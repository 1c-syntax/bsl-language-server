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
package com.github._1c_syntax.bsl.languageserver.types.inferencer;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SourceDefinedSymbol;
import com.github._1c_syntax.bsl.languageserver.types.AssignmentCommentCache;
import com.github._1c_syntax.bsl.languageserver.types.index.InferredExpressionTypeIndex.FlowBodyKey;
import com.github._1c_syntax.bsl.languageserver.types.index.MethodReturnTypeIndexer.ConfigurationGeneration;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.util.HashSet;

/**
 * Изменяемое состояние одного запроса вывода типов; между потоками не разделяется.
 * <p>
 * Хранит защиту от рекурсии, текущие приближения, зависимости и сессию расчёта потока.
 * При смене документа или режима создаётся вложенный контекст с собственной сессией потока;
 * карта возвращаемых типов передаётся из родительского запроса. Она не переживает запрос
 * и не заменяет общий индекс типов, объединяющий режимы.
 */
final class InferenceContext {
  private static final int ABORT_STAMP_DEPTH_FACTOR = 31;
  private static final int ABORT_STAMP_MISSING_FACTOR = 961;

  final DocumentContext documentContext;
  /** Выбранный режим; {@code null} определяет возможные режимы по модулю, методу и позиции выражения. */
  final @Nullable ExecutionContext executionContext;
  /** Общая для вложенных контекстов одного запроса карта завершённых результатов функций. */
  final ContextualReturnCache contextualReturns;
  private final RequestCaches requestCaches;
  final Set<SourceDefinedSymbol> visited;
  /**
   * Тип, накопленный к текущему моменту для символа, инференс которого ещё не
   * завершён. Self-reference (например, {@code Строка = Строка + "..."}) резолвится
   * в это частичное значение вместо {@link TypeSet#EMPTY}, что даёт one-pass
   * фикс-точку по присваиваниям вместо потери типа на guard'е циклов (#4205).
   */
  final Map<SourceDefinedSymbol, TypeSet> inProgress;
  /**
   * Расчёты по потоку, идущие прямо сейчас в рамках этого вывода. Вывод типа
   * присваивания просит типы переменных из правой части, и если они из того же тела,
   * запрос приходит посреди его же расчёта — тогда он читает строящееся окружение,
   * а не запускает расчёт тела заново.
   */
  final VariableFlowAnalyzer.FlowSession flowSession;
  /** Исходные данные потока текущего запроса; признак разрешения кеша проверяется при каждом обращении. */
  @Nullable FlowInputs flowInputs;
  /**
   * Документы, чьё содержимое участвовало в расчёте: их правка делает
   * закэшированный результат недействительным.
   */
  final Set<URI> dependencies;
  /** Методы, типы возврата которых понадобились расчёту. */
  final Set<MethodSymbol> consulted = new HashSet<>();
  /** Вызовы, отсечённые защитой от повторного входа вместо чтения результата метода. */
  final Set<MethodSymbol> cutMethods = new HashSet<>();
  /** Ключи тел, чьи текущие окружения были проверены при вычислении. */
  final Set<FlowBodyKey> flowBodiesRead = new HashSet<>();
  /** Расчёт упёрся в уже считающийся метод и оборвал цикл. */
  boolean cycleCut;
  /**
   * Расчёт упёрся в метод, тело которого уже считается не ради его значения, и оборвал
   * вход. Как и обрыв цикла, делает результат зависимым от точки входа, но уточняющего
   * прохода не требует.
   */
  boolean bodyInFlowCut;
  /** Идёт уточняющий проход по телу рекурсивной функции с её же приближением. */
  boolean refining;
  /** Отсутствие состояния означает, что расчёт пока не встретил недостающих входов. */
  private @Nullable MissingInputs missingInputs;
  /** Расчёт сорвался либо поток не разместил обращение: пустой ответ нельзя сохранять как полный. */
  boolean failed;
  /** Расчёт оборван ограничением глубины; результат зависит от оставшегося бюджета. */
  boolean depthCut;
  int depth;
  /** Запрос начат публичным выводом выражения; вложенный расчёт потока всё равно не ждёт других владельцев. */
  boolean sharedRootFlow;

  InferenceContext(DocumentContext documentContext, @Nullable ExecutionContext executionContext) {
    this(documentContext, executionContext, new CompilationContextMemo(), null);
  }

