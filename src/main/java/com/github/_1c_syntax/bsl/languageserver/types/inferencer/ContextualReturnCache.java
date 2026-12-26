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
import com.github._1c_syntax.bsl.languageserver.types.index.InferredExpressionTypeIndex.FlowBodyKey;
import com.github._1c_syntax.bsl.languageserver.types.index.MethodReturnTypeIndexer.ConfigurationGeneration;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SourceDefinedSymbol;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Результаты функций в пределах одного запроса вывода и одной версии приближений.
 * <p>
 * Изменение ячеек либо вход/выход их уточняющего расчёта инвалидирует зависимые результаты.
 * Завершённые значения без чтения ячеек сохраняются с проверкой защиты от повторного входа.
 * Вложенные расчёты делят этот кеш; между потоками и запросами он не передаётся.
 * Частичный результат требует совпадения защиты для методов, участвовавших в расчёте,
 * включая отсечённые вызовы, и активности тел, чьи окружения были прочитаны.
 * Состояние общих ячеек и возможность чтения готовых окружений потока также совпадают.
 * Результат, отсечённый ограничением глубины, сохраняет исходный бюджет вычисления.
 */
final class ContextualReturnCache {
  final @Nullable ConfigurationGeneration returnGeneration;
  private final Map<ContextualReturnKey, TypeSet> values = new HashMap<>();
  private final Map<Site, List<Entry>> guarded = new HashMap<>();
  /** Один завершённый результат на метод и режим, если расчёт не обращался к ячейкам. */
  private @Nullable Map<ContextualReturnKey, Entry> withoutCellInputs;
  /** Найденные соответствия полным запросам, чтобы повторный запрос не перебирал совместимые записи. */
  private final Map<Guard, Result> matchedGuards = new HashMap<>();
  /** Непрозрачные ключи приближений: общий индекс не удерживает через них запрос или AST. */
  private final Map<ContextualReturnKey, List<ApproximationInput>> approximationInputs = new HashMap<>();
  /** Связь тела с объявлением постоянна в пределах запроса и не зависит от приближений ячеек. */
  private final Map<BSLParser.CodeBlockContext, Optional<MethodSymbol>> bodyMethods = new HashMap<>();
  private long revision;
  private long cellReads;
  private long unshareableReads;
  private @Nullable CellPreparationAttempts preparations;
  private @Nullable ContextualReturnCache preparationOwner;
  /** Сессии потока в пределах одного запроса: повторный вход в тот же документ и режим переиспользует ячейки. */
  private @Nullable Map<FlowSessionKey, VariableFlowAnalyzer.FlowSession> flowSessions;
  /** Самостоятельный расчёт ячеек. Его промежуточные результаты остаются внутри запроса. */
  boolean preparingCells;
  /** Изолированный корневой расчёт ячеек документа; не запускает вложенные корневые расчёты. */
  boolean computingRootCells;
  /** Стартовое доразрешение может подготовить ячейки после первого наполнения области. */
  boolean resolvingDeferredReturns;

  ContextualReturnCache() {
    this(null);
  }

  ContextualReturnCache(@Nullable ConfigurationGeneration returnGeneration) {
    this.returnGeneration = returnGeneration;
    revision = 0;
  }

  ContextualReturnCache forRefinement() {
    return forRefinement(Map.of());
  }

  ContextualReturnCache forRefinement(Map<SourceDefinedSymbol, TypeSet> refinedInProgress) {
    var result = new ContextualReturnCache(returnGeneration);
    result.preparationOwner = preparationOwner == null ? this : preparationOwner;
    result.preparingCells = preparingCells;
    result.computingRootCells = computingRootCells;
    result.resolvingDeferredReturns = resolvingDeferredReturns;
    if (flowSessions != null) {
      for (var entry : flowSessions.entrySet()) {
        var sourceSession = entry.getValue();
        if (!sourceSession.cellsComputing()) {
          continue;
        }
        var targetSession = new VariableFlowAnalyzer.FlowSession(result::invalidate, result::noteCellRead);
        targetSession.contextTracking = sourceSession.contextTracking;
        targetSession.contextFreeDeclarations = sourceSession.contextFreeDeclarations;
        targetSession.contextSensitive = sourceSession.contextSensitive;
        targetSession.contextGeneration = sourceSession.contextGeneration;
        sourceSession.copyActiveCellsTo(targetSession);
        result.registerFlowSession(entry.getKey().document, entry.getKey().context, refinedInProgress, true,
          targetSession);
      }
    }
    return result;
  }

