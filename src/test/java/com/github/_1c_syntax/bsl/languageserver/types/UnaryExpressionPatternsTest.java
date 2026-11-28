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
package com.github._1c_syntax.bsl.languageserver.types;

import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Optional;

import static com.github._1c_syntax.bsl.languageserver.util.TestUtils.qualifiedNames;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Унарные выражения: -/+/НЕ в разных позициях и комбинациях.
 */
@CleanupContextBeforeClassAndAfterClass
class UnaryExpressionPatternsTest extends AbstractServerContextAwareTest {

  @Autowired
  private TypeService typeService;

  @Test
  void simpleUnaryMinus() {
    var t = at("А = -10", "А = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Число");
  }

  @Test
  void doubleUnaryMinus() {
    var t = at("Б = -(-20)", "Б = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Число");
  }

  @Test
  void unaryMinusOnVariable() {
    var t = at("В = -А", "В = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Число");
  }

  @Test
  void unaryMinusOnExpression() {
    var t = at("Г = -(А + Б)", "Г = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Число");
  }

  @Test
  void simpleUnaryPlus() {
    var t = at("Д = +10", "Д = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Число");
  }

  @Test
  void simpleNot() {
    var t = at("З = НЕ Истина", "З = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Булево");
  }

  @Test
  void notOnComparison() {
    var t = at("К = НЕ (10 > 5)", "К = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Булево");
  }

  @Test
  void notOnLogicalExpression() {
    var t = at("М = НЕ (Истина И Ложь)", "М = ".length());
    assertThat(qualifiedNames(t)).containsExactly("Булево");
  }

  @Test
  void unaryMinusInBinop() {
    var t = at("Н = -10 + 20", "Н = ".length());
    assertThat(qualifiedNames(t)).contains("Число");
  }

  @Test
  void notInTernary() {
    var t = at("Т = ?(НЕ Ложь, \"первая\", \"вторая\")", "Т = ".length());
    assertThat(qualifiedNames(t)).contains("Строка");
  }

  @Test
  void memberResolvesUnderNot() {
    var member = memberAt("У1 = НЕ Массив.Найти(1)", "У1 = НЕ Массив.".length());
    assertThat(member).isPresent();
    assertThat(member.orElseThrow().descriptor().name()).isEqualTo("Найти");
  }

  @Test
  void memberResolvesUnderUnaryMinus() {
    var member = memberAt("У2 = -Массив.Количество()", "У2 = -Массив.".length());
    assertThat(member).isPresent();
    assertThat(member.orElseThrow().descriptor().name()).isEqualTo("Количество");
  }

  private Optional<TypeService.TypedMember> memberAt(String marker, int offsetInMarker) {
    return typeService.memberAt(doc(), positionOf(marker, offsetInMarker));
  }

  private TypeSet at(String marker, int offsetInMarker) {
    return typeService.expressionTypesAt(doc(), positionOf(marker, offsetInMarker));
  }

  private Position positionOf(String marker, int offsetInMarker) {
    var content = doc().getContent();
    int markerStart = content.indexOf(marker);
    int targetOffset = markerStart + offsetInMarker;
    int lineStart = content.lastIndexOf('\n', targetOffset) + 1;
    int line = content.substring(0, targetOffset).split("\n").length - 1;
    int charInLine = targetOffset - lineStart;
    return new Position(line, charInLine + 1);
  }

  private DocumentContext doc() {
    return TestUtils.getDocumentContextFromFile(
      "./src/test/resources/types/UnaryExpressionPatterns.bsl");
  }
}
