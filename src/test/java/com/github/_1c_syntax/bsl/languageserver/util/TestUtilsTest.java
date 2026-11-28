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
package com.github._1c_syntax.bsl.languageserver.util;

import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUtilsTest {

  private static final String CONTENT = "Процедура Тест()\n\tА = 1;\nБ = А + 2;\nКонецПроцедуры\n";

  @Test
  void positionOfPointsInsideMarkerLine() {
    assertThat(TestUtils.positionOf(CONTENT, "А = 1", "А = ".length()))
      .isEqualTo(new Position(1, 5));
  }

  @Test
  void positionOfMarkerAtLineStart() {
    assertThat(TestUtils.positionOf(CONTENT, "Б = А", 0))
      .isEqualTo(new Position(2, 0));
  }

  @Test
  void positionOfOffsetPastLineEndMovesToNextLine() {
    assertThat(TestUtils.positionOf(CONTENT, "1;\n", "1;\n".length()))
      .isEqualTo(new Position(2, 0));
  }

  @Test
  void positionAtEndOfContentIsAfterLastLine() {
    assertThat(TestUtils.positionAt(CONTENT, CONTENT.length()))
      .isEqualTo(new Position(4, 0));
  }

  @Test
  void positionAtStartOfContent() {
    assertThat(TestUtils.positionAt(CONTENT, 0))
      .isEqualTo(new Position(0, 0));
  }

  @Test
  void lastSegmentOfRhsIsAfterLastDotOutsideLiteral() {
    var content = "Ф = ПолучитьФорму(\"Документ.Д1.Форма.Ф\").Элементы;\n";

    assertThat(TestUtils.positionOfLastSegmentOfRhs(content, "Ф"))
      .isEqualTo(new Position(0, content.indexOf("Элементы")));
  }

  @Test
  void lastSegmentOfRhsWithoutDotIsRhsStart() {
    var content = "А.Б = 1;\nВ = Г;\n";

    assertThat(TestUtils.positionOfLastSegmentOfRhs(content, "В"))
      .isEqualTo(new Position(1, "В = ".length()));
  }

  @Test
  void lastSegmentOfRhsWithMissingAssignmentFails() {
    assertThatThrownBy(() -> TestUtils.positionOfLastSegmentOfRhs(CONTENT, "В"))
      .isInstanceOf(AssertionError.class)
      .hasMessageContaining("В = ");
  }

  @Test
  void positionOfMissingMarkerFails() {
    assertThatThrownBy(() -> TestUtils.positionOf(CONTENT, "В = 3", 0))
      .isInstanceOf(AssertionError.class)
      .hasMessageContaining("В = 3");
  }
}
