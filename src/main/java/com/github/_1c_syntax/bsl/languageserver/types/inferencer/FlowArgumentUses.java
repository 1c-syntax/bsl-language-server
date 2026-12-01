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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.function.Predicate;

/** Передача значения из локального окружения через аргумент вызова. */
final class FlowArgumentUses {
  private FlowArgumentUses() {
  }

  /** Проверить передачу параметра целиком или любого обращения, начинающегося с него. */
  static boolean escapes(DocumentContext document, BSLParser.CodeBlockContext body, VariableSymbol variable,
                         Predicate<ParserRuleContext> reachable, boolean directOnly) {
    for (var node : Trees.<ParserRuleContext>findAllRuleNodes(body, BSLParser.RULE_callParam)) {
      if (!reachable.test(node)) {
        continue;
      }
      for (var identifier : Trees.findAllTokenNodes(node, BSLParser.IDENTIFIER)) {
        if (isArgumentUse(identifier, variable.getName(), directOnly)
          && document.getSymbolTreeNoLock().getVariableSymbolInScope(body, identifier.getText()).orElse(null) == variable) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean isArgumentUse(ParseTree identifier, String name, boolean directOnly) {
    if (!(identifier.getParent() instanceof BSLParser.ComplexIdentifierContext complex)
      || complex.IDENTIFIER() != identifier || !identifier.getText().equalsIgnoreCase(name)) {
      return false;
    }
    return !directOnly || complex.modifier().isEmpty();
  }
}
