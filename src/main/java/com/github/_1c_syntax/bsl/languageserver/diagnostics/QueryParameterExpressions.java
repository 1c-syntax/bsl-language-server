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
package com.github._1c_syntax.bsl.languageserver.diagnostics;

import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Check;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.ParameterNames;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Parameters;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Query;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Ref;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Structure;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Truth;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Value;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterFlow.key;
import static com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Unknown.VALUE;
import static com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.known;

/** Перенос фактов в порядке вычисления выражений BSL. Ссылка и результат вызова имеют разные значения. */
final class QueryParameterExpressions {
  private record LineCount(int size) implements Value { }
  private record LineIndex(int current, int last) implements Value { }

  record Guard(Check check, boolean negated) {
    Boolean value(QueryParameterState state) {
      var result = state.guards.get(check);
      return result == null ? null : result != negated;
    }
  }

  private static final Set<String> EXECUTE = Set.of("execute", "executebatch", "executebatchwithintermediatedata",
    "выполнить", "выполнитьпакет", "выполнитьпакетспромежуточнымиданными");
  private static final Set<String> FILLED = Set.of("значениезаполнено", "valueisfilled");
  private static final Set<String> PURE = Set.of("пустаястрока", "isblankstring", "типзнч", "typeof", "тип", "type");
  private final QueryParameterFlow flow;
  private final QueryParameterFlow.Body current;
  private final ParserRuleContext caller;
  private final Set<ExecutionContext> context;
  final List<QueryParameterState> failures = new ArrayList<>();
  private final List<List<Integer>> paths = new ArrayList<>();
  private int pathIndex;
  private int callIndex;

  QueryParameterExpressions(QueryParameterFlow flow, QueryParameterFlow.Body current, ParserRuleContext caller,
                            Set<ExecutionContext> context) {
    this.current = current;
    this.flow = flow;
    this.caller = caller;
    this.context = context;
  }

  // При нескольких выходах помощника повторяем только текущую вершину с другим выбором результата.
  // Результат вызова уже в кэше, инструкции до него применяются к исходному состоянию вершины.
  private int select(int count) {
    if (count == 1) {
      return 0;
    }
    if (paths.isEmpty()) {
      paths.add(new ArrayList<>());
    }
    var path = paths.get(pathIndex);
    if (callIndex == path.size()) {
      if (paths.size() + count - 1 > QueryParameterFlow.ALTERNATIVES) {
        // Без места для всех вариантов объединяем выходы, иначе порядок ветвей менял бы достоверность.
        path.add(-1);
      } else {
        for (int i = 1; i < count; i++) {
          var next = new ArrayList<>(path);
          next.add(i);
          paths.add(next);
        }
        path.add(0);
      }
    }
    return path.get(callIndex++);
  }

  boolean nextPath() {
    if (paths.isEmpty()) {
      return false;
    }
    callIndex = 0;
    if (++pathIndex < paths.size()) {
      return true;
    }
    pathIndex = 0;
    paths.clear();
    return false;
  }

  void statement(ParserRuleContext node, QueryParameterState state) {
    if (!state.normal) {
      return;
    }
    if (node instanceof BSLParser.AssignmentContext assignment) {
      assign(assignment, state);
    } else if (node instanceof BSLParser.CallStatementContext call) {
      var receiver = call.globalMethodCall() == null ? lookup(call.IDENTIFIER(), state) : global(call.globalMethodCall(), state);
      receiver = modifiers(receiver, call.modifier(), state);
      if (call.accessCall() != null) {
        method(receiver, call.accessCall().methodCall(), state);
      }
    } else if (node instanceof BSLParser.ReturnStatementContext ret) {
      state.returned = expression(ret.expression(), state);
    } else {
      node.getRuleContexts(BSLParser.ExpressionContext.class).forEach(expr -> expression(expr, state));
    }
  }

