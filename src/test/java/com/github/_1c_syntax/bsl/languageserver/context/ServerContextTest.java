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
import com.github._1c_syntax.bsl.languageserver.client.WorkDoneProgressHelper;
import com.github._1c_syntax.bsl.languageserver.client.LanguageClientHolder;
import com.github._1c_syntax.bsl.languageserver.client.ClientCapabilitiesHolder;
import com.github._1c_syntax.bsl.languageserver.configuration.events.LanguageServerConfigurationChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent;
import com.github._1c_syntax.bsl.languageserver.providers.DiagnosticProvider;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.infrastructure.ContextPropagatingExecutorService;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.spy;
import static org.junit.jupiter.api.Assertions.assertAll;

@CleanupContextBeforeClassAndAfterEachTestMethod
@RecordApplicationEvents
class ServerContextTest extends AbstractServerContextAwareTest {

  private static final String PATH_TO_METADATA = "src/test/resources/metadata/designer";
  private static final String PATH_TO_MODULE_FILE = "CommonModules/ПервыйОбщийМодуль/Ext/Module.bsl";
  private static final String PATH_TO_CATALOG_FILE = "Catalogs/Справочник1/Ext/ManagerModule.bsl";
  private static final String PATH_TO_CATALOG_MODULE_FILE = "Catalogs/Справочник1/Ext/ObjectModule.bsl";

  @MockitoSpyBean(name = "computeConfigurationExecutor")
  private ExecutorService computeConfigurationExecutor;

  @MockitoSpyBean
  private WorkDoneProgressHelper workDoneProgressHelper;

  @Autowired
  private GlobalScopeProvider globalScopeProvider;

  @Autowired
  private ApplicationEvents applicationEvents;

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
  void populationCountsCompletedFilesAndDescribesTheActiveFile() throws Exception {
    initServerContext(PATH_TO_METADATA);
    var reporter = mock(WorkDoneProgressHelper.WorkDoneProgressReporter.class);
    var activity = new AtomicReference<Supplier<String>>();
    doReturn(reporter).when(workDoneProgressHelper).createProgress(ArgumentMatchers.anyInt(), ArgumentMatchers.anyString());
    doAnswer(invocation -> {
      activity.set(invocation.getArgument(0));
      return true;
    }).when(reporter).reportActivity(ArgumentMatchers.any());
    var file = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    var lock = (ReentrantReadWriteLock) context.getDocumentLock(Absolute.uri(file.toURI()));
    var workspace = context.getWorkspaceUri();
    lock.writeLock().lock();
    var populating = CompletableFuture.runAsync(() ->
      WorkspaceContextHolder.run(workspace, () -> context.populateContext(List.of(file))));
    try {
      await().atMost(Duration.ofSeconds(10)).until(lock::hasQueuedThreads);
      verify(reporter, never()).tick();
      assertThat(activity.get()).isNotNull();
      assertThat(activity.get().get()).contains("ПервыйОбщийМодуль", "Module.bsl");
    } finally {
      lock.writeLock().unlock();
      populating.get(30, TimeUnit.SECONDS);
    }
    verify(reporter).tick();
  }

