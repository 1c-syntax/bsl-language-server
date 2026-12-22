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
package com.github._1c_syntax.bsl.languageserver.types.registry;

import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.DocumentState;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextSymbolTreeRebuiltEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentClearedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentRemovedEvent;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SourceDefinedSymbol;
import com.github._1c_syntax.bsl.languageserver.references.ReferenceIndex;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.symbol.PlatformMemberSymbol;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.utils.Absolute;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Модули заимствованного документа из основной конфигурации и из расширения строятся, не
 * дожидаясь друг друга.
 * <p>
 * Модуль объекта документа и модуль объекта расширения, заимствующего документ, — источники
 * членов одного типа {@code ДокументОбъект.Документ1}; так же устроены модули менеджера. Строя
 * или проверяя дерево символов под блокировкой документа, модуль спрашивает члены своего типа —
 * какие его методы обработчики событий, какие голые присваивания реквизиты, — то есть читает
 * и дерево второго модуля, а тип его экспортной переменной со ссылкой «см.» ищет по функции из
 * того же дерева. Если второй модуль в это же время перестраивается, а его построение так же
 * читает дерево первого, ожидание замкнётся: так зависал {@code analyze}.
 */
@CleanupContextBeforeClassAndAfterClass
class BorrowedDocumentModulesLockTest extends AbstractServerContextAwareTest {

  private static final Path FIXTURE =
    Path.of("src/test/resources/metadata/borrowedDocumentModules").toAbsolutePath();
  private static final String MAIN_OBJECT_MODULE = "cf/Documents/Документ1/Ext/ObjectModule.bsl";
  private static final String EXTENSION_OBJECT_MODULE = "cfe/Documents/Документ1/Ext/ObjectModule.bsl";
  private static final String MAIN_MANAGER_MODULE = "cf/Documents/Документ1/Ext/ManagerModule.bsl";
  private static final String EXTENSION_MANAGER_MODULE = "cfe/Documents/Документ1/Ext/ManagerModule.bsl";
  private static final String LATE_VARIABLE = "Поздний";

  @Autowired
  private TypeRegistry typeRegistry;

  @Autowired
  private GlobalScopeProvider globalScopeProvider;

  @Autowired
  private ConfigurableApplicationContext applicationContext;

  @Autowired
  private ConfigurationModuleMembersProvider membersProvider;

  @Autowired
  private ReferenceIndex referenceIndex;

  @Autowired
  @Qualifier("diagnosticComputerExecutor")
  private ExecutorService executor;

