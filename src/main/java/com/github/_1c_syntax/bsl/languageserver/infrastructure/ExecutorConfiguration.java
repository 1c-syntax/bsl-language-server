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
package com.github._1c_syntax.bsl.languageserver.infrastructure;

import io.sentry.spring7.SentryTaskDecorator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;

import java.net.URI;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Конфигурация исполнителей для обработки асинхронных задач.
 * <p>
 * ForkJoinPool-исполнители (в которых запускаются {@code parallelStream()}) создаются
 * per-workspace — каждый воркспейс получает свой набор пулов. Worker threads
 * устанавливают workspace URI в ThreadLocal при старте ({@code onStart()}),
 * что гарантирует корректную работу workspace-scoped proxy в fork-задачах.
 * Там же воркер получает своё имя — до регистрации в пуле его индекс ещё не известен.
 * <p>
 * Исключение: {@code computeConfigurationExecutor} — singleton, т.к. вызывает
 * внешнюю библиотеку MDClasses, не использующую ThreadLocal из BSL LS.
 * <p>
 * Остальные исполнители — короткоживущие обработчики запросов LSP без {@code parallelStream()}
 * внутри — реализуются через {@link SimpleAsyncTaskExecutor} в режиме виртуальных потоков
 * ({@code setVirtualThreads(true)}) с {@link TaskDecorator} для прокидывания контекста.
 * <p>
 * Методы с {@code @Async} исполняются на исполнителе, названном в аннотации. Исполнитель по
 * умолчанию не настроен: {@code @Async} без имени ушёл бы на исполнитель, который Spring
 * выберет сам, и без контекста workspace.
 */
@Configuration
@EnableAsync(proxyTargetClass = true)
public class ExecutorConfiguration {

  @Bean
  public SentryTaskDecorator sentryDecorator() {
    return new SentryTaskDecorator();
  }

  @Bean
  public ContextPropagatingTaskDecorator contextPropagatingDecorator() {
    return new ContextPropagatingTaskDecorator();
  }

  @Bean
  public TaskDecorator compositeTaskDecorator(
    SentryTaskDecorator sentryDecorator,
    TaskDecorator contextPropagatingDecorator) {
    return runnable -> sentryDecorator.decorate(contextPropagatingDecorator.decorate(runnable));
  }

  // --- Virtual-thread beans (no parallelStream inside) ---
  // Короткие задачи-обработчики запросов LSP: один виртуальный поток на задачу,
  // TaskDecorator переносит контекст (Sentry + micrometer) через async-границу.

  @Bean
  public AsyncTaskExecutor textDocumentServiceExecutor(TaskDecorator compositeTaskDecorator) {
    return createVirtualThreadExecutor(compositeTaskDecorator, "text-document-service-");
  }

  @Bean
  public AsyncTaskExecutor workspaceServiceExecutor(TaskDecorator compositeTaskDecorator) {
    return createVirtualThreadExecutor(compositeTaskDecorator, "workspace-service-");
  }

  @Bean
  public AsyncTaskExecutor platformTypesWarmupExecutor(TaskDecorator compositeTaskDecorator) {
    return createVirtualThreadExecutor(compositeTaskDecorator, "platform-types-warmup-");
  }

  @Bean
  public AsyncTaskExecutor sentryExecutor(TaskDecorator compositeTaskDecorator) {
    return createVirtualThreadExecutor(compositeTaskDecorator, "sentry-");
  }

  // Асинхронные обработчики событий: @Async("asyncEventListenerExecutor").
  @Bean
  public AsyncTaskExecutor asyncEventListenerExecutor(TaskDecorator compositeTaskDecorator) {
    return createVirtualThreadExecutor(compositeTaskDecorator, "async-event-listener-");
  }

  // --- ForkJoinPool beans (parallelStream runs inside) ---
  // Per-workspace: worker threads set workspace URI in onStart(),
  // so parallelStream forks always have correct ThreadLocal context.

  @Bean(destroyMethod = "shutdown")
  @WorkspaceScope(proxyMode = ScopedProxyMode.INTERFACES)
  public ExecutorService populateContextExecutor() {
    return createWorkspaceForkJoinPool("populate-context-");
  }

