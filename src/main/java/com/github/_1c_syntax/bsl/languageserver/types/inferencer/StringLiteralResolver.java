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

import com.github._1c_syntax.bsl.languageserver.cfg.CfgBuildOptions;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgEdgeType;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraph;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraphIndex;
import com.github._1c_syntax.bsl.languageserver.cfg.PreprocessorFlow;
import com.github._1c_syntax.bsl.languageserver.cfg.TryExceptVertex;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.variable.VariableKind;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver;
import com.github._1c_syntax.bsl.languageserver.utils.MultilingualStringAnalyser;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import lombok.RequiredArgsConstructor;
import org.antlr.v4.runtime.ParserRuleContext;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Строковый литерал, одинаковый на всех достижимых путях к чтению. */
@Component
@RequiredArgsConstructor
public final class StringLiteralResolver {
  private final ControlFlowGraphIndex graphs;
  private final VariableFlowAnalyzer variables;
  private final CompilationContextResolver contexts;

  /** Возвращает исходный текст литерала с кавычками или {@code null}, если он неизвестен. */
  public @Nullable String resolve(DocumentContext document, BSLParser.@Nullable ExpressionContext expression) {
    var member = singleMember(expression);
    if (member == null || member.complexIdentifier() == null) {
      return literal(member);
    }
    var read = member.complexIdentifier();
    var body = FlowLayout.enclosingBody(read);
    if (read.IDENTIFIER() == null || body == null) {
      return null;
    }
    var layout = variables.layoutOf(document, body);
    var statement = layout.enclosingStatement(read);
    var vertex = statement == null ? null : layout.vertexOf(statement);
    if (statement == null || vertex == null) {
      return null;
    }
    var indexed = graphs.indexedGraphOf(document, body, CfgBuildOptions.defaults());
    var active = contexts.narrowedContextsAt(document, body, Ranges.create(read).getStart())
      .or(() -> contexts.possibleContexts(document, body)).orElseThrow();
    // Нельзя соединять рёбра разных режимов. Без директив у всех режимов одна общая проекция.
    var flows = Collections.newSetFromMap(new IdentityHashMap<PreprocessorFlow, Boolean>());
    for (var context : active) {
      var flow = indexed.compiledFlow(Set.of(context));
      if (flow.vertices().contains(vertex)) {
        flows.add(flow);
      }
    }
    if (flows.isEmpty()) {
      return null;
    }

    var statements = layout.statementsOf(vertex);
    var before = statements.indexOf(statement);
    var position = read.getStart().getTokenIndex();
    if (!read.modifier().isEmpty()) {
      return propertyLiteral(read, statements, before, position);
    }
    var symbols = document.getSymbolTree();
    var name = localName(symbols, member);
    var search = new Search(indexed.graph(), layout, symbols);
    if (name == null || search.passedByReference(statement, name, position)) {
      return null;
    }
    return search.find(new Read(vertex, before, name), flows);
  }

  // У свойства учитываем только непосредственную запись в то же поле в этом базовом блоке.
  private static @Nullable String propertyLiteral(BSLParser.ComplexIdentifierContext read,
                                                  List<ParserRuleContext> statements, int before, int position) {
    if (read.modifier().size() == 1 && read.modifier(0).accessProperty() != null && before > 0
      && statements.get(before - 1) instanceof BSLParser.AssignmentContext assignment
      && assignment.lValue().getText().equalsIgnoreCase(read.getText())
      && Trees.<BSLParser.DoCallContext>findAllRuleNodes(statements.get(before), BSLParser.RULE_doCall)
        .stream().noneMatch(call -> call.getStop().getTokenIndex() < position)) {
      return literal(singleMember(assignment.expression()));
    }
    return null;
  }

  // Первое чтение видит лишь префикс блока. По обратному ребру нужен уже весь блок.
  private record Read(CfgVertex vertex, int before, String name) { }

  @RequiredArgsConstructor
  private static final class Search {
    private final ControlFlowGraph graph;
    private final FlowLayout layout;
    private final SymbolTree symbols;
    private final ArrayDeque<Read> pending = new ArrayDeque<>();
    private @Nullable String result;

    private @Nullable String find(Read first, Set<PreprocessorFlow> flows) {
      for (var flow : flows) {
        if (!matches(first, flow)) {
          return null;
        }
      }
      return result;
    }

    private boolean matches(Read first, PreprocessorFlow flow) {
      var seen = new HashSet<Read>();
      pending.add(first);
      while (!pending.isEmpty()) {
        var read = pending.removeFirst();
        if (seen.add(read) && !trace(read, flow)) {
          return false;
        }
      }
      return true;
    }