  CellPreparationAttempts cellPreparations() {
    var owner = preparationOwner == null ? this : preparationOwner;
    if (owner.preparations == null) {
      owner.preparations = new CellPreparationAttempts();
    }
    return owner.preparations;
  }

  VariableFlowAnalyzer.@Nullable FlowSession flowSession(
    DocumentContext document,
    @Nullable ExecutionContext context,
    Map<SourceDefinedSymbol, TypeSet> inProgress,
    boolean refining
  ) {
    return flowSessions == null ? null : flowSessions.get(new FlowSessionKey(document, context, inProgress, refining));
  }

  void registerFlowSession(
    DocumentContext document,
    @Nullable ExecutionContext context,
    Map<SourceDefinedSymbol, TypeSet> inProgress,
    boolean refining,
    VariableFlowAnalyzer.FlowSession session
  ) {
    if (flowSessions == null) {
      flowSessions = new HashMap<>();
    }
    flowSessions.putIfAbsent(new FlowSessionKey(document, context, inProgress, refining), session);
  }

  Set<BSLParser.CodeBlockContext> otherActiveBodies(VariableFlowAnalyzer.FlowSession current) {
    if (flowSessions == null) {
      return Set.of();
    }
    Set<BSLParser.CodeBlockContext> active = null;
    for (var session : flowSessions.values()) {
      if (session != current && session.computing()) {
        if (active == null) {
          active = new HashSet<>();
        }
        active.addAll(session.activeBodies());
      }
    }
    return active == null ? Set.of() : Set.copyOf(active);
  }

  void copyActiveSession(
    DocumentContext document,
    @Nullable ExecutionContext context,
    VariableFlowAnalyzer.FlowSession sourceSession
  ) {
    var targetSession = new VariableFlowAnalyzer.FlowSession(this::invalidate, this::noteCellRead);
    targetSession.contextTracking = sourceSession.contextTracking;
    targetSession.contextFreeDeclarations = sourceSession.contextFreeDeclarations;
    targetSession.contextSensitive = sourceSession.contextSensitive;
    targetSession.contextGeneration = sourceSession.contextGeneration;
    sourceSession.copyActiveCellsTo(targetSession);
    registerFlowSession(document, context, Map.of(), false, targetSession);
  }

  boolean isBodyInFlow(
    DocumentContext owner,
    VariableFlowAnalyzer.@Nullable FlowSession currentSession,
    Supplier<BSLParser.@Nullable CodeBlockContext> bodySupplier
  ) {
    var currentComputing = currentSession != null && currentSession.computing();
    if (!currentComputing && !hasComputingSessionFor(owner, currentSession)) {
      return false;
    }
    var body = bodySupplier.get();
    if (body == null) {
      return false;
    }
    if (currentComputing && currentSession.computing(body)) {
      return true;
    }
    return isComputingInRegisteredSession(owner, currentSession, body);
  }

  private boolean hasComputingSessionFor(DocumentContext owner, VariableFlowAnalyzer.@Nullable FlowSession skip) {
    if (flowSessions == null) {
      return false;
    }
    for (var entry : flowSessions.entrySet()) {
      if (entry.getKey().document == owner && entry.getValue() != skip && entry.getValue().computing()) {
        return true;
      }
    }
    return false;
  }

  private boolean isComputingInRegisteredSession(
    DocumentContext owner,
    VariableFlowAnalyzer.@Nullable FlowSession skip,
    BSLParser.CodeBlockContext body
  ) {
    if (flowSessions == null) {
      return false;
    }
    for (var entry : flowSessions.entrySet()) {
      var session = entry.getValue();
      if (entry.getKey().document == owner && session != skip && session.computing(body)) {
        return true;
      }
    }
    return false;
  }

  private static final class FlowSessionKey {
    private static final int HASH_FACTOR = 31;
    private final DocumentContext document;
    private final @Nullable ExecutionContext context;
    private final Map<SourceDefinedSymbol, TypeSet> inProgress;
    private final boolean refining;

