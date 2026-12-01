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

import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceBeanScope;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.utils.Absolute;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerContextProviderLifecycleTest {

  @Test
  void shutdownSignalsEveryWorkspaceBeforeWaitingForTheFirst(@TempDir Path root) throws Exception {
    var firstWork = new WorkspaceBackgroundWork();
    var secondWork = new WorkspaceBackgroundWork();
    var waitingForWorkspace = new CountDownLatch(1);
    var first = contextWithBackgroundWork(firstWork, waitingForWorkspace);
    var second = contextWithBackgroundWork(secondWork, waitingForWorkspace);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", first);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), mock(WorkspaceBeanScope.class));
    provider.addWorkspace(Absolute.uri(root.resolve("first").toUri()));
    beans.addBean("serverContext", second);
    provider.addWorkspace(Absolute.uri(root.resolve("second").toUri()));

    var started = new CountDownLatch(2);
    var releaseWorkers = new CountDownLatch(1);
    Runnable work = () -> {
      started.countDown();
      await().atMost(Duration.ofSeconds(5)).until(() -> releaseWorkers.getCount() == 0);
    };
    try (var executor = Executors.newFixedThreadPool(3)) {
      var firstTask = executor.submit(() -> firstWork.run(work));
      var secondTask = executor.submit(() -> secondWork.run(work));
      try {
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        var shutdown = executor.submit(provider::clear);
        try {
          assertThat(waitingForWorkspace.await(5, TimeUnit.SECONDS)).isTrue();
          assertThat(firstWork.isStopped()).isTrue();
          assertThat(secondWork.isStopped()).isTrue();
          assertThat(shutdown.isDone()).isFalse();
        } finally {
          releaseWorkers.countDown();
          shutdown.get(5, TimeUnit.SECONDS);
        }
        assertThat(firstTask.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(secondTask.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(provider.getAllContexts()).isEmpty();
      } finally {
        releaseWorkers.countDown();
        provider.clear();
      }
    }
  }

  private static ServerContext contextWithBackgroundWork(WorkspaceBackgroundWork work, CountDownLatch waiting) {
    var context = mock(ServerContext.class);
    doAnswer(invocation -> {
      work.requestStop();
      return null;
    }).when(context).requestBackgroundWorkStop();
    doAnswer(invocation -> {
      work.requestStop();
      waiting.countDown();
      work.stop();
      return null;
    }).when(context).stopBackgroundWork();
    return context;
  }

  /** Новые внешние документы выбирают оставшийся контекст, пока старый ещё завершает подготовку. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void removalRepointsFallbackBeforeWaitingForPreparation(boolean synthetic, @TempDir Path root) {
    // given
    var removed = mock(ServerContext.class);
    var remaining = mock(ServerContext.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", removed);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), mock(WorkspaceBeanScope.class));
    var removedUri = Absolute.uri(root.resolve("removed").toUri());
    var remainingUri = synthetic ? ServerContextProvider.DEFAULT_WORKSPACE_URI
      : Absolute.uri(root.resolve("remaining").toUri());
    var folder = new WorkspaceFolder(removedUri.toString(), "removed");
    provider.addWorkspace(folder);
    beans.addBean("serverContext", remaining);
    if (synthetic) {
      provider.registerDefaultWorkspace();
    } else {
      provider.addWorkspace(remainingUri);
    }
    try {
      doAnswer(invocation -> {
        assertThat(provider.getAllContexts()).containsEntry(removedUri, removed);
        assertThat(provider.resolveContextForDocument(URI.create("untitled:NewDocument")))
          .isSameAs(remaining);
        assertThat(provider.resolveContextForDocument(Absolute.uri(root.resolve("outside.bsl").toUri())))
          .isSameAs(remaining);
        verify(removed, never()).clear();
        return null;
      }).when(removed).awaitPreparation();

      // when
      provider.removeWorkspace(folder);

      // then
      assertThat(provider.getAllContexts()).containsEntry(remainingUri, remaining).doesNotContainKey(removedUri);
      verify(removed).clear();
    } finally {
      WorkspaceContextHolder.unregisterWorkspace(removedUri);
      WorkspaceContextHolder.unregisterWorkspace(remainingUri);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void opensAnUntitledDocumentWhenThePrimaryRetiresDuringSelection(boolean sameUri, @TempDir Path root) {
    var retired = mock(ServerContext.class);
    var remaining = mock(ServerContext.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", retired);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), mock(WorkspaceBeanScope.class));
    var retiredUri = Absolute.uri(root.resolve("retired").toUri());
    var remainingUri = Absolute.uri(root.resolve("remaining").toUri());
    var formerPrimary = new WorkspaceFolder(retiredUri.toString(), "retired");
    provider.addWorkspace(formerPrimary);
    beans.addBean("serverContext", remaining);
    if (!sameUri) {
      provider.addWorkspace(remainingUri);
    }

    doAnswer(invocation -> {
      provider.removeWorkspace(formerPrimary);
      if (sameUri) {
        provider.addWorkspace(formerPrimary);
      }
      return true;
    }).when(retired).isBackgroundWorkStopped();
    doAnswer(invocation -> invocation.<Supplier<Boolean>>getArgument(0).get())
      .when(remaining).callBackgroundWork(any(), any());
    var opened = new AtomicReference<ServerContext>();
    try {
      provider.runDocumentOpen(URI.create("untitled:DuringPrimaryChange"), target -> {
        opened.set(target);
        return true;
      });

      assertThat(opened.get()).isSameAs(remaining);
    } finally {
      provider.clear();
    }
  }

  @Test
  void opensInFallbackWhileStoppedPrimaryHasNotYetBeenRepointed(@TempDir Path root) {
    var retiring = mock(ServerContext.class);
    var fallback = mock(ServerContext.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", retiring);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), mock(WorkspaceBeanScope.class));
    var uri = Absolute.uri(root.toUri());
    var folder = new WorkspaceFolder(uri.toString(), "retiring");
    provider.addWorkspace(folder);
    beans.addBean("serverContext", fallback);
    var stopped = new AtomicBoolean();
    when(retiring.isBackgroundWorkStopped()).thenAnswer(ignored -> stopped.get());
    doAnswer(invocation -> invocation.<Supplier<Boolean>>getArgument(0).get())
      .when(fallback).callBackgroundWork(any(), any());
    doAnswer(invocation -> {
      assertThat(provider.getPrimaryContext()).isSameAs(retiring);
      assertThat(provider.getAllContexts()).containsEntry(ServerContextProvider.DEFAULT_WORKSPACE_URI, fallback);
      stopped.set(true);

      var opened = new AtomicReference<ServerContext>();
      CompletableFuture.runAsync(() -> provider.runDocumentOpen(URI.create("untitled:DuringStop"), target -> {
        opened.set(target);
        return true;
      })).get(5, TimeUnit.SECONDS);
      assertThat(opened.get()).isSameAs(fallback);
      return null;
    }).when(retiring).requestBackgroundWorkStop();

    try {
      provider.removeWorkspaceKeepingFallback(folder);
      verify(retiring).requestBackgroundWorkStop();
      assertThat(provider.getPrimaryContext()).isSameAs(fallback);
    } finally {
      provider.clear();
    }
  }

  /** Удаляемый последний контекст перестаёт принимать fallback-документы до очистки. */
  @Test
  void removingLastWorkspaceStopsFallbackBeforeWaitingForPreparation(@TempDir Path root) {
    // given
    var context = mock(ServerContext.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", context);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), mock(WorkspaceBeanScope.class));
    var uri = Absolute.uri(root.toUri());
    var folder = new WorkspaceFolder(uri.toString(), "last");
    provider.addWorkspace(folder);
    var externalDocument = URI.create("untitled:NewDocument");
    try {
      doAnswer(invocation -> {
        assertThat(provider.getAllContexts()).containsEntry(uri, context);
        assertThatThrownBy(() -> provider.resolveContextForDocument(externalDocument))
          .isInstanceOf(IllegalStateException.class);
        return null;
      }).when(context).awaitPreparation();

      // when
      provider.removeWorkspace(folder);

      // then
      assertThat(provider.getAllContexts()).isEmpty();
    } finally {
      WorkspaceContextHolder.unregisterWorkspace(uri);
    }
  }

  /** Ошибка отката дополняет исходную ошибку регистрации и не удерживает имя workspace. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void failedCleanupPreservesRegistrationErrorAndReleasesName(boolean linkageError) {
    // given
    var uri = ServerContextProvider.DEFAULT_WORKSPACE_URI;
    var context = mock(ServerContext.class);
    var scope = mock(WorkspaceBeanScope.class);
    Throwable failure = linkageError ? new LinkageError("registration") : new IllegalStateException("registration");
    var cleanup = new IllegalStateException("cleanup");
    doThrow(failure).when(context).setWorkspaceUri(uri);
    doThrow(cleanup).when(scope).removeWorkspace(uri);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", context);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), scope);

    // when
    var thrown = catchThrowable(provider::registerDefaultWorkspace);

    // then
    assertThat(thrown).isSameAs(failure)
      .satisfies(exception -> assertThat(exception.getSuppressed()).containsExactly(cleanup));
    assertThat(provider.getAllContexts()).isEmpty();
    assertThatThrownBy(() -> WorkspaceContextHolder.set(uri)).isInstanceOf(IllegalStateException.class);
    verify(scope).removeWorkspace(uri);
  }

  /** Неудачная регистрация освобождает scoped-бины до повторной попытки с тем же URI. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void failedRegistrationRollsBackScopeAndNameBeforeRetry(boolean synthetic, @TempDir Path root) {
    // given
    var uri = synthetic ? ServerContextProvider.DEFAULT_WORKSPACE_URI : Absolute.uri(root.toUri());
    var scope = new WorkspaceBeanScope();
    var context = mock(ServerContext.class);
    var first = new AtomicBoolean(true);
    var initialBean = new AtomicReference<Object>();
    var retriedBean = new AtomicReference<Object>();
    var destructions = new AtomicInteger();
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", new FactoryBean<ServerContext>() {
      @Override
      public ServerContext getObject() {
        var partial = scope.get("partial", Object::new);
        scope.registerDestructionCallback("partial", destructions::incrementAndGet);
        if (first.getAndSet(false)) {
          initialBean.set(partial);
          throw new IllegalStateException("broken context");
        }
        retriedBean.set(partial);
        return context;
      }

      @Override
      public Class<?> getObjectType() {
        return ServerContext.class;
      }
    });
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), scope);
    try {
      // when
      var failure = catchThrowable(() -> {
        if (synthetic) {
          provider.registerDefaultWorkspace();
        } else {
          provider.addWorkspace(uri);
        }
      });

      // then
      assertThat(failure).hasStackTraceContaining("broken context");
      assertThat(provider.getAllContexts()).isEmpty();
      assertThat(scope.getRegisteredWorkspaceUris()).isEmpty();
      assertThat(destructions).hasValue(1);
      assertThatThrownBy(() -> WorkspaceContextHolder.set(uri)).isInstanceOf(IllegalStateException.class);

      // when
      var retried = synthetic ? provider.registerDefaultWorkspace() : provider.addWorkspace(uri);

      // then
      assertThat(retried).isSameAs(context);
      assertThat(retriedBean.get()).isNotSameAs(initialBean.get());
    } finally {
      provider.clear();
      WorkspaceContextHolder.unregisterWorkspace(uri);
    }
    assertThat(destructions).hasValue(2);
  }

  /** Отложенный обработчик подготовки находит контекст и бины до начала их очистки. */
  @Test
  void removalKeepsWorkspaceAvailableUntilPreparationHandlerCompletes(@TempDir Path root) {
    // given
    var context = mock(ServerContext.class);
    var scope = mock(WorkspaceBeanScope.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", context);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), scope);
    var uri = Absolute.uri(root.toUri());
    var folder = new WorkspaceFolder(uri.toString(), "preparing");
    provider.addWorkspace(folder);
    try {
      doAnswer(invocation -> {
        // Registration may start after removal has begun and resolve its context then.
        var preparing = provider.getAllContexts().get(uri);
        assertThat(preparing).isSameAs(context);
        verify(context, never()).clear();
        verify(scope, never()).removeWorkspace(uri);
        preparing.finishPreparation();
        return null;
      }).when(context).awaitPreparation();

      // when
      provider.removeWorkspace(folder);

      // then
      assertThat(provider.getAllContexts()).doesNotContainKey(uri);
      var order = inOrder(context, scope);
      order.verify(context).awaitPreparation();
      order.verify(context).finishPreparation();
      order.verify(context).clear();
      order.verify(scope).removeWorkspace(uri);
    } finally {
      WorkspaceContextHolder.unregisterWorkspace(uri);
    }
  }

  /** Новая регистрация того же URI ждёт окончания удаления прежнего scope. */
  @Test
  void registrationWaitsUntilPreviousWorkspaceScopeIsRemoved(@TempDir Path root) throws Exception {
    // given
    var previous = mock(ServerContext.class);
    var replacement = mock(ServerContext.class);
    var scope = mock(WorkspaceBeanScope.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", previous);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), scope);
    var uri = Absolute.uri(root.toUri());
    var folder = new WorkspaceFolder(uri.toString(), "reopened");
    provider.addWorkspace(folder);
    var cleanupStarted = new CountDownLatch(1);
    var releaseCleanup = new CountDownLatch(1);
    var additionThread = new AtomicReference<Thread>();
    var executor = Executors.newFixedThreadPool(2);
    try {
      doAnswer(invocation -> {
        cleanupStarted.countDown();
        assertThat(releaseCleanup.await(5, TimeUnit.SECONDS)).isTrue();
        return null;
      }).when(scope).removeWorkspace(uri);

      // when
      var removal = executor.submit(() -> provider.removeWorkspace(folder));
      assertThat(cleanupStarted.await(5, TimeUnit.SECONDS)).isTrue();
      beans.addBean("serverContext", replacement);
      var addition = executor.submit(() -> {
        additionThread.set(Thread.currentThread());
        return provider.addWorkspace(folder);
      });
      await().atMost(Duration.ofSeconds(5)).until(() ->
        addition.isDone() || isBlockedOnProvider(additionThread, provider));

      // then
      assertThat(addition.isDone()).isFalse();

      // when
      releaseCleanup.countDown();
      removal.get(5, TimeUnit.SECONDS);

      // then
      assertThat(addition.get(5, TimeUnit.SECONDS)).isSameAs(replacement);
      assertThat(provider.getAllContexts()).containsEntry(uri, replacement);
      verify(replacement, never()).clear();
      verify(scope).removeWorkspace(uri);
    } finally {
      releaseCleanup.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
      WorkspaceContextHolder.unregisterWorkspace(uri);
    }
  }

  /** Два одновременных удаления ожидают подготовку и очищают workspace ровно один раз. */
  @Test
  void concurrentRemovalsPrepareAndClearTheWorkspaceOnlyOnce(@TempDir Path root) throws Exception {
    // given
    var context = mock(ServerContext.class);
    var scope = mock(WorkspaceBeanScope.class);
    var beans = new StaticListableBeanFactory();
    beans.addBean("serverContext", context);
    var provider = new ServerContextProvider(beans.getBeanProvider(ServerContext.class),
      mock(LanguageServerConfiguration.class), scope);
    var uri = Absolute.uri(root.toUri());
    var folder = new WorkspaceFolder(uri.toString(), "removed-twice");
    provider.addWorkspace(folder);
    var preparationStarted = new CountDownLatch(1);
    var releasePreparation = new CountDownLatch(1);
    var preparationCalls = new AtomicInteger();
    var secondThread = new AtomicReference<Thread>();
    var executor = Executors.newFixedThreadPool(2);
    try {
      doAnswer(invocation -> {
        preparationCalls.incrementAndGet();
        preparationStarted.countDown();
        assertThat(releasePreparation.await(5, TimeUnit.SECONDS)).isTrue();
        return null;
      }).when(context).awaitPreparation();

      // when
      var first = executor.submit(() -> provider.removeWorkspace(folder));
      assertThat(preparationStarted.await(5, TimeUnit.SECONDS)).isTrue();
      var second = executor.submit(() -> {
        secondThread.set(Thread.currentThread());
        provider.removeWorkspace(folder);
      });
      await().atMost(Duration.ofSeconds(5)).until(() ->
        preparationCalls.get() == 2 || isBlockedOnProvider(secondThread, provider));
      releasePreparation.countDown();
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);

      // then
      assertThat(provider.getAllContexts()).doesNotContainKey(uri);
      verify(context).awaitPreparation();
      verify(context).clear();
      verify(scope).removeWorkspace(uri);
    } finally {
      releasePreparation.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
      WorkspaceContextHolder.unregisterWorkspace(uri);
    }
  }

  /** Проверить ожидание монитора именно провайдера, исключая блокировку внутри executor или Spring. */
  private static boolean isBlockedOnProvider(AtomicReference<Thread> threadReference, ServerContextProvider provider) {
    var thread = threadReference.get();
    if (thread == null) {
      return false;
    }
    var info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId());
    if (info == null || info.getThreadState() != Thread.State.BLOCKED || info.getLockInfo() == null) {
      return false;
    }
    var lock = info.getLockInfo();
    return lock.getClassName().equals(ServerContextProvider.class.getName())
      && lock.getIdentityHashCode() == System.identityHashCode(provider);
  }
}
