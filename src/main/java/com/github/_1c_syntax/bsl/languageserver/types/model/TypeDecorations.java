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
package com.github._1c_syntax.bsl.languageserver.types.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BinaryOperator;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Операции над декорационными картами {@link TypeSet}: копирование, слияние, замена
 * ключей и отбор.
 * <p>
 * Декораций у набора несколько (типы элементов, поля, их ленивые варианты, описываемые
 * типы), и все они устроены одинаково — плоская карта «тип → значение» либо вложенная
 * «тип → имя → значение». Плотничество по этим картам одно на все декорации и живёт
 * здесь, а не в самом наборе: набор остаётся значением, а не сборником утилит.
 */
final class TypeDecorations {

  private TypeDecorations() {
    // операции статические
  }

  /** Неизменяемая копия плоской карты, компактная для малых размеров (см. {@link SmallCollections}). */
  static <K, V> Map<K, V> immutableCopy(Map<K, V> source) {
    return SmallCollections.orderedMap(source);
  }

  /** Неизменяемая глубокая копия вложенной карты (ключ → имя → значение). */
  static <K, N, V> Map<K, Map<N, V>> immutableNestedCopy(Map<K, Map<N, V>> source) {
    if (source.isEmpty()) {
      return Collections.emptyMap();
    }
    var copy = new LinkedHashMap<K, Map<N, V>>();
    for (var entry : source.entrySet()) {
      copy.put(entry.getKey(), SmallCollections.orderedMap(entry.getValue()));
    }
    return SmallCollections.orderedMap(copy);
  }

  /** Слияние плоских карт: пересекающиеся ключи сливаются {@code merger}. */
  static <V> Map<TypeRef, V> mergedFlat(Map<TypeRef, V> first, Map<TypeRef, V> second,
                                        BinaryOperator<V> merger) {
    if (first == second || second.isEmpty()) {
      return first;
    }
    if (first.isEmpty()) {
      return second;
    }
    Map<TypeRef, V> result = null;
    for (var entry : second.entrySet()) {
      var ref = entry.getKey();
      var incoming = entry.getValue();
      var existing = first.get(ref);
      var merged = existing == null ? incoming : merger.apply(existing, incoming);
      if (existing == null || merged != existing) {
        if (result == null) {
          result = new LinkedHashMap<>(first);
        }
        result.put(ref, merged);
      }
    }
    return result == null ? first : result;
  }

  /** Слияние типов элементов с учётом наличия коллекции без уточнения на другом пути. */
  static Map<TypeRef, TypeSet> joinedElements(TypeSet first, TypeSet second) {
    var merged = mergedFlat(first.elementTypes(), second.elementTypes(), TypeSet::unionAlternatives);
    if (merged.isEmpty() && first.lazyElements().isEmpty() && second.lazyElements().isEmpty()) {
      return merged;
    }
    Map<TypeRef, TypeSet> adjusted = null;
    for (var ref : first.refs()) {
      if (!second.refs().contains(ref)) {
        continue;
      }
      var firstHasElement = first.elementTypes().containsKey(ref) || first.lazyElements().containsKey(ref);
      var secondHasElement = second.elementTypes().containsKey(ref) || second.lazyElements().containsKey(ref);
      if (firstHasElement != secondHasElement) {
        var element = merged.getOrDefault(ref, TypeSet.EMPTY);
        if (!element.hasUnknownAlternative()) {
          if (adjusted == null) {
            adjusted = new LinkedHashMap<>(merged);
          }
          adjusted.put(ref, element.withUnknownAlternative(true));
        }
      }
    }
    return adjusted == null ? merged : adjusted;
  }