    private FlowSessionKey(DocumentContext document, @Nullable ExecutionContext context,
                           Map<SourceDefinedSymbol, TypeSet> inProgress, boolean refining) {
      this.document = document;
      this.context = context;
      this.inProgress = inProgress.isEmpty() ? Map.of() : Map.copyOf(inProgress);
      this.refining = refining;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof FlowSessionKey key && document == key.document && context == key.context
        && refining == key.refining && inProgress.equals(key.inProgress);
    }

    @Override
    public int hashCode() {
      var hash = HASH_FACTOR * System.identityHashCode(document) + Objects.hashCode(context);
      return HASH_FACTOR * (HASH_FACTOR * hash + Boolean.hashCode(refining)) + inProgress.hashCode();
    }
  }

  @Nullable TypeSet get(ContextualReturnKey key) {
    var result = values.get(key);
    if (result != null) {
      noteCellRead();
      noteUnshareableRead();
    }
    return result;
  }

  long revision() {
    return revision;
  }

  long cellReads() {
    return cellReads;
  }

  long unshareableReads() {
    return unshareableReads;
  }

  void noteCellRead() {
    // Сюда относятся и чтения готовых значений с неизвестным набором входных ячеек.
    cellReads++;
    if (preparationOwner != null) {
      preparationOwner.noteCellRead();
    }
  }

  void noteUnshareableRead() {
    // Чтения чужого AST или локального кеша без полного набора зависимостей не публикуются в общий кеш.
    unshareableReads++;
  }

  Object approximationInputs(Guard guard) {
    var entries = approximationInputs.computeIfAbsent(guard.key(), key -> new ArrayList<>());
    for (var entry : entries) {
      if (entry.guard().equals(guard)) {
        return entry.input();
      }
    }
    var input = new Object();
    entries.add(new ApproximationInput(guard, input));
    return input;
  }

  private record ApproximationInput(Guard guard, Object input) { }

  /** Результат, вычисленный через изменение зависимостей, не становится актуальным задним числом. */
  void remember(ContextualReturnKey key, TypeSet value, long startedAtRevision) {
    if (startedAtRevision == revision) {
      values.put(key, value);
    }
  }

  void invalidate() {
    revision++;
    if (!values.isEmpty()) {
      values.clear();
    }
    if (!guarded.isEmpty()) {
      guarded.clear();
    }
    if (!matchedGuards.isEmpty()) {
      matchedGuards.clear();
    }
    if (!approximationInputs.isEmpty()) {
      approximationInputs.clear();
    }
  }

  /** Защита от повторного входа и остаток глубины на входе в расчёт. */
  record Guard(ContextualReturnKey key, Set<SourceDefinedSymbol> visited,
               Set<FlowBodyKey> activeBodies, Set<MethodSymbol> activeMethods,
               Set<FlowBodyKey> otherBodies, int depth, boolean cellsComputing) {
    Guard(ContextualReturnKey key, Set<SourceDefinedSymbol> visited,
          Set<FlowBodyKey> activeBodies, int depth) {
      this(key, visited, activeBodies, Set.of(), activeBodies, depth, false);
    }
  }

  /** Частичный результат сохраняет признаки отсечения и зависимости для вызывающего расчёта. */
  record Result(TypeSet types, Set<MethodSymbol> consulted, Set<URI> dependencies, Set<MethodSymbol> cutMethods,
                Set<FlowBodyKey> flowBodiesRead,
                boolean cycleCut, boolean bodyInFlowCut, boolean depthCut,
                @Nullable Set<MethodSymbol> missingInputs, boolean incompleteCellInput) {
    Result(TypeSet types, Set<MethodSymbol> consulted, Set<URI> dependencies, Set<MethodSymbol> cutMethods,
           Set<FlowBodyKey> flowBodiesRead,
           boolean cycleCut, boolean bodyInFlowCut, boolean depthCut) {
      this(types, consulted, dependencies, cutMethods, flowBodiesRead, cycleCut, bodyInFlowCut, depthCut, Set.of(),
        false);
    }
  }

  private record Site(ContextualReturnKey key, Set<FlowBodyKey> otherBodies,
                      boolean rootFlow, boolean cellsComputing) {
    static Site of(Guard guard) {
      return new Site(guard.key(), guard.otherBodies(), guard.visited().size() <= 1, guard.cellsComputing());
    }
  }