  // resolveReturnTypesExecutor — отдельный от populateContextExecutor: проход доразрешения
  // запускается слушателем события наполнения, то есть изнутри задачи того пула, и класть
  // в него же собственные задачи означало бы занимать пул, который сейчас занят.
  @Bean(destroyMethod = "shutdown")
  @WorkspaceScope(proxyMode = ScopedProxyMode.INTERFACES)
  public ExecutorService resolveReturnTypesExecutor() {
    return createWorkspaceForkJoinPool("resolve-return-types-");
  }

  // computeConfigurationExecutor — singleton, вызывает MDClasses (не использует ThreadLocal BSL LS)
  @Bean(destroyMethod = "shutdown")
  public ExecutorService computeConfigurationExecutor() {
    return createSharedForkJoinExecutorService("compute-configuration-");
  }

  // diagnosticComputerExecutor — обычный ThreadPoolExecutor, а не ForkJoinPool: диагностики одного
  // документа сабмитятся отдельными задачами, а вызывающая сторона собирает результат через
  // Future.get(). Блокировка на get() обычного пула не проходит через ForkJoinPool.managedBlock,
  // поэтому вызов из воркера ForkJoinPool (пакетный analyze, анализ проекта при старте) не плодит
  // компенсирующие потоки. Контекст workspace несёт ContextPropagatingExecutorService (per-task).
  @Bean(destroyMethod = "shutdown")
  @WorkspaceScope(proxyMode = ScopedProxyMode.INTERFACES)
  public ExecutorService diagnosticComputerExecutor() {
    return createWorkspaceExecutorService("diagnostic-computer-");
  }

  // Ограниченный пул без очереди. Занятый исполнитель сразу отклоняет задачу.
  @Bean(destroyMethod = "shutdown")
  public ExecutorService memberAccessHelperExecutor() {
    int defaultWorkers = Math.clamp(ForkJoinPool.getCommonPoolParallelism(), 1, 3);
    return memberAccessHelperExecutor(defaultWorkers);
  }

  public ExecutorService memberAccessHelperExecutor(int requestedWorkers) {
    int workers = Math.clamp(requestedWorkers, 1, 8);
    return new ContextPropagatingExecutorService(new ThreadPoolExecutor(
      workers, workers, 0L, TimeUnit.MILLISECONDS,
      new SynchronousQueue<>(), new NamedThreadFactory("member-access-helper-")
    ));
  }

  @Bean(destroyMethod = "shutdown")
  @WorkspaceScope(proxyMode = ScopedProxyMode.INTERFACES)
  public ExecutorService analyzeOnStartExecutor() {
    return createWorkspaceForkJoinPool("analyze-on-start-");
  }

  @Bean(destroyMethod = "shutdown")
  @WorkspaceScope(proxyMode = ScopedProxyMode.INTERFACES)
  public ExecutorService semanticTokensExecutor() {
    return createWorkspaceForkJoinPool("semantic-tokens-");
  }

  @Bean(destroyMethod = "shutdown")
  @WorkspaceScope(proxyMode = ScopedProxyMode.INTERFACES)
  public ExecutorService cliExecutor() {
    return createWorkspaceForkJoinPool("cli-");
  }

  // reportWriteExecutor — ровно один поток: задачи записи отчётов исполняются по порядку, и
  // репортёры пишут в свои генераторы без синхронизации. Очередь не ограничена: постановка
  // задачи не ждёт записи. Контекст workspace постановщика несёт ContextPropagatingExecutorService
  // (per-task).
  @Bean(destroyMethod = "shutdown")
  public ExecutorService reportWriteExecutor() {
    return new ContextPropagatingExecutorService(
      Executors.newSingleThreadExecutor(new NamedThreadFactory("report-write-"))
    );
  }

  private static AsyncTaskExecutor createVirtualThreadExecutor(
    TaskDecorator taskDecorator, String threadNamePrefix) {
    var executor = new SimpleAsyncTaskExecutor(threadNamePrefix);
    executor.setVirtualThreads(true);
    executor.setTaskDecorator(taskDecorator);
    return executor;
  }

