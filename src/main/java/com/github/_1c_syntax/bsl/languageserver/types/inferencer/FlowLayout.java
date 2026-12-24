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

import com.github._1c_syntax.bsl.languageserver.cfg.BasicBlockVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgEdge;
import com.github._1c_syntax.bsl.languageserver.cfg.ConditionalVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraph;
import com.github._1c_syntax.bsl.languageserver.cfg.ForLoopVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ForeachLoopVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.WhileLoopVertex;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.utils.Lazy;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.eclipse.lsp4j.Position;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collections;
import java.util.Iterator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Разложенное по позициям тело метода: операторы графа с их границами и вершинами,
 * плюс порядок обхода вершин.
 * <p>
 * Считается один раз на тело и переиспользуется всеми запросами по всем переменным.
 * Границы операторов хранятся числами, а не объектами диапазонов: поиск оператора по
 * позиции идёт на каждый запрос типа, и создание диапазона на каждый оператор
 * обходилось дороже самого поиска.
 */
final class FlowLayout {

  private static final int MIN_BRANCH_EDGES = 2;
  private static final CfgEdge[] NO_PREDECESSORS = new CfgEdge[0];
  private static final int[] NO_PREDECESSOR_INDEXES = new int[0];

  /**
   * Оператор с границами и вершиной, которой он принадлежит.
   */
  private record Slot(
    ParserRuleContext statement,
    int startLine,
    int startChar,
    int endLine,
    int endChar,
    CfgVertex vertex
  ) {

    /** Лежит ли позиция внутри границ оператора. */
    boolean covers(Position position) {
      var line = position.getLine();
      if (line < startLine || line > endLine) {
        return false;
      }
      if (line == startLine && position.getCharacter() < startChar) {
        return false;
      }
      return line != endLine || position.getCharacter() <= endChar;
    }

    /** Начинается ли оператор не позже позиции. */
    boolean startsNotAfter(Position position) {
      return startLine < position.getLine()
        || startLine == position.getLine() && startChar <= position.getCharacter();
    }
  }

  private final ControlFlowGraph graph;
  private final List<Slot> slots;
  private final Map<ParserRuleContext, Slot> byStatement;
  private final List<CfgVertex> orderedVertices;
  private final int bodyStartLine;
  private final int bodyEndLine;

  /** Операторы с вызовами: считаются по первому требованию, см. {@link #hasCall}. */
  private final Lazy<Set<ParserRuleContext>> callStatements = new Lazy<>(this::findCallStatements);
  private final Lazy<VertexTraversal> traversal = new Lazy<>(this::indexVertices);

  /** Номера вершин и предшественников в порядке штатного обхода. */
  record VertexTraversal(List<CfgVertex> vertices, CfgEdge[][] incoming, int[][] predecessors, int entry, int exit) {
    VertexTraversal {
      vertices = List.copyOf(vertices);
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof VertexTraversal that && entry == that.entry && exit == that.exit
        && vertices.equals(that.vertices) && Arrays.deepEquals(incoming, that.incoming)
        && Arrays.deepEquals(predecessors, that.predecessors);
    }

    @Override
    public int hashCode() {
      return Objects.hash(vertices, Arrays.deepHashCode(incoming), Arrays.deepHashCode(predecessors), entry, exit);
    }

    @Override
    public String toString() {
      return "VertexTraversal[vertices=" + vertices + ", incoming=" + Arrays.deepToString(incoming)
        + ", predecessors=" + Arrays.deepToString(predecessors) + ", entry=" + entry + ", exit=" + exit + "]";
    }
  }

  private FlowLayout(
    ControlFlowGraph graph,
    List<Slot> slots,
    Map<ParserRuleContext, Slot> byStatement,
    List<CfgVertex> orderedVertices,
    int bodyStartLine,
    int bodyEndLine
  ) {
    this.graph = graph;
    this.slots = slots;
    this.byStatement = byStatement;
    this.orderedVertices = orderedVertices;
    this.bodyStartLine = bodyStartLine;
    this.bodyEndLine = bodyEndLine;
  }