  @Test
  void populationActivityCountsTheSameEntriesItUsesToFindTheOldestFile(@TempDir Path root) {
    var activeFiles = spy(new ConcurrentHashMap<URI, Long>());
    var now = System.nanoTime();
    activeFiles.put(root.resolve("Oldest.bsl").toUri(), now - TimeUnit.SECONDS.toNanos(2));
    activeFiles.put(root.resolve("Latest.bsl").toUri(), now);
    var observed = Set.copyOf(activeFiles.entrySet());
    doAnswer(invocation -> {
      activeFiles.clear();
      return observed;
    }).when(activeFiles).entrySet();

    String description = ReflectionTestUtils.invokeMethod(ServerContext.class, "describeActiveFile",
      activeFiles, root, "%s|%d|%d");

    assertThat(description).startsWith("Oldest.bsl|").endsWith("|2");
    assertThat(activeFiles).isEmpty();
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

  @Test
  void populateAfterBackgroundWorkIsStoppedAddsNoDocuments() {
    // given
    initServerContext(PATH_TO_METADATA, false);
    context.stopBackgroundWork();
    clearInvocations(workDoneProgressHelper);

    // when
    context.populateContext();

    // then
    assertThat(context.getDocuments()).isEmpty();
    verify(workDoneProgressHelper, never()).createProgress(ArgumentMatchers.anyInt(), ArgumentMatchers.anyString());
  }

  @Test
  void stoppingDuringDiscoveryWaitsForDiscoveryToFinish() throws Exception {
    initServerContext(PATH_TO_METADATA, false);
    var reporter = mock(WorkDoneProgressHelper.WorkDoneProgressReporter.class);
    doReturn(reporter).when(workDoneProgressHelper).createProgress(0, "");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    doAnswer(invocation -> {
      entered.countDown();
      awaitWithinTestTimeout(release);
      return null;
    }).when(reporter).beginProgress(ArgumentMatchers.anyString());
    var workspace = context.getWorkspaceUri();
    var population = CompletableFuture.runAsync(() -> WorkspaceContextHolder.run(workspace, context::populateContext));
    var drainLock = workspaceDrainLock();
    FutureTask<Void> stopping = null;
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      stopping = new FutureTask<>(context::stopBackgroundWork, null);
      var stopThread = Thread.ofPlatform().start(stopping);
      awaitWorkspaceDrain(drainLock, stopThread, stopping);
    } finally {
      release.countDown();
      awaitPopulationAndStop(population, stopping);
    }
    assertThat(context.getDocuments()).isEmpty();
  }

  @Test
  void stoppingWhilePopulationWaitsForDocumentLockSkipsParsing() throws Exception {
    initServerContext(PATH_TO_METADATA, false);
    var reporter = mock(WorkDoneProgressHelper.WorkDoneProgressReporter.class);
    doReturn(reporter).when(workDoneProgressHelper)
      .createProgress(ArgumentMatchers.eq(1), ArgumentMatchers.anyString());
    var file = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    var lock = (ReentrantReadWriteLock) context.getDocumentLock(Absolute.uri(file.toURI()));
    var workspace = context.getWorkspaceUri();
    lock.writeLock().lock();
    try (var controls = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      var population = controls.submit(() ->
        WorkspaceContextHolder.run(workspace, () -> context.populateContext(List.of(file))));
      CompletableFuture<Void> stopping;
      try {
        await().atMost(Duration.ofSeconds(10)).until(lock::hasQueuedThreads);
        stopping = CompletableFuture.runAsync(context::stopBackgroundWork);
        await().atMost(Duration.ofSeconds(10)).until(context::isBackgroundWorkStopped);
      } finally {
        lock.writeLock().unlock();
      }
      population.get(10, TimeUnit.SECONDS);
      stopping.get(10, TimeUnit.SECONDS);
    }
    assertThat(context.getDocuments()).isEmpty();
    verify(reporter, never()).tick();
    verify(reporter).endProgress("");
  }

  /** Закрытие области после появления индикатора отменяет загрузку файлов без сообщения об успехе. */
  @Test
  void stoppingPopulationAfterProgressStartsSkipsFilesAndDoesNotReportCompletion() throws Exception {
    initServerContext(PATH_TO_METADATA, false);
    var reporter = mock(WorkDoneProgressHelper.WorkDoneProgressReporter.class);
    var stopping = new AtomicReference<CompletableFuture<Void>>();
    var activity = new AtomicReference<Supplier<String>>();
    doReturn(reporter).when(workDoneProgressHelper)
      .createProgress(ArgumentMatchers.anyInt(), ArgumentMatchers.anyString());
    doAnswer(invocation -> {
      activity.set(invocation.getArgument(0));
      stopping.set(CompletableFuture.runAsync(context::stopBackgroundWork));
      await().atMost(Duration.ofSeconds(10)).until(context::isBackgroundWorkStopped);
      return true;
    }).when(reporter).reportActivity(ArgumentMatchers.any());

    context.populateContext(List.of(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE)));

