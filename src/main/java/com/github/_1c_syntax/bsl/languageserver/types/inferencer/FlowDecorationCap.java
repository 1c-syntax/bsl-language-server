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

import com.github._1c_syntax.bsl.languageserver.types.model.LocalField;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ограничение глубины вложенности декораций {@link TypeSet} при итеративном расчёте потока.
 * <p>
 * При циклических мутациях открытых объектов данных ({@code Структура.Вставить}, {@code Соответствие.Вставить})
 * через циклы или переменные модуля вложенность декораций растёт на каждом проходе без ограничения,
 * что приводит к экспоненциальному росту деревьев {@link TypeSet}. Ограничение глубины сохраняет
 * головные типы и неглубокие поля без изменений и гарантирует сходимость неподвижной точки.
 */
final class FlowDecorationCap {

  static final int MAX_DEPTH = 3;

  private FlowDecorationCap() {
    // утилитный класс
  }

  /**
   * Ограничить глубину вложенных декораций {@code types} значением {@link #MAX_DEPTH}.
   * Возвращает исходный экземпляр без аллокаций, если глубина уже в пределах порога.
   */
  static TypeSet cap(TypeSet types) {
    if (!hasNestedDecorations(types)) {
      return types;
    }
    return cap(types, MAX_DEPTH, new DepthMemo());
  }

  /**
   * Быстрая линейная проверка уровня 1 без рекурсии и аллокаций: если ни у одного прямого
   * дочернего набора нет собственных декораций, глубина заведомо не превышает 1 ({@code <= MAX_DEPTH}).
   */
  private static boolean hasNestedDecorations(TypeSet types) {
    if (!hasDecorations(types)) {
      return false;
    }
    for (var element : types.elementTypes().values()) {
      if (hasDecorations(element)) {
        return true;
      }
    }
    for (var fields : types.localFields().values()) {
      for (var field : fields.values()) {
        if (hasDecorations(field.types())) {
          return true;
        }
      }
    }
    for (var described : types.describedTypes().values()) {
      if (hasDecorations(described)) {
        return true;
      }
    }
    return false;
  }

  private static TypeSet cap(TypeSet types, int remainingDepth, DepthMemo memo) {
    if (!hasDecorations(types)) {
      return types;
    }
    if (remainingDepth <= 0) {
      return TypeSet.of(types.refs());
    }
    var cached = memo.get(remainingDepth, types);
    if (cached != null) {
      return cached;
    }
    var nextDepth = remainingDepth - 1;
    var elements = capFlat(types.elementTypes(), nextDepth, memo);
    var fields = capFields(types.localFields(), nextDepth, memo);
    var described = capFlat(types.describedTypes(), nextDepth, memo);
    var result = (elements == types.elementTypes()
      && fields == types.localFields()
      && described == types.describedTypes())
      ? types
      : new TypeSet(types.refs(), elements, fields, types.lazyElements(), types.lazyFields(), described);
    memo.put(remainingDepth, types, result);
    return result;
  }

  private static Map<TypeRef, TypeSet> capFlat(Map<TypeRef, TypeSet> source, int depth, DepthMemo memo) {
    if (source.isEmpty()) {
      return source;
    }
    Map<TypeRef, TypeSet> updated = null;
    for (var entry : source.entrySet()) {
      var capped = cap(entry.getValue(), depth, memo);
      if (capped != entry.getValue()) {
        if (updated == null) {
          updated = new LinkedHashMap<>(source);
        }
        updated.put(entry.getKey(), capped);
      }
    }
    return updated == null ? source : updated;
  }

  private static Map<TypeRef, Map<String, LocalField>> capFields(
    Map<TypeRef, Map<String, LocalField>> source,
    int depth,
    DepthMemo memo
  ) {
    if (source.isEmpty()) {
      return source;
    }
    Map<TypeRef, Map<String, LocalField>> updated = null;
    for (var entry : source.entrySet()) {
      var inner = capInnerFields(entry.getValue(), depth, memo);
      if (inner != entry.getValue()) {
        if (updated == null) {
          updated = new LinkedHashMap<>(source);
        }
        updated.put(entry.getKey(), inner);
      }
    }
    return updated == null ? source : updated;
  }

  private static Map<String, LocalField> capInnerFields(
    Map<String, LocalField> source,
    int depth,
    DepthMemo memo
  ) {
    Map<String, LocalField> updated = null;
    for (var entry : source.entrySet()) {
      var field = entry.getValue();
      var cappedTypes = cap(field.types(), depth, memo);
      if (cappedTypes != field.types()) {
        if (updated == null) {
          updated = new LinkedHashMap<>(source);
        }
        updated.put(entry.getKey(), new LocalField(cappedTypes, field.description()));
      }
    }
    return updated == null ? source : updated;
  }

  private static final class DepthMemo {
    private @Nullable Map<TypeSet, TypeSet> d1;
    private @Nullable Map<TypeSet, TypeSet> d2;
    private @Nullable Map<TypeSet, TypeSet> d3;

    private DepthMemo() {
      // создаётся лениво при глубине декораций >= 2
    }

    private @Nullable Map<TypeSet, TypeSet> existingBucket(int depth) {
      return switch (depth) {
        case 1 -> d1;
        case 2 -> d2;
        default -> d3;
      };
    }

    private Map<TypeSet, TypeSet> bucket1() {
      if (d1 == null) {
        d1 = new IdentityHashMap<>();
      }
      return d1;
    }

    private Map<TypeSet, TypeSet> bucket2() {
      if (d2 == null) {
        d2 = new IdentityHashMap<>();
      }
      return d2;
    }

    private Map<TypeSet, TypeSet> bucket3() {
      if (d3 == null) {
        d3 = new IdentityHashMap<>();
      }
      return d3;
    }

    private Map<TypeSet, TypeSet> bucket(int depth) {
      return switch (depth) {
        case 1 -> bucket1();
        case 2 -> bucket2();
        default -> bucket3();
      };
    }

    @Nullable
    TypeSet get(int depth, TypeSet key) {
      var bucket = existingBucket(depth);
      return bucket == null ? null : bucket.get(key);
    }

    void put(int depth, TypeSet key, TypeSet value) {
      bucket(depth).put(key, value);
    }
  }

  private static boolean hasDecorations(TypeSet types) {
    return !types.elementTypes().isEmpty()
      || !types.localFields().isEmpty()
      || !types.lazyElements().isEmpty()
      || !types.lazyFields().isEmpty()
      || !types.describedTypes().isEmpty();
  }
}
