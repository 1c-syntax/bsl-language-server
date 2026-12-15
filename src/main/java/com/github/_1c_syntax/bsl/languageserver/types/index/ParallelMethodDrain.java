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
package com.github._1c_syntax.bsl.languageserver.types.index;

import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.types.registry.MemberLookupSession;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Кооперативный параллельный пересчёт списка методов одного документа с ожиданием
 * фактически запущенных помощников до выхода вызывающего потока.
 */
@Slf4j
final class ParallelMethodDrain {

  private final List<MethodSymbol> methods;
  private final Consumer<MethodSymbol> recompute;
  private final Executor executor;
  private final int maxHelpers;
  private final AtomicInteger cursor = new AtomicInteger();
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition helpersDone = lock.newCondition();
  private final AtomicReference<@Nullable Throwable> helperFailure = new AtomicReference<>();
  private int activeHelpers;
  private boolean closed;

  ParallelMethodDrain(
    List<MethodSymbol> methods,
    Consumer<MethodSymbol> recompute,
    Executor executor,
    int maxHelpers
  ) {
    this.methods = methods;
    this.recompute = recompute;
    this.executor = executor;
    this.maxHelpers = maxHelpers;
  }

  void run(int parallelism, boolean useForkJoinStealing) {
    var workerCount = Math.clamp((long) parallelism - 1, 1, Math.min(maxHelpers, methods.size() - 1));
    var forked = submitHelpers(workerCount, useForkJoinStealing);
    try {
      drain();
    } finally {
      awaitHelpers(forked);
    }
    rethrowHelperFailure();
  }

  private List<ForkJoinTask<?>> submitHelpers(int workerCount, boolean useForkJoinStealing) {
    if (useForkJoinStealing) {
      var tasks = new ArrayList<ForkJoinTask<?>>(workerCount);
      for (var i = 0; i < workerCount; i++) {
        tasks.add(ForkJoinTask.adapt(this::runHelper).fork());
      }
      return tasks;
    }
    for (var i = 0; i < workerCount; i++) {
      try {
        executor.execute(this::runHelper);
      } catch (RejectedExecutionException busy) {
        LOGGER.debug("Parallel return-type helper rejected by executor", busy);
        break;
      }
    }
    return List.of();
  }

  private void runHelper() {
    lock.lock();
    try {
      if (closed) {
        return;
      }
      activeHelpers++;
    } finally {
      lock.unlock();
    }
    try {
      drain();
    } catch (RuntimeException | Error t) {
      helperFailure.compareAndSet(null, t);
    } finally {
      finishHelper();
    }
  }

  private void finishHelper() {
    lock.lock();
    try {
      activeHelpers--;
      if (activeHelpers == 0 && closed) {
        helpersDone.signalAll();
      }
    } finally {
      lock.unlock();
    }
  }

  private void drain() {
    try (var _ = MemberLookupSession.openIfAbsent()) {
      for (var index = cursor.getAndIncrement(); index < methods.size(); index = cursor.getAndIncrement()) {
        if (Thread.currentThread().isInterrupted() || helperFailure.get() != null) {
          break;
        }
        recompute.accept(methods.get(index));
      }
    }
  }

  private void awaitHelpers(List<ForkJoinTask<?>> forked) {
    lock.lock();
    try {
      closed = true;
      while (activeHelpers > 0) {
        helpersDone.awaitUninterruptibly();
      }
    } finally {
      lock.unlock();
    }
    forked.forEach(task -> task.cancel(false));
  }

  private void rethrowHelperFailure() {
    var failure = helperFailure.get();
    if (failure instanceof RuntimeException runtime) {
      throw runtime;
    }
    if (failure instanceof Error error) {
      throw error;
    }
    if (failure != null) {
      throw new IllegalStateException("Error recomputing return types", failure);
    }
  }
}