  @Test
  void objectModuleRereadDoesNotWaitForExtensionModule() throws Exception {
    // given: блокировку модуля расширения держит тестовый поток, как держал бы её поток,
    // перестраивающий этот модуль. Памятка членов типа сброшена: иначе члены модулей не
    // перечитываются.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();
    typeRegistry.invalidateMembers(objectType);
    var extensionLock = computeLock(extension);
    extensionLock.lock();
    try {
      // when: модуль основной конфигурации перечитан с тем же текстом, как во втором проходе
      // analyze; вставшее перечитывание обрывается таймаутом ожидания, а не вешает весь прогон.
      var content = Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
      executor.submit(() -> context.rebuildDocument(main, content, 1)).get(30, TimeUnit.SECONDS);

      // then: в членах типа, собранных на другом потоке, пока модуль расширения занят, есть
      // экспортный метод этого модуля и его экспортная переменная с типом по ссылке «см.», оба —
      // из прежнего дерева модуля.
      assertThat(main.getContent()).isEqualTo(content);
      var members = executor.submit(() -> typeRegistry.getMembers(objectType, FileType.BSL))
        .get(30, TimeUnit.SECONDS);
      assertThat(members).extracting(MemberDescriptor::name).contains("Расш1_Заполнить");
      assertThat(members)
        .filteredOn(member -> member.name().equals("Расш1_Кэш"))
        .extracting(member -> member.returnType().qualifiedName())
        .containsExactly("Структура");

      // when: перестроение модуля расширения закончилось, экспортный метод в нём переименован.
      var changed = Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE))
        .replace("Расш1_Заполнить", "Расш1_Очистить");
      context.rebuildDocument(extension, changed, 1);
    } finally {
      extensionLock.unlock();
    }

    // then: члены типа собраны по новому дереву модуля расширения, прежнее в памятке не осталось.
    assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
      .extracting(MemberDescriptor::name)
      .contains("Расш1_Очистить")
      .doesNotContain("Расш1_Заполнить");
  }

  @Test
  void extensionModuleEditDoesNotWaitForMainModule() throws Exception {
    // given: блокировку модуля основной конфигурации держит тестовый поток.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();
    typeRegistry.invalidateMembers(objectType);
    var mainLock = computeLock(main);
    mainLock.lock();
    try {
      // when: в модуль расширения дописали процедуру, которая присваивает экспортной переменной
      // модуля основной конфигурации, — дерево строится заново.
      var content = Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE))
        + "\nПроцедура Расш1_Сбросить()\n\tКэш = Неопределено;\nКонецПроцедуры\n";
      executor.submit(() -> context.rebuildDocument(extension, content, 1)).get(30, TimeUnit.SECONDS);

      // then: дерево построено по новому тексту, а присваивание признано реквизитом типа — по
      // прежнему дереву модуля основной конфигурации.
      var tree = extension.getSymbolTree();
      assertThat(tree.getMethodSymbol("Расш1_Сбросить")).isPresent();
      assertThat(tree.getBasis().bareSelfProperties()).contains("Кэш");
    } finally {
      mainLock.unlock();
    }
  }

  @Test
  void extensionTreeBuiltOverRebuildingMainModuleIsCorrectedOnReread() throws Exception {
    // given: модуль расширения построен, пока модуль основной конфигурации перестраивался и
    // ещё не объявил экспортную переменную, которой расширение присваивает.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionContent = extensionAssigningLateVariable();
    // Перепроверки соседних модулей откладываются: дерево должно исправить само перечитывание.
    var deferred = new CopyOnWriteArrayList<Runnable>();
    ConfigurationModuleMembersProvider provider = AopTestUtils.getUltimateTargetObject(membersProvider);
    var refreshExecutor = ReflectionTestUtils.getField(provider, "coSourceRefreshExecutor");
    ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", deferringExecutor(deferred));
    try {
      buildExtensionWhileMainModuleRebuildsDeclaringLateVariable(main, extension, extensionContent);

      // when: модуль расширения перечитан с тем же текстом, как во втором проходе analyze.
      context.rebuildDocument(extension, extensionContent, 2);

      // then: присваивание признано реквизитом типа — по дереву модуля основной конфигурации,
      // достроенному после первого построения расширения, — и индекс ссылок собран по новому
      // дереву, хотя ни одна перепроверка ещё не выполнялась.
      assertThat(deferred).isNotEmpty();
      assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).contains(LATE_VARIABLE);
      assertLateVariableRefersToMainModule(extension, extensionContent);

      // when: отложенные перепроверки выполнены — и те, что они начинают сами.
      while (!deferred.isEmpty()) {
        deferred.removeFirst().run();
      }

      // then: дерево перечитанного модуля годно, и перепроверка его не испортила.
      assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).contains(LATE_VARIABLE);
      assertLateVariableRefersToMainModule(extension, extensionContent);
    } finally {
      ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", refreshExecutor);
    }
  }

  @Test
  void extensionTreeBuiltOverRebuildingMainModuleIsCorrectedWithoutReread() throws Exception {
    // given: модуль расширения построен, пока модуль основной конфигурации перестраивался и
    // ещё не объявил экспортную переменную, которой расширение присваивает.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionContent = extensionAssigningLateVariable();
    var events = new CopyOnWriteArrayList<ApplicationEvent>();

    try (var _ = recordEvents(extension, events)) {
      // when: перестроение модуля основной конфигурации закончилось, а модуль расширения после
      // этого никто не перечитывает — в редакторе правили только основной модуль.
      buildExtensionWhileMainModuleRebuildsDeclaringLateVariable(main, extension, extensionContent);

      // then: дерево модуля расширения не осталось построенным по прежнему дереву основного:
      // присваивание признано реквизитом типа, и индекс ссылок собран по новому дереву. Дерево
      // перепроверяется не на потоке правки, поэтому результат дожидается.
      await().pollInSameThread().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
        assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).contains(LATE_VARIABLE);
        assertLateVariableRefersToMainModule(extension, extensionContent);
        // Об этом сказано перестройкой дерева — под блокировкой документа; изменение текста было
        // одно — правка расширения.
        assertThat(events)
          .hasAtLeastOneElementOfType(DocumentContextSymbolTreeRebuiltEvent.class)
          .doesNotHaveAnyElementsOfTypes(TreeRebuiltOutsideLock.class);
        assertThat(events)
          .filteredOn(DocumentContextContentChangedEvent.class::isInstance)
          .map(DocumentContextContentChangedEvent.class::cast)
          .filteredOn(DocumentContextContentChangedEvent::isContentChanged)
          .hasSize(1);
      });
    }
  }

  @Test
  void releasedExtensionTreeIsCorrectedWhenMainModuleDeclaresVariable() throws Exception {
    // given: модуль расширения разобран при наполнении и освобождён, а модуль основной
    // конфигурации ещё не объявляет переменную, которой расширение присваивает.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionContent = Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE));
    assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).doesNotContain(LATE_VARIABLE);
    assertThat(context.getDocumentState(extension)).isEqualTo(DocumentState.WITHOUT_CONTENT);

    var events = new CopyOnWriteArrayList<ApplicationEvent>();

    try (var _ = recordEvents(extension, events)) {
      // when: в модуле основной конфигурации объявили экспортную переменную, а файл модуля
      // расширения никто не открывал.
      var mainContent = "Перем " + LATE_VARIABLE + " Экспорт;\n"
        + Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
      context.rebuildDocument(main, mainContent, 1);

      // then: дерево модуля расширения построено заново по его файлу, присваивание признано
      // реквизитом типа, индекс ссылок собран по новому дереву, а сам модуль снова освобождён:
      // иначе каждый такой модуль держал бы текст до конца сессии. Текст модуля не менялся —
      // об этом сказано перестройкой дерева, а не изменением содержимого.
      await().pollInSameThread().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
        assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).contains(LATE_VARIABLE);
        assertLateVariableRefersToMainModule(extension, extensionContent);
        assertThat(context.getDocumentState(extension)).isEqualTo(DocumentState.WITHOUT_CONTENT);
        assertThat(events)
          .hasAtLeastOneElementOfType(DocumentContextSymbolTreeRebuiltEvent.class)
          .doesNotHaveAnyElementsOfTypes(TreeRebuiltOutsideLock.class);
        assertThat(events)
          .filteredOn(DocumentContextContentChangedEvent.class::isInstance)
          .map(DocumentContextContentChangedEvent.class::cast)
          .noneMatch(DocumentContextContentChangedEvent::isContentChanged);
      });
    }
  }

  @Test
  void refreshOfReplacedModuleLeavesItsReplacementAlone() throws Exception {
    // given: модуль расширения разобран при наполнении и освобождён; его освобождение после
    // перепроверки отслеживается по экземпляру.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionUri = extension.getUri();
    var staleRefreshCleared = new CountDownLatch(1);
    ApplicationListener<ServerContextDocumentClearedEvent> listener = (ServerContextDocumentClearedEvent event) -> {
      if (event.getDocumentContext() == extension) {
        staleRefreshCleared.countDown();
      }
    };
    applicationContext.addApplicationListener(listener);
    var mainContent = "Перем " + LATE_VARIABLE + " Экспорт;\n"
      + Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
    var extensionLock = computeLock(extension);
    Future<DocumentContext> replacement;
    try {
      extensionLock.lock();
      try {
        // when: в основном модуле объявили переменную, и перепроверка модуля расширения уже
        // убедилась, что он действующий, но ждёт построения его дерева.
        context.rebuildDocument(main, mainContent, 1);
        await().atMost(Duration.ofSeconds(30)).until(extensionLock::hasQueuedThreads);

        // when: тем временем файл модуля расширения удалили и завели заново — с тем же URI, но
        // другим экземпляром, — и перечитали.
        replacement = executor.submit(() -> {
          context.removeDocument(extensionUri);
          var fresh = context.addDocument(extensionUri);
          context.rebuildDocument(fresh);
          return fresh;
        });
        try {
          replacement.get(2, TimeUnit.SECONDS);
        } catch (TimeoutException _) {
          // удаление дожидается перепроверки
        }
      } finally {
        extensionLock.unlock();
      }
      var fresh = replacement.get(30, TimeUnit.SECONDS);
      assertThat(staleRefreshCleared.await(30, TimeUnit.SECONDS)).isTrue();

      // then: перепроверка прежнего экземпляра не тронула новый: он действующий и разобран.
      assertThat(fresh).isNotSameAs(extension);
      assertThat(context.getDocument(extensionUri)).isSameAs(fresh);
      assertThat(context.getDocumentState(fresh)).isEqualTo(DocumentState.WITH_CONTENT);
    } finally {
      applicationContext.removeApplicationListener(listener);
    }
  }

  @Test
  void managerModuleEditDoesNotWaitForExtensionModule() throws Exception {
    // given: модули менеджера — источники членов типа ДокументМенеджер.Документ1, блокировку
    // модуля расширения держит тестовый поток.
    initServerContext(FIXTURE);
    var main = document(MAIN_MANAGER_MODULE);
    var extension = document(EXTENSION_MANAGER_MODULE);
    var managerType = typeRegistry.resolve("ДокументМенеджер.Документ1", FileType.BSL).orElseThrow();
    typeRegistry.invalidateMembers(managerType);
    var extensionLock = computeLock(extension);
    extensionLock.lock();
    try {
      // when: модуль основной конфигурации правят — дерево строится заново.
      var content = Files.readString(FIXTURE.resolve(MAIN_MANAGER_MODULE)) + "\n";
      executor.submit(() -> context.rebuildDocument(main, content, 1)).get(30, TimeUnit.SECONDS);

      // then: дерево построено по новому тексту, а в членах типа, собранных на другом потоке,
      // пока модуль расширения занят, есть его экспортная функция.
      assertThat(main.getContent()).isEqualTo(content);
      var members = executor.submit(() -> typeRegistry.getMembers(managerType, FileType.BSL))
        .get(30, TimeUnit.SECONDS);
      assertThat(members).extracting(MemberDescriptor::name).contains("Расш1_Найти");
    } finally {
      extensionLock.unlock();
    }
  }

  @Test
  void removedExtensionModuleDropsMembersRefreshesMainAndRebindsReplacement() throws Exception {
    // given: модуль основной конфигурации присваивает экспортной переменной модуля расширения,
    // и его дерево считает это обращением к реквизиту типа.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionUri = extension.getUri();
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();
    var mainContent = Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE))
      + "\nПроцедура СброситьКэшРасширения()\n\tРасш1_Кэш = Неопределено;\nКонецПроцедуры\n";
    context.rebuildDocument(main, mainContent, 1);
    assertThat(main.getSymbolTree().getBasis().bareSelfProperties()).contains("Расш1_Кэш");

    // when: модуль расширения удалён из рабочей области.
    context.removeDocument(extensionUri);

    // then: его члены исчезли из типа, обратная ссылка URI очищена, а дерево основного модуля
    // перепроверено и больше не считает присваивание обращением к реквизиту.
    assertThat(globalScopeProvider.moduleTypeRefByUri(extensionUri)).isEmpty();
    assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
      .extracting(MemberDescriptor::name)
      .doesNotContain("Расш1_Кэш", "Расш1_Заполнить");
    await().pollInSameThread().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
      assertThat(main.getSymbolTree().getBasis().bareSelfProperties()).doesNotContain("Расш1_Кэш")
    );

    // when: модуль расширения заведён заново по тому же URI с новым экспортным методом.
    var fresh = context.addDocument(extensionUri);
    var freshContent = Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE))
      + "\nПроцедура Расш1_ПослеВозврата() Экспорт\nКонецПроцедуры\n";
    context.rebuildDocument(fresh, freshContent, 1);

    // then: члены типа читаются с нового экземпляра без дублирования, а основной модуль снова
    // признаёт присваивание реквизитом типа.
    assertThat(fresh).isNotSameAs(extension);
    var membersAfterReadd = typeRegistry.getMembers(objectType, FileType.BSL);
    assertThat(membersAfterReadd)
      .extracting(MemberDescriptor::name)
      .contains("Расш1_Кэш", "Расш1_ПослеВозврата");
    assertThat(membersAfterReadd)
      .filteredOn(member -> member.name().equals("Расш1_ПослеВозврата"))
      .hasSize(1);
    await().pollInSameThread().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
      assertThat(main.getSymbolTree().getBasis().bareSelfProperties()).contains("Расш1_Кэш")
    );
  }

  @Test
  void rejectedCoSourceRefreshDoesNotFailRebuild() throws Exception {
    // given: исполнитель фоновых перепроверок со-источников отклоняет задачи (например, при остановке).
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();
    ConfigurationModuleMembersProvider provider = AopTestUtils.getUltimateTargetObject(membersProvider);
    var refreshExecutor = ReflectionTestUtils.getField(provider, "coSourceRefreshExecutor");
    AsyncTaskExecutor rejectingExecutor = task -> {
      throw new TaskRejectedException("rejected");
    };
    ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", rejectingExecutor);
    try {
      // when: в основном модуле добавлена новая экспортная переменная.
      var mainContent = "Перем " + LATE_VARIABLE + " Экспорт;\n"
        + Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
      context.rebuildDocument(main, mainContent, 1);

      // then: перестроение и регистрация членов завершаются штатно, без исключения наружу.
      assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
        .extracting(MemberDescriptor::name)
        .contains(LATE_VARIABLE);
    } finally {
      ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", refreshExecutor);
    }
  }

  @Test
  void delayedRemovalEventAfterReplacementRegisteredPreservesReplacement() throws Exception {
    // given: модуль расширения удалён, заведён заново по тому же URI и уже разобран.
    initServerContext(FIXTURE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionUri = extension.getUri();
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();

    context.removeDocument(extensionUri);
    var fresh = context.addDocument(extensionUri);
    var freshContent = Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE))
      + "\nПроцедура Расш1_ПослеВозврата() Экспорт\nКонецПроцедуры\n";
    context.rebuildDocument(fresh, freshContent, 1);

    // when: приходит запоздавшее событие удаления прежнего экземпляра по тому же URI.
    applicationContext.publishEvent(new ServerContextDocumentRemovedEvent(context, extensionUri));

    // then: регистрация живой замены и её члены не затронуты.
    assertThat(globalScopeProvider.moduleTypeRefByUri(extensionUri)).contains(objectType);
    assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
      .extracting(MemberDescriptor::name)
      .contains("Расш1_Кэш", "Расш1_ПослеВозврата");
  }

  @Test
  void removalEventAfterAddDocumentBeforeReplacementRebuildClearsRemovedRegistration() throws Exception {
    // given: при публикации события удаления по тому же URI успевает выполниться addDocument
    // без разбора — ещё до того, как провайдер обработает удаление старого экземпляра.
    initServerContext(FIXTURE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionUri = extension.getUri();
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();
    var freshRef = new AtomicReference<DocumentContext>();
    SmartApplicationListener addBeforeCleanup = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return ServerContextDocumentRemovedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        var removed = (ServerContextDocumentRemovedEvent) event;
        if (removed.getUri().equals(extensionUri)) {
          freshRef.compareAndSet(null, context.addDocument(extensionUri));
        }
      }
    };
    applicationContext.addApplicationListener(addBeforeCleanup);
    try {
      // when: прежний документ удалён, а новый уже создан через addDocument, но ещё не разобран.
      context.removeDocument(extensionUri);

      // then: устаревшая регистрация удалённого экземпляра очищена, несмотря на наличие fresh.
      var fresh = freshRef.get();
      assertThat(fresh).isNotNull().isNotSameAs(extension);
      assertThat(context.getDocumentNoLock(extensionUri)).isSameAs(fresh);
      assertThat(globalScopeProvider.moduleTypeRefByUri(extensionUri)).isEmpty();
      assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
        .extracting(MemberDescriptor::name)
        .doesNotContain("Расш1_Кэш", "Расш1_Заполнить");

      // when: новый экземпляр разбирается.
      var freshContent = Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE))
        + "\nПроцедура Расш1_ПослеВозврата() Экспорт\nКонецПроцедуры\n";
      context.rebuildDocument(fresh, freshContent, 1);

      // then: члены нового экземпляра зарегистрированы штатно.
      assertThat(globalScopeProvider.moduleTypeRefByUri(extensionUri)).contains(objectType);
      assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
        .extracting(MemberDescriptor::name)
        .contains("Расш1_Кэш", "Расш1_ПослеВозврата");
    } finally {
      applicationContext.removeApplicationListener(addBeforeCleanup);
    }
  }

  @Test
  void extensionRegisteredAfterMainModuleDeclaredVariableIsCorrected() throws Exception {
    // given: модуль расширения заведён заново и ещё не стал источником членов типа. Его дерево
    // построено по прежнему дереву модуля основной конфигурации, где переменной ещё нет, а
    // регистрация источника задержана.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extensionUri = document(EXTENSION_OBJECT_MODULE).getUri();
    var extensionContent = extensionAssigningLateVariable();
    var mainContent = "Перем " + LATE_VARIABLE + " Экспорт;\n"
      + Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
    var deferred = new CopyOnWriteArrayList<Runnable>();
    ConfigurationModuleMembersProvider provider = AopTestUtils.getUltimateTargetObject(membersProvider);
    var refreshExecutor = ReflectionTestUtils.getField(provider, "coSourceRefreshExecutor");
    ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", deferringExecutor(deferred));
    var extensionRef = new AtomicReference<DocumentContext>();
    var extensionTreeBuilt = new CountDownLatch(1);
    var releaseExtension = new CountDownLatch(1);
    SmartApplicationListener holdExtensionBeforeRegistration = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return DocumentContextContentChangedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        if (((DocumentContextContentChangedEvent) event).getSource() != extensionRef.get()) {
          return;
        }
        extensionTreeBuilt.countDown();
        try {
          releaseExtension.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException _) {
          Thread.currentThread().interrupt();
        }
      }
    };
    applicationContext.addApplicationListener(holdExtensionBeforeRegistration);
    try {
      context.removeDocument(extensionUri);
      var extension = context.addDocument(extensionUri);
      extensionRef.set(extension);
      Future<?> extensionBuild = executor.submit(() -> context.rebuildDocument(extension, extensionContent, 1));
      assertThat(extensionTreeBuilt.await(30, TimeUnit.SECONDS)).isTrue();
      assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).doesNotContain(LATE_VARIABLE);

      // when: модуль основной конфигурации объявил переменную и зарегистрировался раньше, чем
      // модуль расширения; затем выполнены отложенные перепроверки — и те, что они начинают сами.
      context.rebuildDocument(main, mainContent, 1);
      releaseExtension.countDown();
      extensionBuild.get(30, TimeUnit.SECONDS);
      while (!deferred.isEmpty()) {
        deferred.removeFirst().run();
      }

      // then: дерево модуля расширения не осталось построенным по прежнему дереву основного.
      assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).contains(LATE_VARIABLE);
      assertLateVariableRefersToMainModule(extension, extensionContent);
    } finally {
      releaseExtension.countDown();
      applicationContext.removeApplicationListener(holdExtensionBeforeRegistration);
      ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", refreshExecutor);
    }
  }

  @Test
  void staleRebuildWhileResidualRegistrationRemainsDoesNotTriggerRefresh() {
    // given: модуль расширения снят с рабочей области, но его запись ещё не удалена из
    // провайдера (до выполнения обработчика ServerContextDocumentRemovedEvent).
    initServerContext(FIXTURE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionUri = extension.getUri();
    var deferred = new CopyOnWriteArrayList<Runnable>();
    ConfigurationModuleMembersProvider provider = AopTestUtils.getUltimateTargetObject(membersProvider);
    var refreshExecutor = ReflectionTestUtils.getField(provider, "coSourceRefreshExecutor");
    var staleCheckRan = new AtomicBoolean();
    var tasksScheduledByStaleRebuild = new AtomicReference<Integer>();
    SmartApplicationListener staleRebuildBeforeCleanup = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return ServerContextDocumentRemovedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        var removed = (ServerContextDocumentRemovedEvent) event;
        if (removed.getUri().equals(extensionUri) && staleCheckRan.compareAndSet(false, true)) {
          membersProvider.handleEvent(new DocumentContextSymbolTreeRebuiltEvent(extension));
          tasksScheduledByStaleRebuild.set(deferred.size());
        }
      }
    };
    ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", deferringExecutor(deferred));
    applicationContext.addApplicationListener(staleRebuildBeforeCleanup);
    try {
      // when: документ удалён, и до очистки записи приходит событие перестройки устаревшего экземпляра.
      context.removeDocument(extensionUri);

      // then: устаревший экземпляр отвергнут и не поставил задачу перепроверки со-источников.
      assertThat(staleCheckRan).isTrue();
      assertThat(tasksScheduledByStaleRebuild.get()).isZero();
    } finally {
      applicationContext.removeApplicationListener(staleRebuildBeforeCleanup);
      ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", refreshExecutor);
    }
  }

  @Test
  void repeatedEditsCoalescePendingAndInFlightCoSourceRefreshes() throws Exception {
    // given: модуль расширения присваивает двум переменным, которые по очереди появятся в основном.
    initServerContext(FIXTURE);
    var secondLateVariable = "ПоздняяПеременная2";
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionContent = extensionAssigningLateVariable()
      + "\nПроцедура Расш1_СброситьВторую()\n\t" + secondLateVariable + " = Неопределено;\nКонецПроцедуры\n";
    context.rebuildDocument(extension, extensionContent, 1);

    var baseMainContent = Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
    var firstMainContent = "Перем " + LATE_VARIABLE + " Экспорт;\n" + baseMainContent;
    var secondMainContent = "Перем " + LATE_VARIABLE + " Экспорт;\nПерем " + secondLateVariable + " Экспорт;\n"
      + baseMainContent;

    var deferred = new CopyOnWriteArrayList<Runnable>();
    ConfigurationModuleMembersProvider provider = AopTestUtils.getUltimateTargetObject(membersProvider);
    var refreshExecutor = ReflectionTestUtils.getField(provider, "coSourceRefreshExecutor");
    var triggeredDuringRefresh = new AtomicBoolean();
    ApplicationListener<DocumentContextSymbolTreeRebuiltEvent> editDuringRefresh =
      (DocumentContextSymbolTreeRebuiltEvent event) -> {
        if (ModuleSymbolMemberExtractor.sameDocument(event.getSource(), extension)
          && triggeredDuringRefresh.compareAndSet(false, true)) {
          context.rebuildDocument(main, secondMainContent, 4);
        }
      };
    ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", deferringExecutor(deferred));
    applicationContext.addApplicationListener(editDuringRefresh);
    try {
      // when: серия быстрых правок основного модуля приходит до старта фоновой перепроверки.
      context.rebuildDocument(main, firstMainContent + "\n", 1);
      context.rebuildDocument(main, firstMainContent + "\n\n", 2);
      context.rebuildDocument(main, firstMainContent + "\n\n\n", 3);

      // then: все три правки схлопнулись в одну задачу перепроверки расширения.
      assertThat(deferred).hasSize(1);

      // when: единственная задача выполняется, а во время перестроения дерева приходит ещё правка.
      deferred.removeFirst().run();

      // then: активный воркер сам выполнил догоняющий проход без новой задачи для расширения,
      // дерево расширения уже видит обе переменные, а две перестройки расширения схлопнулись в
      // одну фоновую задачу для основного модуля.
      assertThat(triggeredDuringRefresh).isTrue();
      assertThat(extension.getSymbolTree().getBasis().bareSelfProperties())
        .contains(LATE_VARIABLE, secondLateVariable);
      assertThat(deferred).hasSize(1);

      // when: довыполнена единственная задача перепроверки основного модуля.
      while (!deferred.isEmpty()) {
        deferred.removeFirst().run();
      }

      // then: состояние перепроверок полностью очищено.
      var pendingRefreshes = (Map<?, ?>) ReflectionTestUtils.getField(provider, "pendingRefreshes");
      assertThat(pendingRefreshes).isEmpty();
    } finally {
      applicationContext.removeApplicationListener(editDuringRefresh);
      ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", refreshExecutor);
    }
  }

  @Test
  void deferredRefreshOfRemovedModuleLeavesNoLockBehind() throws Exception {
    // given: правка основного модуля поставила в очередь перепроверку модуля расширения.
    initServerContext(FIXTURE);
    var main = document(MAIN_OBJECT_MODULE);
    var extension = document(EXTENSION_OBJECT_MODULE);
    var extensionUri = extension.getUri();
    context.rebuildDocument(extension, extensionAssigningLateVariable(), 1);

    var deferred = new CopyOnWriteArrayList<Runnable>();
    ConfigurationModuleMembersProvider provider = AopTestUtils.getUltimateTargetObject(membersProvider);
    var refreshExecutor = ReflectionTestUtils.getField(provider, "coSourceRefreshExecutor");
    ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", deferringExecutor(deferred));
    try {
      var mainContent = Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
      context.rebuildDocument(main, "Перем " + LATE_VARIABLE + " Экспорт;\n" + mainContent, 1);
      assertThat(deferred).isNotEmpty();

      // when: модуль расширения удалён до того, как перепроверка дошла до него.
      context.removeDocument(extensionUri);
      while (!deferred.isEmpty()) {
        deferred.removeFirst().run();
      }

      // then: перепроверка не оставляет в контексте блокировку удалённого документа.
      ServerContext target = AopTestUtils.getUltimateTargetObject(context);
      @SuppressWarnings("unchecked")
      var documentLocks = (Map<URI, ?>) ReflectionTestUtils.getField(target, "documentLocks");
      assertThat(documentLocks).doesNotContainKey(extensionUri);
    } finally {
      ReflectionTestUtils.setField(provider, "coSourceRefreshExecutor", refreshExecutor);
    }
  }

  @Test
  void removingLastIndexedExtensionCoSourceRestoresModuleTypeUriToMainModule() throws Exception {
    // given: модуль менеджера расширения перестроен последним и стал текущим URI типа в GlobalScopeProvider.
    initServerContext(FIXTURE);
    var main = document(MAIN_MANAGER_MODULE);
    var extension = document(EXTENSION_MANAGER_MODULE);
    var extensionUri = extension.getUri();
    var managerType = typeRegistry.resolve("ДокументМенеджер.Документ1", FileType.BSL).orElseThrow();
    var extensionContent = Files.readString(FIXTURE.resolve(EXTENSION_MANAGER_MODULE)) + "\n";
    context.rebuildDocument(extension, extensionContent, 1);
    assertThat(globalScopeProvider.uriByModuleTypeRef(managerType)).contains(extensionUri);

    // when: модуль расширения удалён из рабочей области (дерево основного модуля не устарело).
    context.removeDocument(extensionUri);

    // then: обратная ссылка типа сразу восстановлена на оставшийся основной модуль.
    assertThat(globalScopeProvider.moduleTypeRefByUri(extensionUri)).isEmpty();
    assertThat(globalScopeProvider.uriByModuleTypeRef(managerType)).contains(main.getUri());
  }

  private static String extensionAssigningLateVariable() throws Exception {
    return Files.readString(FIXTURE.resolve(EXTENSION_OBJECT_MODULE))
      + "\nПроцедура Расш1_Сбросить()\n\t" + LATE_VARIABLE + " = Неопределено;\nКонецПроцедуры\n";
  }

  /**
   * Строит модуль расширения на другом потоке, пока блокировку модуля основной конфигурации
   * держит тестовый поток, как держал бы её поток, перестраивающий этот модуль. Затем
   * перестроение основного модуля заканчивается: в нём появляется экспортная переменная
   * {@link #LATE_VARIABLE}.
   */
  private void buildExtensionWhileMainModuleRebuildsDeclaringLateVariable(
    DocumentContext main,
    DocumentContext extension,
    String extensionContent
  ) throws Exception {
    var objectType = typeRegistry.resolve("ДокументОбъект.Документ1", FileType.BSL).orElseThrow();
    typeRegistry.invalidateMembers(objectType);
    var mainContent = "Перем " + LATE_VARIABLE + " Экспорт;\n"
      + Files.readString(FIXTURE.resolve(MAIN_OBJECT_MODULE));
    var mainLock = computeLock(main);
    mainLock.lock();
    try {
      executor.submit(() -> context.rebuildDocument(extension, extensionContent, 1))
        .get(30, TimeUnit.SECONDS);
      // Расширение видит прежнее дерево основного модуля, где переменной ещё нет.
      assertThat(extension.getSymbolTree().getBasis().bareSelfProperties()).doesNotContain(LATE_VARIABLE);

      context.rebuildDocument(main, mainContent, 1);
    } finally {
      mainLock.unlock();
    }
    assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
      .extracting(MemberDescriptor::name)
      .contains(LATE_VARIABLE);
  }

  /**
   * Обращение к {@link #LATE_VARIABLE} в модуле расширения проиндексировано и ведёт на
   * экспортную переменную модуля основной конфигурации, а не на переменную самого модуля,
   * которую завело бы дерево, построенное по прежнему дереву основного модуля.
   */
  private void assertLateVariableRefersToMainModule(DocumentContext extension, String extensionContent) {
    var lines = extensionContent.split("\n", -1);
    var line = 0;
    while (!lines[line].startsWith("\t" + LATE_VARIABLE)) {
      line++;
    }
    var main = document(MAIN_OBJECT_MODULE);
    var reference = referenceIndex.getReference(extension.getUri(), new Position(line, 2));
    // Обращение к реквизиту self-типа ведёт на член типа; объявление — его символ-источник.
    assertThat(reference).hasValueSatisfying(found ->
      assertThat(found.symbol())
        .asInstanceOf(InstanceOfAssertFactories.type(PlatformMemberSymbol.class))
        .extracting(member -> member.getDescriptor().sourceSymbol())
        .asInstanceOf(InstanceOfAssertFactories.type(SourceDefinedSymbol.class))
        .extracting(SourceDefinedSymbol::getOwner)
        .isSameAs(main));
  }

  /**
   * Записывает события изменения содержимого и перестройки дерева, источник которых —
   * документ, пока запись не закрыта. Событие перестройки обязано приходить, пока публикующий
   * поток держит блокировку документа на запись: слушатели читают дерево разбора, и писатель,
   * освобождающий документ под этой блокировкой, не должен отнять его посреди их работы.
   */
  private AutoCloseable recordEvents(DocumentContext document, List<ApplicationEvent> events) {
    ApplicationListener<ApplicationEvent> listener = (ApplicationEvent event) -> {
      var source = switch (event) {
        case DocumentContextContentChangedEvent changed -> changed.getSource();
        case DocumentContextSymbolTreeRebuiltEvent rebuilt -> rebuilt.getSource();
        default -> null;
      };
      if (source != document) {
        return;
      }
      events.add(event);
      var lock = (ReentrantReadWriteLock) context.getDocumentLock(document.getUri());
      if (event instanceof DocumentContextSymbolTreeRebuiltEvent && !lock.isWriteLockedByCurrentThread()) {
        events.add(new TreeRebuiltOutsideLock(document));
      }
    };
    applicationContext.addApplicationListener(listener);
    return () -> applicationContext.removeApplicationListener(listener);
  }

  /** Исполнитель, который не выполняет задачи, а складывает их — их выполняет тест. */
  private static AsyncTaskExecutor deferringExecutor(List<Runnable> deferred) {
    return deferred::add;
  }

  /** Отметка о событии перестройки дерева, опубликованном без блокировки документа. */
  private static final class TreeRebuiltOutsideLock extends ApplicationEvent {
    TreeRebuiltOutsideLock(DocumentContext source) {
      super(source);
    }
  }

  private DocumentContext document(String path) {
    var documentContext = context.getDocument(Absolute.uri(FIXTURE.resolve(path).toUri()));
    assertThat(documentContext).as("документ %s в рабочей папке", path).isNotNull();
    return documentContext;
  }

  private static ReentrantLock computeLock(DocumentContext documentContext) {
    var lock = (ReentrantLock) ReflectionTestUtils.getField(documentContext, "computeLock");
    assertThat(lock).isNotNull();
    return lock;
  }
}
