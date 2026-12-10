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

import com.github._1c_syntax.bsl.languageserver.cfg.ForLoopVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ForeachLoopVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.WhileLoopVertex;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.variable.VariableKind;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.Facts;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLLexer;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Окружение писателя для текущих выходов ячеек с замыканием по входным переменным. */
record CellWriterInputs(FlowVariables variables, List<VariableSymbol> readCells) {

  /** Зависимости видимых переменных тела, вычисляемые лениво по неизменному AST и раскладке. */
  static final class BodyVariableGraph {
    private final SymbolTree tree;
    private final BSLParser.CodeBlockContext body;
    private final FlowLayout layout;
    private final Set<VariableSymbol> visible;
    private final Map<VariableSymbol, List<ParserRuleContext>> statementsByVariable;
    private final Map<ParserRuleContext, List<VariableSymbol>> statementCache = new ConcurrentHashMap<>();
    private final AtomicReferenceArray<List<VariableSymbol>> resolvedByIndex;
    private final AtomicReference<@Nullable List<VariableSymbol>> controlReads = new AtomicReference<>();

    private BodyVariableGraph(
      SymbolTree tree,
      BSLParser.CodeBlockContext body,
      FlowLayout layout,
      Set<VariableSymbol> visible,
      Map<VariableSymbol, List<ParserRuleContext>> statementsByVariable,
      int variableCount
    ) {
      this.tree = tree;
      this.body = body;
      this.layout = layout;
      this.visible = visible;
      this.statementsByVariable = statementsByVariable;
      resolvedByIndex = new AtomicReferenceArray<>(variableCount);
    }

    List<VariableSymbol> controlReads() {
      var cached = controlReads.get();
      if (cached != null) {
        return cached;
      }
      var computed = collectReferencedVariables(
        tree, body, CellWriterInputs.controlReads(body, layout), visible, statementCache);
      if (controlReads.compareAndSet(null, computed)) {
        return computed;
      }
      var current = controlReads.get();
      return current != null ? current : computed;
    }

    List<VariableSymbol> dependenciesOf(VariableSymbol variable, int index) {
      var cached = resolvedByIndex.get(index);
      if (cached != null) {
        return cached;
      }
      var statements = statementsByVariable.get(variable);
      var computed = statements == null || statements.isEmpty()
        ? List.<VariableSymbol>of()
        : collectReferencedVariables(tree, body, statements, visible, statementCache);
      return resolvedByIndex.compareAndSet(index, null, computed) ? computed : resolvedByIndex.get(index);
    }
  }

  static Facts compute(VariableFlowAnalyzer analyzer, DocumentContext document, BSLParser.CodeBlockContext body,
                       List<VariableSymbol> requested, FlowInputs inputs,
                       Map<BSLParser.CodeBlockContext, Optional<CellWriterInputs>> writerInputs) {
    var layout = analyzer.layoutOf(document, body);
    if (inputs.readModuleVariables() == null) {
      return analyzer.compute(document, body, layout, inputs);
    }
    var choice = writerInputs.computeIfAbsent(body, key -> {
      var variables = analyzer.variablesOf(document, key, layout, inputs);
      var graph = analyzer.writerGraphOf(document, key, layout, variables, inputs);
      return Optional.ofNullable(select(variables, graph, requested, inputs));
    });
    if (choice.isEmpty()) {
      return analyzer.compute(document, body, layout, inputs);
    }
    var selected = choice.orElseThrow();
    if (inputs.session().contextTracking) {
      inputs.session().contextSensitive = true;
    }
    analyzer.ensureCellsFor(document, selected.readCells(), inputs, null);
    return analyzer.computeFacts(document, body, layout, inputs, selected.variables());
  }