    assertThat(stopping.get()).isNotNull();
    stopping.get().get(10, TimeUnit.SECONDS);
    assertThat(context.getDocuments()).isEmpty();
    assertThat(activity.get()).isNotNull();
    assertThat(activity.get().get()).isEmpty();
    verify(reporter, never()).tick();
    verify(reporter).endProgress("");
  }

  @Test
  void stoppingWaitsForConfigurationTriggeredDiagnosticRefresh(@TempDir Path workspace) throws Exception {
    initServerContext(workspace, false);
    var document = context.addDocument(workspace.resolve("Module.bsl").toUri());
    context.openDocument(document, "", 1);
    var provider = spy(new DiagnosticProvider(
      mock(LanguageClientHolder.class), mock(ClientCapabilitiesHolder.class), serverContextProvider));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    doAnswer(invocation -> {
      entered.countDown();
      awaitWithinTestTimeout(release);
      return null;
    }).when(provider).computeAndPublishDiagnostics(document);
    var workspaceUri = context.getWorkspaceUri();
    var refresh = CompletableFuture.runAsync(() -> WorkspaceContextHolder.run(workspaceUri, () ->
      provider.handleConfigurationChangedEvent(
        new LanguageServerConfigurationChangedEvent(context.getLanguageServerConfiguration()))));
    FutureTask<Void> stopping = null;
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      stopping = new FutureTask<>(context::stopBackgroundWork, null);
      var stopThread = Thread.ofPlatform().start(stopping);
      awaitWorkspaceDrain(workspaceDrainLock(), stopThread, stopping);
    } finally {
      release.countDown();
      var stoppingToAwait = stopping;
      assertAll(
        () -> refresh.get(10, TimeUnit.SECONDS),
        () -> {
          if (stoppingToAwait != null) {
            stoppingToAwait.get(10, TimeUnit.SECONDS);
          }
        }
      );
    }
  }

  @Test
  void interruptedPopulationKeepsWorkersTrackedUntilTheyFinish() throws Exception {
    initServerContext(PATH_TO_METADATA, false);
    var executorField = "populateContextExecutor";
    var originalExecutor = (ExecutorService) ReflectionTestUtils.getField(context, executorField);
    var controlledExecutor = mock(ExecutorService.class);
    var getEntered = new CountDownLatch(2);
    doAnswer(invocation -> {
      var submitted = originalExecutor.submit(invocation.<Runnable>getArgument(0));
      var observed = mock(Future.class);
      doAnswer(ignored -> {
        getEntered.countDown();
        return submitted.get();
      }).when(observed).get();
      return observed;
    }).when(controlledExecutor).submit(ArgumentMatchers.any(Runnable.class));

    ReflectionTestUtils.setField(context, executorField, controlledExecutor);
    try {
      assertInterruptedPopulationWaitsForWorker(getEntered);
    } finally {
      ReflectionTestUtils.setField(context, executorField, originalExecutor);
    }
  }

  private void assertInterruptedPopulationWaitsForWorker(CountDownLatch getEntered) throws InterruptedException {
    var backgroundWork = ReflectionTestUtils.getField(context, "backgroundWork");
    var stopLock = (ReentrantReadWriteLock) ReflectionTestUtils.getField(backgroundWork, "lock");
    var file = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    var lock = (ReentrantReadWriteLock) context.getDocumentLock(Absolute.uri(file.toURI()));
    var failure = new AtomicReference<RuntimeException>();
    var interruptPreserved = new AtomicBoolean();
    var workspace = context.getWorkspaceUri();
    lock.writeLock().lock();
    var population = Thread.ofPlatform().start(() -> WorkspaceContextHolder.run(workspace, () -> {
      try {
        context.populateContext(List.of(file));
      } catch (RuntimeException e) {
        failure.set(e);
      } finally {
        interruptPreserved.set(Thread.currentThread().isInterrupted());
      }
    }));
    CompletableFuture<Void> stopping = null;
    try {
      await().atMost(Duration.ofSeconds(10)).until(lock::hasQueuedThreads);
      population.interrupt();
      assertThat(getEntered.await(10, TimeUnit.SECONDS)).isTrue();
      stopping = CompletableFuture.runAsync(context::stopBackgroundWork);
      await().atMost(Duration.ofSeconds(10)).until(stopLock::hasQueuedThreads);
      assertThat(stopping).isNotDone();
    } finally {
      lock.writeLock().unlock();
      var stoppingToAwait = stopping;
      assertAll(
        () -> {
          population.join(10000);
          assertThat(population.isAlive()).isFalse();
        },
        () -> {
          if (stoppingToAwait != null) {
            stoppingToAwait.get(10, TimeUnit.SECONDS);
          }
        }
      );
    }
    assertThat(failure.get()).isInstanceOf(IllegalStateException.class)
      .hasCauseInstanceOf(InterruptedException.class);
    assertThat(interruptPreserved).isTrue();
    assertThat(context.getDocuments()).isEmpty();
  }

  @Test
  void stoppingWhileReportingCompletedPopulationStillPublishesEvent() {
    initServerContext(PATH_TO_METADATA, false);
    var reporter = mock(WorkDoneProgressHelper.WorkDoneProgressReporter.class);
    doReturn(reporter).when(workDoneProgressHelper)
      .createProgress(ArgumentMatchers.eq(1), ArgumentMatchers.anyString());
    doAnswer(invocation -> {
      context.requestBackgroundWorkStop();
      return null;
    }).when(reporter).endProgress(ArgumentMatchers.anyString());

    context.populateContext(List.of(new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE)));

    assertThat(context.isBackgroundWorkStopped()).isTrue();
    verify(reporter).tick();
    verify(reporter).endProgress(ArgumentMatchers.argThat(message -> !message.isEmpty()));
    assertThat(applicationEvents.stream(ServerContextPopulatedEvent.class)
      .map(ServerContextPopulatedEvent::getSource)).containsExactly(context);
  }

  @Test
  void failedPopulationKeepsOtherWorkersTrackedUntilTheyFinish() throws Exception {
    initServerContext(PATH_TO_METADATA, false);
    var workspace = context.getWorkspaceUri();
    var executorField = "populateContextExecutor";
    var original = ReflectionTestUtils.getField(context, executorField);
    assertThat(original).isInstanceOf(ExecutorService.class);
    try (var pool = new ForkJoinPool(2, workers -> new ForkJoinWorkerThread(workers) {
      @Override
      protected void onStart() {
        WorkspaceContextHolder.set(workspace);
        super.onStart();
      }
    }, null, true);
         var controlled = spy(new ContextPropagatingExecutorService(pool))) {
      var failureObserved = new CountDownLatch(1);
      doAnswer(invocation -> {
        var submitted = (Future<?>) invocation.callRealMethod();
        var observed = mock(Future.class);
        doAnswer(ignored -> {
          try {
            return submitted.get();
          } catch (ExecutionException e) {
            failureObserved.countDown();
            throw e;
          }
        }).when(observed).get();
        return observed;
      }).when(controlled).submit(ArgumentMatchers.any(Runnable.class));

      ReflectionTestUtils.setField(context, executorField, controlled);
      try {
        assertFailedPopulationWaitsForOtherWorkers(failureObserved);
      } finally {
        ReflectionTestUtils.setField(context, executorField, original);
      }
    }
  }

  private void assertFailedPopulationWaitsForOtherWorkers(CountDownLatch failureObserved) throws Exception {
    var blocked = new File(PATH_TO_METADATA, PATH_TO_MODULE_FILE);
    var failing = new File(PATH_TO_METADATA, PATH_TO_CATALOG_FILE);
    var lock = (ReentrantReadWriteLock) context.getDocumentLock(Absolute.uri(blocked.toURI()));
    var reporter = mock(WorkDoneProgressHelper.WorkDoneProgressReporter.class);
    doReturn(reporter).when(workDoneProgressHelper)
      .createProgress(ArgumentMatchers.anyInt(), ArgumentMatchers.anyString());
    var entered = new CountDownLatch(1);
    var fail = new CountDownLatch(1);
    doAnswer(invocation -> {
      entered.countDown();
      awaitWithinTestTimeout(fail);
      throw new IllegalStateException("population worker failed");
    }).when(reporter).tick();
    var failure = new AtomicReference<RuntimeException>();
    var workspace = context.getWorkspaceUri();
    var drainLock = workspaceDrainLock();
    var population = new FutureTask<Void>(() -> WorkspaceContextHolder.run(workspace, () -> {
      try {
        context.populateContext(List.of(blocked, failing));
      } catch (RuntimeException e) {
        failure.set(e);
      }
    }), null);
    lock.writeLock().lock();
    var coordinator = Thread.ofPlatform().start(population);
    FutureTask<Void> stopping = null;
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      await().atMost(Duration.ofSeconds(10)).until(lock::hasQueuedThreads);
      fail.countDown();
      assertThat(failureObserved.await(10, TimeUnit.SECONDS)).isTrue();
      // Корневая задача уже упала, но второй работник по-прежнему ждёт блокировку документа.
      await().atMost(Duration.ofSeconds(10))
        .until(() -> population.isDone() || isWaitingForPopulationWorkers(coordinator));
      assertThat(population.isDone()).isFalse();
      stopping = new FutureTask<>(context::stopBackgroundWork, null);
      var stopThread = Thread.ofPlatform().start(stopping);
      awaitWorkspaceDrain(drainLock, stopThread, stopping);
    } finally {
      fail.countDown();
      lock.writeLock().unlock();
      awaitPopulationAndStop(population, stopping);
    }
    assertThat(failure.get()).isInstanceOf(IllegalStateException.class)
      .hasMessage("Error populating context");
    verify(reporter).endProgress("");
  }

  @Test
  void stoppingBackgroundWorkWaitsForWorkInProgress() throws Exception {
    // given — фоновая работа идёт
    initServerContext();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var work = CompletableFuture.runAsync(() -> context.runBackgroundWork(() -> {
      entered.countDown();
      awaitWithinTestTimeout(release);
    }));
    FutureTask<Void> stopping = null;
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

      stopping = new FutureTask<>(context::stopBackgroundWork, null);
      var stopThread = Thread.ofPlatform().start(stopping);
      awaitWorkspaceDrain(workspaceDrainLock(), stopThread, stopping);
    } finally {
      release.countDown();
      awaitPopulationAndStop(work, stopping);
    }

    // и новая работа уже не начинается
    var started = new boolean[1];
    assertThat(context.runBackgroundWork(() -> started[0] = true)).isFalse();
    assertThat(started[0]).isFalse();
  }

  @Test
  void finishingPreparationSkipsSecondRebindAfterStop() {
    initServerContext();
    var preparing = spy(context);
    preparing.beginPreparation();
    doAnswer(invocation -> {
      preparing.requestBackgroundWorkStop();
      return null;
    }).when(preparing).refreshDocumentsCreatedWhilePreparing();

    preparing.finishPreparation();
    preparing.awaitPreparation();

    verify(preparing).refreshDocumentsCreatedWhilePreparing();
  }

  private ReentrantReadWriteLock workspaceDrainLock() {
    var backgroundWork = ReflectionTestUtils.getField(context, "backgroundWork");
    return (ReentrantReadWriteLock) ReflectionTestUtils.getField(backgroundWork, "lock");
  }

  private static void awaitWorkspaceDrain(ReentrantReadWriteLock drainLock, Thread stopThread, Future<?> stopping) {
    await().atMost(Duration.ofSeconds(10))
      .until(() -> stopping.isDone() || drainLock.hasQueuedThread(stopThread));
    assertThat(stopping.isDone()).isFalse();
  }

  private static boolean isWaitingForPopulationWorkers(Thread coordinator) {
    return coordinator.getState() == Thread.State.WAITING && Arrays.stream(coordinator.getStackTrace())
      .anyMatch(frame -> frame.getClassName().equals(Phaser.class.getName()) && frame.getMethodName().equals("awaitAdvance"));
  }

  private static void awaitPopulationAndStop(Future<?> population, Future<?> stopping) {
    assertAll(
      () -> population.get(10, TimeUnit.SECONDS),
      () -> {
        if (stopping != null) {
          stopping.get(10, TimeUnit.SECONDS);
        }
      }
    );
  }

  private static void awaitWithinTestTimeout(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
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
      awaitConfigurationReadRelease(finishReading);
      return invocation.callRealMethod();
    }).when(computeConfigurationExecutor).submit(ArgumentMatchers.<Callable<Object>>any());
    context = serverContextProvider.addWorkspace(Absolute.uri(Absolute.path(PATH_TO_METADATA).toUri()));
    WorkspaceContextHolder.set(context.getWorkspaceUri());
    return finishReading;
  }

  private static void awaitConfigurationReadRelease(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Metadata read was not released by the test");
      }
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
