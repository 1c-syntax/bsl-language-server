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

import com.github._1c_syntax.bsl.languageserver.cfg.CfgVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.PreprocessorFlow;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import org.antlr.v4.runtime.ParserRuleContext;
import org.jspecify.annotations.Nullable;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.Facts;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.Change;

import static com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.MAX_PASSES;

/**
 * Один расчёт по телу: держит исходные данные и разложенное тело, чтобы не таскать их
 * через все шаги.
 */
final class VariableFlowPass {

  private final VariableFlowAnalyzer analyzer;
  private final DocumentContext documentContext;
  private final FlowLayout layout;
  private final FlowLayout.VertexTraversal traversal;
  private final FlowInputs inputs;
  /** Переменные тела по их номерам в окружении. */
  private final FlowVariables bodyVariables;
  /** Номера переменных, видимых другим телам: их тип сбрасывается на вызовах. */
  private final List<Integer> shared;
  /** Достижимая часть графа во всех возможных режимах; {@code null} отключает модель контекстов 1С. */
  private final @Nullable PreprocessorFlow compiledFlow;

  private final FlowAssignmentMemo assignments = new FlowAssignmentMemo();

  /**
   * Окружение перед каждым оператором. Заполняется по ходу расчёта, а не только в конце:
   * пока идут проходы, отсюда отвечают вложенные запросы про переменные этого же тела.
   */
  private final Map<ParserRuleContext, FlowEnvironment> beforeStatement = new IdentityHashMap<>();

  /** Окружение на входе в тело: считается по первому требованию и переиспользуется. */
  @Nullable
  private FlowEnvironment entry;

  /**
   * Значения перед каждым вызовом. Вместе с выходным окружением дают значения переменных
   * по всей области видимости, в том числе локальных переменных в их объявлении.
   */
  private FlowEnvironment leaving = FlowEnvironment.EMPTY;
  private FlowEnvironment lastLeavingInput = FlowEnvironment.EMPTY;
  /** Изменившиеся после предыдущего вызова переменные; на входе в вершину учитываются все. */
  private final BitSet changedForLeaving;

  /** Посчитанное окружение на выходе вершины и вход, для которого он посчитан. */
  private final FlowEnvironment[] outputsByVertex;
  private final FlowEnvironment[] outgoingInput;

  VariableFlowPass(
    VariableFlowAnalyzer analyzer,
    DocumentContext documentContext,
    FlowLayout layout,
    FlowInputs inputs,
    @Nullable PreprocessorFlow compiledFlow,
    FlowVariables bodyVariables
  ) {
    this.analyzer = analyzer;
    this.documentContext = documentContext;
    this.layout = layout;
    traversal = layout.traversal();
    this.inputs = inputs;
    this.compiledFlow = compiledFlow;
    this.bodyVariables = bodyVariables;
    this.shared = new ArrayList<>(0);
    for (var i = 0; i < bodyVariables.variables().size(); i++) {
      if (inputs.sharedWithOtherBodies().test(bodyVariables.variables().get(i))) {
        shared.add(i);
      }
    }
    changedForLeaving = new BitSet(bodyVariables.variables().size());
    outputsByVertex = new FlowEnvironment[traversal.vertices().size()];
    outgoingInput = new FlowEnvironment[traversal.vertices().size()];
  }

  /**
   * Окружение перед каждым оператором тела и окружение на выходе из него. Считается
   * один раз: сперва окружения по вершинам до неподвижной точки, затем один проход по
   * операторам каждой вершины.
   *
   * @return окружения тела.
   */
  Facts computeFacts() {
    var byVertex = computeEntryFacts();
    for (var i = 0; i < byVertex.length; i++) {
      var vertex = traversal.vertices().get(i);
      if (compiledFlow != null && !compiledFlow.vertices().contains(vertex)) {
        continue;
      }
      // Через тот же кэш выхода: к концу поиска неподвижной точки он уже посчитан для
      // этих же входных окружений, и повторный проход по операторам не нужен — вместе с
      // ним не нужны и повторные вызовы колбэков мутаторов.
      var input = byVertex[i];
      outgoingOf(i, input == null ? FlowEnvironment.EMPTY : input);
    }
    // Окружение на входе в вершину выхода — это и есть окружение на выходе из тела:
    // в неё сходятся все пути, включая Возврат из середины. Факта у неё может не быть
    // (тело пустое либо выход недостижим) — тогда с чем вошли, с тем и вышли.
    var exitIndex = traversal.exit();
    var exit = exitIndex < 0 ? null : byVertex[exitIndex];
    if (exit == null) {
      exit = entryEnvironment();
    }
    return new Facts(bodyVariables.indexes(), beforeStatement, bodyVariables.changesByStatement(), exit.union(leaving));
  }