  Boolean loopHeader(ParserRuleContext node, QueryParameterState state, boolean iteration) {
    if (node instanceof BSLParser.ForEachStatementContext loop) {
      expression(loop.expression(), state);
      state.bind(key(loop.IDENTIFIER().getText()), VALUE);
    } else if (node instanceof BSLParser.ForStatementContext loop) {
      var name = key(loop.IDENTIFIER().getText());
      if (iteration) {
        var index = state.variables.get(name);
        state.bind(name, VALUE);
        return index instanceof LineIndex line ? advanceLine(state, name, line.current() + 1, line.last()) : null;
      }
      Value bound = VALUE;
      for (var expr : loop.expression()) {
        bound = expression(expr, state);
      }
      state.bind(name, VALUE);
      if (loop.expression().size() != 2) {
        return null;
      }
      var from = number(loop.expression(0));
      var to = number(loop.expression(1));
      if (from != null && to != null && from.compareTo(to) > 0) {
        return false;
      }
      if (from != null && from.compareTo(BigDecimal.ONE) == 0 && bound instanceof LineCount lines
        && lines.size() <= QueryParameterFlow.ALTERNATIVES) {
        return advanceLine(state, name, 1, lines.size());
      }
    }
    return null;
  }

  private static boolean advanceLine(QueryParameterState state, String name, int current, int last) {
    if (current > last) {
      return false;
    }
    state.bind(name, new LineIndex(current, last));
    return true;
  }

  private static BigDecimal number(BSLParser.ExpressionContext expr) {
    if (expr.member().size() != 1 || expr.member(0).constValue() == null
      || expr.member(0).constValue().numeric() == null) {
      return null;
    }
    var text = expr.getText();
    return text.matches("[+-]?[0-9]+([.][0-9]+)?") ? new BigDecimal(text) : null;
  }

  private void assign(BSLParser.AssignmentContext assignment, QueryParameterState state) {
    var target = assignment.lValue();
    var value = Trees.nodeContainsErrors(assignment) ? VALUE : expression(assignment.expression(), state);
    if (!state.normal) {
      return;
    }
    if (target == null || target.IDENTIFIER() == null) {
      state.escape(value);
      return;
    }
    var name = key(target.IDENTIFIER().getText());
    var acceptor = target.acceptor();
    if (acceptor == null) {
      state.bind(name, value);
      return;
    }
    var receiver = modifiers(lookup(target.IDENTIFIER(), state), acceptor.modifier(), state);
    if (acceptor.accessIndex() != null) {
      var index = expression(acceptor.accessIndex().expression(), state);
      state.invalidateProperty(receiver, index instanceof QueryText text ? key(text.value()) : null);
    } else if (acceptor.accessProperty() != null) {
      state.invalidateProperty(receiver, key(acceptor.accessProperty().IDENTIFIER().getText()));
    }
    if (receiver instanceof Ref ref && acceptor.accessProperty() != null
      && textProperty(acceptor.accessProperty().IDENTIFIER().getText())) {
      state.queries.computeIfPresent(ref, (ignored, query) ->
        query.setText(assignment, value instanceof QueryText text ? text : null));
    } else {
      if (receiver instanceof Parameters) {
        state.escape(receiver);
      }
      state.escape(value);
    }
  }

  Value expression(BSLParser.ExpressionContext expr, QueryParameterState state) {
    if (!state.normal || expr == null || expr.member().isEmpty() || expr.member().size() != expr.operation().size() + 1) {
      return VALUE;
    }
    var comparison = compareStrings(expr, state);
    if (comparison != null) {
      return comparison ? Truth.TRUE : Truth.FALSE;
    }
    if (expr.member().size() == 1) {
      return member(expr.member(0), state);
    }
    return logical(expr, state, 0, expr.member().size(), false);
  }

