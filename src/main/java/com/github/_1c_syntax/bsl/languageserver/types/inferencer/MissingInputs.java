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

import com.github._1c_syntax.bsl.languageserver.types.index.MethodDeclarationKey;
import com.github._1c_syntax.bsl.languageserver.types.index.SymbolTypeIndex.ReturnTypeInputs;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Недостающие входы отдельного расчёта вывода типов. */
final class MissingInputs {
  /** Недостающие возвраты. {@code null} допускает другую причину неполноты. */
  private @Nullable Map<MethodDeclarationKey, ReturnTypeInputs> methods;
  private boolean incompleteCell;

  MissingInputs() {
    methods = new HashMap<>();
  }

  void noteUnavailable() {
    methods = null;
  }

  void noteIncompleteCell() {
    incompleteCell = true;
  }

  boolean hasIncompleteCell() {
    return incompleteCell;
  }

  boolean hasOtherMissingInputs() {
    return methods == null || !methods.isEmpty();
  }

  void remember(ReturnTypeInputs inputs) {
    if (methods == null) {
      return;
    }

    var previous = methods.putIfAbsent(new MethodDeclarationKey(inputs.method()), inputs);
    if (previous != null && !previous.sameSources(inputs)) {
      methods = null;
    }
  }

  void inherit(MissingInputs inherited) {
    var sources = inherited.methods;
    inherit(sources == null ? null : sources.values(), inherited.incompleteCell);
  }

  void inherit(@Nullable Collection<ReturnTypeInputs> inherited, boolean incomplete) {
    incompleteCell |= incomplete;
    if (inherited == null) {
      methods = null;
    } else {
      inherited.forEach(this::remember);
    }
  }

  static void inheritSnapshot(InferenceContext context, @Nullable List<ReturnTypeInputs> missing,
                              boolean incompleteCell) {
    if (missing == null || !missing.isEmpty() || incompleteCell) {
      context.missingInputs().inherit(missing, incompleteCell);
    }
  }

  /** Снимок недостающих входов сохраняет причину неполноты при повторном чтении результата. */
  static @Nullable List<ReturnTypeInputs> snapshot(InferenceContext context) {
    if (context.flowSession.cellsIncomplete()) {
      return null;
    }

    var missing = context.existingMissingInputs();
    if (missing == null) {
      return List.of();
    }

    var methods = missing.methods;
    return methods == null ? null : List.copyOf(methods.values());
  }

  /** Только перечисленные возвращаемые значения мешают завершению; null сохраняет прочую неполноту. */
  static @Nullable List<ReturnTypeInputs> incompleteMethodReturns(InferenceContext context) {
    if (!context.sawMissing() && !context.failed) {
      return List.of();
    }
    if (context.hasIncompleteCellInput() || context.failed || context.depthCut || context.bodyInFlowCut) {
      return null;
    }

    var methods = snapshot(context);
    return methods == null || methods.isEmpty() ? null : methods;
  }
}