  InferenceContext(DocumentContext documentContext, @Nullable ExecutionContext executionContext,
                   CompilationContextMemo compilation) {
    this(documentContext, executionContext, compilation, null);
  }

  InferenceContext(DocumentContext documentContext, @Nullable ExecutionContext executionContext,
                   CompilationContextMemo compilation, @Nullable ConfigurationGeneration returnGeneration) {
    this(documentContext, executionContext, new ContextualReturnCache(returnGeneration),
      new RequestCaches(compilation, new AssignmentCommentCache()));
  }

  private InferenceContext(DocumentContext documentContext, @Nullable ExecutionContext executionContext,
                           ContextualReturnCache contextualReturns, RequestCaches requestCaches) {
    this(documentContext, executionContext, contextualReturns, flowSessionFor(contextualReturns), requestCaches);
    contextualReturns.registerFlowSession(documentContext, executionContext, Map.of(), false, flowSession);
  }

  private InferenceContext(DocumentContext documentContext, @Nullable ExecutionContext executionContext,
                           ContextualReturnCache contextualReturns, VariableFlowAnalyzer.FlowSession flowSession,
                           RequestCaches requestCaches) {
    this.documentContext = documentContext;
    this.executionContext = executionContext;
    this.contextualReturns = contextualReturns;
    this.requestCaches = requestCaches;
    this.flowSession = flowSession;
    this.visited = new HashSet<>();
    this.inProgress = new HashMap<>();
    this.dependencies = new HashSet<>();
  }

  CompilationContextMemo compilation() {
    return requestCaches.compilation();
  }

  AssignmentCommentCache assignmentComments() {
    return requestCaches.assignmentComments();
  }

  private record RequestCaches(CompilationContextMemo compilation, AssignmentCommentCache assignmentComments) {
  }

  private static VariableFlowAnalyzer.FlowSession flowSessionFor(ContextualReturnCache cache) {
    return new VariableFlowAnalyzer.FlowSession(cache::invalidate, cache::noteCellRead, cache::noteUnshareableRead);
  }

  /** Защита от повторного входа или лимит глубины не дали завершить вывод. */
  boolean hasCut() {
    return cycleCut || bodyInFlowCut || depthCut;
  }

  void noteDepthCut() {
    depthCut = true;
    missingInputs().depthCutCount++;
  }

  boolean hasUnenumeratedMissingData() {
    return missingInputs != null && missingInputs.methods == null;
  }

  int localTargetAbortStamp() {
    var otherMissing = hasUnenumeratedMissingData() ? -1 : missingMethodInputs().size();
    var depthCuts = missingInputs == null ? 0 : missingInputs.depthCutCount;
    return (failed ? 1 : 0) + ABORT_STAMP_DEPTH_FACTOR * depthCuts + ABORT_STAMP_MISSING_FACTOR * otherMissing;
  }

  /** Недоступны данные, а не только возвращаемое значение известной функции. */
  void noteMissingData() {
    missingInputs().methods = null;
  }

  void noteIncompleteCellInput() {
    missingInputs().incompleteCell = true;
  }

  void noteMissingMethod(MethodSymbol method) {
    var methods = missingInputs().methods;
    if (methods != null) {
      methods.add(method);
    }
  }

  void inheritMissingInputs(InferenceContext nested) {
    inheritMissingInputs(nested.missingMethodInputs(),
      nested.hasIncompleteCellInput() || nested.flowSession.cellsIncomplete());
  }

  void inheritMissingInputs(@Nullable Set<MethodSymbol> missing, boolean incompleteCell) {
    if (incompleteCell) {
      noteIncompleteCellInput();
    }
    if (missing == null) {
      noteMissingData();
      return;
    }
    if (missing.isEmpty()) {
      return;
    }
    var methods = missingInputs().methods;
    if (methods != null) {
      methods.addAll(missing);
    }
  }

  /** Снимок недостающих входов сохраняет причину неполноты при повторном чтении результата. */
  @Nullable Set<MethodSymbol> missingInputSnapshot() {
    var methods = missingMethodInputs();
    return methods == null ? null : Set.copyOf(methods);
  }

  boolean sawMissing() {
    return hasIncompleteCellInput() || hasOtherMissingInputs();
  }