  private record Entry(Guard guard, Result result) {
    boolean matches(Guard current) {
      return (!result.depthCut() || guard.depth() == current.depth())
        && sameVisited(current)
        && sameActiveMethods(current)
        && sameMembership(result.flowBodiesRead(), guard.activeBodies(), current.activeBodies());
    }

    private boolean sameVisited(Guard current) {
      return sameMembership(result.consulted(), guard.visited(), current.visited())
        && sameMembership(result.cutMethods(), guard.visited(), current.visited());
    }

    private boolean sameActiveMethods(Guard current) {
      return sameMembership(result.consulted(), guard.activeMethods(), current.activeMethods())
        && sameMembership(result.cutMethods(), guard.activeMethods(), current.activeMethods());
    }

    private static <T> boolean sameMembership(Set<T> queries, Set<? super T> previous, Set<? super T> current) {
      for (var query : queries) {
        if (previous.contains(query) != current.contains(query)) {
          return false;
        }
      }
      return true;
    }
  }

  Guard guard(ContextualReturnKey key, InferenceContext context) {
    Set<FlowBodyKey> activeBodyKeys = new HashSet<>();
    Set<MethodSymbol> activeMethods = new HashSet<>();
    Set<FlowBodyKey> otherBodies = new HashSet<>();
    collectActiveBodies(context.documentContext, context.flowSession, activeBodyKeys, activeMethods, otherBodies);
    if (flowSessions != null) {
      for (var entry : flowSessions.entrySet()) {
        var session = entry.getValue();
        if (session != context.flowSession && session.computing()) {
          collectActiveBodies(entry.getKey().document, session, activeBodyKeys, activeMethods, otherBodies);
        }
      }
    }
    return new Guard(key, Set.copyOf(context.visited), Set.copyOf(activeBodyKeys), Set.copyOf(activeMethods),
      Set.copyOf(otherBodies), context.depth, context.flowSession.cellsComputing());
  }

  private void collectActiveBodies(
    DocumentContext document,
    VariableFlowAnalyzer.FlowSession session,
    Set<FlowBodyKey> activeBodyKeys,
    Set<MethodSymbol> activeMethods,
    Set<FlowBodyKey> otherBodies
  ) {
    var uri = document.getUri();
    for (var body : session.activeBodies()) {
      var bodyKey = new FlowBodyKey(uri, body.getStart().getTokenIndex());
      if (!activeBodyKeys.add(bodyKey)) {
        continue;
      }
      var method = bodyMethods.computeIfAbsent(body, ignored -> methodOf(body, document));
      if (method.isPresent()) {
        activeMethods.add(method.orElseThrow());
      } else {
        otherBodies.add(bodyKey);
      }
    }
  }

  private static Optional<MethodSymbol> methodOf(BSLParser.CodeBlockContext body, DocumentContext document) {
    BSLParser.SubContext sub = Trees.getAncestorByRuleIndex(body, BSLParser.RULE_sub);
    return sub == null ? Optional.empty() : document.getSymbolTreeNoLock().getMethodSymbol(sub);
  }

  @Nullable Result get(Guard guard) {
    return get(guard, false);
  }

  @Nullable Result get(Guard guard, boolean allowIndependent) {
    var matched = matchedGuards.get(guard);
    if (matched != null) {
      noteCellRead();
      noteUnshareableRead();
      return matched;
    }
    var site = Site.of(guard);
    var entries = guarded.get(site);
    if (entries != null) {
      for (var entry : entries) {
        if (entry.matches(guard)) {
          matchedGuards.put(guard, entry.result());
          noteCellRead();
          noteUnshareableRead();
          return entry.result();
        }
      }
    }
    var independent = allowIndependent && withoutCellInputs != null ? withoutCellInputs.get(guard.key()) : null;
    if (independent != null && Site.of(independent.guard()).equals(site) && independent.matches(guard)) {
      noteUnshareableRead();
      return independent.result();
    }
    return null;
  }

  void rememberWithoutCellInputs(Guard guard, Result result) {
    if (withoutCellInputs == null) {
      withoutCellInputs = new HashMap<>();
    }
    withoutCellInputs.put(guard.key(), new Entry(guard, result));
  }

  void remember(Guard guard, Result result, long startedAtRevision) {
    if (startedAtRevision == revision) {
      guarded.computeIfAbsent(Site.of(guard), ignored -> new ArrayList<>()).add(new Entry(guard, result));
    }
  }
}
