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
package com.github._1c_syntax.bsl.languageserver.diagnostics;

import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.utils.Absolute;
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

@CleanupContextBeforeClassAndAfterEachTestMethod
class QueryNestedFieldsByDotDiagnosticTest extends AbstractDiagnosticTest<QueryNestedFieldsByDotDiagnostic> {

  private static final String GENERIC = "Обнаружено разыменование ссылочного поля";
  private static final String COMPOSITE =
    "Поле есть у нескольких типов ссылки. Обращение через точку может привести к дополнительным соединениям";

  QueryNestedFieldsByDotDiagnosticTest() {
    super(QueryNestedFieldsByDotDiagnostic.class);
  }

  @Test
  void test() {

    List<Diagnostic> diagnostics = getDiagnostics();

    assertThat(diagnostics).hasSize(13);
    assertThat(diagnostics, true)
      .hasRange(21, 3, 21, 40) //Ошибка №1
      .hasRange(22, 3, 22, 39) //Ошибка №1
      .hasRange(23, 3, 23, 36) //Ошибка №1
      .hasRange(24, 3, 24, 43) //Ошибка №1
      .hasRange(29, 3, 29, 33) //Ошибка №7
      .hasRange(53, 6, 53, 39) //Ошибка №3
      .hasRange(53, 41, 53, 77) //Ошибка №3
      .hasRange(53, 79, 53, 116) //Ошибка №3
      .hasRange(101, 7, 101, 61) //Ошибка №2
      .hasRange(102, 7, 102, 64) //Ошибка №2
      .hasRange(103, 7, 103, 65) //Ошибка №2
      .hasRange(115, 3, 115, 82) //Ошибка №6
      .hasRange(137, 6, 137, 40); //Ошибка №8
  }

  @Test
  void checksTheRequestedFieldOnEachReferenceBeforeCombiningReturnTypes() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Цены.Объект.Код,
      | ВЫРАЗИТЬ(Цены.Объект КАК Справочник.Номенклатура).Код,
      | Цены.ВладелецЦены.Артикул
      |ИЗ РегистрСведений.ЦеныОбъектов КАК Цены
      |ГДЕ Цены.Объект ССЫЛКА Справочник.Номенклатура";
      """);

    // Оба справочника имеют Код одного типа. Из пяти возможных владельцев Артикул есть только у Номенклатуры.
    assertThat(diagnostics, true).hasSize(1)
      .hasMessageOnRange(COMPOSITE, 1, 2, 17);
  }

  @Test
  void checksStandardFieldsAgainstTheCatalogSettings() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Цены.Объект.Владелец,
      | Цены.Объект.Owner,
      | Цены.Объект.Родитель
      |ИЗ РегистрСведений.ЦеныОбъектов КАК Цены";
      """);

    // Владелец указан только у справочника Склады. Иерархии нет у обоих справочников.
    assertThat(diagnostics, true).hasSize(1)
      .hasMessageOnRange(GENERIC, 3, 2, 22);
  }

  @Test
  void checksCommonAttributesForEachReferenceTarget() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Цены.Объект.регион,
      | Цены.ВладелецЦены.Регион,
      | Остатки.Номенклатура.Регион
      |ИЗ РегистрСведений.ЦеныОбъектов КАК Цены
      | ЛЕВОЕ СОЕДИНЕНИЕ РегистрНакопления.ТоварыНаСкладах.Остатки() КАК Остатки
      | ПО Цены.Объект = Остатки.Номенклатура";
      """);

    // Регион исключён только у справочника Склады. У Объекта остаётся одна цель, у ВладельцаЦены — четыре.
    assertThat(diagnostics, true).hasSize(1)
      .hasMessageOnRange(COMPOSITE, 2, 2, 26);
  }

  @Test
  void resolvesEnglishNamesWithoutATypeFilter() {
    var diagnostics = withMetadata("""
      Query.Text = "SELECT
      | Prices.Объект.Code,
      | CAST(Prices.Объект AS Catalog.Номенклатура).Code
      |FROM InformationRegister.ЦеныОбъектов AS Prices";
      """);

    assertThat(diagnostics, true).hasSize(1)
      .hasMessageOnRange(COMPOSITE, 1, 2, 20);
  }

  @Test
  void resolvesBalanceDimensionAndKeepsVirtualTableParameterCheck() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Остатки.Номенклатура.Наименование,
      | Остатки.Номенклатура.Код
      |ИЗ РегистрНакопления.ТоварыНаСкладах.Остатки(,
      | Номенклатура.Код = &Код) КАК Остатки
      |ГДЕ Остатки.Номенклатура = &Товар";
      """);

    assertThat(diagnostics, true).hasSize(1)
      .hasMessageOnRange(GENERIC, 4, 2, 18);
  }

  @Test
  void resolvesAliasesInTheirOwnQueryAndJoin() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Цены.Объект.Код,
      | Данные.Объект.Код
      |ИЗ ВТ КАК Данные
      | ЛЕВОЕ СОЕДИНЕНИЕ РегистрСведений.ЦеныОбъектов КАК цены
      | ПО Данные.Объект = Цены.Объект
      |ГДЕ Цены.Объект В (ВЫБРАТЬ
      | Цены.Объект.Код
      | ИЗ ВТ КАК Цены)
      | И Цены.Объект.Код = &Код";
      """);

    assertThat(diagnostics, true).hasSize(4)
      .hasMessageOnRange(COMPOSITE, 1, 2, 17)
      .hasMessageOnRange(GENERIC, 2, 2, 19)
      .hasMessageOnRange(GENERIC, 7, 2, 17)
      .hasMessageOnRange(COMPOSITE, 9, 4, 19);
  }

  @Test
  void keepsGenericMessageForUnknownTargetsAndLongerPaths() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Цены.Товар.Код,
      | Цены.Объект.ИзРасширения,
      | Цены.Объект.Новый.Код
      |ИЗ РегистрСведений.ЦеныОбъектов КАК Цены";
      """);

    assertThat(diagnostics, true).hasSize(3)
      .hasMessageOnRange(GENERIC, 1, 2, 16)
      .hasMessageOnRange(GENERIC, 2, 2, 26)
      .hasMessageOnRange(GENERIC, 3, 2, 23);
  }

  @Test
  void keepsReferenceAccessSeparateFromReadingAnAttribute() {
    var diagnostics = withMetadata("""
      Запрос.Текст = "ВЫБРАТЬ
      | Цены.Объект.Ссылка,
      | Цены.Объект.Ref
      |ИЗ РегистрСведений.ЦеныОбъектов КАК Цены";
      """);

    assertThat(diagnostics, true).hasSize(2)
      .hasMessageOnRange(GENERIC, 1, 2, 20)
      .hasMessageOnRange(GENERIC, 2, 2, 17);
  }

  @Test
  void keepsGenericMessageWithoutMetadata() {
    var document = TestUtils.getDocumentContext("""
      Запрос.Текст = "ВЫБРАТЬ Цены.Объект.Код ИЗ РегистрСведений.ЦеныОбъектов КАК Цены";
      """, context);

    assertThat(getDiagnostics(document), true).hasSize(1)
      .hasMessageOnRange(GENERIC, 0, 24, 39);
  }

  private List<Diagnostic> withMetadata(String source) {
    initServerContext(Absolute.path("src/test/resources/metadata/queryNestedFieldsByDot"));
    return getDiagnostics(TestUtils.getDocumentContext(source, context));
  }
}
