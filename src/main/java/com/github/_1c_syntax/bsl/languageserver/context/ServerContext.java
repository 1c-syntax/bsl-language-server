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

import com.github._1c_syntax.bsl.languageserver.client.WorkDoneProgressHelper;
import com.github._1c_syntax.bsl.languageserver.configuration.GlobalLanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.utils.BSLFiles;
import com.github._1c_syntax.bsl.languageserver.configuration.Resources;
import com.github._1c_syntax.bsl.mdclasses.MDCReadSettings;
import com.github._1c_syntax.bsl.mdclasses.MDClasses;
import com.github._1c_syntax.bsl.mdclasses.Solution;
import com.github._1c_syntax.bsl.mdo.CommonModule;
import com.github._1c_syntax.bsl.types.ConfigurationSource;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.bsl.types.ScriptVariant;
import com.github._1c_syntax.utils.Absolute;
import com.github._1c_syntax.utils.Lazy;
import com.github.benmanes.caffeine.cache.Cache;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * Контекст сервера - центральное хранилище информации о рабочей области.
 * <p>
 * Управляет коллекцией всех документов проекта, метаданными конфигурации 1С,
 * обеспечивает доступ к контекстам отдельных документов и их синхронизацию.
 */
@Slf4j
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@RequiredArgsConstructor
public class ServerContext {
  private static final MDCReadSettings SOLUTION_READ_SETTINGS = MDCReadSettings.builder()
    .skipDataCompositionSchema(true)
    .build();

  private final ObjectProvider<DocumentContext> documentContextProvider;
  private final WorkDoneProgressHelper workDoneProgressHelper;
  private final GlobalLanguageServerConfiguration globalConfiguration;
  @Qualifier("computeConfigurationExecutor")
  private final ExecutorService computeConfigurationExecutor;
  @Qualifier("populateContextExecutor")
  private final ExecutorService populateContextExecutor;

  /**
   * Ограниченный кэш резолва общего модуля по имени ({@code имя -> Optional<CommonModule>},
   * кэшируются и промахи) — workspace-scoped бин (см. {@code CacheConfiguration#commonModuleCache}).
   * Резолв зависит только от конфигурации воркспейса, а {@code findCommonModule} вызывается на
   * каждый идентификатор при заполнении индекса ссылок — memo снимает повторное сворачивание
   * регистра в {@code CaseInsensitiveMap} конфигурации. Сбрасывается в {@link #clear()}.
   */
  private final Cache<String, Optional<CommonModule>> commonModuleCache;
  private volatile CommonModuleNameFilter commonModuleNameFilter = CommonModuleNameFilter.ALLOW_ALL;

  @Getter
  @Setter
  @SuppressWarnings("NullAway.Init")
  private LanguageServerConfiguration languageServerConfiguration;

  @Getter
  @Setter
  @SuppressWarnings("NullAway.Init")
  private URI workspaceUri;

  private final Map<URI, DocumentContext> documents = new ConcurrentHashMap<>();
  private final Lazy<Solution> configurationMetadata = new Lazy<>(this::computeConfigurationMetadata);
  @Nullable
  @Setter
  @Getter
  private Path configurationRoot;
  private final Map<URI, String> mdoRefs = new ConcurrentHashMap<>();
  /**
   * Внутренний EnumMap не потокобезопасен; создаётся обёрнутый в
   * {@link Collections#synchronizedMap(Map)} (см. {@link #addMdoRefByUri(URI, DocumentContext)}).
   */
  private final Map<String, Map<ModuleType, DocumentContext>> documentsByMDORef
    = new ConcurrentHashMap<>();
  private final Map<URI, ReadWriteLock> documentLocks = new ConcurrentHashMap<>();

  private final Map<DocumentContext, DocumentState> states = new ConcurrentHashMap<>();
  private final Set<DocumentContext> openedDocuments = ConcurrentHashMap.newKeySet();
  /** Остановка фоновой работы и очистка этой рабочей области. */
  private final WorkspaceBackgroundWork backgroundWork = new WorkspaceBackgroundWork();

  /**
   * Подготовка рабочей области, идущая в фоне (см. {@link #beginPreparation()}); завершена,
   * если рабочая область не готовится.
   */
  private final AtomicReference<CompletableFuture<@Nullable Void>> preparation
    = new AtomicReference<>(CompletableFuture.completedFuture(null));

  /** Документы, заведённые, пока рабочая область готовилась в фоне. */
  private final Set<DocumentContext> createdWhilePreparing = ConcurrentHashMap.newKeySet();