  // Сначала разделяем по ИЛИ, затем по И. Значение слева уже вычислено, даже если
  // вызов справа изменит ту же переменную по ссылке.
  private Value logical(BSLParser.ExpressionContext expr, QueryParameterState state, int start, int end, boolean and) {
    var neutral = and ? Truth.TRUE : Truth.FALSE;
    var decisive = and ? Truth.FALSE : Truth.TRUE;
    Value result = neutral;
    int first = start;
    for (int i = start; i < end && state.normal; i++) {
      if (i + 1 < end) {
        var op = expr.operation(i);
        if (op.boolOperation() == null || and != (op.getText().equalsIgnoreCase("И")
          || op.getText().equalsIgnoreCase("And"))) {
          continue;
        }
      }
      var target = result == VALUE ? state.copy() : state;
      var operand = and ? sequence(expr, target, start, i + 1) : logical(expr, target, start, i + 1, true);
      if (target != state) {
        if (!target.normal) {
          failures.add(target);
          return decisive;
        }
        int choice = chooseBranch(state, target, decisive, operand);
        if (choice == 0) {
          return decisive;
        }
        state.adopt(choice == 1 ? target : state.merge(target));
        if (choice == 1) {
          result = neutral;
        }
      }
      if (start == first && i + 1 == end) {
        return operand;
      }
      if (operand == decisive) {
        return operand;
      }
      if (!(operand instanceof Truth)) {
        result = VALUE;
      }
      start = i + 1;
    }
    return result;
  }

  private Value sequence(BSLParser.ExpressionContext expr, QueryParameterState state, int start, int end) {
    if (end == start + 2 && !state.guards.isEmpty()) {
      var guard = comparison(expr, start);
      var known = guard == null ? null : guard.value(state);
      if (known != null) {
        return known ? Truth.TRUE : Truth.FALSE;
      }
    }
    Value result = member(expr.member(start), state);
    for (int i = start + 1; i < end && state.normal; i++) {
      var next = member(expr.member(i), state);
      result = expr.operation(i - 1).PLUS() != null && result instanceof QueryText left && next instanceof QueryText right
        ? known(left.plus(right, QueryText.range(expr, flow.lines))) : VALUE;
    }
    return result;
  }

  private Value constant(BSLParser.ConstValueContext constant) {
    if (constant.string() != null) {
      return known(flow.literals.computeIfAbsent(constant.string(), literal -> QueryText.literal(literal, flow.lines)));
    }
    if (constant.TRUE() != null) {
      return Truth.TRUE;
    }
    return constant.FALSE() != null ? Truth.FALSE : VALUE;
  }

  private Value member(BSLParser.MemberContext node, QueryParameterState state) {
    Value value;
    if (node.constValue() != null) {
      value = constant(node.constValue());
    } else if (node.complexIdentifier() != null) {
      var id = node.complexIdentifier();
      if (id.newExpression() != null) {
        value = creation(id.newExpression(), state);
      } else if (id.globalMethodCall() != null) {
        value = global(id.globalMethodCall(), state);
      } else if (id.ternaryOperator() != null) {
        value = ternary(id.ternaryOperator(), state);
      } else {
        value = lookup(id.IDENTIFIER(), state);
      }
      value = modifiers(value, id.modifier(), state);
    } else if (node.globalMethodCall() != null) {
      value = global(node.globalMethodCall(), state);
    } else if (node.expression() != null) {
      value = expression(node.expression(), state);
    } else if (node.waitExpression() != null) {
      value = expression(node.waitExpression().expression(), state);
    } else {
      value = lookup(node.IDENTIFIER(), state);
    }
    value = modifiers(value, node.modifier(), state);
    if (node.unaryModifier() != null && value instanceof Truth
      && Set.of("не", "not").contains(key(node.unaryModifier().getText()))) {
      return value == Truth.TRUE ? Truth.FALSE : Truth.TRUE;
    }
    if (value == VALUE) {
      var known = truthMember(node, state);
      if (known != null) {
        return known ? Truth.TRUE : Truth.FALSE;
      }
    }
    return node.unaryModifier() == null ? value : VALUE;
  }

  private Value ternary(BSLParser.TernaryOperatorContext ternary, QueryParameterState state) {
    if (ternary.expression().size() != 3) {
      return VALUE;
    }
    var condition = condition(ternary.expression(0), state);
    if (condition != null) {
      return expression(ternary.expression(condition ? 1 : 2), state);
    }
    var other = state.copy();
    var left = expression(ternary.expression(1), state);
    var right = expression(ternary.expression(2), other);
    if (!other.normal) {
      failures.add(other);
      return left;
    }
    if (!state.normal) {
      failures.add(state.copy());
      state.adopt(other);
      return right;
    }
    int choice = chooseBranch(state, other, left, right);
    if (choice == 0) {
      return left;
    }
    if (choice == 1) {
      state.adopt(other);
      return right;
    }
    state.adopt(state.merge(other));
    return left.equals(right) ? left : VALUE;
  }

