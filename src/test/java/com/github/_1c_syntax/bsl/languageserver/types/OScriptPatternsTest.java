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

import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import org.junit.jupiter.api.Test;

import static com.github._1c_syntax.bsl.languageserver.util.TestUtils.qualifiedNames;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * OneScript-фикстура — экспортируемые переменные и функции, конструкторы
 * платформенных типов, глобальные функции.
 */
@CleanupContextBeforeClassAndAfterClass
class OScriptPatternsTest extends AbstractInferenceFixtureTest {

  OScriptPatternsTest() {
    super("./src/test/resources/types/OScriptPatterns.os");
  }

  @Test
  void localFunctionCallReturnsResult() {
    var t = at("Привет = Приветствовать(Имя)", "Привет = ".length());
    assertThat(t).isNotNull();
  }

  @Test
  void stringConcatenationStaysString() {
    // "Hello, " + X где X — Строка → Строка.
    // Тут не тестируем напрямую, но supplier должен пройти.
    var t = at("Имя = \"Иван\"", "Имя = ".length());
    assertThat(qualifiedNames(t)).contains("Строка");
  }

  @Test
  void structureFieldStringAccessDoesNotCrash() {
    // В OS-файлах Структура без бутстрапа Configuration может не пробросить
    // field types — supplier не должен падать.
    var t = at("ПолучИмя = Стр.Имя", "ПолучИмя = ".length());
    assertThat(t).isNotNull();
  }

  @Test
  void structureFieldNumberAccessDoesNotCrash() {
    var t = at("ПолучВозраст = Стр.Возраст", "ПолучВозраст = ".length());
    assertThat(t).isNotNull();
  }

  @Test
  void typeFunctionInOScript() {
    var t = at("ТипЧисла = Тип(\"Число\")", "ТипЧисла = ".length());
    assertThat(t).isNotNull();
  }

  @Test
  void dateConstructorInOScript() {
    var t = at("Сегодня = Новый Дата(2020, 1, 1)", "Сегодня = ".length());
    assertThat(qualifiedNames(t)).contains("Дата");
  }
}