  /**
   * Отметить начало подготовки рабочей области в фоне — чтения метаданных и регистрации типов
   * конфигурации. Подготовка идёт до {@link #finishPreparation()}; если она уже идёт, вызов
   * ничего не меняет.
   * <p>
   * Пока рабочая область готовится, {@link #getConfiguration()} при непрочитанных метаданных
   * отвечает пустой конфигурацией, а не ждёт чтения. Документы, заведённые за это время, по
   * окончании подготовки привязываются к конфигурации заново
   * ({@link #refreshDocumentsCreatedWhilePreparing()}). Наполнение начинается не раньше конца
   * подготовки.
   */
  void beginPreparation() {
    preparation.updateAndGet(current -> current.isDone() ? new CompletableFuture<>() : current);
  }

  /**
   * Закончить подготовку рабочей области: заново привязать к конфигурации документы,
   * заведённые за время подготовки, и отпустить тех, кто её ждёт.
   * <p>
   * Берёт блокировки документов по одной, поэтому вызывающий поток не должен держать
   * блокировку какого-либо документа.
   */
  public void finishPreparation() {
    try {
      refreshDocumentsCreatedWhilePreparing();
    } finally {
      preparation.get().complete(null);
    }
    // Документ, заведённый, пока перепривязывались прочие, остался в очереди, если узнал о
    // подготовке до её конца; узнавший после перепривязал себя сам (createDocumentContext).
    runBackgroundWork(this::refreshDocumentsCreatedWhilePreparing);
  }

  /**
   * Дождаться конца подготовки рабочей области, если она идёт в фоне: метаданные конфигурации
   * прочитаны, её типы зарегистрированы.
   */
  public void awaitPreparation() {
    preparation.get().join();
  }

  /**
   * Дождаться конца подготовки, показывая клиенту, что ждём регистрацию типов конфигурации:
   * на большой конфигурации это десятки секунд, и без индикатора они выглядят зависанием.
   */
  private void awaitPreparationShowingProgress() {
    var current = preparation.get();
    if (current.isDone()) {
      return;
    }
    var progress = workDoneProgressHelper.createProgress(0, "");
    progress.beginProgress(getMessage("registerConfigurationTypes"));
    try {
      current.join();
    } finally {
      progress.endProgress(getMessage("registerConfigurationTypesDone"));
    }
  }

  /**
   * Пересчитать привязку к метаданным конфигурации у документов, заведённых, пока шла
   * подготовка рабочей области в фоне: их тип модуля и ссылка на объект метаданных могли быть
   * посчитаны без конфигурации ({@link #rebindDocument(DocumentContext)}). Документы,
   * пересчитанные раньше, повторно не трогаются.
   * <p>
   * Берёт блокировки документов по одной, поэтому вызывающий поток не должен держать
   * блокировку какого-либо документа.
   */
  public void refreshDocumentsCreatedWhilePreparing() {
    if (createdWhilePreparing.isEmpty()) {
      return;
    }
    // Пересчёт и слушатели изменения привязки обращаются к бинам рабочей области, а поток
    // подготовки её не знает.
    WorkspaceContextHolder.run(workspaceUri, () -> {
      for (var documentContext : List.copyOf(createdWhilePreparing)) {
        var lock = getDocumentLock(documentContext.getUri());
        lock.writeLock().lock();
        try {
          if (createdWhilePreparing.remove(documentContext)) {
            rebindDocument(documentContext);
          }
        } finally {
          lock.writeLock().unlock();
        }
      }
    });
  }

  public void populateContext() {
    runBackgroundWork(this::discoverAndPopulateContext);
  }

  private void discoverAndPopulateContext() {
    if (configurationRoot == null) {
      LOGGER.info("Can't populate server context. Configuration root is not defined.");
      return;
    }

    var startedAt = System.nanoTime();
    var workDoneProgressReporter = workDoneProgressHelper.createProgress(0, "");
    workDoneProgressReporter.beginProgress(getMessage("populateFindFiles"));

    LOGGER.debug("Finding files to populate context...");
    var files = BSLFiles.listBslFiles(configurationRoot, languageServerConfiguration.getExcludePaths());
    workDoneProgressReporter.endProgress("");
    LOGGER.info("Found {} files to populate context of {} in {} ms",
      files.size(), configurationRoot, millisSince(startedAt));
    populateContext(files);
    // Слушатели события наполнения (дорасчёт типов и прочее) отработали в этом же вызове.
    if (!isBackgroundWorkStopped()) {
      LOGGER.info("Workspace {} is ready in {} ms: context populated, post-population work done",
        configurationRoot, millisSince(startedAt));
    }
  }

  /**
   * Наполнить контекст документами из перечисленных файлов.
   * <p>
   * Наполнение — фоновая работа ({@link #runBackgroundWork(Runnable)}): после остановки
   * ({@link #stopBackgroundWork()}) оставшиеся файлы не разбираются, а об остановленном
   * наполнении не сообщается. Обработка окончания наполнения — слушатели
   * {@code ServerContextPopulatedEvent} — идёт как его часть.
   *
   * @param files файлы модулей.
   */
  public void populateContext(Collection<File> files) {
    runBackgroundWork(() -> {
      try {
        populateDocuments(files);
      } catch (CancellationException e) {
        LOGGER.debug("Populating context stopped.", e);
      }
    });
  }

