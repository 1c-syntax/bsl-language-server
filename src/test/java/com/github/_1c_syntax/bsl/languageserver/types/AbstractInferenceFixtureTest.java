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
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Тест вывода типов по одной фикстуре: тип выражения ищется по фрагменту её текста.
 */
public abstract class AbstractInferenceFixtureTest extends AbstractServerContextAwareTest {

  @Autowired
  protected TypeService typeService;

  private final String fixturePath;

  /**
   * @param fixturePath путь к файлу фикстуры
   */
  protected AbstractInferenceFixtureTest(String fixturePath) {
    this.fixturePath = fixturePath;
  }

  /**
   * Документ фикстуры.
   *
   * @return документ, прочитанный из файла фикстуры
   */
  protected DocumentContext doc() {
    return TestUtils.getDocumentContextFromFile(fixturePath);
  }

  /**
   * Типы выражения, которое начинается на смещении {@code offsetInMarker} от начала фрагмента
   * {@code marker}: курсор ставится на символ внутрь выражения.
   *
   * @param marker         фрагмент текста фикстуры
   * @param offsetInMarker смещение начала выражения от начала фрагмента
   * @return типы выражения
   */
  protected TypeSet at(String marker, int offsetInMarker) {
    var dc = doc();
    return typeService.expressionTypesAt(dc, TestUtils.positionOf(dc, marker, offsetInMarker + 1));
  }
}