  /**
   * Тип переменной перед оператором по тому, что насчитано к этому моменту. Отвечает на
   * вложенный запрос из вывода типа чьего-то присваивания в этом же теле.
   *
   * @param statement оператор, перед которым нужен тип.
   * @param variable  переменная.
   * @return тип; {@code null}, если до этого оператора расчёт ещё не дошёл и ответа
   *     у него нет.
   */
  @Nullable
  TypeSet estimateAt(ParserRuleContext statement, VariableSymbol variable) {
    var index = bodyVariables.indexes().get(variable);
    if (index == null) {
      return null;
    }
    var environment = beforeStatement.get(statement);
    var type = environment == null ? null : environment.get(index);
    assignments.recordRead(statement, index, type);
    return type;
  }

  /**
   * Окружение на входе в каждую вершину. Расчёт идёт проходами по всем вершинам, пока
   * значения не перестанут меняться: так тип, приходящий по обратному ребру цикла,
   * доезжает до вершин, посещённых раньше него.
   */
  private FlowEnvironment[] computeEntryFacts() {
    var facts = new FlowEnvironment[traversal.vertices().size()];
    var entryIndex = traversal.entry();
    facts[entryIndex] = entryEnvironment();

    for (var pass = 0; pass < MAX_PASSES; pass++) {
      var changed = false;
      for (var i = 0; i < facts.length; i++) {
        var vertex = traversal.vertices().get(i);
        if (compiledFlow != null && !compiledFlow.vertices().contains(vertex)) {
          continue;
        }
        var incoming = joinOfPredecessors(i, facts);
        if (i == entryIndex) {
          incoming = incoming.union(entryEnvironment());
        }
        if (!incoming.equals(facts[i])) {
          facts[i] = incoming;
          changed = true;
        }
      }
      if (!changed) {
        break;
      }
    }
    return facts;
  }

  /**
   * Окружение на входе в тело: что известно о переменных до первого присваивания.
   * Считается один раз — источники объявленного типа тянут разбор комментариев и
   * аннотаций, а спрашивают их в каждом проходе.
   */
  private FlowEnvironment entryEnvironment() {
    if (entry == null) {
      var types = new TypeSet[bodyVariables.variables().size()];
      for (var i = 0; i < types.length; i++) {
        var type = entryFactOf(bodyVariables.variables().get(i));
        types[i] = type.equals(TypeSet.EMPTY) ? TypeSet.EMPTY : type;
      }
      entry = new FlowEnvironment(types);
    }
    return entry;
  }

  /**
   * Тип переменной на входе в это тело. У переменной, живущей в одном теле, это
   * объявленное о ней; у видимой другим телам — то, с чем из тел выходят.
   */
  private TypeSet entryFactOf(VariableSymbol variable) {
    return inputs.sharedWithOtherBodies().test(variable)
      ? analyzer.cellOf(documentContext, variable, inputs, bodyVariables.readModuleVariables().contains(variable))
      : inputs.declaredFact().apply(variable);
  }

  /**
   * Объединение окружений на выходе всех предшественников вершины. По рёбрам веток
   * условия окружение проходит суженным: на истинной ветке верно само условие, на
   * ложной — его отрицание. Этим же получается сужение охранным предложением
   * ({@code Если Х = Неопределено Тогда Возврат; КонецЕсли;}) — до кода за условием
   * доходит только ложная ветка.
   */
  private FlowEnvironment joinOfPredecessors(int vertex, FlowEnvironment[] facts) {
    var joined = FlowEnvironment.EMPTY;
    var edges = traversal.incoming()[vertex];
    var sources = traversal.predecessors()[vertex];
    for (var i = 0; i < edges.length; i++) {
      var edge = edges[i];
      if (compiledFlow != null && !compiledFlow.edges().contains(edge)) {
        continue;
      }
      var predecessor = sources[i];
      var atPredecessor = facts[predecessor];
      if (atPredecessor != null) {
        var outgoing = outgoingOf(predecessor, atPredecessor);
        var narrowed = FlowConditionNarrowing.narrow(traversal.vertices().get(predecessor), edge.getType(), outgoing,
          inputs.narrowing(), bodyVariables.variables(), bodyVariables.indexes());
        joined = joined.joinAlternatives(narrowed);
      }
    }
    return joined;
  }

