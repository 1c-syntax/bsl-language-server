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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.registry.GlobalScopeProvider;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.eclipse.lsp4j.Range;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Проверка существования и доступности членов без формирования диагностических сообщений.
 * <p>
 * Контекст уточняет тип получателя; найденное объявление не исчезает из поиска из-за
 * недоступности. Отсутствующий член и запрещённый вызов одной цели в одном режиме
 * поэтому не дают двух ошибок. Разные получатели или режимы могут иметь разные ошибки.
 * <p>
 * Состояние обхода и кеши принадлежат одному вызову {@link #check}; компонент не удерживает AST.
 */
@Component
@WorkspaceScope
public class MemberAccessChecker {
  private static final int MIN_PARALLEL_SITES = 8_192;
  private static final int MIN_MULTI_RANGE_SITES = 32_768;
  private static final int MAX_RANGES = 8;

  private final CompilationContextResolver contextResolver;
  private final TypeService typeService;
  private final GlobalScopeProvider globalScopeProvider;
  private final @Nullable ExecutorService helperExecutor;
  private final @Nullable Map<URI, ServerContext> liveContexts;

  public MemberAccessChecker(CompilationContextResolver contextResolver, TypeService typeService,
                             GlobalScopeProvider globalScopeProvider) {
    this(contextResolver, typeService, globalScopeProvider, null, null);
  }

  @Autowired
  public MemberAccessChecker(CompilationContextResolver contextResolver, TypeService typeService,
                             GlobalScopeProvider globalScopeProvider,
                             @Qualifier("memberAccessHelperExecutor") @Nullable ExecutorService helperExecutor,
                             @Nullable ServerContextProvider contextProvider) {
    this.contextResolver = contextResolver;
    this.typeService = typeService;
    this.globalScopeProvider = globalScopeProvider;
    this.helperExecutor = helperExecutor;
    // Провайдер возвращает живое представление карты контекстов, а не их снимок.
    liveContexts = contextProvider != null ? contextProvider.getAllContexts() : null;
  }

  /**
   * Доказанная проблема обращения; допустимые и неразрешённые обращения проблем не создают.
   */
  public sealed interface Problem permits UnknownMember, UnavailableMember {
  }

  /**
   * Член отсутствует у известных типов получателя либо неизвестно голое имя.
   *
   * @param range         диапазон имени.
   * @param name          имя обращения.
   * @param receiverTypes типы без этого члена; пустой набор для голого имени.
   * @param context       режим, в котором установлена ошибка; пусто для проверки без известного режима.
   */
  public record UnknownMember(Range range, String name, TypeSet receiverTypes,
                              Optional<ExecutionContext> context) implements Problem {
  }

  /**
   * Известный метод или свойство, обращение к которому запрещено в данном режиме.
   *
   * @param range             диапазон имени обращения.
   * @param name              имя члена.
   * @param context           режим вызывающего кода.
   * @param kind              метод или свойство.
   * @param moduleName        имя общего модуля, если все альтернативные объявления принадлежат ему.
   * @param moduleUnavailable недоступен сам общий модуль, а не только его метод.
   */
  public record UnavailableMember(Range range, String name, ExecutionContext context, MemberKind kind,
                                  Optional<String> moduleName, boolean moduleUnavailable) implements Problem {
  }

  /**
   * Проверить обращения файла в выбранных режимах.
   * <p>
   * На одно обращение возвращается не более одной проблемы существования члена
   * и по одной проблеме доступности вызова на каждый контекст. При неизвестном контексте
   * сохраняется обычная проверка имён; доступность вызова не предполагается.
   * OneScript использует собственную достижимость препроцессора и проверку имён без режимов 1С.
   *
   * @param document        документ с доступным AST.
   * @param enabledContexts выбранные пользователем режимы; не расширяют возможности модуля.
   * @param checks          требуемые виды проверки.
   * @return неизменяемый список проблем в порядке исходного текста.
   */
  public List<Problem> check(DocumentContext document, Set<ExecutionContext> enabledContexts,
                             Set<MemberAccessCheckKind> checks) {
    var contexts = new MemberAccessContexts(document, contextResolver, typeService, globalScopeProvider);
    var collector = new MemberAccessCollector(document, enabledContexts, checks, contexts, contextResolver.supportedContexts(document));
    ParseTreeWalker.DEFAULT.walk(collector, document.getAst());
    var accesses = collector.accesses();
    var helper = helperExecutor;
    var registry = liveContexts;
    if (helper != null && registry != null && checks.equals(Set.of(MemberAccessCheckKind.AVAILABILITY))
      && accesses.size() >= MIN_PARALLEL_SITES) {
      var workspace = WorkspaceContextHolder.get();
      int cut = workspace == null || !WorkspaceContextHolder.isRegistered(workspace) ? 0 : independentSplit(accesses);
      if (workspace != null && cut != 0) {
        var owner = new ParallelCheckOwner(registry, workspace, document.getServerContext(), document.getUri(), document);
        if (accesses.size() >= MIN_MULTI_RANGE_SITES) {
          var ranges = independentRanges(accesses, MAX_RANGES);
          if (ranges.size() >= 3) {
            return checkRangesInOrder(helper, () -> checkAccesses(document, checks, contexts, accesses, null),
              ranges.size(), index -> {
                owner.requireCurrent();
                var rangeContexts = index == 0 ? contexts
                  : new MemberAccessContexts(document, contextResolver, typeService, globalScopeProvider);
                return checkAccesses(document, checks, rangeContexts, ranges.get(index), owner);
              }, owner::requireCurrent);
          }
        }
        return checkInOrder(helper,
          () -> checkAccesses(document, checks, contexts, accesses, null),
          () -> checkAccesses(document, checks, contexts, accesses.subList(0, cut), owner),
          () -> {
            owner.requireCurrent();
            var siblingContexts = new MemberAccessContexts(document, contextResolver, typeService, globalScopeProvider);
            return checkAccesses(document, checks, siblingContexts, accesses.subList(cut, accesses.size()), owner);
          },
          owner::requireCurrent);
      }
    }
    return checkAccesses(document, checks, contexts, accesses, null);
  }

  /** Проверка принадлежности документа на границе работы, без удержания workspace или документа. */
  record ParallelCheckOwner(Map<URI, ServerContext> registry, URI workspace, ServerContext server,
                            URI documentUri, DocumentContext document) {
    void requireCurrent() {
      if (!workspace.equals(WorkspaceContextHolder.get()) || registry.get(workspace) != server
        || server.getDocumentNoLock(documentUri) != document) {
        throw new CancellationException("Workspace or document replaced during parallel member access checking");
      }
    }
  }

  private List<Problem> checkAccesses(DocumentContext document, Set<MemberAccessCheckKind> checks,
                                      MemberAccessContexts contexts, List<MemberAccessSite> accesses,
                                      @Nullable ParallelCheckOwner owner) {
    if (owner != null) {
      owner.requireCurrent();
    }

    var globals = new GlobalMemberTargets(document, contextResolver, globalScopeProvider);
    var problems = new MemberAccessProblems(document, contextResolver);
    var analysis = new MemberAccessAnalysis(document, checks, contexts, contextResolver, typeService, globals, problems);
    if (owner != null) {
      for (var access : accesses) {
        if (Thread.currentThread().isInterrupted()) {
          throw new CancellationException("Parallel member access checking interrupted");
        }
        owner.requireCurrent();
        analysis.checkAccess(access);
      }
    } else {
      accesses.forEach(analysis::checkAccess);
    }
    return problems.results();
  }

  /** Выбирает ближайшую к середине границу, не разрывая цепочки и вложенные обращения. */
  static int independentSplit(List<MemberAccessSite> accesses) {
    Map<ParseTree, Integer> lastAccess = new IdentityHashMap<>();
    for (int i = 0; i < accesses.size(); i++) {
      lastAccess.put(accesses.get(i).chain(), i);
    }

    int middle = accesses.size() / 2;
    int chainEnd = 0;
    int best = 0;
    for (int i = 0; i < accesses.size() - 1; i++) {
      chainEnd = Math.max(chainEnd, lastAccess.get(accesses.get(i).chain()));
      if (i < chainEnd) {
        continue;
      }

      int boundary = i + 1;
      if (boundary >= middle) {
        return best != 0 && middle - best < boundary - middle ? best : boundary;
      }
      best = boundary;
    }
    return best;
  }

  /** Сохраняет все вхождения цепочки и вложенные обращения между ними в одном участке. */
  static List<List<MemberAccessSite>> independentRanges(List<MemberAccessSite> accesses, int limit) {
    int target = (accesses.size() + limit - 1) / limit;
    Map<ParseTree, Integer> lastAccess = new IdentityHashMap<>();
    for (int i = 0; i < accesses.size(); i++) {
      lastAccess.put(accesses.get(i).chain(), i);
    }

    var ranges = new ArrayList<List<MemberAccessSite>>(limit);
    int start = 0;
    int chainEnd = 0;
    for (int i = 0; i < accesses.size(); i++) {
      chainEnd = Math.max(chainEnd, lastAccess.get(accesses.get(i).chain()));
      if (i >= chainEnd && i + 1 - start >= target) {
        ranges.add(accesses.subList(start, i + 1));
        start = i + 1;
      }
    }
    if (start < accesses.size()) {
      ranges.add(accesses.subList(start, accesses.size()));
    }
    return ranges;
  }

  static <T> List<T> checkRangesInOrder(ExecutorService helper, Supplier<List<T>> serial, int rangeCount,
                                       IntFunction<List<T>> checkRange, Runnable beforeParallelReturn) {
    // Первый участок остаётся у вызвавшего потока с контекстами, собранными при обходе AST.
    var next = new AtomicInteger(1);
    var findings = new AtomicReferenceArray<List<T>>(rangeCount);
    Callable<Void> drain = () -> {
      for (int index = next.getAndIncrement(); index < rangeCount; index = next.getAndIncrement()) {
        findings.set(index, checkRange.apply(index));
      }
      return null;
    };

    var workers = new ArrayList<Future<Void>>(2);
    try {
      workers.add(helper.submit(drain));
    } catch (RejectedExecutionException busy) {
      return serial.get();
    }

    try {
      findings.set(0, checkRange.apply(0));
      for (int index = next.getAndIncrement(); index < rangeCount; index = next.getAndIncrement()) {
        for (var worker : workers) {
          if (worker.isDone()) {
            worker.get();
          }
        }
        // Дополнительного помощника можно подключить после завершения участка вызвавшего потока.
        if (workers.size() == 1 && next.get() < rangeCount - 1) {
          try {
            workers.add(helper.submit(drain));
          } catch (RejectedExecutionException busy) {
            // Свободные участки остаются доступны работающим исполнителям.
          }
        }
        findings.set(index, checkRange.apply(index));
      }
      for (var worker : workers) {
        worker.get();
      }

      var ordered = new ArrayList<T>();
      for (int index = 0; index < rangeCount; index++) {
        ordered.addAll(findings.get(index));
      }
      beforeParallelReturn.run();
      return List.copyOf(ordered);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Parallel member access checking interrupted", failure);
    } catch (ExecutionException failure) {
      var cause = failure.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Parallel member access checking failed", cause);
    } finally {
      for (var worker : workers) {
        if (!worker.isDone()) {
          worker.cancel(true);
        }
      }
    }
  }

  static <T> List<T> checkInOrder(ExecutorService helper, Supplier<List<T>> serial,
                                  Supplier<List<T>> prefix, Supplier<List<T>> suffix,
                                  @Nullable Runnable beforeParallelReturn) {
    Future<List<T>> future;
    try {
      future = helper.submit(suffix::get);
    } catch (RejectedExecutionException busy) {
      return serial.get();
    }

    try {
      var head = prefix.get();
      var tail = future.get();
      var findings = new ArrayList<T>(head.size() + tail.size());
      findings.addAll(head);
      findings.addAll(tail);
      if (beforeParallelReturn != null) {
        beforeParallelReturn.run();
      }
      return List.copyOf(findings);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Parallel member access checking interrupted", failure);
    } catch (ExecutionException failure) {
      var cause = failure.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Parallel member access checking failed", cause);
    } finally {
      if (!future.isDone()) {
        future.cancel(true);
      }
    }
  }

}