  /**
   * Разложить тело по графу его потока управления.
   *
   * @param graph граф тела.
   * @param body  блок кода тела.
   * @return раскладка.
   */
  static FlowLayout of(ControlFlowGraph graph, BSLParser.CodeBlockContext body) {
    var slots = new ArrayList<Slot>();
    Map<ParserRuleContext, Slot> byStatement = new IdentityHashMap<>();
    for (var vertex : graph.vertexSet()) {
      switch (vertex) {
        case BasicBlockVertex block -> {
          for (var statement : block.statements()) {
            addSlot(slots, byStatement, statement, statement.getStop(), vertex);
          }
        }
        // Связывание «Для Каждого Х Из Коллекция» — тоже присваивание, но отдельным
        // оператором в граф оно не попадает. Берём заголовок цикла, ограничивая его
        // выражением коллекции: тело лежит дальше и должно остаться за отдельными
        // операторами, иначе участки текста перестанут быть непересекающимися.
        case ForeachLoopVertex loop ->
          addSlot(slots, byStatement, loop.getLoopHeader(), forEachLoopHeaderStop(loop.getLoopHeader()), vertex);
        // «Для Сч = 1 По Граница» — присваивание счётчика, тоже без отдельного оператора.
        case ForLoopVertex loop ->
          addSlot(slots, byStatement, loop.getLoopHeader(), forLoopHeaderStop(loop.getLoopHeader()), vertex);
        // Само условие «Если …» отдельным оператором в граф не попадает, а обращения к
        // переменным в нём — самое частое место, где спрашивают тип. Регистрируем выражение
        // условия: типы в нём — те, что пришли на вход вершины, ещё не суженные этим же
        // условием (сужение применяется к рёбрам ветвления, то есть дальше).
        case ConditionalVertex conditional ->
          addConditionSlot(slots, byStatement, conditional.getExpression(), vertex);
        // Условие «Пока …» — то же самое.
        case WhileLoopVertex loop ->
          addConditionSlot(slots, byStatement, loop.getExpression(), vertex);
        case null, default -> {
          // прочие вершины операторов не содержат
        }
      }
    }
    // Операторы графа занимают непересекающиеся участки текста (составные операторы в
    // вершины не кладутся — только листовые), поэтому отсортированный список даёт
    // двоичный поиск по позиции вместо перебора всего тела.
    slots.sort(Comparator.comparingInt(Slot::startLine).thenComparingInt(Slot::startChar));
    var bodyStart = body.getStart();
    // Последнего токена может не быть у недоразобранного блока — тогда границей служит первый.
    var bodyStop = Objects.requireNonNullElse(body.getStop(), bodyStart);
    return new FlowLayout(
      graph,
      List.copyOf(slots),
      byStatement,
      orderVertices(graph),
      bodyStart.getLine() - 1,
      bodyStop.getLine() - 1
    );
  }

  VertexTraversal traversal() {
    return traversal.getOrCompute();
  }

