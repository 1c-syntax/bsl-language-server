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

import static com.github._1c_syntax.bsl.languageserver.util.TestUtils.qualifiedNames;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Поток-API типы: JSON/XML, HTTP, Запрос, Файл, ТекстовыйДокумент. Конструкторы
 * и методы должны корректно резолвиться или supplier должен не падать.
 */
@CleanupContextBeforeClassAndAfterClass
class StreamingApiPatternsTest extends AbstractServerContextAwareTest {

  @Autowired
  private TypeService typeService;

  @Test
  void jsonWriterConstructor() {
    var t = at("ЗапJSON = Новый ЗаписьJSON", "ЗапJSON = ".length());
    assertThat(qualifiedNames(t)).contains("ЗаписьJSON");
  }

  @Test
  void jsonReaderConstructor() {
    var t = at("ЧтJSON = Новый ЧтениеJSON", "ЧтJSON = ".length());
    assertThat(qualifiedNames(t)).contains("ЧтениеJSON");
  }

  @Test
  void xmlWriterConstructor() {
    var t = at("ЗапXML = Новый ЗаписьXML", "ЗапXML = ".length());
    assertThat(qualifiedNames(t)).contains("ЗаписьXML");
  }

  @Test
  void xmlReaderConstructor() {
    var t = at("ЧтXML = Новый ЧтениеXML", "ЧтXML = ".length());
    assertThat(qualifiedNames(t)).contains("ЧтениеXML");
  }

  @Test
  void queryConstructor() {
    var t = at("Запрос = Новый Запрос", "Запрос = ".length());
    assertThat(qualifiedNames(t)).contains("Запрос");
  }

  @Test
  void textDocumentConstructor() {
    var t = at("ТекстДок = Новый ТекстовыйДокумент", "ТекстДок = ".length());
    assertThat(qualifiedNames(t)).contains("ТекстовыйДокумент");
  }

  @Test
  void fileConstructor() {
    var t = at("Файл = Новый Файл(\"/tmp/test.txt\")", "Файл = ".length());
    assertThat(qualifiedNames(t)).contains("Файл");
  }

  @Test
  void httpConnectionConstructor() {
    var t = at("Соед = Новый HTTPСоединение(\"example.com\")", "Соед = ".length());
    assertThat(t).isNotNull();
  }

  private TypeSet at(String marker, int offsetInMarker) {
    var dc = doc();
    var content = dc.getContent();
    int markerStart = content.indexOf(marker);
    int targetOffset = markerStart + offsetInMarker;
    int lineStart = content.lastIndexOf('\n', targetOffset) + 1;
    int line = content.substring(0, targetOffset).split("\n").length - 1;
    int charInLine = targetOffset - lineStart;
    return typeService.expressionTypesAt(dc, new Position(line, charInLine + 1));
  }

  private DocumentContext doc() {
    return TestUtils.getDocumentContextFromFile(
      "./src/test/resources/types/StreamingApiPatterns.bsl");
  }
}
