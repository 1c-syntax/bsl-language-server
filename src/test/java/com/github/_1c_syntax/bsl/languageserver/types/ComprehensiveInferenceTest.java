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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static com.github._1c_syntax.bsl.languageserver.util.TestUtils.qualifiedNames;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Большая фикстура с множеством платформенных конструкторов и вызовов —
 * подталкивает coverage в ExpressionTypeInferencer и PlatformMethodCallInlayHintCollector.
 */
@CleanupContextBeforeClassAndAfterClass
class ComprehensiveInferenceTest extends AbstractServerContextAwareTest {

  @Autowired
  private TypeService typeService;

  @Test
  void fixedStructureFromStructureGetsBaseType() {
    var types = at("ФиксСтр = Новый ФиксированнаяСтруктура(Стр1)",
      "ФиксСтр = ".length());

    assertThat(qualifiedNames(types)).containsAnyOf("ФиксированнаяСтруктура", "FixedStructure");
  }

  @Test
  void fixedMapFromMapGetsBaseType() {
    var types = at("ФиксСоо = Новый ФиксированноеСоответствие(Со1)",
      "ФиксСоо = ".length());

    assertThat(qualifiedNames(types)).containsAnyOf("ФиксированноеСоответствие", "FixedMap");
  }

  @Test
  void fixedArrayFromArrayGetsBaseType() {
    var types = at("ФиксМасс = Новый ФиксированныйМассив(Новый Массив(1, 2))",
      "ФиксМасс = ".length());

    assertThat(qualifiedNames(types)).containsAnyOf("ФиксированныйМассив", "FixedArray");
  }

  @Test
  void dateConstructorTypedAsDate() {
    var types = at("Д1 = Новый Дата(2020, 1, 1)", "Д1 = ".length());

    assertThat(qualifiedNames(types)).containsAnyOf("Дата", "Date");
  }

  @Test
  void uuidConstructorTyped() {
    var types = at("УИД1 = Новый УникальныйИдентификатор",
      "УИД1 = ".length());

    assertThat(qualifiedNames(types)).containsAnyOf("УникальныйИдентификатор", "UUID");
  }

  private TypeSet at(String marker, int offsetInMarker) {
    var dc = doc();
    return typeService.expressionTypesAt(dc, TestUtils.positionOf(dc, marker, offsetInMarker + 1));
  }

  private DocumentContext doc() {
    return TestUtils.getDocumentContextFromFile(
      "./src/test/resources/types/ComprehensiveInference.bsl");
  }
}