  private VertexTraversal indexVertices() {
    var count = orderedVertices.size();
    Map<CfgVertex, Integer> indexes = new IdentityHashMap<>(count);
    for (var i = 0; i < count; i++) {
      indexes.put(orderedVertices.get(i), i);
    }

    var edgesByVertex = new CfgEdge[count][];
    var predecessors = new int[count][];
    for (var i = 0; i < count; i++) {
      var incomingEdges = graph.incomingEdgesOf(orderedVertices.get(i));
      var edges = incomingEdges.isEmpty() ? NO_PREDECESSORS : incomingEdges.toArray(CfgEdge[]::new);
      var sources = edges.length == 0 ? NO_PREDECESSOR_INDEXES : new int[edges.length];
      for (var edge = 0; edge < edges.length; edge++) {
        sources[edge] = indexes.get(graph.getEdgeSource(edges[edge]));
      }
      edgesByVertex[i] = edges;
      predecessors[i] = sources;
    }
    return new VertexTraversal(orderedVertices, edgesByVertex, predecessors,
      indexes.get(graph.getEntryPoint()), indexes.getOrDefault(graph.getExitPoint(), -1));
  }
  /**
   * Конец заголовка цикла обхода: выражение коллекции, дальше начинается тело.
   * На недописанном заголовке выражения может не быть — тогда берётся последний
   * реальный токен заголовка до тела, чтобы слот не перекрыл операторы тела.
   *
   * @param header заголовок цикла обхода.
   * @return последний токен заголовка.
   */
  private static @Nullable Token forEachLoopHeaderStop(BSLParser.ForEachStatementContext header) {
    var collection = header.expression();
    if (collection != null && collection.getStop() != null) {
      return collection.getStop();
    }
    for (var node : new TerminalNode[]{
      header.DO_KEYWORD(), header.IN_KEYWORD(), header.IDENTIFIER(), header.EACH_KEYWORD()
    }) {
      if (node != null && !(node instanceof ErrorNode)) {
        return node.getSymbol();
      }
    }
    return header.codeBlock() == null ? header.getStop() : header.getStart();
  }

  private static void addConditionSlot(
    List<Slot> slots,
    Map<ParserRuleContext, Slot> byStatement,
    BSLParser.@Nullable ExpressionContext expression,
    CfgVertex vertex
  ) {
    if (expression != null) {
      addSlot(slots, byStatement, expression, expression.getStop(), vertex);
    }
  }

  /**
   * Конец заголовка счётного цикла: выражение верхней границы, дальше начинается тело.
   * Без «Каждого» разбор относит заголовок к счётному циклу и без границ (= … По …) —
   * тогда концом служит сам заголовок.
   *
   * @param header заголовок счётного цикла.
   * @return последний токен заголовка.
   */
  private static @Nullable Token forLoopHeaderStop(BSLParser.ForStatementContext header) {
    var bounds = header.expression();
    return bounds.isEmpty() ? header.getStop() : bounds.getLast().getStop();
  }

  /**
   * Добавить оператор в раскладку.
   *
   * @param slots       накапливаемый список.
   * @param byStatement карта «оператор → слот».
   * @param statement   узел оператора.
   * @param stopToken   последний токен, входящий в границы; {@code null} — начало оператора.
   * @param vertex      вершина, которой принадлежит оператор.
   */
  private static void addSlot(
    List<Slot> slots,
    Map<ParserRuleContext, Slot> byStatement,
    ParserRuleContext statement,
    @Nullable Token stopToken,
    CfgVertex vertex
  ) {
    var start = statement.getStart();
    var stop = stopToken != null && !isBefore(stopToken, start) ? stopToken : start;
    var slot = new Slot(
      statement,
      start.getLine() - 1,
      start.getCharPositionInLine(),
      stop.getLine() - 1,
      stop.getCharPositionInLine() + stop.getText().length(),
      vertex
    );
    slots.add(slot);
    byStatement.put(statement, slot);
  }

  private static boolean isBefore(Token candidate, Token reference) {
    return candidate.getLine() < reference.getLine()
      || (candidate.getLine() == reference.getLine()
        && candidate.getCharPositionInLine() < reference.getCharPositionInLine());
  }

  /** Один незавершённый шаг обхода; стек Java при обходе длинных графов не растёт. */
  private record TraversalFrame(CfgVertex vertex, Iterator<CfgEdge> edges) { }

