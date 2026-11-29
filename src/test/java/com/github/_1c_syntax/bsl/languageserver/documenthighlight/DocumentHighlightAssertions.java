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

import org.eclipse.lsp4j.DocumentHighlight;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Проверки подсветок в тестах поставщиков подсветки.
 */
final class DocumentHighlightAssertions {

  private DocumentHighlightAssertions() {
  }

  /**
   * Среди подсветок есть подсветка с указанным диапазоном.
   *
   * @param highlights подсветки
   * @param startLine  строка начала диапазона
   * @param startChar  символ начала диапазона
   * @param endLine    строка конца диапазона
   * @param endChar    символ конца диапазона
   */
  static void assertHighlightRange(
    List<DocumentHighlight> highlights,
    int startLine, int startChar,
    int endLine, int endChar
  ) {
    var expectedRange = new Range(
      new Position(startLine, startChar),
      new Position(endLine, endChar)
    );
    assertThat(highlights)
      .extracting(DocumentHighlight::getRange)
      .contains(expectedRange);
  }
}
