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
package com.github._1c_syntax.bsl.languageserver.types;

import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.infrastructure.ExecutorConfiguration;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceBeanScope;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import com.github._1c_syntax.utils.Absolute;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(15)
class MemberAccessParallelTest {
  @TempDir
  Path temp;

  @Test
  void busyHelperAllowsAnotherWorkspaceToFinishSerially() throws Exception {
    var first = temp.resolve("first").toUri();
    var second = temp.resolve("second").toUri();
    var rightIsRunning = new CountDownLatch(1);
    var finishRight = new CountDownLatch(1);
    WorkspaceContextHolder.registerWorkspace(first, "first");
    WorkspaceContextHolder.registerWorkspace(second, "second");
    try (var helper = new ExecutorConfiguration().memberAccessHelperExecutor(1);
         var diagnosticWorkers = Executors.newFixedThreadPool(2)) {
      Future<List<String>> firstResult;
      try {
        firstResult = diagnosticWorkers.submit(() -> WorkspaceContextHolder.call(first, () -> {
          var caller = Thread.currentThread();
          return MemberAccessChecker.checkInOrder(
            helper,
            () -> { throw new AssertionError("The first helper should be available"); },
            () -> List.of("prefix"),
            () -> {
              assertNotSame(caller, Thread.currentThread());
              assertEquals(first, WorkspaceContextHolder.get());
              assertEquals("first", WorkspaceContextHolder.getName());
              rightIsRunning.countDown();
              await(finishRight);
              return List.of("suffix");
            },
            null);
        }));
        await(rightIsRunning);
        var secondResult = diagnosticWorkers.submit(() -> WorkspaceContextHolder.call(second, () ->
          MemberAccessChecker.checkInOrder(
            helper,
            () -> {
              assertEquals(second, WorkspaceContextHolder.get());
              assertEquals("second", WorkspaceContextHolder.getName());
              return List.of("serial");
            },
            () -> { throw new AssertionError("The busy helper must leave the second document serial"); },
            () -> { throw new AssertionError("The second suffix must not run"); },
            null)));
        assertEquals(List.of("serial"), secondResult.get(5, TimeUnit.SECONDS));
      } finally {
        finishRight.countDown();
      }
      assertEquals(List.of("prefix", "suffix"), firstResult.get(5, TimeUnit.SECONDS));
    } finally {
      WorkspaceContextHolder.unregisterWorkspace(first);
      WorkspaceContextHolder.unregisterWorkspace(second);
    }
  }