    private boolean trace(Read read, PreprocessorFlow flow) {
      var statements = layout.statementsOf(read.vertex());
      for (int i = read.before() - 1; i >= 0; i--) {
        var statement = statements.get(i);
        if (statement instanceof BSLParser.AssignmentContext assignment
          && assignment.lValue().getText().equalsIgnoreCase(read.name())) {
          return acceptSource(read.vertex(), i, singleMember(assignment.expression()));
        }
        if (invalidates(statement, read.name())) {
          return false;
        }
      }
      return addPredecessors(read, flow);
    }

    private boolean acceptSource(CfgVertex vertex, int index, BSLParser.@Nullable MemberContext source) {
      var value = literal(source);
      if (value != null) {
        if (result != null && !result.equals(value)) {
          return false;
        }
        result = value;
        return true;
      }
      var copy = localName(symbols, source);
      if (copy == null) {
        return false;
      }
      pending.add(new Read(vertex, index, copy));
      return true;
    }

    private boolean addPredecessors(Read read, PreprocessorFlow flow) {
      if (read.vertex() == graph.getEntryPoint()) {
        return false;
      }
      for (var edge : graph.incomingEdgesOf(read.vertex())) {
        if (!flow.edges().contains(edge)) {
          continue;
        }
        var source = graph.getEdgeSource(edge);
        // Переход в обработчик возможен после любой записи внутри попытки.
        if (source instanceof TryExceptVertex && edge.getType() == CfgEdgeType.FALSE_BRANCH) {
          return false;
        }
        pending.add(new Read(source, layout.statementsOf(source).size(), read.name()));
      }
      return true;
    }

    private boolean invalidates(ParserRuleContext statement, String name) {
      return switch (statement) {
        case BSLParser.ExecuteStatementContext ignored -> true;
        case BSLParser.ForStatementContext loop -> name.equalsIgnoreCase(loop.IDENTIFIER().getText())
          || loop.expression().stream().anyMatch(expression -> passedByReference(expression, name, Integer.MAX_VALUE));
        case BSLParser.ForEachStatementContext loop -> name.equalsIgnoreCase(loop.IDENTIFIER().getText())
          || passedByReference(loop.expression(), name, Integer.MAX_VALUE);
        default -> passedByReference(statement, name, Integer.MAX_VALUE);
      };
    }

    private boolean passedByReference(ParserRuleContext statement, String name, int before) {
      for (var args : Trees.<BSLParser.CallParamListContext>findAllRuleNodes(statement, BSLParser.RULE_callParamList)) {
        if (args.getStop().getTokenIndex() >= before) {
          continue;
        }
        if (args.getParent() instanceof BSLParser.DoCallContext invocation
          && invocation.getParent() instanceof BSLParser.GlobalMethodCallContext call
          && onlyReadsArguments(call)) {
          continue;
        }
        if (args.callParam().stream().anyMatch(arg -> arg.getStart() == arg.getStop()
          && name.equalsIgnoreCase(arg.getStart().getText()))) {
          return true;
        }
      }
      return false;
    }

    private boolean onlyReadsArguments(BSLParser.GlobalMethodCallContext call) {
      var name = call.methodName().getText();
      return (MultilingualStringAnalyser.isStrTemplateCall(call) || MultilingualStringAnalyser.isNStrCall(call)
        || name.equalsIgnoreCase("Сообщить") || name.equalsIgnoreCase("Message"))
        && symbols.getMethodSymbol(name).isEmpty();
    }
  }

  private static @Nullable String localName(SymbolTree symbols, BSLParser.@Nullable MemberContext member) {
    var id = member == null ? null : member.complexIdentifier();
    if (id == null || id.IDENTIFIER() == null || !id.modifier().isEmpty()) {
      return null;
    }
    return symbols.getVariableSymbolInScope(id, id.IDENTIFIER().getText())
      .filter(variable -> variable.getKind() == VariableKind.DYNAMIC || variable.getKind() == VariableKind.LOCAL)
      .map(VariableSymbol::getName).orElse(null);
  }

  private static BSLParser.@Nullable MemberContext singleMember(BSLParser.@Nullable ExpressionContext expression) {
    var member = expression == null || expression.getChildCount() != 1 ? null : expression.member(0);
    return member != null && member.getChildCount() == 1 ? member : null;
  }

  private static @Nullable String literal(BSLParser.@Nullable MemberContext member) {
    var value = member == null ? null : member.constValue();
    return value == null || value.string() == null ? null : value.string().getText();
  }
}