  // Нельзя сочетать имя из одной ветви с привязками запроса или объектом из другой.
  private int chooseBranch(QueryParameterState first, QueryParameterState second, Value left, Value right) {
    if (!first.queries.equals(second.queries) || !first.sameQueryBindings(second)
      || !left.equals(right) && (left instanceof Structure || right instanceof Structure)) {
      return select(2);
    }
    return -1;
  }

  private static Value lookup(TerminalNode identifier, QueryParameterState state) {
    if (identifier == null) {
      return VALUE;
    }
    var name = key(identifier.getText());
    var guard = state.guards.get(new Check(name, ""));
    if (guard != null) {
      return guard ? Truth.TRUE : Truth.FALSE;
    }
    return state.variables.getOrDefault(name, VALUE);
  }

  private static String variable(BSLParser.ExpressionContext expr) {
    var name = subject(expr);
    return name != null && name.indexOf('.') < 0 ? name : null;
  }

  Boolean condition(BSLParser.ExpressionContext expr, QueryParameterState state) {
    return expression(expr, state) instanceof Truth value ? value == Truth.TRUE : null;
  }

  // Разделяем варианты только при использовании имени. Последующее условие видит тот же выбор.
  private Value chooseName(String name, QueryParameterState state) {
    var value = state.variables.get(name);
    if (value instanceof ParameterNames choices) {
      int choice = select(choices.names().size());
      if (choice >= 0) {
        var chosen = choices.names().get(choice);
        // Равные списки вариантов из независимых вызовов не связаны друг с другом.
        state.variables.replaceAll((key, other) -> other == choices ? chosen : other);
        return chosen;
      }
    }
    return value;
  }

  // Выбор режима по строковому аргументу, в том числе «Режим = "А" Или Режим = "Б"».
  private Boolean compareStrings(BSLParser.ExpressionContext expr, QueryParameterState state) {
    var count = expr.member().size();
    if (count < 2 || count % 2 != 0 || count != expr.operation().size() + 1) {
      return null;
    }
    boolean result = false;
    for (int i = 0; i < count; i += 2) {
      if (!"=".equals(expr.operation(i).getText())
        || i > 0 && !Set.of("или", "or").contains(key(expr.operation(i - 1).getText()))) {
        return null;
      }
      var name = subject(expr.member(i));
      var right = expr.member(i + 1);
      if (name == null || right.constValue() == null || right.constValue().string() == null
        || right.unaryModifier() != null || !right.modifier().isEmpty()
        || right.constValue().string().getTokens().size() != 1
        || !(chooseName(name, state) instanceof QueryText text)) {
        return null;
      }
      var literal = right.constValue().string().getText();
      result |= literal.equals("\"" + text.value().replace("\"", "\"\"") + "\"");
    }
    return result;
  }

  private static String subject(BSLParser.ExpressionContext expression) {
    return expression != null && expression.member().size() == 1 ? subject(expression.member(0)) : null;
  }

  private static String subject(BSLParser.MemberContext node) {
    if (node.unaryModifier() != null || !node.modifier().isEmpty()) {
      return null;
    }
    if (node.expression() != null) {
      return subject(node.expression());
    }
    var id = node.complexIdentifier();
    if (id == null) {
      return node.IDENTIFIER() == null ? null : key(node.IDENTIFIER().getText());
    }
    if (id.IDENTIFIER() == null || id.modifier().size() > 1) {
      return null;
    }
    if (id.modifier().isEmpty()) {
      return key(id.IDENTIFIER().getText());
    }
    return id.modifier(0).accessProperty() == null ? null : key(id.getText());
  }

