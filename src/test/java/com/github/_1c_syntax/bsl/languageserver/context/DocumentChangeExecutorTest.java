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

import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.util.WorkspaceContextTestExecutionListener;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class DocumentChangeExecutorTest {

  private static final URI TEST_URI = URI.create("file:///test.bsl");
  private static final URI WORKSPACE_URI = WorkspaceContextTestExecutionListener.DEFAULT_TEST_WORKSPACE;

  private DocumentContext documentContext;
  private ServerContext serverContext;
  private DocumentChangeExecutor.DocumentChangeListener listener;
  private DocumentChangeExecutor executor;
  private AtomicInteger listenerCalls;

  @BeforeEach
  void setUp() {
    WorkspaceContextHolder.registerWorkspace(WORKSPACE_URI, "test-workspace");

    documentContext = mock(DocumentContext.class);
    serverContext = mock(ServerContext.class);
    when(documentContext.getContent()).thenReturn("base");
    when(documentContext.getVersion()).thenReturn(0);
    when(documentContext.getUri()).thenReturn(TEST_URI);
    when(documentContext.getServerContext()).thenReturn(serverContext);
    when(serverContext.getWorkspaceUri()).thenReturn(WORKSPACE_URI);

    // Create a map to store locks per URI, ensuring the same lock is returned for the same URI
    Map<URI, ReadWriteLock> lockMap = new ConcurrentHashMap<>();
    when(serverContext.getDocumentLock(any())).thenAnswer(invocation -> {
      URI uri = invocation.getArgument(0);
      return lockMap.computeIfAbsent(uri, k -> new ReentrantReadWriteLock());
    });
    when(serverContext.isCurrentDocumentLock(any(), any())).thenAnswer(invocation ->
      lockMap.get(invocation.getArgument(0)) == invocation.getArgument(1));
    when(serverContext.getDocumentNoLock(TEST_URI)).thenReturn(documentContext);
    when(serverContext.underDocumentWriteLock(any(), any())).thenCallRealMethod();
    doCallRealMethod().when(serverContext).runUnderDocumentWriteLock(any(), any());

    listenerCalls = new AtomicInteger();
    listener = (ctx, content, version) -> listenerCalls.incrementAndGet();
    executor = new DocumentChangeExecutor(
      documentContext,
      DocumentChangeExecutorTest::apply,
      listener,
      "test"
    );
  }

  @AfterEach
  void tearDown() throws InterruptedException {
    executor.shutdown();
    executor.awaitTermination(1, TimeUnit.SECONDS);
    WorkspaceContextHolder.clear();
    WorkspaceContextHolder.unregisterWorkspace(WORKSPACE_URI);
  }

  private static String apply(String base, List<TextDocumentContentChangeEvent> changes) {
    String result = base;
    for (var change : changes) {
      result = change.getText();
    }
    return result;
  }

  @Test
  void awaitLatestCancelsRatherThanAcceptingAChangeForAReplacedDocument() {
    var replacement = mock(DocumentContext.class);
    when(serverContext.getDocumentNoLock(TEST_URI)).thenReturn(replacement);

    executor.submit(1, List.of(new TextDocumentContentChangeEvent("change")));
    var waiting = executor.awaitLatest();

    assertThatThrownBy(() -> waiting.get(5, TimeUnit.SECONDS)).isInstanceOf(CancellationException.class);
    assertThat(listenerCalls.get()).isZero();
    assertThat(executor.awaitLatest()).isCancelled();
  }

  @Test
  void awaitLatestCompletesAfterChangeApplied() throws Exception {
    // Shutdown executor from setUp before creating a new one
    executor.shutdown();
    executor.awaitTermination(1, TimeUnit.SECONDS);

    var change = List.of(new TextDocumentContentChangeEvent("first"));
    var latch = new CountDownLatch(1);
    listener = (ctx, content, version) -> {
      listenerCalls.incrementAndGet();
      latch.countDown();
    };

    executor = new DocumentChangeExecutor(
      documentContext,
      DocumentChangeExecutorTest::apply,
      listener,
      "test"
    );

    executor.submit(1, change);
    CompletableFuture<Void> waiter = executor.awaitLatest();

    latch.await(1, TimeUnit.SECONDS);
    waiter.get(1, TimeUnit.SECONDS);
    assertThat(listenerCalls.get()).isEqualTo(1);
  }

  /**
   * Проверяет, что workspace context корректно установлен в потоке-исполнителе при вызове onChange.
   * Это регрессионный тест для бага: DocumentChangeExecutor создаёт собственный поток без
   * workspace context, что приводило к ScopeNotActiveException при обращении к workspace-scoped бинам
   * (например, AnnotationRepository) внутри обработчика события rebuild.
   */
  @Test
  void flushPendingChanges_setsWorkspaceContextOnWorkerThread() throws Exception {
    executor.shutdown();
    executor.awaitTermination(1, TimeUnit.SECONDS);

    var capturedWorkspaceUri = new AtomicReference<URI>();
    var latch = new CountDownLatch(1);

    listener = (ctx, content, version) -> {
      capturedWorkspaceUri.set(WorkspaceContextHolder.get());
      latch.countDown();
    };

    executor = new DocumentChangeExecutor(
      documentContext,
      DocumentChangeExecutorTest::apply,
      listener,
      "test"
    );

    executor.submit(1, List.of(new TextDocumentContentChangeEvent("updated")));
    assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();

    assertThat(capturedWorkspaceUri.get())
      .as("workspace context must be set on the worker thread during onChange")
      .isEqualTo(WORKSPACE_URI);
  }

  @Test
  void awaitLatestReturnsImmediatelyWhenUpToDate() throws Exception {
    assertThat(executor.awaitLatest().isDone()).isTrue();

    executor.submit(1, List.of(new TextDocumentContentChangeEvent("updated")));
    executor.awaitLatest().get(1, TimeUnit.SECONDS);
    assertThat(executor.awaitLatest().isDone()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void stoppingCancelsWaitersForFailedChanges(boolean immediately) throws Exception {
    var changeStarted = new CountDownLatch(1);
    var finishChange = new CompletableFuture<Void>();
    restartExecutor((context, content, version) -> {
      changeStarted.countDown();
      finishChange.join();
      throw new IllegalStateException("Change listener failed");
    });

    try {
      executor.submit(1, List.of(new TextDocumentContentChangeEvent("change")));
      assertThat(changeStarted.await(5, TimeUnit.SECONDS)).isTrue();
      var waiting = executor.awaitLatest();
      assertThat(waiting.isDone()).isFalse();

      if (immediately) {
        executor.shutdownNow();
      } else {
        executor.shutdown();
      }
      finishChange.complete(null);

      assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
      assertThat(waiting).isCancelled();
      assertThat(executor.awaitLatest()).isCancelled();
    } finally {
      finishChange.complete(null);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void awaitLatestResolvesWhenRegistrationRacesWithWorkerExit(boolean changeApplied) throws Exception {
    var changeStarted = new CountDownLatch(1);
    var registerStarted = new CountDownLatch(1);
    var finishChange = new CompletableFuture<Void>();
    var finishRegistration = new CompletableFuture<Void>();
    restartExecutor((context, content, version) -> {
      changeStarted.countDown();
      finishChange.join();
      if (!changeApplied) {
        throw new IllegalStateException("Change listener failed");
      }
    });

    var waiters = spy(new ConcurrentSkipListMap<Integer, CopyOnWriteArrayList<CompletableFuture<Void>>>());
    doAnswer(invocation -> {
      registerStarted.countDown();
      finishRegistration.join();
      return invocation.callRealMethod();
    }).when(waiters).compute(any(), any());
    ReflectionTestUtils.setField(executor, "versionWaiters", waiters);

    try {
      executor.submit(1, List.of(new TextDocumentContentChangeEvent("change")));
      assertThat(changeStarted.await(5, TimeUnit.SECONDS)).isTrue();
      var registration = CompletableFuture.supplyAsync(executor::awaitLatest);
      assertThat(registerStarted.await(5, TimeUnit.SECONDS)).isTrue();

      executor.shutdown();
      finishChange.complete(null);
      assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
      finishRegistration.complete(null);

      var waiting = registration.get(5, TimeUnit.SECONDS);
      if (changeApplied) {
        assertThat(waiting.get(5, TimeUnit.SECONDS)).isNull();
        assertThat(executor.awaitLatest().get(5, TimeUnit.SECONDS)).isNull();
      } else {
        assertThat(waiting).isCancelled();
      }
      assertThat(waiters).isEmpty();
    } finally {
      finishChange.complete(null);
      finishRegistration.complete(null);
    }
  }

  private void restartExecutor(DocumentChangeExecutor.DocumentChangeListener changeListener) throws InterruptedException {
    executor.shutdown();
    assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    executor = new DocumentChangeExecutor(documentContext, DocumentChangeExecutorTest::apply, changeListener, "test");
  }
}
