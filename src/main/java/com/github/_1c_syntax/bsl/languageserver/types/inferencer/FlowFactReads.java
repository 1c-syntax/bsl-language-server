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

import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.FlowLayout.Slot;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.Change;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.Facts;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.eclipse.lsp4j.Position;
import org.jspecify.annotations.Nullable;

import java.util.List;

/** Чтение вычисленного окружения у оператора. */
final class FlowFactReads {
  private FlowFactReads() {
  }

  static @Nullable TypeSet typeBefore(@Nullable Facts facts, ParserRuleContext statement, VariableSymbol variable) {
    if (facts == null) {
      return null;
    }
    var index = facts.indexOf(variable);
    return index == null ? null : facts.beforeStatement().getOrDefault(statement, FlowEnvironment.EMPTY).get(index);
  }

  static @Nullable TypeSet typeAt(Facts facts, Slot slot, @Nullable ParserRuleContext node, Position usePosition,
    boolean atDefinition, VariableSymbol variable, FlowInputs inputs) {
    var statement = slot.statement();
    var before = typeBefore(facts, statement, variable);
    if (before == null) {
      return null;
    }
    var change = changeOf(facts, statement, variable);
    var inclusive = node == null
      ? atDefinition
      : (change != null && change.definition() && Ranges.containsPosition(node, change.position()));
    if (!inclusive || change == null) {
      return narrowedInsideCondition(slot, usePosition, variable, before, inputs);
    }
    return change.definition()
      ? inputs.assigned().at(variable, statement, change.position())
      : inputs.mutations().apply(variable, change.position(), before);
  }

  private static TypeSet narrowedInsideCondition(Slot slot, Position position, VariableSymbol variable,
                                                TypeSet before, FlowInputs inputs) {
    if (!(slot.statement() instanceof BSLParser.ExpressionContext condition) || !FlowLayout.isCondition(slot)) {
      return before;
    }
    return inputs.narrowing().narrowBefore(variable, condition, position, before);
  }

  /** Изменение типа переменной в этом операторе; {@code null}, если его тут нет. */
  @Nullable
  private static Change changeOf(Facts facts, ParserRuleContext statement, VariableSymbol variable) {
    for (var change : facts.changesByStatement().getOrDefault(statement, List.of())) {
      if (change.variable() == variable) {
        return change;
      }
    }
    return null;
  }
}