  // Учитываем только чтение переменной/свойства и константу. У вызовов возможны побочные эффекты.
  static Guard comparison(BSLParser.ExpressionContext expr, int index) {
    var right = expr.member(index + 1);
    if (right.constValue() == null || right.constValue().string() != null || right.unaryModifier() != null
      || !right.modifier().isEmpty() || expr.operation(index) == null) {
      return null;
    }
    var op = expr.operation(index).getText();
    if (!Set.of("=", "<>", ">", "<", ">=", "<=").contains(op)) {
      return null;
    }
    var literal = key(right.constValue().getText());
    if (right.constValue().numeric() == null && !Set.of("null", "неопределено", "undefined").contains(literal)) {
      return null;
    }
    var name = subject(expr.member(index));
    boolean negate = "<>".equals(op);
    return name == null ? null : new Guard(new Check(name, (negate ? "=" : op) + literal), negate);
  }

  static Guard guard(BSLParser.ExpressionContext expression) {
    if (expression == null) {
      return null;
    }
    return switch (expression.member().size()) {
      case 1 -> guard(expression.member(0));
      case 2 -> comparison(expression, 0);
      default -> null;
    };
  }

  private static Guard guard(BSLParser.MemberContext node) {
    if (!node.modifier().isEmpty()) {
      return null;
    }
    boolean negated = node.unaryModifier() != null;
    if (negated && !Set.of("не", "not").contains(key(node.unaryModifier().getText()))) {
      return null;
    }
    if (node.expression() != null) {
      var inner = guard(node.expression());
      return inner == null ? null : new Guard(inner.check, negated != inner.negated);
    }
    var complex = node.complexIdentifier();
    var call = complex == null ? node.globalMethodCall() : complex.modifier().isEmpty() ? complex.globalMethodCall() : null;
    if (call != null && FILLED.contains(key(call.methodName().getText())) && complete(call.doCall())
      && call.doCall().callParamList() != null && call.doCall().callParamList().callParam().size() == 1) {
      var argument = variable(call.doCall().callParamList().callParam(0).expression());
      return argument == null ? null : new Guard(new Check(argument, "filled"), negated);
    }
    var id = complex == null ? node.IDENTIFIER() : complex.modifier().isEmpty() ? complex.IDENTIFIER() : null;
    return id == null ? null : new Guard(new Check(key(id.getText()), ""), negated);
  }

  private static Boolean truthMember(BSLParser.MemberContext node, QueryParameterState state) {
    var guard = guard(node);
    if (guard == null) {
      return null;
    }
    if (guard.check.test().equals("filled") && state.variables.get(guard.check.subject()) instanceof QueryText text) {
      return text.value().isBlank() == guard.negated;
    }
    return guard.value(state);
  }

  private Value modifiers(Value receiver, List<? extends BSLParser.ModifierContext> modifiers, QueryParameterState state) {
    for (var modifier : modifiers) {
      if (modifier.accessCall() != null) {
        receiver = method(receiver, modifier.accessCall().methodCall(), state);
      } else if (modifier.accessProperty() != null && receiver instanceof Ref ref) {
        var name = key(modifier.accessProperty().IDENTIFIER().getText());
        var query = state.queries.get(ref);
        if (textProperty(name) && query != null) {
          receiver = known(query.text());
        } else {
          receiver = name.equals("параметры") || name.equals("parameters") ? new Parameters(ref) : VALUE;
        }
      } else {
        if (modifier.accessIndex() != null) {
          expression(modifier.accessIndex().expression(), state);
        }
        receiver = VALUE;
      }
    }
    return receiver;
  }

  private static boolean textProperty(String name) {
    return name.equalsIgnoreCase("текст") || name.equalsIgnoreCase("text");
  }

  private Value creation(BSLParser.NewExpressionContext creation, QueryParameterState state) {
    var args = arguments(creation.doCall(), state);
    if (creation.typeName() != null) {
      var type = key(creation.typeName().getText());
      if (args.isEmpty() && (type.equals("соответствие") || type.equals("map")) && flow.platformType(type)) {
        return QueryParameterState.BuiltIn.MAP;
      }
      if ((type.equals("структура") || type.equals("structure")) && flow.platformType(type)) {
        args.forEach(state::escape);
        return new Structure(creation, null);
      }
    }
    if (!flow.queryConstructor(creation) || creation.doCall() != null && !complete(creation.doCall())) {
      args.forEach(state::escape);
      return VALUE;
    }
    var ref = new Ref(creation, caller);
    // При повторной аллокации оставшиеся ссылки на предыдущую итерацию больше не точны.
    state.variables.values().removeIf(ref::equals);
    var text = args.size() == 1 && args.getFirst() instanceof QueryText string ? string : null;
    state.queries.put(ref, Query.fresh(creation, text));
    return ref;
  }

