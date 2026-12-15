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

import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLLexer;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Зависимости видимых переменных тела, вычисляемые лениво по неизменному AST и раскладке. */
final class BodyVariableGraph {
  private final SymbolTree tree;
  private final BSLParser.CodeBlockContext body;
  private final FlowLayout layout;
  private final Set<VariableSymbol> visible;
  private final Map<VariableSymbol, List<ParserRuleContext>> statementsByVariable;
  private final Map<ParserRuleContext, List<VariableSymbol>> statementCache = new ConcurrentHashMap<>();
  private final AtomicReferenceArray<List<VariableSymbol>> resolvedByIndex;
  private final AtomicReference<@Nullable List<VariableSymbol>> controlReads = new AtomicReference<>();

  BodyVariableGraph(
    SymbolTree tree,
    BSLParser.CodeBlockContext body,
    FlowLayout layout,
    FlowVariables variables,
    Map<VariableSymbol, List<ParserRuleContext>> statementsByVariable
  ) {
    this.tree = tree;
    this.body = body;
    this.layout = layout;
    var visibleSet = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    visibleSet.addAll(variables.visibleVariables());
    this.visible = visibleSet;
    this.statementsByVariable = statementsByVariable;
    resolvedByIndex = new AtomicReferenceArray<>(variables.variables().size());
  }

  boolean containsVisible(VariableSymbol variable) {
    return visible.contains(variable);
  }

  List<VariableSymbol> controlReads() {
    var cached = controlReads.get();
    if (cached != null) {
      return cached;
    }
    var computed = collectReferencedVariables(CellWriterInputs.controlReads(body, layout));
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
      : collectReferencedVariables(statements);
    return resolvedByIndex.compareAndSet(index, null, computed) ? computed : resolvedByIndex.get(index);
  }

  /** Учитываются переменные в операторах, включая получателей и индексы. */
  private List<VariableSymbol> collectReferencedVariables(List<ParserRuleContext> statements) {
    var found = Collections.newSetFromMap(new IdentityHashMap<VariableSymbol, Boolean>());
    var result = new ArrayList<VariableSymbol>();
    for (var statement : statements) {
      for (var variable : variablesInStatement(statement)) {
        if (found.add(variable)) {
          result.add(variable);
        }
      }
    }
    return List.copyOf(result);
  }

  private List<VariableSymbol> variablesInStatement(ParserRuleContext statement) {
    var vars = statementCache.get(statement);
    if (vars != null) {
      return vars;
    }
    vars = referencedInStatement(statement);
    var existing = statementCache.putIfAbsent(statement, vars);
    return existing != null ? existing : vars;
  }

  private List<VariableSymbol> referencedInStatement(ParserRuleContext statement) {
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
