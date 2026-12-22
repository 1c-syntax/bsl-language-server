/*
 * This file is a part of BSL Language Server.
 *
 * Copyright (c) 2018-2026
 * Alexey Sosnoviy <labotamy@gmail.com>, Nikita Fedkin <nixel2007@gmail.com> and contributors
 *
 * SPDX-License-Identifier: LGPL-3.0-or-later
 *
 * BSL Language Server is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 3.0 of the License, or (at your option) any later version.
 *
 * BSL Language Server is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with BSL Language Server.
 */
package com.github._1c_syntax.bsl.languageserver.context;

import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.ExpressionTypeInferencer;
import com.github._1c_syntax.bsl.languageserver.types.registry.GlobalScopeProvider;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import com.github._1c_syntax.bsl.types.ConfigurationSource;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.bsl.types.ScriptVariant;
import com.github._1c_syntax.utils.Absolute;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

@CleanupContextBeforeClassAndAfterEachTestMethod
class ServerContextTest extends AbstractServerContextAwareTest {

  private static final String PATH_TO_METADATA = "src/test/resources/metadata/designer";
  private static final String PATH_TO_MODULE_FILE = "CommonModules/ПервыйОбщийМодуль/Ext/Module.bsl";
  private static final String PATH_TO_CATALOG_FILE = "Catalogs/Справочник1/Ext/ManagerModule.bsl";
  private static final String PATH_TO_CATALOG_MODULE_FILE = "Catalogs/Справочник1/Ext/ObjectModule.bsl";

  @MockitoSpyBean(name = "computeConfigurationExecutor")
  private ExecutorService computeConfigurationExecutor;

  @Autowired
  @Qualifier("diagnosticComputerExecutor")
  private ExecutorService workspaceExecutor;

  @Autowired
  private GlobalScopeProvider globalScopeProvider;