  boolean hasIncompleteCellInput() {
    return missingInputs != null && missingInputs.incompleteCell;
  }

  boolean hasOtherMissingInputs() {
    var methods = missingMethodInputs();
    return methods == null || !methods.isEmpty();
  }

  private @Nullable Set<MethodSymbol> missingMethodInputs() {
    return missingInputs == null ? Set.of() : missingInputs.methods;
  }

  private MissingInputs missingInputs() {
    if (missingInputs == null) {
      missingInputs = new MissingInputs();
    }
    return missingInputs;
  }

  void noteIncompleteCells() {
    if (flowSession.cellsIncomplete()) {
      noteIncompleteCellInput();
    }
  }

  /** Только перечисленные возвращаемые значения мешают завершению; null сохраняет прочую неполноту. */
  @Nullable Set<MethodSymbol> incompleteMethodReturns() {
    if (!sawMissing() && !failed) {
      return Set.of();
    }
    var methods = missingMethodInputs();
    if (hasIncompleteCellInput() || methods == null || failed || flowSession.cellsIncomplete()) {
      return null;
    }
    if (depthCut || bodyInFlowCut || methods.isEmpty()) {
      return null;
    }
    return Set.copyOf(methods);
  }

  private static final class MissingInputs {
    /** Недостающие возвраты. {@code null} также допускает другую причину неполноты. */
    private @Nullable Set<MethodSymbol> methods;
    private boolean incompleteCell;
    private int depthCutCount;

    private MissingInputs() {
      methods = new HashSet<>();
    }
  }

  /** Запрос без выбора одного режима объединяет результаты доступных контекстов. */
  static InferenceContext neutral(DocumentContext documentContext) {
    return new InferenceContext(documentContext, null);
  }

  /** Новый расчёт приближения с общими метаданными, но без прежних значений типов и потока. */
  InferenceContext forRefinement() {
    var result = new InferenceContext(documentContext, null, contextualReturns.forRefinement(), requestCaches);
    flowSession.copyActiveCellsTo(result.flowSession);
    return result;
  }

  /** Новый уточняющий расчёт рекурсивного метода с переносом активных вычислений ячеек всех режимов. */
  InferenceContext forRefinement(MethodSymbol method, TypeSet approximation) {
    Map<SourceDefinedSymbol, TypeSet> nextInProgress = new HashMap<>(inProgress);
    nextInProgress.put(method, approximation);
    var nextReturns = contextualReturns.forRefinement(nextInProgress);
    var session = nextReturns.flowSession(documentContext, null, nextInProgress, true);
    if (session == null) {
      session = flowSessionFor(nextReturns);
      flowSession.copyActiveCellsTo(session);
      nextReturns.registerFlowSession(documentContext, null, nextInProgress, true, session);
    }
    var result = new InferenceContext(documentContext, null, nextReturns, session, requestCaches);
    result.depth = depth + 1;
    result.refining = true;
    result.visited.addAll(visited);
    result.visited.add(method);
    result.inProgress.putAll(nextInProgress);
    return result;
  }

  /** Состояние одного вложенного расчёта; признаки его неполноты не наследуются от соседних вызовов. */
  InferenceContext nested(DocumentContext owner, @Nullable ExecutionContext target) {
    var session = nestedFlowSession(owner, target);
    var result = new InferenceContext(owner, target, contextualReturns, session, requestCaches);
    result.visited.addAll(visited);
    result.inProgress.putAll(inProgress);
    result.depth = depth;
    result.refining = refining;
    result.sharedRootFlow = sharedRootFlow;
    return result;
  }

  private VariableFlowAnalyzer.FlowSession nestedFlowSession(DocumentContext owner,
                                                             @Nullable ExecutionContext target) {
    if (owner == documentContext && target == executionContext) {
      return flowSession;
    }
    var existing = contextualReturns.flowSession(owner, target, inProgress, refining);
    if (existing != null) {
      return existing;
    }
    var created = flowSessionFor(contextualReturns);
    contextualReturns.registerFlowSession(owner, target, inProgress, refining, created);
    created.contextTracking = flowSession.contextTracking;
    created.contextFreeDeclarations = flowSession.contextFreeDeclarations;
    created.contextSensitive = flowSession.contextSensitive;
    created.contextGeneration = flowSession.contextGeneration;
    return created;
  }
}