  /** Слияние полей одного владельца по альтернативным путям, включая отсутствующие уточнения. */
  static Map<TypeRef, Map<String, LocalField>> joinedFields(TypeSet first, TypeSet second) {
    var firstFields = first.localFields();
    var secondFields = second.localFields();
    if (firstFields.isEmpty() && secondFields.isEmpty()
      && first.lazyFields().isEmpty() && second.lazyFields().isEmpty()) {
      return firstFields;
    }
    Map<TypeRef, Map<String, LocalField>> merged = null;
    for (var ref : second.refs()) {
      var left = firstFields.getOrDefault(ref, Map.of());
      var right = secondFields.getOrDefault(ref, Map.of());
      var joined = right;
      if (first.refs().contains(ref)) {
        var leftLazy = first.lazyFields().getOrDefault(ref, Map.of()).keySet();
        var rightLazy = second.lazyFields().getOrDefault(ref, Map.of()).keySet();
        if (left == right && leftLazy.equals(rightLazy)) {
          continue;
        }
        joined = joinedFields(left, right, leftLazy, rightLazy);
      }
      if (!joined.isEmpty() && (joined.size() != left.size()
        || joined.entrySet().stream().anyMatch(entry -> entry.getValue() != left.get(entry.getKey())))) {
        if (merged == null) {
          merged = new LinkedHashMap<>(firstFields);
        }
        merged.put(ref, joined);
      }
    }
    return merged == null ? firstFields : merged;
  }

  private static Map<String, LocalField> joinedFields(Map<String, LocalField> left, Map<String, LocalField> right,
                                                       Set<String> leftLazy, Set<String> rightLazy) {
    var leftByName = caseInsensitiveFields(left);
    var rightByName = caseInsensitiveFields(right);
    var leftNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    leftNames.addAll(leftByName.keySet());
    leftNames.addAll(leftLazy);
    var rightNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    rightNames.addAll(rightByName.keySet());
    rightNames.addAll(rightLazy);

    var names = new LinkedHashSet<>(left.keySet());
    names.addAll(right.keySet());
    names.addAll(leftLazy);
    names.addAll(rightLazy);
    var seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    var joined = new LinkedHashMap<String, LocalField>();
    for (var name : names) {
      if (!seen.add(name)) {
        continue;
      }
      var leftField = leftByName.get(name);
      var rightField = rightByName.get(name);
      var field = leftField == null ? rightField
        : rightField == null ? leftField : LocalField.mergeAlternatives(leftField, rightField);
      if (!leftNames.contains(name) || !rightNames.contains(name)) {
        field = field == null
          ? LocalField.of(TypeSet.EMPTY.withUnknownAlternative(true))
          : new LocalField(field.types().withUnknownAlternative(true), field.description());
      }
      if (field != null) {
        joined.put(name, field);
      }
    }
    return joined;
  }

  private static Map<String, LocalField> caseInsensitiveFields(Map<String, LocalField> fields) {
    var byName = new TreeMap<String, LocalField>(String.CASE_INSENSITIVE_ORDER);
    fields.forEach((name, field) -> byName.merge(name, field, LocalField::merge));
    return byName;
  }

  static Map<TypeRef, LazyTypeSet> joinedLazyElements(TypeSet first, TypeSet second) {
    return mergedFlat(
      mapSharedOwners(first.lazyElements(), second.refs(), LazyTypeSet::requiringKnownTypes),
      mapSharedOwners(second.lazyElements(), first.refs(), LazyTypeSet::requiringKnownTypes),
      LazyTypeSet::combine);
  }

  static Map<TypeRef, Map<String, LazyField>> joinedLazyFields(TypeSet first, TypeSet second) {
    return mergedNested(
      mapSharedOwners(first.lazyFields(), second.refs(), TypeDecorations::requiringKnownFieldTypes),
      mapSharedOwners(second.lazyFields(), first.refs(), TypeDecorations::requiringKnownFieldTypes),
      LazyField::merge);
  }

  private static Map<String, LazyField> requiringKnownFieldTypes(Map<String, LazyField> fields) {
    Map<String, LazyField> updated = null;
    for (var entry : fields.entrySet()) {
      var field = entry.getValue();
      var types = field.types().requiringKnownTypes();
      if (types != field.types()) {
        if (updated == null) {
          updated = new LinkedHashMap<>(fields);
        }
        updated.put(entry.getKey(), new LazyField(types, field.description()));
      }
    }
    return updated == null ? fields : updated;
  }