  @Test
  void removalThatWaitedForRemovedLockLeavesReplacementWhileItsLockIsHeld() throws Exception {
    // given: документ зарегистрирован, его блокировку держит тестовый поток, а удаление того же
    // URI на другом потоке встало её ждать.
    initServerContext(PATH_TO_METADATA);
    var uri = Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE));
    var removedLock = (ReentrantReadWriteLock) context.getDocumentLock(uri);
    var replacementHeld = new CountDownLatch(1);
    var releaseReplacement = new CountDownLatch(1);
    Future<?> waitingRemoval;
    DocumentContext replacement;
    removedLock.writeLock().lock();
    try {
      waitingRemoval = workspaceExecutor.submit(() -> context.removeDocument(uri));
      await().atMost(Duration.ofSeconds(30)).until(removedLock::hasQueuedThreads);

      // when: документ удалён — его блокировка снята с URI — и заведён заново под новой
      // блокировкой, которую держит другой писатель.
      context.removeDocument(uri);
      replacement = context.addDocument(uri);
      var replacementLock = context.getDocumentLock(uri);
      assertThat(replacementLock).isNotSameAs(removedLock);
      new Thread(() -> {
        replacementLock.writeLock().lock();
        try {
          replacementHeld.countDown();
          releaseReplacement.await();
        } catch (InterruptedException _) {
          Thread.currentThread().interrupt();
        } finally {
          replacementLock.writeLock().unlock();
        }
      }).start();
      assertThat(replacementHeld.await(30, TimeUnit.SECONDS)).isTrue();
    } finally {
      removedLock.writeLock().unlock();
    }

    try {
      // then: ждавшее удаление не трогает новый документ, пока его блокировку держат.
      try {
        waitingRemoval.get(2, TimeUnit.SECONDS);
      } catch (TimeoutException _) {
        // удаление ждёт действующую блокировку
      }
      assertThat(context.getDocumentNoLock(uri)).isSameAs(replacement);
    } finally {
      releaseReplacement.countDown();
    }

    // then: дождавшись её, удаление снимает документ.
    waitingRemoval.get(30, TimeUnit.SECONDS);
    assertThat(context.getDocumentNoLock(uri)).isNull();
  }

  @Test
  void removalOfObservedDocumentThatWaitedForRemovedLockLeavesReplacement() throws Exception {
    // given: удаление конкретного экземпляра документа встало ждать его блокировку.
    initServerContext(PATH_TO_METADATA);
    var uri = Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE));
    var removed = context.getDocumentNoLock(uri);
    assertThat(removed).isNotNull();
    var removedLock = (ReentrantReadWriteLock) context.getDocumentLock(uri);
    Future<?> waitingRemoval;
    DocumentContext replacement;
    removedLock.writeLock().lock();
    try {
      waitingRemoval = workspaceExecutor.submit(() -> context.removeDocumentIfCurrent(removed));
      await().atMost(Duration.ofSeconds(30)).until(removedLock::hasQueuedThreads);

      // when: пока оно ждёт, документ удалён и заведён по тому же URI заново.
      context.removeDocument(uri);
      replacement = context.addDocument(uri);
    } finally {
      removedLock.writeLock().unlock();
    }

    // then: дождавшееся удаление не снимает новый экземпляр.
    waitingRemoval.get(30, TimeUnit.SECONDS);
    assertThat(context.getDocumentNoLock(uri)).isSameAs(replacement);
  }

  @Test
  void writersOfAlreadyRemovedDocumentLeaveNoLockBehind() {
    // given: документ удалён из контекста, а у писателей остался его экземпляр.
    initServerContext(PATH_TO_METADATA);
    var uri = Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE));
    var removed = context.getDocumentNoLock(uri);
    assertThat(removed).isNotNull();
    context.removeDocument(uri);

    // when: запоздавшие писатели обращаются к удалённому экземпляру.
    context.removeDocumentIfCurrent(removed);
    context.refreshSymbolTree(removed);
    context.tryClearDocument(removed);
    context.closeDocument(removed);
    context.rebindDocument(removed);

    // then: блокировка, взятая ради них, не остаётся в контексте.
    ServerContext target = AopTestUtils.getUltimateTargetObject(context);
    @SuppressWarnings("unchecked")
    var documentLocks = (Map<URI, ?>) ReflectionTestUtils.getField(target, "documentLocks");
    assertThat(documentLocks).doesNotContainKey(uri);
  }

  @Test
  void lateWriterOfRemovedDocumentDoesNotDetachLockObtainedByAnotherThread() {
    // given: документ удалён, а другой поток уже получил блокировку его URI, но ещё не взял её
    // (так её получает открытие документа в редакторе перед тем, как завести его заново).
    initServerContext(PATH_TO_METADATA);
    var uri = Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE));
    var removed = context.getDocumentNoLock(uri);
    assertThat(removed).isNotNull();
    context.removeDocument(uri);
    var obtained = context.getDocumentLock(uri);

    // when: запоздавший писатель обращается к удалённому экземпляру.
    context.removeDocumentIfCurrent(removed);
    context.refreshSymbolTree(removed);
    context.tryClearDocument(removed);
    context.closeDocument(removed);
    context.rebindDocument(removed);

    // then: полученная тем потоком блокировка остаётся действующей для URI.
    assertThat(context.getDocumentLock(uri)).isSameAs(obtained);
  }

  @Test
  void writerNestedInHeldLockOfRemovedDocumentKeepsThatLockMapped() {
    // given: документ удалён, а поток взял блокировку его URI сам, снаружи писателя.
    initServerContext(PATH_TO_METADATA);
    var uri = Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE));
    var removed = context.getDocumentNoLock(uri);
    assertThat(removed).isNotNull();
    context.removeDocument(uri);
    var held = context.getDocumentLock(uri);
    held.writeLock().lock();
    try {
      // when: под ней он обращается к удалённому экземпляру.
      context.tryClearDocument(removed);

      // then: блокировка, которую он держит, остаётся действующей для URI — отпустить её
      // можно, найдя по URI.
      assertThat(context.getDocumentLock(uri)).isSameAs(held);
    } finally {
      held.writeLock().unlock();
    }
  }

  @Test
  void retiredDocumentOperationsDoNotLeakStateOrCorruptReplacement() {
    // given: документ удалён из контекста, а у запоздавшего вызывающего остался прежний экземпляр.
    initServerContext(PATH_TO_METADATA);
    var uri = Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE));
    var removed = context.getDocumentNoLock(uri);
    assertThat(removed).isNotNull();
    context.removeDocument(uri);

    // when/then: повторное удаление идемпотентно, а очистка снятого экземпляра не возвращает его в states.
    context.removeDocument(uri);
    assertThat(context.tryClearDocument(removed)).isFalse();
    ServerContext target = AopTestUtils.getUltimateTargetObject(context);
    @SuppressWarnings("unchecked")
    var states = (Map<DocumentContext, DocumentState>) ReflectionTestUtils.getField(target, "states");
    assertThat(states).doesNotContainKey(removed);

    // when/then: по тому же URI заведён новый экземпляр без текста — перечитывание старого игнорируется.
    var replacement = context.addDocument(uri);
    assertThat(replacement).isNotSameAs(removed);
    context.rebuildDocument(removed);
    assertThat(context.getDocumentState(replacement)).isEqualTo(DocumentState.WITHOUT_CONTENT);

    // when/then: новый экземпляр разобран — очистка старого не сбрасывает состояние замены.
    context.rebuildDocument(replacement);
    assertThat(context.getDocumentState(replacement)).isEqualTo(DocumentState.WITH_CONTENT);
    assertThat(context.getDocumentState(removed)).isEqualTo(DocumentState.WITHOUT_CONTENT);
    assertThat(context.tryClearDocument(removed)).isFalse();
    assertThat(context.getDocumentState(replacement)).isEqualTo(DocumentState.WITH_CONTENT);

    // when/then: новый экземпляр открыт — закрытие старого не снимает флаг открытия и текст замены.
    context.openDocument(replacement, replacement.getContent(), 1);
    assertThat(context.isDocumentOpened(replacement)).isTrue();
    assertThat(context.isDocumentOpened(removed)).isFalse();
    context.closeDocument(removed);
    assertThat(context.isDocumentOpened(replacement)).isTrue();
    assertThat(context.getDocumentState(replacement)).isEqualTo(DocumentState.WITH_CONTENT);
  }

  @Autowired
  private TypeService typeService;

  @Autowired
  private TypeRegistry typeRegistry;

  @Test
  void commonModuleLookupMatchesTheLoadedDictionary() {
    initServerContext(PATH_TO_METADATA);
    var configuration = context.getConfiguration();
    var names = configuration.getMergedConfiguration().getCommonModulesByName().keySet();
    assertThat(names).isNotEmpty();
    for (var name : names) {
      assertThat(context.findCommonModuleForTypeName(name)).isEqualTo(configuration.findCommonModule(name));
      var upper = name.toUpperCase(java.util.Locale.ROOT);
      assertThat(context.findCommonModuleForTypeName(upper)).isEqualTo(configuration.findCommonModule(upper));
    }
    for (var name : List.of("СправочникМенеджер.Справочник1", "Unknown.Module", "Unknown")) {
      assertThat(context.findCommonModuleForTypeName(name)).isEqualTo(configuration.findCommonModule(name));
    }
  }

  @Test
  void commonModuleLookupStillWorksAfterMetadataClear() {
    initServerContext(PATH_TO_METADATA);
    var name = context.getConfiguration().getMergedConfiguration().getCommonModulesByName().keySet()
      .iterator().next();
    assertThat(context.findCommonModuleForTypeName(name)).isPresent();
    context.clear();
    assertThat(context.findCommonModuleForTypeName(name)).isPresent();
    assertThat(context.findCommonModuleForTypeName("Unknown.Module"))
      .isEqualTo(context.getConfiguration().findCommonModule("Unknown.Module"));
  }

  @Test
  void scriptVariantLanguageFollowsTheConfiguration() {
    initServerContext(PATH_TO_METADATA);

    assertThat(context.getConfiguration().getScriptVariant()).isEqualTo(ScriptVariant.RUSSIAN);
    assertThat(context.getScriptVariantLanguage())
      .as("язык исходников проекта — из ScriptVariant конфигурации, а не из настроек LS")
      .isEqualTo(Language.RU);
  }

  @Test
  void withoutConfigurationScriptVariantLanguageFallsBackToTheServerLanguage() {
    // Проект без mdclasses-конфы: ScriptVariant взять неоткуда, остаётся язык сервера.
    initServerContext();
    var serverLanguage = context.getLanguageServerConfiguration().getLanguage();

    assertThat(context.getConfiguration().getConfigurationSource()).isEqualTo(ConfigurationSource.EMPTY);
    assertThat(context.getScriptVariantLanguage()).isEqualTo(serverLanguage);
  }

  @Test
  void testConfigurationMetadata() {
    // given
    initServerContext(PATH_TO_METADATA);

    // when
    var configurationMetadata = context.getConfiguration();

    // then
    assertThat(configurationMetadata).isNotNull();

    assertThat(configurationMetadata.getScriptVariant()).isEqualTo(ScriptVariant.RUSSIAN);

    assertThat(configurationMetadata.getConfigurationSource()).isEqualTo(ConfigurationSource.DESIGNER);

    assertThat(configurationMetadata.getCompatibilityMode().getMinor()).isEqualTo(3);
    assertThat(configurationMetadata.getCompatibilityMode().getVersion()).isEqualTo(10);

    File file = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    ModuleType type = configurationMetadata.getModuleTypeByURI(Absolute.uri(file.toURI()));
    assertThat(type).isEqualTo(ModuleType.CommonModule);
  }

  @Test
  void testMdoRefs() {
    // given
    initServerContext(PATH_TO_METADATA);
    var mdoRefCommonModule = "CommonModule.ПервыйОбщийМодуль";

    var documentContext = addDocumentContext(context, PATH_TO_MODULE_FILE);

    // then
    assertThat(context.getDocument(mdoRefCommonModule, documentContext.getModuleType()))
      .isPresent()
      .get()
      .isEqualTo(documentContext);
    assertThat(context.getDocuments(mdoRefCommonModule))
      .hasSize(1)
      .containsKey(documentContext.getModuleType())
      .containsValue(documentContext);

    // given — документы справочника; повтор добавления того же файла для проверки на дубль
    addDocumentContext(context, PATH_TO_CATALOG_MODULE_FILE);
    addDocumentContext(context, PATH_TO_CATALOG_FILE);

    // для проверки на дубль
    addDocumentContext(context, PATH_TO_CATALOG_FILE);

    // then
    assertThat(context.getDocuments("Catalog.Справочник1"))
      .hasSize(2)
      .containsKeys(ModuleType.ManagerModule, ModuleType.ObjectModule);

    // when
    context.removeDocument(Absolute.uri(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE)));

    // then
    assertThat(context.getDocument(mdoRefCommonModule, ModuleType.CommonModule))
      .isNotPresent();
  }

  @Test
  void testErrorConfigurationMetadata() {
    // given
    Path path = Absolute.path(PATH_TO_METADATA + "test");

    initServerContext(path);

    // when
    var configurationMetadata = context.getConfiguration();

    // then
    assertThat(configurationMetadata).isNotNull();
    assertThat(configurationMetadata.getModulesByType()).isEmpty();
  }

  @Test
  void testPopulateContext() {
    // given
    initServerContext(PATH_TO_METADATA, false);
    assertThat(context.getDocuments()).isEmpty();

    // when
    context.populateContext();

    // then
    assertThat(context.getDocuments()).hasSizeGreaterThan(0);
  }

  /** Каталоги, перечисленные в {@code excludePaths} конфигурации, не попадают в начальный контекст. */
  @Test
  void testPopulateContextExcludesPathsFromConfig() {
    // given
    Path path = Absolute.path(PATH_TO_METADATA);
    initServerContext(path, false);
    context.getLanguageServerConfiguration().setExcludePaths(List.of("CommonModules"));

    // when
    context.populateContext();

    // then
    var documents = context.getDocuments();
    assertThat(documents).isNotEmpty();
    var commonModuleUris = documents.keySet().stream()
      .map(URI::getPath)
      .filter(p -> p.contains("CommonModules"))
      .toList();
    assertThat(commonModuleUris).isEmpty();
  }

  @Test
  void configurationReadInBackgroundIsNotAwaited() {
    // given
    var finishReading = addWorkspacePreparedInBackground();

    // when
    var seenMeanwhile = context.getConfiguration().getConfigurationSource();
    var documentContext = addDocumentContext(context, PATH_TO_MODULE_FILE);
    var moduleTypeMeanwhile = documentContext.getModuleType();
    var managerTypeMeanwhile = typeRegistry.resolve("СправочникМенеджер.Справочник1");
    finishReading.countDown();
    context.awaitPreparation();

    // then
    assertThat(seenMeanwhile).isEqualTo(ConfigurationSource.EMPTY);
    assertThat(moduleTypeMeanwhile).isEqualTo(ModuleType.UNKNOWN);
    assertThat(managerTypeMeanwhile).isEmpty();
    assertThat(context.getConfiguration().getConfigurationSource()).isEqualTo(ConfigurationSource.DESIGNER);
    assertThat(typeRegistry.resolve("СправочникМенеджер.Справочник1"))
      .as("регистрация читает настоящие метаданные, а не пустую конфигурацию на время подготовки")
      .isPresent();
    assertThat(documentContext.getModuleType()).isEqualTo(ModuleType.CommonModule);
    assertThat(context.getDocument("CommonModule.ПервыйОбщийМодуль", ModuleType.CommonModule))
      .contains(documentContext);
  }

  @Test
  void failedRegistrationStillEndsPreparation() {
    // given: чтение метаданных падает — регистрация типов кончается исключением.
    serverContextProvider.clear();
    doThrow(new IllegalStateException("metadata reading failed"))
      .when(computeConfigurationExecutor).submit(ArgumentMatchers.<Callable<Object>>any());

    // when
    var workspace = serverContextProvider.addWorkspace(Absolute.uri(Absolute.path(PATH_TO_METADATA).toUri()));

    // then: подготовка заканчивается — наполнение, которое её ждёт, не повиснет.
    assertTimeoutPreemptively(Duration.ofSeconds(30), workspace::awaitPreparation);
  }

  @Test
  void workspaceRemovedWhilePreparingWaitsForPreparationToEnd() throws InterruptedException {
    // given: рабочую область снимают, пока её типы ещё регистрируются.
    var finishReading = addWorkspacePreparedInBackground();
    var workspaceUri = context.getWorkspaceUri();
    var removing = new Thread(() ->
      serverContextProvider.removeWorkspace(new WorkspaceFolder(workspaceUri.toString(), "test")));
    removing.start();
    await().atMost(Duration.ofSeconds(10)).until(() -> removing.getState() == Thread.State.WAITING);

    // when
    finishReading.countDown();
    removing.join(Duration.ofSeconds(30));

    // then: конец регистрации нашёл свой контекст, и снятие дождалось его.
    assertThat(removing.isAlive()).isFalse();
    assertThat(serverContextProvider.getAllContexts()).doesNotContainKey(workspaceUri);
  }

  @Test
  void populateWaitsForConfigurationTypes() throws InterruptedException {
    // given
    var finishReading = addWorkspacePreparedInBackground();
    var workspaceUri = context.getWorkspaceUri();
    var populating = new Thread(() -> WorkspaceContextHolder.run(workspaceUri, context::populateContext));
    populating.start();
    await().atMost(Duration.ofSeconds(10)).until(() -> populating.getState() == Thread.State.WAITING);

    // when
    var documentsMeanwhile = context.getDocuments().size();
    finishReading.countDown();
    populating.join(Duration.ofSeconds(60));

    // then
    assertThat(documentsMeanwhile).as("наполнение ждёт регистрации типов").isZero();
    assertThat(populating.isAlive()).isFalse();
    assertThat(context.getDocuments()).isNotEmpty();
    assertThat(context.getDocument("CommonModule.ПервыйОбщийМодуль", ModuleType.CommonModule)).isPresent();
  }

  @Test
  void documentOpenedWhilePreparingIsReboundWithoutReparsing() throws IOException {
    // given
    var finishReading = addWorkspacePreparedInBackground();
    var file = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    var documentContext = context.addDocument(Absolute.uri(file));
    context.openDocument(documentContext, Files.readString(file.toPath()), 1);
    var symbolTreeMeanwhile = documentContext.getSymbolTree();
    var astMeanwhile = documentContext.getAst();
    var moduleTypeRefMeanwhile = globalScopeProvider.moduleTypeRefByUri(documentContext.getUri());

    // when
    finishReading.countDown();
    context.awaitPreparation();

    // then
    assertThat(documentContext.getAst()).as("текст заново не разбирается").isSameAs(astMeanwhile);
    assertThat(documentContext.getSymbolTree()).isNotSameAs(symbolTreeMeanwhile);
    assertThat(documentContext.getSymbolTree().getModule().getName()).isEqualTo("CommonModule.ПервыйОбщийМодуль");
    assertThat(documentContext.getModuleType()).isEqualTo(ModuleType.CommonModule);
    assertThat(context.getDocumentState(documentContext)).isEqualTo(DocumentState.WITH_CONTENT);
    // Модуль зарегистрирован слушателем изменения привязки: правки текста не было.
    assertThat(moduleTypeRefMeanwhile).isEmpty();
    assertThat(globalScopeProvider.moduleTypeRefByUri(documentContext.getUri())).isPresent();
  }

  @Test
  void documentOpenedWhilePreparingIsRecomputedOnItsNewSymbols() {
    // given: документ открыт, пока читаются метаданные, — значения его функций посчитаны по
    // дереву символов без конфигурации, и раскладка расчёта по потоку осела по узлам дерева
    // разбора, которое перепривязка оставит прежним.
    var finishReading = addWorkspacePreparedInBackground();
    var file = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    var documentContext = context.addDocument(Absolute.uri(file));
    var inferencerLog = (Logger) LoggerFactory.getLogger(ExpressionTypeInferencer.class);
    var logged = new ListAppender<ILoggingEvent>();
    logged.start();
    inferencerLog.addAppender(logged);
    try {
      context.openDocument(documentContext, """
        Функция Собрать(Значение) Экспорт
        	Если Значение = 1 Тогда
        		Результат = Новый Массив;
        		Для Индекс = 0 По Результат.ВГраница() Цикл
        			Результат[Индекс] = 1;
        		КонецЦикла;
        		Возврат Результат;
        	КонецЕсли;
        	Результат = Новый Структура;
        	Возврат Результат;
        КонецФункции
        """, 1);
      // Тип в точке спрашивают и запросы редактора — подсказка, подсветка.
      typeService.expressionTypesAt(documentContext, new Position(6, 12));

      // when: метаданные прочитаны, документ перепривязан, и его функции пересчитаны.
      finishReading.countDown();
      context.awaitPreparation();
    } finally {
      inferencerLog.detachAppender(logged);
    }

    // then: пересчёт видел уже сброшенную раскладку. Возьми он прежнюю — её ячейки ссылаются
    // на символы прежнего дерева, и переменная «не размещена в расчёте по потоку».
    assertThat(logged.list).filteredOn(event -> event.getLevel() == Level.ERROR).isEmpty();
  }

  @Test
  void documentClearedWhilePreparingDoesNotStayUnderModuleTypeComputedWithoutConfiguration() {
    // given
    var finishReading = addWorkspacePreparedInBackground();
    var documentContext = addDocumentContext(context, PATH_TO_MODULE_FILE);
    var mdoRefMeanwhile = documentContext.getMdoRef();
    // Очистка сбрасывает и тип модуля, посчитанный без конфигурации.
    context.tryClearDocument(documentContext);

    // when
    finishReading.countDown();
    context.awaitPreparation();

    // then
    assertThat(context.getDocuments(mdoRefMeanwhile)).doesNotContainKey(ModuleType.UNKNOWN);
    assertThat(context.getDocument("CommonModule.ПервыйОбщийМодуль", ModuleType.CommonModule))
      .contains(documentContext);
  }

  /** Сорвавшееся чтение файла не помечает документ прочитанным: следующая попытка читает файл снова. */
  @Test
  void rebuildDocumentFromUnreadableFileLeavesDocumentWithoutContent(@TempDir Path tempDir) throws IOException {
    // given: на месте файла каталог — существует, но прочитать нельзя
    initServerContext();
    var file = tempDir.resolve("Unreadable.bsl");
    var documentContext = context.addDocument(Absolute.uri(file.toUri()));
    Files.createDirectory(file);

    // when
    context.rebuildDocument(documentContext);

    // then
    assertThat(context.getDocumentState(documentContext)).isEqualTo(DocumentState.WITHOUT_CONTENT);

    // when: файл стал читаемым
    Files.delete(file);
    Files.writeString(file, "Процедура Тест()\nКонецПроцедуры\n");
    context.rebuildDocument(documentContext);

    // then
    assertThat(context.getDocumentState(documentContext)).isEqualTo(DocumentState.WITH_CONTENT);
    assertThat(documentContext.getContent()).contains("Процедура Тест()");
  }

  @Test
  void orderFilesForPopulationPrioritizesCommonManagerAndLargeModules(@TempDir Path tempDir) throws IOException {
    var smallObject = tempDir.resolve("Catalogs/A/Ext/ObjectModule.bsl");
    var commonSmall = tempDir.resolve("CommonModules/ModA/Ext/Module.bsl");
    var managerMedium = tempDir.resolve("Catalogs/B/Ext/ManagerModule.bsl");
    var largeObject = tempDir.resolve("Documents/Big/Ext/ObjectModule.bsl");

    Files.createDirectories(smallObject.getParent());
    Files.createDirectories(commonSmall.getParent());
    Files.createDirectories(managerMedium.getParent());
    Files.createDirectories(largeObject.getParent());

    Files.writeString(smallObject, "Процедура М() КонецПроцедуры\n".repeat(10));
    Files.writeString(commonSmall, "Процедура О() КонецПроцедуры\n");
    Files.writeString(managerMedium, "Процедура С() КонецПроцедуры\n".repeat(5));
    Files.write(largeObject, new byte[1_000_001]);

    var ordered = ServerContext.orderFilesForPopulation(List.of(
      smallObject.toFile(),
      commonSmall.toFile(),
      managerMedium.toFile(),
      largeObject.toFile()
    ));

    assertThat(ordered).containsExactly(
      largeObject.toFile(),
      managerMedium.toFile(),
      commonSmall.toFile(),
      smallObject.toFile()
    );
  }

  /**
   * Добавить рабочую область с конфигурацией, не дожидаясь её подготовки: чтение метаданных
   * идёт в фоне и не закончится, пока не отпущена защёлка.
   *
   * @return защёлка, по которой заканчивается чтение метаданных.
   */
  private CountDownLatch addWorkspacePreparedInBackground() {
    serverContextProvider.clear();
    var finishReading = new CountDownLatch(1);
    doAnswer(invocation -> {
      awaitUninterruptibly(finishReading);
      return invocation.callRealMethod();
    }).when(computeConfigurationExecutor).submit(ArgumentMatchers.<Callable<Object>>any());
    context = serverContextProvider.addWorkspace(Absolute.uri(Absolute.path(PATH_TO_METADATA).toUri()));
    WorkspaceContextHolder.set(context.getWorkspaceUri());
    return finishReading;
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private DocumentContext addDocumentContext(ServerContext serverContext, String path) {
    var file = new File(PATH_TO_METADATA, path);
    var uri = Absolute.uri(file);
    var documentContext = serverContext.addDocument(uri);
    serverContext.rebuildDocument(documentContext);
    return documentContext;
  }
}