  /**
   * Вершины в обратном порядке завершения обхода в глубину. В ациклической части графа
   * предшественники стоят перед преемниками, в том числе при разной длине веток.
   * Недостижимые из входа вершины сохраняют порядок графа и добавляются в конец.
   */
  private static List<CfgVertex> orderVertices(ControlFlowGraph graph) {
    var ordered = new ArrayList<CfgVertex>(graph.vertexSet().size());
    var visited = new HashSet<CfgVertex>();
    var pending = new ArrayDeque<TraversalFrame>();
    var entry = graph.getEntryPoint();
    visited.add(entry);
    pending.push(new TraversalFrame(entry, reverseEdges(graph, entry)));
    while (!pending.isEmpty()) {
      var frame = pending.peek();
      if (frame.edges().hasNext()) {
        var target = graph.getEdgeTarget(frame.edges().next());
        if (visited.add(target)) {
          pending.push(new TraversalFrame(target, reverseEdges(graph, target)));
        }
      } else {
        ordered.add(pending.pop().vertex());
      }
    }
    Collections.reverse(ordered);
    for (var vertex : graph.vertexSet()) {
      if (visited.add(vertex)) {
        ordered.add(vertex);
      }
    }
    return List.copyOf(ordered);
  }

  /** Обратный просмотр рёбер сохраняет порядок веток после разворота списка вершин. */
  private static Iterator<CfgEdge> reverseEdges(ControlFlowGraph graph, CfgVertex vertex) {
    var edges = graph.outgoingEdgesOf(vertex);
    return edges.size() < MIN_BRANCH_EDGES ? edges.iterator() : List.copyOf(edges).reversed().iterator();
  }

  /** Вершины в порядке расчёта потока. */
  List<CfgVertex> orderedVertices() {
    return orderedVertices;
  }

  /**
   * Операторы вершины по порядку следования в коде. У вершины цикла обхода это заголовок
   * со связыванием переменной: для расчёта он такое же присваивание, как остальные.
   */
  List<ParserRuleContext> statementsOf(CfgVertex vertex) {
    if (vertex instanceof BasicBlockVertex block) {
      return block.statements();
    }
    if (vertex instanceof ForeachLoopVertex loop) {
      return List.of(loop.getLoopHeader());
    }
    if (vertex instanceof ForLoopVertex loop) {
      return List.of(loop.getLoopHeader());
    }
    // Условие типов не меняет, но окружение перед ним запоминается — оттуда отвечают на
    // запрос про переменную, стоящую в самом условии.
    var condition = FlowConditionNarrowing.conditionOf(vertex);
    return condition == null ? List.of() : List.of(condition);
  }

  /** Вершина, которой принадлежит оператор; {@code null}, если оператора в графе нет. */
  @Nullable
  CfgVertex vertexOf(ParserRuleContext statement) {
    var slot = byStatement.get(statement);
    return slot == null ? null : slot.vertex();
  }

  /** Есть ли оператор в графе. */
  boolean hasStatement(ParserRuleContext statement) {
    return byStatement.containsKey(statement);
  }

  /**
   * @param node узел исходного выражения или оператора.
   * @return самый внешний блок кода над узлом или {@code null}, если узел вне тела.
   */
  static BSLParser.@Nullable CodeBlockContext enclosingBody(ParserRuleContext node) {
    ParserRuleContext current = node;
    BSLParser.CodeBlockContext outermost = null;
    while (current != null) {
      if (current instanceof BSLParser.CodeBlockContext codeBlock) {
        outermost = codeBlock;
      }
      current = current.getParent();
    }
    return outermost;
  }

  /**
   * @param node узел исходного выражения или оператора.
   * @return ближайший оператор из раскладки, содержащий узел, или {@code null}.
   */
  @Nullable
  ParserRuleContext enclosingStatement(ParserRuleContext node) {
    ParserRuleContext current = node;
    while (current != null) {
      if (hasStatement(current)) {
        return current;
      }
      current = current.getParent();
    }
    return null;
  }