  private List<Value> arguments(BSLParser.DoCallContext call, QueryParameterState state) {
    if (call == null || call.callParamList() == null || call.callParamList().getText().isEmpty()) {
      return List.of();
    }
    return call.callParamList().callParam().stream().map(arg -> expression(arg.expression(), state)).toList();
  }

  private Value method(Value receiver, BSLParser.MethodCallContext method, QueryParameterState state) {
    if (!state.normal || method == null || !complete(method.doCall())) {
      return VALUE;
    }
    var name = key(method.methodName().getText());
    var setter = receiver instanceof Ref ref && (name.equals("установитьпараметр") || name.equals("setparameter"))
      ? ref : null;
    var params = method.doCall().callParamList();
    if (setter != null && params != null && params.callParam().size() == 2) {
      chooseName(variable(params.callParam(0).expression()), state);
    }
    var args = arguments(method.doCall(), state);
    if (!state.normal) {
      return VALUE;
    }
    // Получение значения по ключу не меняет переменную, переданную в качестве ключа.
    if (receiver == QueryParameterState.BuiltIn.MAP && args.size() == 1
      && (name.equals("получить") || name.equals("get"))) {
      return VALUE;
    }
    if (EXECUTE.contains(name) && args.isEmpty()) {
      flow.execute(receiver, state, method.methodName());
    } else if (setter != null && args.size() == 2) {
      state.queries.computeIfPresent(setter, (ignored, query) -> query.setParameter(args.getFirst()));
      state.escape(args.get(1));
    } else {
      if (receiver == VALUE || receiver instanceof Structure) {
        state.invalidateProperty(receiver, null);
      }
      state.escape(receiver);
      opaque(method.doCall(), args, state);
    }
    return VALUE;
  }

  private Value global(BSLParser.GlobalMethodCallContext call, QueryParameterState state) {
    if (!complete(call.doCall())) {
      return VALUE;
    }
    var args = arguments(call.doCall(), state);
    if (!state.normal) {
      return VALUE;
    }
    var name = key(call.methodName().getText());
    var body = flow.method(name);
    if (body != null && args.size() <= body.params().size() && flow.canEnter(body)) {
      return local(call, args, body, state);
    }
    if (body == null && (name.equals("стрчислострок") || name.equals("strlinecount"))) {
      return args.size() == 1 && args.getFirst() instanceof QueryText text ? new LineCount(text.lineCount()) : VALUE;
    }
    if (body == null && (name.equals("стрполучитьстроку") || name.equals("strgetline"))) {
      return args.size() == 2 && args.getFirst() instanceof QueryText text && args.get(1) instanceof LineIndex index
        ? known(text.line(index.current(), QueryText.range(call, flow.lines))) : VALUE;
    }
    if (body == null && (name.equals("стрзаменить") || name.equals("strreplace"))) {
      if (args.size() == 3 && args.get(0) instanceof QueryText source && args.get(1) instanceof QueryText needle
        && args.get(2) instanceof QueryText replacement) {
        return known(source.replace(needle, replacement, QueryText.range(call, flow.lines)));
      }
      return VALUE;
    }
    if (body != null || !PURE.contains(name) && !FILLED.contains(name)) {
      opaque(call.doCall(), args, state);
    }
    return VALUE;
  }

  private static boolean complete(BSLParser.DoCallContext call) {
    return call != null && call.RPAREN() != null && call.RPAREN().getSymbol().getTokenIndex() >= 0;
  }