  /**
   * Завести и разобрать документы перечисленных файлов. По окончании публикуется
   * {@code ServerContextPopulatedEvent}.
   *
   * @param files файлы модулей.
   * @throws CancellationException если фоновая работа остановлена и наполнение не закончено.
   */
  private void populateDocuments(Collection<File> files) {
    // Деревья символов опираются на типы конфигурации и запоминают посчитанное, поэтому
    // документы разбираются только после того, как типы зарегистрированы.
    awaitPreparationShowingProgress();
    // Документы, заведённые во время подготовки, перепривязываются до разбора остальных, даже
    // если подготовка до них ещё не добралась.
    refreshDocumentsCreatedWhilePreparing();

    var workDoneProgressReporter = workDoneProgressHelper.createProgress(
      files.size(),
      getMessage("populateFilesPostfix")
    );
    workDoneProgressReporter.beginProgress(getMessage("populatePopulatingContext"));

    var activeFiles = new ConcurrentHashMap<URI, Long>();
    var activityPattern = getMessage("populateActiveFile");
    var root = configurationRoot;
    var showActivity = workDoneProgressReporter.reportActivity(() -> describeActiveFile(activeFiles, root, activityPattern));

    LOGGER.debug("Populating context...");
    var startedAt = System.nanoTime();

    // Конфигурацию спрашивает каждый создаваемый документ — из неё берётся его mdoRef, — и
    // спрашивает под блокировкой своих вычислений. Лениво из задачи заполнения её читать
    // нельзя: чтение идёт в другом ForkJoinPool, и ждущий его воркер пула заполнения
    // подхватывает чужие задачи заполнения. Те встают на блокировках документов, держатели
    // которых ждут эту же конфигурацию, — и ожидание замыкается.
    var workersCompleted = false;
    boolean complete;
    var cancelled = new AtomicBoolean();
    var workers = new Phaser(1);
    try {
      getConfiguration();
      var population = populateContextExecutor.submit(() ->
        files.parallelStream().forEach((File file) -> {
          if (workers.register() < 0) {
            return;
          }
          try {
            if (cancelled.get() || backgroundWork.isStopped()) {
              return;
            }
            populateFile(file, cancelled, activeFiles, showActivity, workDoneProgressReporter);
          } finally {
            workers.arriveAndDeregister();
          }
        })
      );
      awaitPopulation(population, cancelled);
      workersCompleted = true;
    } catch (ExecutionException e) {
      throw new IllegalStateException("Error populating context", e);
    } finally {
      // Ошибка parallelStream может завершить корневую задачу раньше соседних работников.
      // После снятия последнего допуска новые работники уже не зарегистрируются.
      cancelled.set(true);
      workers.awaitAdvance(workers.arriveAndDeregister());
      complete = workersCompleted && !backgroundWork.isStopped();
      workDoneProgressReporter.endProgress(complete ? getMessage("populateContextPopulated") : "");
    }

    if (!complete) {
      // Часть файлов пропущена, и обрабатывать окончание наполнения незачем: рабочую
      // область закрывают.
      throw new CancellationException("Populating context stopped");
    }
    LOGGER.info("Context of {} populated with {} files in {} ms",
      configurationRoot, files.size(), millisSince(startedAt));
  }

  /** Обработать файл и обновить прогресс, удалив активную метку при любом исходе. */
  private void populateFile(
    File file,
    AtomicBoolean cancelled,
    Map<URI, Long> activeFiles,
    boolean showActivity,
    WorkDoneProgressHelper.WorkDoneProgressReporter progress
  ) {
    var uri = Absolute.uri(file.toURI());
    if (showActivity) {
      activeFiles.put(uri, System.nanoTime());
    }
    try {
      if (populateDocument(uri, cancelled)) {
        progress.tick();
      }
    } finally {
      if (showActivity) {
        activeFiles.remove(uri);
      }
    }
  }

  /** Дождаться физического завершения задачи, сохранив прерывание и отменив оставшиеся файлы. */
  private static void awaitPopulation(Future<?> population, AtomicBoolean cancelled) throws ExecutionException {
    InterruptedException interruption = null;
    try {
      while (true) {
        try {
          population.get();
          break;
        } catch (InterruptedException e) {
          interruption = e;
          cancelled.set(true);
        }
      }
    } finally {
      if (interruption != null) {
        Thread.currentThread().interrupt();
      }
    }
    if (interruption != null) {
      throw new IllegalStateException("Interrupted while populating context", interruption);
    }
  }

