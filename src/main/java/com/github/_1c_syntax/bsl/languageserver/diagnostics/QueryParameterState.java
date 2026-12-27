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

import com.github._1c_syntax.bsl.parser.BSLParser;
import lombok.EqualsAndHashCode;
import org.antlr.v4.runtime.ParserRuleContext;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/** Состояние одной альтернативы CFG. Значения и состояния экземпляров неизменяемы. */
@EqualsAndHashCode
final class QueryParameterState {
  interface Value { }
  enum Unknown implements Value { VALUE }
  enum BuiltIn implements Value { MAP }
  enum Truth implements Value { TRUE, FALSE }
  record Ref(BSLParser.NewExpressionContext allocation, ParserRuleContext caller) implements Value { }
  record Parameters(Ref owner) implements Value { }
  // Конструктор и цепочка мест вызова, через которые новый объект вернулся наружу.
  record Structure(ParserRuleContext site, Structure origin) implements Value { }
  /** Возможные имена параметра без размножения путей по всем строковым переменным. */
  record ParameterNames(List<QueryText> names) implements Value { }
  record Query(ParserRuleContext version, QueryText text, Set<String> bound, Set<String> uncertain,
               boolean unknownName) {
    static Query fresh(ParserRuleContext site, QueryText text) {
      return new Query(site, text, Set.of(), Set.of(), false);
    }

    Query setText(ParserRuleContext site, QueryText value) {
      return new Query(site, value, bound, uncertain, unknownName);
    }

    Query setParameter(Value argument) {
      Set<String> keys;
      if (argument instanceof QueryText string) {
        keys = Set.of(QueryParameterFlow.key(string.value()));
      } else if (argument instanceof ParameterNames choices) {
        keys = new HashSet<>();
        choices.names.forEach(text -> keys.add(QueryParameterFlow.key(text.value())));
      } else {
        return new Query(version, text, bound, uncertain, true);
      }
      if (keys.size() > 1) {
        var maybe = new HashSet<>(uncertain);
        maybe.addAll(keys);
        maybe.removeAll(bound);
        return new Query(version, text, bound, Set.copyOf(maybe), unknownName);
      }
      var names = new HashSet<>(bound);
      names.addAll(keys);
      return new Query(version, text, Set.copyOf(names), uncertain, unknownName);
    }

    Query escape() {
      return new Query(version, null, Set.of(), Set.of(), true);
    }

    Query unknownParameters() {
      return new Query(version, text, Set.of(), Set.of(), true);
    }

    Query merge(Query other) {
      var common = new HashSet<>(bound);
      common.retainAll(other.bound);
      var maybe = new HashSet<>(uncertain);
      maybe.addAll(other.uncertain);
      maybe.addAll(bound);
      maybe.addAll(other.bound);
      maybe.removeAll(common);
      boolean sameVersion = version == other.version && Objects.equals(text, other.text);
      return new Query(sameVersion ? version : null, sameVersion ? text : null, Set.copyOf(common),
        Set.copyOf(maybe), unknownName || other.unknownName);
    }
  }

  /** Условие над переменной или её свойством, например Level > 1 и Options.Level > 1. */
  record Check(String subject, String test) {
    String root() {
      int dot = subject.indexOf('.');
      return dot < 0 ? subject : subject.substring(0, dot);
    }

    String property() {
      int dot = subject.indexOf('.');
      return dot < 0 ? null : subject.substring(dot + 1);
    }
  }

  private record Property(String name, Value owner) {
    boolean matches(Value receiver, String property) {
      return (property == null || name.equals(property))
        && (!(receiver instanceof Structure) || receiver.equals(owner));
    }
  }

  final Map<String, Value> variables = new HashMap<>();
  final Map<Ref, Query> queries = new HashMap<>();
  final Map<Check, Boolean> guards = new HashMap<>();
  private final Set<Property> preservedProperties = new HashSet<>();
  Value returned = Unknown.VALUE;
  boolean normal = true;

  QueryParameterState copy() {
    var copy = new QueryParameterState();
    copy.variables.putAll(variables);
    copy.queries.putAll(queries);
    copy.guards.putAll(guards);
    copy.preservedProperties.addAll(preservedProperties);
    copy.returned = returned;
    copy.normal = normal;
    return copy;
  }

  // Ссылки на входные объекты сохраняются, включая переданные по значению.
  void scopeStructures(QueryParameterState input, ParserRuleContext call) {
    variables.replaceAll((name, value) -> inCaller(value, input, call));
    returned = inCaller(returned, input, call);
  }

  private static Value inCaller(Value value, QueryParameterState input, ParserRuleContext call) {
    return value instanceof Structure structure && !input.variables.containsValue(structure)
      ? new Structure(call, structure) : value;
  }

  /** Разные ссылки и фрагменты с параметрами должны дойти до места выполнения раздельно. */
  boolean sameQueryBindings(QueryParameterState other) {
    return preservesBindingsOf(other) && other.preservesBindingsOf(this);
  }

  private boolean preservesBindingsOf(QueryParameterState other) {
    for (var entry : other.variables.entrySet()) {
      var value = entry.getValue();
      if ((value instanceof Ref || value instanceof Parameters || value instanceof Structure
        || value instanceof QueryText text && text.hasMarker())
        && !value.equals(variables.get(entry.getKey()))) {
        return false;
      }
    }
    return true;
  }