  private Value local(BSLParser.GlobalMethodCallContext call, List<Value> args, QueryParameterFlow.Body body,
                      QueryParameterState state) {
    var frame = new QueryParameterState();
    frame.watchProperties(state);
    frame.importShared(state, flow.moduleNames(current), flow.moduleNames(body));
    for (int i = 0; i < body.params().size(); i++) {
      var param = body.params().get(i);
      var name = key(param.IDENTIFIER().getText());
      var argument = i < args.size() ? call.doCall().callParamList().callParam(i).expression() : null;
      if (argument == null) {
        if (param.defaultValue() != null && param.defaultValue().constValue() != null) {
          frame.bind(name, constant(param.defaultValue().constValue()));
        }
      } else {
        frame.importValue(name, args.get(i), state);
        frame.copyGuard(name, state, subject(argument));
      }
    }
    var exits = flow.call(body, frame, call, context);
    if (exits.isEmpty()) {
      state.normal = false;
      return VALUE;
    }
    int choice = select(exits.size());
    if (choice >= 0) {
      return applyExit(call, args, body, state, frame, exits.get(choice));
    }

    // Исключение продолжает выполнение в обработчике со своими изменениями запроса.
    var normal = exits.stream().filter(exit -> exit.normal).reduce(QueryParameterState::merge);
    var failure = exits.stream().filter(exit -> !exit.normal).reduce(QueryParameterState::merge);
    if (normal.isEmpty()) {
      return applyExit(call, args, body, state, frame, failure.orElseThrow());
    }
    failure.ifPresent(exit -> {
      var failed = state.copy();
      applyExit(call, args, body, failed, frame, exit);
      failures.add(failed);
    });
    return applyExit(call, args, body, state, frame, normal.get());
  }

  private Value applyExit(BSLParser.GlobalMethodCallContext call, List<Value> args, QueryParameterFlow.Body body,
                          QueryParameterState state, QueryParameterState frame, QueryParameterState exit) {
    state.normal = exit.normal;
    state.applyWrites(frame, exit);
    for (var ref : frame.queries.keySet()) {
      state.queries.computeIfPresent(ref, (key, previous) -> exit.queries.get(ref));
    }
    state.importShared(exit, flow.moduleNames(current), flow.moduleNames(body));
    state.importQuery(exit.returned, exit);
    for (int i = 0; i < args.size(); i++) {
      var param = body.params().get(i);
      if (param.VAL_KEYWORD() == null) {
        var name = key(param.IDENTIFIER().getText());
        var result = exit.variables.getOrDefault(name, VALUE);
        var argument = call.doCall().callParamList().callParam(i).expression();
        if (!result.equals(args.get(i))) {
          state.importQuery(result, exit);
          writeArgument(argument, result, state);
        }
        state.copyGuard(subject(argument), exit, name);
      }
    }
    return exit.returned;
  }

  private void opaque(BSLParser.DoCallContext call, List<Value> args, QueryParameterState state) {
    for (int i = 0; i < args.size(); i++) {
      var argument = call.callParamList().callParam(i).expression();
      var value = args.get(i);
      if ((value == VALUE || value instanceof Structure) && variable(argument) != null) {
        state.invalidateProperty(value, null);
      }
      state.escape(value);
      writeArgument(argument, VALUE, state);
    }
  }

  private void writeArgument(BSLParser.ExpressionContext argument, Value value, QueryParameterState state) {
    var name = variable(argument);
    if (name != null) {
      state.bind(name, value);
      return;
    }
    if (argument == null || argument.member().size() != 1) {
      return;
    }
    var access = argument.member(0).complexIdentifier();
    if (access == null || access.IDENTIFIER() == null || access.modifier().size() != 1) {
      return;
    }
    var modifier = access.modifier(0);
    var property = modifier.accessProperty();
    var receiver = lookup(access.IDENTIFIER(), state);
    if (property != null) {
      state.invalidateProperty(receiver, key(property.IDENTIFIER().getText()));
    } else if (modifier.accessIndex() != null) {
      // Индекс уже вычислен при чтении аргумента. Повторять его побочные эффекты нельзя.
      var index = modifier.accessIndex().expression();
      var literal = index.member().size() == 1 ? index.member(0).constValue() : null;
      var indexKey = literal != null && constant(literal) instanceof QueryText text ? key(text.value()) : null;
      state.invalidateProperty(receiver, indexKey);
    }
    if (property != null && textProperty(property.IDENTIFIER().getText()) && receiver instanceof Ref ref) {
      state.queries.computeIfPresent(ref, (ignored, query) ->
        query.setText(argument, value instanceof QueryText text ? text : null));
    }
  }
}