  /**
   * Является ли оператор выражением условия ветвления или цикла {@code Пока}.
   * <p>
   * Отличать нужно потому, что внутри условия значим порядок проверок, а внутри обычного
   * оператора — нет.
   *
   * @param statement оператор графа.
   * @return {@code true}, если это условие своей вершины.
   */
  boolean isCondition(ParserRuleContext statement) {
    var slot = byStatement.get(statement);
    if (slot == null) {
      return false;
    }
    var vertex = slot.vertex();
    if (vertex instanceof ConditionalVertex conditional) {
      return conditional.getExpression() == statement;
    }
    return vertex instanceof WhileLoopVertex loop && loop.getExpression() == statement;
  }

  /**
   * Содержит ли оператор вызов метода — точку, в которой управление уходит из этого тела.
   * <p>
   * Нужно переменным, видимым другим телам модуля: вызванный метод мог присвоить им что
   * угодно, поэтому после такого оператора их тип возвращается к объединению по области
   * видимости.
   * Считается по первому требованию и на всё тело сразу: переменных модуля в теле обычно
   * нет вовсе, и обход дерева всех операторов тогда не нужен.
   *
   * @param statement оператор графа.
   * @return {@code true}, если внутри оператора есть вызов метода.
   */
  boolean hasCall(ParserRuleContext statement) {
    return callStatements.getOrCompute().contains(statement);
  }

  /** Найти операторы, внутри которых есть вызов. */
  private Set<ParserRuleContext> findCallStatements() {
    var found = new HashSet<ParserRuleContext>();
    for (var slot : slots) {
      if (containsCall(slot)) {
        found.add(slot.statement());
      }
    }
    return Set.copyOf(found);
  }

  /**
   * Есть ли вызов внутри границ оператора. Границы проверяются отдельно от дерева: у
   * заголовка цикла узел включает и тело, которое в оператор заголовка не входит.
   *
   * @param slot оператор с границами.
   * @return {@code true}, если хотя бы один вызов начинается внутри границ.
   */
  private static boolean containsCall(Slot slot) {
    var calls = Trees.findAllRuleNodes(slot.statement(), BSLParser.RULE_globalMethodCall, BSLParser.RULE_methodCall);
    for (var call : calls) {
      var start = call.getStart();
      if (slot.covers(new Position(start.getLine() - 1, start.getCharPositionInLine()))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Оператор, накрывающий позицию; {@code null}, если такого нет.
   * <p>
   * Двоичный поиск по отсортированным операторам: запрос типа приходит на каждое
   * обращение к члену, и перебор всего тела делал стоимость квадратичной по его длине.
   */
  @Nullable
  ParserRuleContext statementAt(Position position) {
    var low = 0;
    var high = slots.size() - 1;
    var candidate = -1;
    while (low <= high) {
      var middle = (low + high) >>> 1;
      if (slots.get(middle).startsNotAfter(position)) {
        candidate = middle;
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }
    if (candidate < 0) {
      return null;
    }
    var slot = slots.get(candidate);
    return slot.covers(position) ? slot.statement() : null;
  }

  /** Накрывает ли позицию хоть один оператор графа. */
  boolean isPlaced(Position position) {
    return statementAt(position) != null;
  }

  /** Лежит ли позиция внутри тела (по строкам). */
  boolean insideBody(Position position) {
    return position.getLine() >= bodyStartLine && position.getLine() <= bodyEndLine;
  }

  /**
   * Позиции из набора, попавшие в каждый оператор. Считается один раз на набор позиций
   * и переиспользуется всеми проходами расчёта.
   *
   * @param positions позиции присваиваний или операторов-мутаторов.
   * @return карта «оператор → позиция из набора»; операторов без попаданий в ней нет.
   */
  Map<ParserRuleContext, Position> index(Iterable<Position> positions) {
    Map<ParserRuleContext, Position> byStatementPosition = new HashMap<>();
    for (var position : positions) {
      var statement = statementAt(position);
      if (statement != null) {
        byStatementPosition.put(statement, position);
      }
    }
    return byStatementPosition;
  }
}