  /**
   * Окружение на выходе вершины — то же, что на входе, но с применёнными операторами.
   * <p>
   * Считается один раз на каждое входное окружение, а не на каждое исходящее ребро.
   * Иначе операторы вершины проигрывались бы заново для каждого её последователя, а
   * вместе с ними — колбэки операторов-мутаторов, которые тянут разбор вызова и вывод
   * типа значения. Сравнение входа идёт по ссылке: окружения неизменяемы, и при
   * изменении на месте старого создаётся новое.
   *
   * @param vertex   номер вершины в порядке обхода.
   * @param incoming окружение на входе в неё.
   * @return окружение на выходе.
   */
  private FlowEnvironment outgoingOf(int vertex, FlowEnvironment incoming) {
    if (outgoingInput[vertex] == incoming) {
      return outputsByVertex[vertex];
    }
    var result = applyStatements(traversal.vertices().get(vertex), incoming);
    outgoingInput[vertex] = incoming;
    outputsByVertex[vertex] = result;
    return result;
  }

  /**
   * Применить к окружению все операторы вершины по порядку, попутно запоминая окружение
   * перед каждым из них: пока идут проходы, отсюда отвечают вложенные запросы.
   */
  private FlowEnvironment applyStatements(CfgVertex vertex, FlowEnvironment incoming) {
    changedForLeaving.set(0, bodyVariables.variables().size());
    var current = incoming;
    for (var statement : layout.statementsOf(vertex)) {
      beforeStatement.put(statement, current);
      current = applyStatement(statement, current);
    }
    return current;
  }

  /**
   * Изменение окружения одним оператором: присваивание задаёт тип переменной заново,
   * оператор-мутатор дополняет уже накопленный. Операторов без изменений — большинство,
   * и они окружение не трогают.
   */
  private FlowEnvironment applyStatement(ParserRuleContext statement, FlowEnvironment incoming) {
    var changes = bodyVariables.changesByStatement().get(statement);
    var current = incoming;
    if (changes != null) {
      for (var change : changes) {
        var variable = change.variable();
        var raw = change.definition()
          ? assignments.at(change, statement, beforeStatement, inputs.assigned())
          : inputs.mutations().apply(variable, change.position(), current.get(change.index()));
        var updated = FlowDecorationCap.cap(raw);
        if (updated != raw && inputs.session().cellsComputing()) {
          inputs.session().markCellsIncomplete();
        }
        var changed = current.with(change.index(), updated, bodyVariables.variables().size());
        if (changed != current) {
          changedForLeaving.set(change.index());
        }
        current = changed;
      }
    }
    return forgetSharedAfterCall(statement, changes, current);
  }

  /**
   * Запомнить значения перед вызовом и вернуть к объединению по области видимости
   * переменные, видимые другим телам, если оператор содержит вызов.
   * <p>
   * Вызванный метод мог присвоить такой переменной что угодно, поэтому дальше по коду
   * известно только объединение по области видимости — оно же входной факт. Присваивание в самом
   * операторе сильнее: оно происходит после того, как вызов вернул управление.
   * Точность здесь оператора, а не выражения: если вызов и обращение стоят в одном
   * операторе, обращение считается случившимся до вызова.
   *
   * @param statement оператор.
   * @param changes   изменения этого оператора; {@code null}, если их нет.
   * @param current   окружение после изменений оператора.
   * @return окружение с возвращёнными к объединению переменными.
   */
  private FlowEnvironment forgetSharedAfterCall(
    ParserRuleContext statement,
    @Nullable List<Change> changes,
    FlowEnvironment current
  ) {
    if (!layout.hasCall(statement)) {
      return current;
    }
    // Значения перед вызовом входят в объединение по области видимости независимо
    // от того, есть ли в этом теле общие переменные.
    var changed = changedForLeaving;
    leaving = leaving.union(current, lastLeavingInput, changed);
    lastLeavingInput = current;
    changed.clear();

    var result = current;
    for (var index : shared) {
      if (assignedBy(changes, index)) {
        continue;
      }
      var afterCall = result.with(index, entryEnvironment().get(index), bodyVariables.variables().size());
      if (afterCall != result) {
        changed.set(index);
      }
      result = afterCall;
    }
    return result;
  }

  /** Задаёт ли оператор тип переменной заново. */
  private static boolean assignedBy(@Nullable List<Change> changes, int index) {
    if (changes == null) {
      return false;
    }
    for (var change : changes) {
      if (change.index() == index && change.definition()) {
        return true;
      }
    }
    return false;
  }
}
