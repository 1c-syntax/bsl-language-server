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
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.SDBLLexer;
import com.github._1c_syntax.bsl.parser.SDBLParser;
import org.eclipse.lsp4j.DocumentHighlight;
import org.eclipse.lsp4j.DocumentHighlightParams;
import java.util.Optional;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Поставщик подсветки для конструкции ВЫБОР/КОГДА/ТОГДА/ИНАЧЕ/КОНЕЦ в SDBL-запросах.
 * <p>
 * При клике на любое ключевое слово конструкции CASE подсвечиваются все связанные:
 * CASE/WHEN/THEN/ELSE/END (ВЫБОР/КОГДА/ТОГДА/ИНАЧЕ/КОНЕЦ).
 */
@Component
public class SDBLCaseDocumentHighlightSupplier extends AbstractSDBLDocumentHighlightSupplier {

  @Override
  public List<DocumentHighlight> getDocumentHighlight(
    DocumentHighlightParams params,
    DocumentContext documentContext,
    Optional<TerminalNodeInfo> terminalNodeInfo
  ) {
    var position = params.getPosition();

    var tokenInfo = findTokenInQueries(position, documentContext);
    if (tokenInfo.isEmpty()) {
      return Collections.emptyList();
    }

    var info = tokenInfo.get();
    var tokenType = info.token().getType();

    if (!isCaseKeyword(tokenType)) {
      return Collections.emptyList();
    }

    // Ищем caseExpression в AST запроса
    var ast = info.tokenizer().getAst();
    // По найденному токену, а не по курсору: курсор может стоять сразу за «КОНЕЦ», за концом
    // выражения.
    return Trees.findInnermostEnclosing(ast, Ranges.create(info.token()).getStart(),
        SDBLParser.CaseExpressionContext.class)
      .map(this::highlightCaseExpression)
      .orElse(Collections.emptyList());
  }

  private boolean isCaseKeyword(int tokenType) {
    return tokenType == SDBLLexer.CASE
      || tokenType == SDBLLexer.WHEN
      || tokenType == SDBLLexer.THEN
      || tokenType == SDBLLexer.ELSE
      || tokenType == SDBLLexer.END;
  }

  private List<DocumentHighlight> highlightCaseExpression(SDBLParser.CaseExpressionContext caseCtx) {
    List<DocumentHighlight> highlights = new ArrayList<>();

    // CASE/ВЫБОР
    addTerminalHighlight(highlights, caseCtx.CASE());

    // WHEN/КОГДА и THEN/ТОГДА для каждой ветки
    for (var branch : caseCtx.caseBranch()) {
      addTerminalHighlight(highlights, branch.WHEN());
      addTerminalHighlight(highlights, branch.THEN());
    }

    // ELSE/ИНАЧЕ (если есть elseExp, значит есть ELSE)
    if (caseCtx.elseExp != null) {
      addTerminalHighlight(highlights, caseCtx.ELSE());
    }

    // END/КОНЕЦ
    addTerminalHighlight(highlights, caseCtx.END());

    return highlights;
  }
}