  @Test
  void prefixFailureCancelsRunningSuffixAndPreservesTheFailure() throws Exception {
    var suffixStarted = new CountDownLatch(1);
    var suffixCancelled = new CountDownLatch(1);
    var waitForCancellation = new CountDownLatch(1);
    var failure = new IllegalArgumentException("prefix failed");
    try (var helper = new ExecutorConfiguration().memberAccessHelperExecutor()) {
      try {
        var actual = assertThrows(IllegalArgumentException.class, () ->
          MemberAccessChecker.checkInOrder(helper,
            () -> { throw new AssertionError("Helper must be available"); },
            () -> {
              await(suffixStarted);
              throw failure;
            },
            () -> {
              suffixStarted.countDown();
              try {
                await(waitForCancellation);
              } catch (CancellationException cancelled) {
                assertTrue(Thread.currentThread().isInterrupted());
                suffixCancelled.countDown();
                throw cancelled;
              }
              throw new AssertionError("The suffix should have been interrupted");
            },
            null));
        assertSame(failure, actual);
        await(suffixCancelled);
      } finally {
        waitForCancellation.countDown();
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void sameUriReopeningDiscardsOldHelperWork(boolean suffixFinishedBeforeReopen) throws Exception {
    var workspace = Absolute.uri(temp.toUri());
    var uri = Absolute.uri(temp.resolve("Caller.bsl").toUri());
    var folder = new WorkspaceFolder(workspace.toString(), "same");
    var original = mock(ServerContext.class);
    var replacement = mock(ServerContext.class);
    var oldDocument = mock(DocumentContext.class);
    var newDocument = mock(DocumentContext.class);
    when(original.getDocumentNoLock(uri)).thenReturn(oldDocument);
    when(replacement.getDocumentNoLock(uri)).thenReturn(newDocument);
    @SuppressWarnings("unchecked")
    ObjectProvider<ServerContext> factory = mock(ObjectProvider.class);
    when(factory.getObject()).thenReturn(original, replacement);
    var provider = new ServerContextProvider(factory, mock(LanguageServerConfiguration.class), new WorkspaceBeanScope());
    var live = provider.getAllContexts();
    var admitted = new CountDownLatch(1);
    var reopened = new CountDownLatch(1);
    var ranSuffix = new AtomicBoolean();

    try (var helper = new ExecutorConfiguration().memberAccessHelperExecutor(1);
         var caller = Executors.newSingleThreadExecutor()) {
      assertSame(original, provider.addWorkspace(folder));
      var owner = new MemberAccessChecker.ParallelCheckOwner(live, workspace, original, uri, oldDocument);
      Future<List<String>> result;
      try {
        result = caller.submit(() -> WorkspaceContextHolder.call(workspace, () ->
          MemberAccessChecker.checkInOrder(helper,
            () -> { throw new AssertionError("The helper must be available"); },
            () -> {
              if (suffixFinishedBeforeReopen) {
                await(reopened);
              }
              return List.of("prefix");
            },
            () -> {
              if (!suffixFinishedBeforeReopen) {
                admitted.countDown();
                await(reopened);
              }
              assertEquals(workspace, WorkspaceContextHolder.get());
              owner.requireCurrent();
              ranSuffix.set(true);
              admitted.countDown();
              return List.of("suffix");
            },
            owner::requireCurrent)));
        await(admitted);
        provider.removeWorkspace(folder);
        assertSame(replacement, provider.addWorkspace(folder));
        assertSame(replacement, live.get(workspace));
        assertSame(oldDocument, original.getDocumentNoLock(uri));
      } finally {
        reopened.countDown();
      }
      assertInstanceOf(CancellationException.class,
        assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS)).getCause());
      assertEquals(suffixFinishedBeforeReopen, ranSuffix.get());
    } finally {
      provider.removeWorkspace(folder);
    }
  }

  @Test
  void sameServerWithReplacementDocumentIsAlsoStale() {
    var workspace = temp.toUri();
    var uri = temp.resolve("Caller.bsl").toUri();
    var server = mock(ServerContext.class);
    var document = mock(DocumentContext.class);
    var replacement = mock(DocumentContext.class);
    when(server.getDocumentNoLock(uri)).thenReturn(document, replacement);
    var owner = new MemberAccessChecker.ParallelCheckOwner(Map.of(workspace, server), workspace, server, uri, document);

    WorkspaceContextHolder.run(workspace, "same", () -> {
      owner.requireCurrent();
      assertThrows(CancellationException.class, owner::requireCurrent);
    });
  }

  @Test
  void splitKeepsInterleavedChainsTogether() {
    var outer = new ParserRuleContext(null, 1);
    var nested = new ParserRuleContext(null, 2);
    var singleton = new ParserRuleContext(null, 3);
    assertEquals(0, MemberAccessChecker.independentSplit(List.of(site(outer), site(nested), site(outer))));
    assertEquals(4, MemberAccessChecker.independentSplit(
      List.of(site(outer), site(nested), site(outer), site(nested), site(singleton))));
  }

  @Test
  void multiRangePartitionKeepsInterleavedChainsAndOrder() {
    var outer = new ParserRuleContext(null, 101);
    var nested = new ParserRuleContext(null, 102);
    var accesses = IntStream.range(0, 16)
      .mapToObj(index -> site(switch (index) {
        case 1, 8 -> outer;
        case 6, 11 -> nested;
        default -> new ParserRuleContext(null, index);
      })).toList();

    var ranges = MemberAccessChecker.independentRanges(accesses, 8);

    assertEquals(List.of(12, 2, 2), ranges.stream().map(List::size).toList());
    var flattened = ranges.stream().flatMap(List::stream).toList();
    for (int index = 0; index < accesses.size(); index++) {
      assertSame(accesses.get(index), flattened.get(index));
    }
  }

  @Test
  void multiRangeFirstRejectionUsesWholeSerialFallback() {
    var helper = mock(ExecutorService.class);
    when(helper.submit(ArgumentMatchers.<Callable<Void>>any())).thenThrow(new RejectedExecutionException());

    var result = MemberAccessChecker.checkRangesInOrder(helper, () -> List.of("serial"), 8,
      index -> { throw new AssertionError("A range ran after the first rejection"); },
      () -> { throw new AssertionError("No parallel results to publish"); });

    assertEquals(List.of("serial"), result);
  }

  @Test
  void multiRangeRetriesSecondAdmissionAndMergesEveryRangeOnceInOrder() {
    var attempts = new AtomicInteger();
    var visits = new AtomicIntegerArray(7);
    var firstStarted = new CountDownLatch(1);
    var lateStarted = new CountDownLatch(1);
    var firstMayFinish = new CountDownLatch(1);
    var mergeChecked = new AtomicBoolean();
    try (var workers = Executors.newFixedThreadPool(2)) {
      var helper = mock(ExecutorService.class);
      when(helper.submit(ArgumentMatchers.<Callable<Void>>any())).thenAnswer(call -> {
        if (attempts.incrementAndGet() == 2) {
          throw new RejectedExecutionException();
        }
        return workers.submit(call.<Callable<Void>>getArgument(0));
      });
      var caller = Thread.currentThread();

      try {
        var result = MemberAccessChecker.checkRangesInOrder(helper,
          () -> { throw new AssertionError("The first helper must be admitted"); }, 7,
          index -> {
            assertEquals(1, visits.incrementAndGet(index));
            if (index == 0) {
              await(firstStarted);
            } else if (index == 1) {
              assertNotSame(caller, Thread.currentThread());
              firstStarted.countDown();
              await(firstMayFinish);
            } else if (index == 3) {
              await(lateStarted);
              firstMayFinish.countDown();
            } else if (index == 4) {
              assertNotSame(caller, Thread.currentThread());
              lateStarted.countDown();
            }
            return List.of(index);
          }, () -> mergeChecked.set(true));

        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6), result);
        assertEquals(3, attempts.get());
        assertTrue(mergeChecked.get());
      } finally {
        firstMayFinish.countDown();
      }
    }
  }

  @Test
  void multiRangeCancelsAdmittedWorkWhenCallerRangeFails() {
    var workerStarted = new CountDownLatch(1);
    var workerCancelled = new CountDownLatch(1);
    var workerMayFinish = new CountDownLatch(1);
    var failure = new IllegalArgumentException("caller range failed");
    try (var helper = Executors.newSingleThreadExecutor()) {
      try {
        var thrown = assertThrows(IllegalArgumentException.class, () ->
          MemberAccessChecker.checkRangesInOrder(helper,
            () -> { throw new AssertionError("The first helper must be admitted"); }, 8,
            index -> {
              if (index == 0) {
                await(workerStarted);
                throw failure;
              }
              workerStarted.countDown();
              try {
                await(workerMayFinish);
              } catch (CancellationException cancelled) {
                assertTrue(Thread.currentThread().isInterrupted());
                workerCancelled.countDown();
                throw cancelled;
              }
              throw new AssertionError("Worker should be interrupted");
            }, () -> { throw new AssertionError("Failed results must not be published"); }));
        assertSame(failure, thrown);
        await(workerCancelled);
      } finally {
        workerMayFinish.countDown();
      }
    }
  }

  private static MemberAccessSite site(ParseTree chain) {
    return new MemberAccessSite(new TerminalNodeImpl(new CommonToken(1, "Property")),
      Optional.empty(), Optional.empty(), false, false, chain);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(5, TimeUnit.SECONDS));
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new CancellationException("Test worker interrupted");
    }
  }
}
