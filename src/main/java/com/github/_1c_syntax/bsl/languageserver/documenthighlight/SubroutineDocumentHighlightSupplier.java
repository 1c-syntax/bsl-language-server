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
package com.github._1c_syntax.bsl.languageserver.documenthighlight;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.eclipse.lsp4j.DocumentHighlight;
import org.eclipse.lsp4j.DocumentHighlightParams;
import java.util.Optional;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Поставщик подсветки для процедур и функций (Procedure/EndProcedure, Function/EndFunction).
 * <p>
 * При клике на ключевое слово Процедура/Функция или КонецПроцедуры/КонецФункции
 * подсвечивается соответствующее парное ключевое слово.
 */
@Component
public class SubroutineDocumentHighlightSupplier extends AbstractASTDocumentHighlightSupplier {

  private static final Set<Integer> METHOD_RULES = Set.of(BSLParser.RULE_procedure, BSLParser.RULE_function);

  @Override
  public List<DocumentHighlight> getDocumentHighlight(
    DocumentHighlightParams params,
    DocumentContext documentContext,
    Optional<TerminalNodeInfo> terminalNodeInfo
  ) {
    if (terminalNodeInfo.isEmpty()) {
      return Collections.emptyList();
    }

    if (!isSubroutineKeyword(terminalNodeInfo.get().tokenType())) {
      return Collections.emptyList();
    }

    // Метод ищется от найденного ключевого слова, а не по курсору: курсор может стоять сразу
    // за последним токеном метода (за «КонецПроцедуры»), за концом его диапазона. Подсвечивается
    // только метод, у которого есть символ.
    var parent = (ParserRuleContext) terminalNodeInfo.get().terminalNode().getParent();
    if (documentContext.getSymbolTree().getEnclosingMethodSymbol(parent).isEmpty()) {
      return Collections.emptyList();
    }

    List<DocumentHighlight> highlights = new ArrayList<>();
    switch (Trees.getAncestorOrSelfByRuleIndex(parent, METHOD_RULES)) {
      case BSLParser.FunctionContext function -> {
        addTokenHighlight(highlights, function.funcDeclaration().FUNCTION_KEYWORD());
        addTokenHighlight(highlights, function.ENDFUNCTION_KEYWORD());
      }
      case BSLParser.ProcedureContext procedure -> {
        addTokenHighlight(highlights, procedure.procDeclaration().PROCEDURE_KEYWORD());
        addTokenHighlight(highlights, procedure.ENDPROCEDURE_KEYWORD());
      }
      case null, default -> {
        // ключевое слово метода вне процедуры и функции не встречается
      }
    }
    return highlights;
  }

  private boolean isSubroutineKeyword(int tokenType) {
    return tokenType == BSLParser.PROCEDURE_KEYWORD
      || tokenType == BSLParser.ENDPROCEDURE_KEYWORD
      || tokenType == BSLParser.FUNCTION_KEYWORD
      || tokenType == BSLParser.ENDFUNCTION_KEYWORD;
  }
}

