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
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Окружение писателя для текущих выходов ячеек с замыканием по входным переменным. */
record CellWriterInputs(FlowVariables variables, List<VariableSymbol> readCells) {

  static Facts compute(VariableFlowAnalyzer analyzer, DocumentContext document, BSLParser.CodeBlockContext body,
                       List<VariableSymbol> requested, FlowInputs inputs,
                       Map<BSLParser.CodeBlockContext, Optional<CellWriterInputs>> writerInputs) {
    var layout = analyzer.layoutOf(document, body);
    if (inputs.readModuleVariables() == null) {
      return analyzer.compute(document, body, layout, inputs);
    }
    var choice = writerInputs.computeIfAbsent(body, (BSLParser.CodeBlockContext key) -> {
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
    var choice = writerInputs.computeIfAbsent(body, (BSLParser.CodeBlockContext key) -> {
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
    var selected = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var pending = new ArrayDeque<VariableSymbol>();
    selected.add(target);
    pending.add(target);
    if (!expandDependencies(variables, graph, selected, pending)) {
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
    return new BodyVariableGraph(tree, body, layout, variables, inputs);
  }

  private static @Nullable CellWriterInputs select(FlowVariables variables, BodyVariableGraph graph,
                                                   List<VariableSymbol> requested, FlowInputs inputs) {
    var selected = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var pending = new ArrayDeque<VariableSymbol>();
    for (var variable : requested) {
      if (graph.containsVisible(variable) && selected.add(variable)) {
        pending.add(variable);
      }
    }
    if (pending.isEmpty()) {
      return null;
    }
    for (var variable : graph.controlReads()) {
      if (selected.add(variable)) {
        pending.addLast(variable);
      }
    }
    if (!expandDependencies(variables, graph, selected, pending)) {
      return null;
    }
    var projected = variables.forVariables(selected);
    var readCells = projected.variables().stream()
      .filter(inputs.sharedWithOtherBodies()).filter(variables.readModuleVariables()::contains).toList();
    return new CellWriterInputs(projected, readCells);
  }

  private static boolean expandDependencies(
    FlowVariables variables,
    BodyVariableGraph graph,
    Set<VariableSymbol> selected,
    Deque<VariableSymbol> pending
  ) {
    var totalVariables = variables.variables().size();
    while (!pending.isEmpty()) {
      var variable = pending.removeFirst();
      var index = variables.indexes().get(variable);
      if (index == null || selected.size() == totalVariables) {
        return false;
      }
      for (var dependency : graph.dependenciesOf(variable, index)) {
        if (selected.add(dependency)) {
          pending.addLast(dependency);
        }
      }
    }
    return selected.size() < totalVariables;
  }

  static Map<VariableSymbol, List<ParserRuleContext>> dependencies(FlowLayout layout,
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
  static List<ParserRuleContext> controlReads(BSLParser.CodeBlockContext body, FlowLayout layout) {
    var result = new ArrayList<>(Trees.<ParserRuleContext>findAllRuleNodes(body, BSLParser.RULE_callStatement));
    for (var vertex : layout.orderedVertices()) {
      switch (vertex) {
        case ForLoopVertex loop -> result.addAll(loop.getLoopHeader().expression());
        case ForeachLoopVertex loop -> addIfPresent(result, loop.getLoopHeader().expression());
        case WhileLoopVertex loop -> addIfPresent(result, loop.getExpression());
        default -> {
          // Входы остальных вершин учитываются по присваиваниям, мутациям и условиям.
        }
      }
    }
    return result;
  }

  private static void addIfPresent(List<ParserRuleContext> target, @Nullable ParserRuleContext node) {
    if (node != null) {
      target.add(node);
    }
  }
}