  static Facts computeTarget(VariableFlowAnalyzer analyzer, DocumentContext document, BSLParser.CodeBlockContext body,
                             FlowLayout layout, VariableSymbol target, FlowInputs inputs) {
    if (inputs.readModuleVariables() == null) {
      return analyzer.compute(document, body, layout, inputs);
    }
    var variables = analyzer.variablesOf(document, body, layout, inputs);
    if (!variables.indexes().containsKey(target) || variables.variables().size() <= 1) {
      return analyzer.compute(document, body, layout, inputs);
    }
    var graph = analyzer.writerGraphOf(document, body, layout, variables, inputs);
    var selected = selectTarget(variables, graph, target, inputs);
    if (selected == null) {
      return analyzer.compute(document, body, layout, inputs);
    }
    updateContextSensitivity(selected.variables().variables(), inputs);
    analyzer.ensureCellsFor(document, selected.readCells(), inputs, null);
    var flowVariables = inputs.session().cellsComputing()
      ? selected.variables().forCells(inputs.session().completedCells())
      : selected.variables();
    return analyzer.computeFacts(document, body, layout, inputs, flowVariables);
  }

  private static void updateContextSensitivity(List<VariableSymbol> variables, FlowInputs inputs) {
    if (!inputs.session().contextTracking) {
      return;
    }
    for (var variable : variables) {
      if ((variable.getKind() == VariableKind.PARAMETER && !inputs.session().contextFreeDeclarations)
        || variable.getKind() == VariableKind.MODULE
        || variable.getKind() == VariableKind.GLOBAL
        || inputs.sharedWithOtherBodies().test(variable)) {
        inputs.session().contextSensitive = true;
        return;
      }
    }
  }

  static List<VariableSymbol> readCellsForWriter(VariableFlowAnalyzer analyzer, DocumentContext document,
                                                 BSLParser.CodeBlockContext body, List<VariableSymbol> requested,
                                                 FlowInputs inputs,
                                                 Map<BSLParser.CodeBlockContext, Optional<CellWriterInputs>> writerInputs) {
    var layout = analyzer.layoutOf(document, body);
    var choice = writerInputs.computeIfAbsent(body, key -> {
      var variables = analyzer.variablesOf(document, key, layout, inputs);
      var graph = analyzer.writerGraphOf(document, key, layout, variables, inputs);
      return Optional.ofNullable(select(variables, graph, requested, inputs));
    });
    if (choice.isPresent()) {
      return choice.orElseThrow().readCells();
    }
    return analyzer.variablesOf(document, body, layout, inputs).readModuleVariables().stream()
      .filter(inputs.sharedWithOtherBodies()).toList();
  }

  private static @Nullable CellWriterInputs selectTarget(FlowVariables variables, BodyVariableGraph graph,
                                                         VariableSymbol target, FlowInputs inputs) {
    if (!variables.indexes().containsKey(target)) {
      return null;
    }
    var totalVariables = variables.variables().size();
    var selected = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var pending = new ArrayDeque<VariableSymbol>();
    selected.add(target);
    pending.add(target);
    while (!pending.isEmpty()) {
      var variable = pending.removeFirst();
      var index = variables.indexes().get(variable);
      if (index == null || selected.size() == totalVariables) {
        return null;
      }
      for (var dependency : graph.dependenciesOf(variable, index)) {
        if (selected.add(dependency)) {
          pending.addLast(dependency);
        }
      }
    }
    if (selected.size() == totalVariables) {
      return null;
    }
    var projected = variables.forVariables(selected);
    var readCells = projected.variables().stream()
      .filter(inputs.sharedWithOtherBodies())
      .filter(variable -> variable == target || variables.readModuleVariables().contains(variable))
      .toList();
    return new CellWriterInputs(projected, readCells);
  }

  static BodyVariableGraph buildGraph(SymbolTree tree, BSLParser.CodeBlockContext body, FlowLayout layout,
                                      FlowVariables variables, FlowInputs inputs) {
    var visible = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    visible.addAll(variables.visibleVariables());
    var statementsByVar = dependencies(layout, variables, inputs);
    return new BodyVariableGraph(tree, body, layout, visible, statementsByVar, variables.variables().size());
  }

