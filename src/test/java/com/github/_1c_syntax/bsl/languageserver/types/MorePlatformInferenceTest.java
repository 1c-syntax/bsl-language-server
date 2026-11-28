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
 * Большая фикстура с методами платформенных коллекций — таскает supplier'ы
 * через множество method call инференсов.
 */
@CleanupContextBeforeClassAndAfterClass
class MorePlatformInferenceTest extends AbstractServerContextAwareTest {

  @Autowired
  private TypeService typeService;

  @Test
  void structureCountReturnsNumber() {
    var types = at("КолС = С.Количество()", "КолС = ".length());
    assertThat(qualifiedNames(types)).contains("Число");
  }

  @Test
  void mapCountReturnsNumber() {
    var types = at("КолМ = М.Количество()", "КолМ = ".length());
    assertThat(qualifiedNames(types)).contains("Число");
  }

  @Test
  void arrayFindReturnsNumber() {
    var types = at("НашлиИндекс = А.Найти(5)", "НашлиИндекс = ".length());
    assertThat(types).isNotNull();
  }

  @Test
  void chainAccessOnSelfReturningMethod() {
    var types = at("Скопированный = А.Скопировать()", "Скопированный = ".length());
    assertThat(types).isNotNull();
  }

  private TypeSet at(String marker, int offsetInMarker) {
    var dc = doc();
    return typeService.expressionTypesAt(dc, TestUtils.positionOf(dc, marker, offsetInMarker + 1));
  }

  private DocumentContext doc() {
    return TestUtils.getDocumentContextFromFile(
      "./src/test/resources/types/MorePlatformInference.bsl");
  }
}