  /** Обработать документ под блокировкой. Вернуть true, если он обработан или уже загружен. */
  private boolean populateDocument(URI uri, AtomicBoolean cancelled) {
    var lock = getDocumentLock(uri);
    lock.writeLock().lock();
    try {
      if (cancelled.get() || backgroundWork.isStopped()) {
        return false;
      }
      var documentContext = documents.get(uri);
      if (documentContext == null) {
        documentContext = createDocumentContext(uri);
        rebuildDocument(documentContext);
        documentContext.freezeComputedData();
        tryClearDocument(documentContext);
      }
      return true;
    } finally {
      lock.writeLock().unlock();
    }
  }

  private static String describeActiveFile(Map<URI, Long> activeFiles, @Nullable Path root, String pattern) {
    Map.@Nullable Entry<URI, Long> oldest = null;
    var activeCount = 0;
    for (var active : activeFiles.entrySet()) {
      activeCount++;
      if (oldest == null || active.getValue() < oldest.getValue()) {
        oldest = active;
      }
    }
    if (oldest == null) {
      return "";
    }

    var path = Path.of(oldest.getKey());
    var display = root != null && path.startsWith(root) ? root.relativize(path) : path;
    var seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - oldest.getValue());
    return pattern.formatted(display, seconds, activeCount);
  }

  public Map<URI, DocumentContext> getDocuments() {
    return Collections.unmodifiableMap(documents);
  }

  public Optional<DocumentContext> getDocument(String mdoRef, ModuleType moduleType) {
    var documentsGroup = documentsByMDORef.get(mdoRef);
    if (documentsGroup != null) {
      return Optional.ofNullable(documentsGroup.get(moduleType));
    }
    return Optional.empty();
  }

  /**
   * Получить документ по URI.
   * <p>
   * URI должен быть уже нормализован (например, получен из DocumentContext или через Absolute.uri).
   *
   * @param uri нормализованный URI документа
   * @return Контекст документа или {@code null}, если документ не найден
   */
  @Nullable
  public DocumentContext getDocument(URI uri) {
    var lock = getDocumentLock(uri);
    lock.readLock().lock();
    try {
      return documents.get(uri);
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Получить документ по URI без захвата блокировки.
   * <p>
   * Этот метод предоставляет прямой доступ к хранилищу документов без синхронизации.
   * Используйте его только в случаях, когда:
   * <ul>
   *   <li>блокировка уже захвачена вызывающим кодом;</li>
   *   <li>операция только на чтение и допускается eventual consistency;</li>
   *   <li>критична производительность и накладные расходы на блокировку недопустимы.</li>
   * </ul>
   * <p>
   * <b>Внимание:</b> использование этого метода без внешней синхронизации может привести
   * к состояниям гонки, если другой поток одновременно модифицирует документ или коллекцию.
   *
   * @param uri нормализованный URI документа
   * @return Контекст документа или {@code null}, если документ не найден
   * @see #getDocument(URI) безопасная версия с захватом блокировки
   * @see #getDocumentLock(URI) получение блокировки для внешней синхронизации
   */
  @Nullable
  public DocumentContext getDocumentNoLock(URI uri) {
    return documents.get(uri);
  }

  /**
   * Получить документ по URI с нормализацией.
   * <p>
   * Используется для внешних вызовов (CLI, Service), где URI может быть не нормализован.
   *
   * @param uri URI документа (будет нормализован)
   * @return Контекст документа или {@code null}, если документ не найден
   */
  @Nullable
  public DocumentContext getDocumentUnsafe(URI uri) {
    return getDocument(Absolute.uri(uri));
  }


  /**
   * Получить документ по строковому URI с нормализацией.
   * <p>
   * Используется для внешних вызовов (CLI, Service), где URI может быть не нормализован.
   *
   * @param uri строковый URI документа
   * @return Контекст документа или {@code null}, если документ не найден
   */
  @Nullable
  public DocumentContext getDocumentUnsafe(String uri) {
    return getDocument(Absolute.uri(uri));
  }

  public Map<ModuleType, DocumentContext> getDocuments(String mdoRef) {
    return documentsByMDORef.getOrDefault(mdoRef, Collections.emptyMap());
  }

  /**
   * Добавить документ в контекст.
   * <p>
   * URI должен быть уже нормализован.
   *
   * @param uri нормализованный URI документа
   * @return Контекст документа
   */
  public DocumentContext addDocument(URI uri) {
    var lock = getDocumentLock(uri);
    lock.writeLock().lock();
    try {
      var documentContext = documents.get(uri);
      if (documentContext == null) {
        documentContext = createDocumentContext(uri);
      }
      return documentContext;
    } finally {
      lock.writeLock().unlock();
    }
  }

  /**
   * Удалить документ из контекста.
   * <p>
   * URI должен быть уже нормализован.
   *
   * @param uri нормализованный URI документа
   */
  public void removeDocument(URI uri) {
    var documentContext = documents.get(uri);
    if (openedDocuments.contains(documentContext)) {
      throw new IllegalStateException("Document %s is opened".formatted(uri));
    }

    removeDocumentMdoRefByUri(uri);
    states.remove(documentContext);
    documents.remove(uri);
    documentLocks.remove(uri);
  }

  /**
   * Удалить все документы из контекста.
   * <p>
   * Каждый документ удаляется через {@link #removeDocument(URI)} — это даёт
   * {@code ServerContextDocumentRemovedEvent} через AOP-аспект, на который
   * подписаны downstream-индексы ({@link com.github._1c_syntax.bsl.languageserver.references.ReferenceIndex},
   * {@link com.github._1c_syntax.bsl.languageserver.types.oscript.OScriptLibraryIndex}
   * и прочие singleton'ы со state, индексирующим документы).
   * <p>
   * Open-документы сначала «закрываются» сбросом {@code openedDocuments}, чтобы
   * {@link #removeDocument(URI)} не падал на guard'е «document is opened».
   * После — финальная очистка карт, не привязанных к конкретному URI
   * ({@code configurationMetadata}).
   * <p>
   * На всё время очистки {@link #isClearing()} отвечает {@code true}.
   */
  public void clear() {
    backgroundWork.runCleanup(() -> {
      openedDocuments.clear();
      for (var uri : new ArrayList<>(documents.keySet())) {
        removeDocument(uri);
      }
      // safety net: если какие-то карты не очистились через removeDocument'ы
      // (например, документ был оторван от mdoRef'а), убираем что осталось.
      documents.clear();
      states.clear();
      documentsByMDORef.clear();
      mdoRefs.clear();
      documentLocks.clear();
      commonModuleNameFilter = CommonModuleNameFilter.ALLOW_ALL;
      commonModuleCache.invalidateAll();
      configurationMetadata.clear();
    });
  }

  /**
   * Очищается ли контекст целиком.
   * <p>
   * Пока идёт {@link #clear()}, документы удаляются по одному и о каждом публикуется событие
   * удаления, но к концу не останется ни одного. Подписчик, которому дорого удалять данные
   * по документу, может по такому событию снести свои данные по контексту разом.
   *
   * @return {@code true}, пока идёт {@link #clear()}.
   */
  public boolean isClearing() {
    return backgroundWork.isClearing();
  }

  /**
   * Выполнить фоновую работу над рабочей областью, если она ещё не остановлена.
   * <p>
   * {@link #stopBackgroundWork()} дожидается конца такой работы, поэтому долгая работа должна
   * сверяться с {@link #isBackgroundWorkStopped()} и после остановки заканчиваться.
   *
   * @param work работа.
   * @return {@code true}, если работа выполнена; {@code false}, если фоновая работа уже остановлена.
   */
  public boolean runBackgroundWork(Runnable work) {
    return backgroundWork.run(work);
  }

  /**
   * Выполнить работу с результатом под тем же допуском, который ждёт остановка области.
   *
   * @param work работа, получившая допуск.
   * @param onStopped результат или исключение при отказе в допуске, вычисляются вне блокировки.
   * @param <T> результат работы.
   * @return результат работы либо результат отказа в допуске.
   */
  public <T extends @Nullable Object> T callBackgroundWork(Supplier<T> work, Supplier<T> onStopped) {
    return backgroundWork.call(work, onStopped);
  }

  /** Запретить новую фоновую работу и сообщить об отмене уже запущенной. */
  void requestBackgroundWorkStop() {
    backgroundWork.requestStop();
  }

  /**
   * Остановить фоновую работу над рабочей областью и дождаться конца той, что уже идёт. После
   * этого с документами области никто не работает, и её можно очищать. Новая фоновая работа не
   * начинается.
   * <p>
   * Вызывающий поток не должен держать блокировок, которых может ждать фоновая работа.
   */
  public void stopBackgroundWork() {
    backgroundWork.stop();
  }

  /**
   * Остановлена ли фоновая работа над рабочей областью ({@link #stopBackgroundWork()}).
   *
   * @return {@code true}, если остановлена: долгой работе пора заканчиваться.
   */
  public boolean isBackgroundWorkStopped() {
    return backgroundWork.isStopped();
  }

  /**
   * Получить блокировку для выполнения операций над документом по URI.
   * <p>
   * Может использоваться для операций, требующих долгосрочной установки блокировки на изменение объекта.
   *
   * @param uri URI документа
   * @return блокировка, связанная с URI документа.
   */
  public ReadWriteLock getDocumentLock(URI uri) {
    return documentLocks.computeIfAbsent(uri, k -> new ReentrantReadWriteLock());
  }

  /**
   * Помечает документ как открытый и перестраивает его содержимое
   * <p>
   * Документы, помеченные как открытые, не будут удаляться из контекста сервера при вызове {@link #removeDocument(URI)},
   * а так же не будут очищаться при вызове {@link #tryClearDocument(DocumentContext)}.
   * <p>
   * Если вспомогательные данные документа был в "замороженном" состоянии, то перед перестроением документа
   * они будут разморожены.
   *
   * @param documentContext документ, который необходимо открыть.
   * @param content         новое содержимое документа.
   * @param version         версия документа.
   */
  public void openDocument(DocumentContext documentContext, String content, Integer version) {
    openedDocuments.add(documentContext);
    documentContext.unfreezeComputedData();
    rebuildDocument(documentContext, content, version);
  }

  /**
   * Проверяет, открыт ли документ в редакторе.
   * <p>
   * Открытые документы управляются клиентом через события textDocument/didOpen,
   * textDocument/didChange и textDocument/didClose. Для таких документов содержимое
   * хранится в памяти сервера и может отличаться от содержимого файла на диске.
   * <p>
   * Открытые документы не будут удалены при вызове {@link #removeDocument(URI)}
   * и не будут очищены при вызове {@link #tryClearDocument(DocumentContext)}.
   *
   * @param documentContext документ для проверки
   * @return {@code true}, если документ открыт в редакторе, {@code false} в противном случае
   */
  public boolean isDocumentOpened(DocumentContext documentContext) {
    return openedDocuments.contains(documentContext);
  }

  /**
   * Возвращает иммутабельный снимок открытых документов workspace
   * (т.е. тех, для которых клиент прислал {@code textDocument/didOpen}
   * и не прислал {@code textDocument/didClose}).
   */
  public Set<DocumentContext> getOpenedDocuments() {
    return Set.copyOf(openedDocuments);
  }

  /**
   * Состояние документа в контексте.
   * <p>
   * Ответ действителен ровно до ближайшей операции над документом; чтобы он не устарел
   * посреди работы, спрашивать состояние и читать вторичные данные надо под одной
   * блокировкой (см. {@link #getDocumentLock(URI)}).
   *
   * @param documentContext документ.
   * @return состояние документа; {@link DocumentState#WITHOUT_CONTENT} для документа, о котором
   *     контексту ещё ничего не известно.
   */
  public DocumentState getDocumentState(DocumentContext documentContext) {
    return states.getOrDefault(documentContext, DocumentState.WITHOUT_CONTENT);
  }

  /**
   * Перестроить документ. В качестве содержимого будут использоваться данные,
   * прочитанные из файла, с которым связан документ.
   * <p>
   * Если файл прочитать не удалось, состояние документа не меняется: документ без текста
   * остаётся {@link DocumentState#WITHOUT_CONTENT}, и следующий вызов прочитает файл снова.
   *
   * @param documentContext документ, который необходимо перестроить.
   */
  public void rebuildDocument(DocumentContext documentContext) {
    if (states.get(documentContext) == DocumentState.WITH_CONTENT) {
      return;
    }

    if (documentContext.rebuildFromFileSystem()) {
      states.put(documentContext, DocumentState.WITH_CONTENT);
    }
  }

  /**
   * Перестроить документ, используя новое содержимое.
   *
   * @param documentContext документ, который необходимо перестроить.
   * @param content         новое содержимое документа.
   * @param version         версия документа.
   */
  public void rebuildDocument(DocumentContext documentContext, String content, Integer version) {
    documentContext.rebuild(content, version);
    states.put(documentContext, DocumentState.WITH_CONTENT);
  }

  /**
   * Попытаться очистить документ, если он не открыт.
   * <p>
   * Закрытый документ освобождается под блокировкой записи: активные читатели
   * сохраняют AST и токены до завершения расчёта. Для открытого документа очистка
   * пропускается без ожидания этой блокировки.
   *
   * @param documentContext документ, который необходимо попытаться закрыть.
   * @return {@code true}, если вторичные данные документа были реально освобождены;
   *         {@code false}, если документ открыт в редакторе и очистка пропущена.
   */
  public boolean tryClearDocument(DocumentContext documentContext) {
    if (openedDocuments.contains(documentContext)) {
      return false;
    }

    var lock = getDocumentLock(documentContext.getUri()).writeLock();
    lock.lock();
    try {
      // Документ могли открыть, пока очистка дожидалась активных читателей.
      if (openedDocuments.contains(documentContext)) {
        return false;
      }

      states.put(documentContext, DocumentState.WITHOUT_CONTENT);
      documentContext.clearSecondaryData();
      return true;
    } finally {
      lock.unlock();
    }
  }


  /**
   * Закрыть документ и очистить его содержимое.
   * <p>
   * Закрытие дожидается активных читателей под блокировкой записи документа.
   *
   * @param documentContext документ, который необходимо закрыть.
   */
  public void closeDocument(DocumentContext documentContext) {
    var lock = getDocumentLock(documentContext.getUri()).writeLock();
    lock.lock();
    try {
      openedDocuments.remove(documentContext);
      states.put(documentContext, DocumentState.WITHOUT_CONTENT);
      documentContext.clearSecondaryData();
    } finally {
      lock.unlock();
    }
  }

  /**
   * Метаданные конфигурации рабочей области; читаются при первом обращении.
   * <p>
   * Пока рабочая область готовится в фоне ({@code beginPreparation()}), а метаданные ещё не
   * прочитаны, отвечает пустой конфигурацией, не дожидаясь чтения.
   *
   * @return метаданные конфигурации; пустые, если конфигурации нет или она ещё читается.
   */
  public Solution getConfiguration() {
    if (!configurationMetadata.isPresent() && isPreparing()) {
      // На большой конфигурации чтение занимает десятки секунд. До его конца рабочая область
      // выглядит как каталог без конфигурации, а документы, заведённые за это время,
      // по окончании подготовки привязываются к ней заново.
      return Solution.EMPTY;
    }
    return configurationMetadata.getOrCompute();
  }

  /**
   * Метаданные конфигурации рабочей области, дождавшись их чтения. В отличие от
   * {@link #getConfiguration()}, пустой конфигурацией, пока рабочая область готовится, не
   * отвечает: метаданные читаются здесь же или дожидаются чтения, начатого раньше.
   *
   * @return метаданные конфигурации; пустые, если конфигурации нет.
   */
  public Solution awaitConfiguration() {
    return configurationMetadata.getOrCompute();
  }

  /**
   * Язык исходников проекта: для конфигурации с заданным {@code ScriptVariant} — именно он
   * (русский/английский); для проекта без mdclasses-конфы и при нераспознанном варианте —
   * {@link LanguageServerConfiguration#getLanguage()}.
   * <p>
   * Этот язык — преобладающий в коде: на нём пишет пользователь и на нём же платформа
   * заполняет то, что зависит от варианта языка. Не путать с языком интерфейса LS.
   * <p>
   * Расчёт живёт здесь, а не у документа, потому что зависит только от конфигурации
   * рабочей области — его спрашивают и там, где документа нет (регистрация типов).
   * У документа остаётся единственная своя поправка — OS-файл
   * (см. {@link DocumentContext#getScriptVariantLanguage()}).
   *
   * @return язык исходников проекта.
   */
  public Language getScriptVariantLanguage() {
    var mdConfiguration = getConfiguration();
    if (mdConfiguration.getConfigurationSource() == ConfigurationSource.EMPTY) {
      return getLanguageServerConfiguration().getLanguage();
    }
    var scriptVariant = mdConfiguration.getScriptVariant();
    if (scriptVariant == ScriptVariant.UNKNOWN) {
      // Не удалось определить язык встроенного языка конфигурации — мягкий фолбэк на
      // UI-язык LS (бросать нельзя: метод дёргается в hot-path completion/hover).
      return getLanguageServerConfiguration().getLanguage();
    }
    return "en".equalsIgnoreCase(scriptVariant.shortName()) ? Language.EN : Language.RU;
  }

  /**
   * Найти общий модуль по имени с мемоизацией (ограниченный кэш {@link #commonModuleCache}).
   * Эквивалентно {@code getConfiguration().findCommonModule(name)}, но без повторного прохода
   * по case-insensitive карте конфигурации на каждый вызов.
   * <p>
   * Ключ кэша — сырой текст идентификатора (намеренно не нормализуется): на попадании это дешёвый
   * lookup без сворачивания регистра — ровно то, ради чего кэш и нужен. {@code toLowerCase} на
   * каждый вызов вернул бы посимвольное сворачивание + аллокацию строки на горячий путь, а
   * экономия (схлопывание редких регистровых вариантов одного имени) — околонулевая. Сам резолв
   * внутри остаётся регистронезависимым.
   *
   * @param name имя общего модуля
   * @return общий модуль или {@link Optional#empty()}, если такого нет
   */
  public Optional<CommonModule> findCommonModule(String name) {
    if (!configurationMetadata.isPresent()) {
      // Ответ по ещё не прочитанной конфигурации запоминать нельзя: промах остался бы в кэше.
      return getConfiguration().findCommonModule(name);
    }
    return commonModuleCache.get(name, key -> getConfiguration().findCommonModule(key));
  }

  /**
   * Найти общий модуль по полному имени типа.
   * <p>
   * Составное имя отбрасывается только тогда, когда загруженный словарь гарантированно
   * не содержит имён с точкой. Пока метаданные не прочитаны, действует обычный резолв.
   *
   * @param name полное имя типа.
   * @return общий модуль с совпадающим именем либо пустой результат.
   */
  public Optional<CommonModule> findCommonModuleForTypeName(String name) {
    if (configurationMetadata.isPresent() && !commonModuleNameFilter.mayContain(name)) {
      return Optional.empty();
    }
    return findCommonModule(name);
  }

  private DocumentContext createDocumentContext(URI uri) {
    var whilePreparing = isPreparing();
    var documentContext = documentContextProvider.getObject(uri, this);

    documents.put(uri, documentContext);
    addMdoRefByUri(uri, documentContext);

    if (whilePreparing) {
      createdWhilePreparing.add(documentContext);
      // Подготовка могла закончиться, пока документ заводился, и пересчитать его уже некому.
      // Блокировка этого документа у вызывающего уже взята, а текста у нового документа нет.
      if (!isPreparing() && createdWhilePreparing.remove(documentContext)) {
        rebindDocument(documentContext);
      }
    }

    return documentContext;
  }

  /**
   * Пересчитать привязку документа к метаданным текущей конфигурации — тип модуля, объект
   * метаданных и ссылку на него ({@link DocumentContext#rebindToConfiguration()}) — и
   * переложить документ в индексе по ссылке на объект метаданных.
   * <p>
   * Берёт блокировку документа на запись.
   *
   * @param documentContext документ.
   * @return {@code true}, если дерево символов документа построено заново; {@code false}, если
   *     документ уже снят с рабочей области или у него нет текста.
   */
  public boolean rebindDocument(DocumentContext documentContext) {
    var uri = documentContext.getUri();
    var lock = getDocumentLock(uri);
    lock.writeLock().lock();
    try {
      if (documents.get(uri) != documentContext) {
        return false;
      }
      removeDocumentMdoRefByUri(uri);
      var rebuilt = documentContext.rebindToConfiguration();
      addMdoRefByUri(uri, documentContext);
      return rebuilt;
    } finally {
      lock.writeLock().unlock();
    }
  }

  private boolean isPreparing() {
    return !preparation.get().isDone();
  }

  private Solution computeConfigurationMetadata() {
    if (configurationRoot == null) {
      return Solution.EMPTY;
    }

    var startedAt = System.nanoTime();
    var progress = workDoneProgressHelper.createProgress(0, "");
    progress.beginProgress(getMessage("computeConfigurationMetadata"));

    Solution configuration;
    try {
      configuration = computeConfigurationExecutor.submit(
        () -> MDClasses.createSolution(configurationRoot, SOLUTION_READ_SETTINGS)).get();
    } catch (ExecutionException e) {
      LOGGER.error("Can't parse configuration metadata. Execution exception: {}", e.getMessage(), e);
      configuration = Solution.EMPTY;
    } catch (InterruptedException e) {
      LOGGER.error("Can't parse configuration metadata. Interrupted exception: {}", e.getMessage(), e);
      configuration = Solution.EMPTY;
      Thread.currentThread().interrupt();
    }

    commonModuleNameFilter = CommonModuleNameFilter.fromNames(
      configuration.getMergedConfiguration().getCommonModulesByName().keySet());
    progress.endProgress(getMessage("computeConfigurationMetadataDone"));
    LOGGER.info("Configuration metadata of {} read in {} ms", configurationRoot, millisSince(startedAt));

    return configuration;
  }

  private static long millisSince(long startedAt) {
    return (System.nanoTime() - startedAt) / 1_000_000;
  }

  /**
   * Регистрирует документ в индексе по {@code mdoRef}.
   * Внутренний {@link EnumMap} оборачивается в
   * {@link Collections#synchronizedMap(Map)}, чтобы конкурентные {@code put}
   * для разных типов модулей одного объекта были безопасны.
   */
  private void addMdoRefByUri(URI uri, DocumentContext documentContext) {
    var mdoRef = documentContext.getMdoRef();

    mdoRefs.put(uri, mdoRef);
    documentsByMDORef.computeIfAbsent(
      mdoRef,
      k -> Collections.synchronizedMap(new EnumMap<>(ModuleType.class))
    ).put(documentContext.getModuleType(), documentContext);
  }

  private void removeDocumentMdoRefByUri(URI uri) {
    var mdoRef = mdoRefs.get(uri);
    if (mdoRef != null) {
      var documentsGroup = documentsByMDORef.get(mdoRef);
      if (documentsGroup != null) {
        // По самому документу, а не по типу модуля: документ, заведённый до прочтения
        // конфигурации, лежит в группе под типом, посчитанным без неё, а тип, посчитанный заново
        // после очистки вторичных данных, уже другой.
        documentsGroup.values().remove(documents.get(uri));
        if (documentsGroup.isEmpty()) {
          documentsByMDORef.remove(mdoRef);
        }
      }
      mdoRefs.remove(uri);
    }
  }

  private String getMessage(String key) {
    return Resources.getResourceString(globalConfiguration.getLanguage(), getClass(), key);
  }


}