  private static @Nullable CellWriterInputs select(FlowVariables variables, BodyVariableGraph graph,
                                                   List<VariableSymbol> requested, FlowInputs inputs) {
    var totalVariables = variables.variables().size();
    var selected = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var pending = new ArrayDeque<VariableSymbol>();
    for (var variable : requested) {
      if (graph.visible.contains(variable) && selected.add(variable)) {
        pending.add(variable);
      }
    }
    if (pending.isEmpty() || selected.size() == totalVariables) {
      return null;
    }

    for (var variable : graph.controlReads()) {
      if (selected.add(variable)) {
        pending.addLast(variable);
      }
    }
    while (!pending.isEmpty()) {
      var variable = pending.removeFirst();
      var index = variables.indexes().get(variable);
      if (index == null || selected.size() == totalVariables) {
        return null;
      }
      for (var dependency : graph.dependenciesOf(variable, index)) {
        if (selected.add(dependency)) {
          pending.addLast(dependency);
        }
      }
    }
    if (selected.size() == totalVariables) {
      return null;
    }

    var projected = variables.forVariables(selected);
    var readCells = projected.variables().stream()
      .filter(inputs.sharedWithOtherBodies()).filter(variables.readModuleVariables()::contains).toList();
    return new CellWriterInputs(projected, readCells);
  }

  private static Map<VariableSymbol, List<ParserRuleContext>> dependencies(FlowLayout layout,
    FlowVariables variables, FlowInputs inputs) {
    Map<VariableSymbol, List<ParserRuleContext>> result = new IdentityHashMap<>();
    variables.changesByStatement().forEach((statement, changes) ->
      changes.forEach(change -> result.computeIfAbsent(change.variable(), unused -> new ArrayList<>()).add(statement)));
    for (var vertex : layout.orderedVertices()) {
      var condition = FlowConditionNarrowing.conditionOf(vertex);
      if (condition == null) {
        continue;
      }
      for (var symbol : inputs.narrowing().variablesOf(condition)) {
        if (symbol instanceof VariableSymbol variable) {
          result.computeIfAbsent(variable, unused -> new ArrayList<>()).add(condition);
        }
      }
    }
    return result;
  }

  /** Заголовки циклов и самостоятельные вызовы читают входы при выполнении тела. */
  private static List<ParserRuleContext> controlReads(BSLParser.CodeBlockContext body, FlowLayout layout) {
    var result = new ArrayList<>(Trees.<ParserRuleContext>findAllRuleNodes(body, BSLParser.RULE_callStatement));
    for (var vertex : layout.orderedVertices()) {
      switch (vertex) {
        case ForLoopVertex loop -> result.addAll(loop.getLoopHeader().expression());
        case ForeachLoopVertex loop -> result.add(loop.getLoopHeader().expression());
        case WhileLoopVertex loop -> result.add(loop.getExpression());
        default -> {
          // Входы остальных вершин учитываются по присваиваниям, мутациям и условиям.
        }
      }
    }
    return result;
  }

  /** Учитываются переменные в операторах, включая получателей и индексы. */
  private static List<VariableSymbol> collectReferencedVariables(
    SymbolTree tree,
    BSLParser.CodeBlockContext body,
    List<ParserRuleContext> statements,
    Set<VariableSymbol> visible,
    Map<ParserRuleContext, List<VariableSymbol>> statementCache
  ) {
    var found = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var result = new ArrayList<VariableSymbol>();
    for (var statement : statements) {
      var vars = statementCache.get(statement);
      if (vars == null) {
        vars = referencedInStatement(tree, body, statement, visible);
        var existing = statementCache.putIfAbsent(statement, vars);
        if (existing != null) {
          vars = existing;
        }
      }
      for (var variable : vars) {
        if (found.add(variable)) {
          result.add(variable);
        }
      }
    }
    return List.copyOf(result);
  }

  private static List<VariableSymbol> referencedInStatement(
    SymbolTree tree,
    BSLParser.CodeBlockContext body,
    ParserRuleContext statement,
    Set<VariableSymbol> visible
  ) {
    var found = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var result = new ArrayList<VariableSymbol>();
    for (var token : Trees.findAllTokenNodes(statement, BSLLexer.IDENTIFIER)) {
      if (!FlowVariables.isVariableIdentifier(token)) {
        continue;
      }
      tree.getVariableSymbolInScope(body, token.getText())
        .filter(visible::contains)
        .filter(found::add)
        .ifPresent(result::add);
    }
    return List.copyOf(result);
  }
}