  private static ExecutorService createWorkspaceForkJoinPool(String prefix) {
    var workspaceUri = WorkspaceContextHolder.get();
    if (workspaceUri == null) {
      throw new IllegalStateException("Workspace context is not set when creating ForkJoinPool");
    }
    var workspaceName = Optional.ofNullable(WorkspaceContextHolder.getName())
      .orElse("default");
    var factory = new WorkspaceAwareFJWTFactory(workspaceUri, workspaceName, prefix);
    var pool = new ForkJoinPool(ForkJoinPool.getCommonPoolParallelism(), factory, null, true);
    return new ContextPropagatingExecutorService(pool);
  }

  private static ExecutorService createWorkspaceExecutorService(String prefix) {
    var workspaceUri = WorkspaceContextHolder.get();
    if (workspaceUri == null) {
      throw new IllegalStateException("Workspace context is not set when creating executor");
    }
    var workspaceName = Optional.ofNullable(WorkspaceContextHolder.getName())
      .orElse("default");
    var parallelism = ForkJoinPool.getCommonPoolParallelism();
    var factory = new NamedThreadFactory(prefix + workspaceName + "-");
    var pool = new ThreadPoolExecutor(
      parallelism, parallelism,
      0L, TimeUnit.MILLISECONDS,
      new LinkedBlockingQueue<>(),
      factory
    );
    return new ContextPropagatingExecutorService(pool);
  }

  private static ExecutorService createSharedForkJoinExecutorService(String threadNamePrefix) {
    var factory = new NamedForkJoinWorkerThreadFactory(threadNamePrefix);
    var pool = new ForkJoinPool(ForkJoinPool.getCommonPoolParallelism(), factory, null, true);
    return new ContextPropagatingExecutorService(pool);
  }

  private record NamedThreadFactory(String prefix, AtomicInteger index) implements ThreadFactory {
    NamedThreadFactory(String prefix) {
      this(prefix, new AtomicInteger());
    }

    @Override
    public Thread newThread(Runnable runnable) {
      var thread = new Thread(runnable, prefix + index.getAndIncrement());
      thread.setDaemon(true);
      return thread;
    }
  }

  /**
   * Фабрика воркеров ForkJoinPool, дающая каждому потоку имя вида {@code prefix + индекс воркера}.
   * <p>
   * Имя задаётся в {@code onStart()}, а не в {@code newThread()}: индекс присваивается воркеру при
   * регистрации в пуле, которая происходит уже после конструктора потока, поэтому в {@code newThread()}
   * метод {@code getPoolIndex()} вернул бы {@code 0} для всех воркеров сразу.
   * <p>
   * Воркер создаётся наследником {@link ForkJoinWorkerThread}, а не через
   * {@code ForkJoinPool.defaultForkJoinWorkerThreadFactory}: та принудительно ставит потоку системный
   * загрузчик классов, который в fat-jar не видит классы приложения. Здесь же context class loader
   * наследуется от потока, спровоцировавшего создание воркера.
   */
  record NamedForkJoinWorkerThreadFactory(String prefix) implements ForkJoinPool.ForkJoinWorkerThreadFactory {
    @Override
    public ForkJoinWorkerThread newThread(ForkJoinPool pool) {
      return new ForkJoinWorkerThread(pool) {
        @Override
        protected void onStart() {
          super.onStart();
          setName(prefix + getPoolIndex());
        }
      };
    }
  }

  /**
   * Фабрика воркеров per-workspace ForkJoinPool: при старте воркер запоминает свой workspace в
   * {@link WorkspaceContextHolder} и получает имя вида
   * {@code prefix + имя workspace + "-" + индекс воркера}.
   * <p>
   * О том, почему имя задаётся именно в {@code onStart()}, см. {@link NamedForkJoinWorkerThreadFactory}.
   */
  record WorkspaceAwareFJWTFactory(
    URI workspaceUri,
    String workspaceName,
    String prefix
  ) implements ForkJoinPool.ForkJoinWorkerThreadFactory {
    @Override
    public ForkJoinWorkerThread newThread(ForkJoinPool pool) {
      return new ForkJoinWorkerThread(pool) {
        @Override
        protected void onStart() {
          WorkspaceContextHolder.set(workspaceUri, workspaceName);
          super.onStart();
          setName(prefix + workspaceName + "-" + getPoolIndex());
        }
      };
    }
  }
}