  private static Value mergeValues(Value left, Value right) {
    if (left.equals(right)) {
      return left;
    }
    if (right == null || !(left instanceof QueryText || left instanceof ParameterNames)) {
      return Unknown.VALUE;
    }
    var names = new LinkedHashSet<QueryText>();
    return addNames(left, names) && addNames(right, names) && names.size() <= QueryParameterFlow.ALTERNATIVES
      ? new ParameterNames(List.copyOf(names)) : Unknown.VALUE;
  }

  private static boolean addNames(Value value, Set<QueryText> names) {
    if (value instanceof QueryText string && !string.hasMarker()) {
      names.add(string);
    } else if (value instanceof ParameterNames choices) {
      names.addAll(choices.names);
    } else {
      return false;
    }
    return true;
  }

  /** Сохраняются только совместимые значения и гарантированные установки. */
  QueryParameterState merge(QueryParameterState other) {
    var merged = copy();
    merged.variables.replaceAll((name, value) -> mergeValues(value, other.variables.get(name)));
    merged.variables.values().removeIf(Unknown.VALUE::equals);
    merged.guards.entrySet().removeIf(e -> !e.getValue().equals(other.guards.get(e.getKey())));
    merged.preservedProperties.retainAll(other.preservedProperties);
    merged.queries.keySet().retainAll(other.queries.keySet());
    merged.queries.replaceAll((ref, query) -> query.merge(other.queries.get(ref)));
    merged.returned = returned.equals(other.returned) ? returned : Unknown.VALUE;
    return merged;
  }

  void bind(String name, Value value) {
    invalidate(name);
    if (value == Unknown.VALUE) {
      variables.remove(name);
    } else {
      variables.put(name, value);
    }
  }

  void invalidate(String name) {
    if (!guards.isEmpty()) {
      guards.keySet().removeIf(check -> check.subject.equals(name) || check.root().equals(name));
    }
  }

  private Property propertyOf(Check check) {
    var owner = variables.get(check.root());
    return new Property(check.property(), owner instanceof Structure ? owner : Unknown.VALUE);
  }

  // Неизвестный получатель может быть псевдонимом. Для структуры учитываем и место вызова фабрики.
  void invalidateProperty(Value receiver, String property) {
    if (!guards.isEmpty()) {
      guards.keySet().removeIf(check -> check.property() != null && propertyOf(check).matches(receiver, property));
    }
    if (!preservedProperties.isEmpty()) {
      preservedProperties.removeIf(watched -> watched.matches(receiver, property));
    }
  }

  // Переприсваивание параметра Знач локально, изменение свойства объекта видно вызывающему коду.
  void watchProperties(QueryParameterState caller) {
    preservedProperties.addAll(caller.preservedProperties);
    for (var check : caller.guards.keySet()) {
      if (check.property() != null) {
        preservedProperties.add(caller.propertyOf(check));
      }
    }
  }

  void applyWrites(QueryParameterState frame, QueryParameterState exit) {
    for (var property : frame.preservedProperties) {
      if (!exit.preservedProperties.contains(property)) {
        invalidateProperty(property.owner, property.name);
      }
    }
  }

  void copyGuard(String name, QueryParameterState from, String source) {
    if (source != null && name != null) {
      invalidate(name);
      from.guards.forEach((check, value) -> {
        if (check.subject.equals(source)) {
          guards.put(new Check(name, check.test), value);
        } else if (check.root().equals(source) && name.indexOf('.') < 0) {
          guards.put(new Check(name + check.subject.substring(source.length()), check.test), value);
        }
      });
    }
  }

  /** Стоимость переноса зависит от числа известных значений, а не от всех переменных модуля. */
  void importShared(QueryParameterState from, Set<String> caller, Set<String> callee) {
    if (caller.isEmpty() || callee.isEmpty()) {
      return;
    }
    Predicate<String> shared = name -> caller.contains(name) && callee.contains(name);
    Predicate<Check> sharedGuard = check -> shared.test(check.root());
    // Вызов мог сбросить значение или условие. Локальные переменные с тем же именем не затрагиваются.
    variables.keySet().removeIf(shared);
    guards.keySet().removeIf(sharedGuard);
    from.variables.forEach((name, value) -> {
      if (shared.test(name)) {
        variables.put(name, value);
        importQuery(value, from);
      }
    });
    from.guards.forEach((name, value) -> {
      if (sharedGuard.test(name)) {
        guards.put(name, value);
      }
    });
  }

  void importValue(String name, Value value, QueryParameterState from) {
    bind(name, value);
    importQuery(value, from);
  }

  void importQuery(Value value, QueryParameterState from) {
    var owner = value instanceof Parameters parameters ? parameters.owner : value;
    if (owner instanceof Ref ref && from.queries.containsKey(ref)) {
      queries.put(ref, from.queries.get(ref));
    }
  }

  void adopt(QueryParameterState other) {
    variables.clear();
    variables.putAll(other.variables);
    queries.clear();
    queries.putAll(other.queries);
    guards.clear();
    guards.putAll(other.guards);
    preservedProperties.clear();
    preservedProperties.addAll(other.preservedProperties);
    returned = other.returned;
    normal = other.normal;
  }

  void escape(Value value) {
    if (value instanceof Ref ref) {
      queries.computeIfPresent(ref, (key, query) -> query.escape());
    } else if (value instanceof Parameters parameters) {
      queries.computeIfPresent(parameters.owner, (key, query) -> query.unknownParameters());
    }
  }

  static Value known(Value value) {
    return value == null ? Unknown.VALUE : value;
  }
}
