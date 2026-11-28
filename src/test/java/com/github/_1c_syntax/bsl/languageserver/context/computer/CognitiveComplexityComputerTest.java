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
package com.github._1c_syntax.bsl.languageserver.context.computer;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class CognitiveComplexityComputerTest {

  @Autowired
  private ObjectProvider<CognitiveComplexityComputer> computerObjectProvider;

  private static final String MODULE = """
    Перем А;
    Если А И А ИЛИ А Тогда
      А = 1;
    КонецЕсли;
    Процедура Тест(Х)
      Если Х И Х ИЛИ Х Тогда
        Для Каждого Э Из Х Цикл
          Тест(Э);
        КонецЦикла;
      ИначеЕсли Х Тогда
        Пока Х Цикл
          Х = ?(Х, 1, 2);
        КонецЦикла;
      Иначе
        Попытка
          Перейти ~М;
        Исключение
        КонецПопытки;
      КонецЕсли;
    КонецПроцедуры
    Б = ?(А, 1, 2);
    """;

  @Test
  void secondaryLocationsAndModuleTotals() {
    // given
    var documentContext = TestUtils.getDocumentContext(MODULE);

    // when
    var data = computerObjectProvider.getObject(documentContext).compute();

    // then
    var method = documentContext.getSymbolTree().getMethods().getFirst();
    assertThat(data.methodsComplexity()).containsEntry(method, 16);
    assertThat("method: " + render(data.methodsComplexitySecondaryLocations().get(method))
      + " | module: " + render(data.fileBlockComplexitySecondaryLocations())
      + " | file=" + data.fileComplexity() + " block=" + data.fileCodeBlockComplexity()).isEqualTo(
      "method: 5:2 +1; 5:9 +1; 5:13 +1; 6:4 +2 (nesting = 1); 7:6 +1; 9:2 +1; 10:4 +2 (nesting = 1); "
        + "11:10 +3 (nesting = 2); 13:2 +1; 15:6 +1; 16:4 +2 (nesting = 1)"
        + " | module: 1:0 +1; 1:7 +1; 1:11 +1; 20:4 +1 | file=20 block=4");
  }

  private static String render(List<ComplexitySecondaryLocation> locations) {
    return locations.stream()
      .map(location -> location.range().getStart().getLine() + ":" + location.range().getStart().getCharacter()
        + " " + location.message())
      .collect(Collectors.joining("; "));
  }

  @Test
  void compute() {
    // given
    DocumentContext documentContext
      = TestUtils.getDocumentContextFromFile("./src/test/resources/context/computer/CognitiveComplexityComputerTest.bsl");

    // when
    Computer<ComplexityData> cognitiveComplexityComputer = computerObjectProvider.getObject(documentContext);
    ComplexityData data = cognitiveComplexityComputer.compute();
    final Map<MethodSymbol, Integer> methodsComplexity = data.methodsComplexity();

    //then
    MethodSymbol example1 = documentContext.getSymbolTree().getMethods().getFirst();
    Integer example1Complexity = methodsComplexity.get(example1);
    assertThat(example1Complexity).isEqualTo(19);

    MethodSymbol example2 = documentContext.getSymbolTree().getMethods().get(1);
    Integer example2Complexity = methodsComplexity.get(example2);
    assertThat(example2Complexity).isEqualTo(33);

    MethodSymbol example3 = documentContext.getSymbolTree().getMethods().get(2);
    Integer example3Complexity = methodsComplexity.get(example3);
    assertThat(example3Complexity).isEqualTo(20);

    MethodSymbol example4 = documentContext.getSymbolTree().getMethods().get(3);
    Integer example4Complexity = methodsComplexity.get(example4);
    assertThat(example4Complexity).isEqualTo(15);
  }
}