  private static <V> Map<TypeRef, V> mapSharedOwners(Map<TypeRef, V> values, Set<TypeRef> otherRefs,
                                                     UnaryOperator<V> mapper) {
    Map<TypeRef, V> updated = null;
    for (var entry : values.entrySet()) {
      if (!otherRefs.contains(entry.getKey())) {
        continue;
      }
      var original = entry.getValue();
      var mapped = mapper.apply(original);
      if (mapped != original) {
        if (updated == null) {
          updated = new LinkedHashMap<>(values);
        }
        updated.put(entry.getKey(), mapped);
      }
    }
    return updated == null ? values : updated;
  }

  /** Слияние вложенных карт: сливаются и типы-ключи, и записи внутри них. */
  static <V> Map<TypeRef, Map<String, V>> mergedNested(Map<TypeRef, Map<String, V>> first,
                                                       Map<TypeRef, Map<String, V>> second,
                                                       BinaryOperator<V> merger) {
    if (first == second || second.isEmpty()) {
      return first;
    }
    if (first.isEmpty()) {
      return second;
    }
    Map<TypeRef, Map<String, V>> result = null;
    for (var entry : second.entrySet()) {
      var ref = entry.getKey();
      var incomingMap = entry.getValue();
      var existingMap = first.get(ref);
      var mergedMap = existingMap == null ? incomingMap : mergedInner(existingMap, incomingMap, merger);
      if (existingMap == null || mergedMap != existingMap) {
        if (result == null) {
          result = new LinkedHashMap<>(first);
        }
        result.put(ref, mergedMap);
      }
    }
    return result == null ? first : result;
  }

  private static <V> Map<String, V> mergedInner(Map<String, V> first, Map<String, V> second,
                                                BinaryOperator<V> merger) {
    if (first == second || second.isEmpty()) {
      return first;
    }
    if (first.isEmpty()) {
      return second;
    }
    Map<String, V> result = null;
    for (var entry : second.entrySet()) {
      var name = entry.getKey();
      var incoming = entry.getValue();
      var existing = first.get(name);
      var merged = existing == null ? incoming : merger.apply(existing, incoming);
      if (existing == null || merged != existing) {
        if (result == null) {
          result = new LinkedHashMap<>(first);
        }
        result.put(name, merged);
      }
    }
    return result == null ? first : result;
  }

  /** Замена ключей плоской карты: сошедшиеся в один ключ значения сливаются. */
  static <V> Map<TypeRef, V> mapKeys(Map<TypeRef, V> source, UnaryOperator<TypeRef> mapper,
                                     BinaryOperator<V> merger, UnaryOperator<V> valueMapper) {
    if (source.isEmpty()) {
      return source;
    }
    var result = new LinkedHashMap<TypeRef, V>();
    source.forEach((TypeRef ref, V value) -> result.merge(mapper.apply(ref), valueMapper.apply(value), merger));
    return result;
  }

  /** Замена ключей вложенной карты: значения по совпавшим именам сливаются. */
  static <V> Map<TypeRef, Map<String, V>> mapNestedKeys(Map<TypeRef, Map<String, V>> source,
                                                        UnaryOperator<TypeRef> mapper,
                                                        BinaryOperator<V> merger,
                                                        UnaryOperator<V> valueMapper) {
    if (source.isEmpty()) {
      return source;
    }
    var result = new LinkedHashMap<TypeRef, Map<String, V>>();
    source.forEach((TypeRef ref, Map<String, V> entries) -> {
      var target = result.computeIfAbsent(mapper.apply(ref), key -> new LinkedHashMap<>());
      entries.forEach((String name, V value) -> target.merge(name, valueMapper.apply(value), merger));
    });
    return result;
  }

  /** Карта без записей по отсеянным типам. */
  static <V> Map<TypeRef, V> filterByKey(Map<TypeRef, V> source, Predicate<TypeRef> keep) {
    if (source.isEmpty()) {
      return source;
    }
    var copy = new LinkedHashMap<TypeRef, V>();
    for (var entry : source.entrySet()) {
      if (keep.test(entry.getKey())) {
        copy.put(entry.getKey(), entry.getValue());
      }
    }
    return copy;
  }
}
