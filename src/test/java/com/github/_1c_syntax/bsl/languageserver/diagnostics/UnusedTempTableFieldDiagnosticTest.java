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

import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UnusedTempTableFieldDiagnosticTest extends AbstractDiagnosticTest<UnusedTempTableFieldDiagnostic> {

  private static final String DEFINITION = "ВЫБРАТЬ Н.Ссылка КАК Ключ, Н.Код КАК Код "
    + "ПОМЕСТИТЬ Т ИЗ Справочник.Номенклатура КАК Н";
  private static final String READER = "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т";

  @Test
  void reportsAliasAndLinksToReader() {
    assertThat(diagnosticInstance.getInfo().isActivatedByDefault()).isFalse();
    assertThat(getDiagnostics()).singleElement().satisfies(diagnostic -> {
      assertThat(diagnostic.getMessage().getLeft()).contains("Т");
      assertField(diagnostic, "Код", Ranges.create(2, 38, 41));
      assertReader(diagnostic, Ranges.create(4, 19, 20));
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т ГДЕ Т.Код = &Код",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т СОЕДИНЕНИЕ Справочник.Валюты КАК Валюты ПО Т.Код = Валюты.Код",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т СГРУППИРОВАТЬ ПО Т.Ключ, Т.Код",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т СГРУППИРОВАТЬ ПО Т.Ключ ИМЕЮЩИЕ МАКСИМУМ(Т.Код) > 0",
    "ВЫБРАТЬ Т.Ключ, КОЛИЧЕСТВО(РАЗЛИЧНЫЕ Т.Код) ИЗ Т КАК Т СГРУППИРОВАТЬ ПО Т.Ключ",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т УПОРЯДОЧИТЬ ПО Т.Код",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т ИТОГИ МАКСИМУМ(Т.Код) ПО ОБЩИЕ",
    "ВЫБРАТЬ А.Ключ ИЗ Т КАК А; ВЫБРАТЬ Б.код ИЗ т КАК Б",
    "ВЫБРАТЬ А.Ключ ИЗ Т КАК А СОЕДИНЕНИЕ Т КАК Б ПО А.Ключ = Б.Код"
  })
  void readsAllClausesAndAllSources(String reader) {
    assertThat(query(DEFINITION + "; " + reader)).isEmpty();
    var extra = DEFINITION.replace("ПОМЕСТИТЬ", ", 1 КАК Лишнее ПОМЕСТИТЬ");
    assertThat(query(extra + "; " + reader)).singleElement().satisfies(diagnostic ->
      assertField(diagnostic, "Лишнее", Ranges.create(2, 50, 56)));
  }

  @Test
  void qualifiedStarReadsOnlyItsOwnTable() {
    var text = DEFINITION + "; ВЫБРАТЬ 1 КАК Номер ПОМЕСТИТЬ Другая; "
      + "ВЫБРАТЬ А.*, Б.Номер ИЗ Т КАК А, Другая КАК Б";
    assertThat(query(text)).isEmpty();
    assertThat(query(text.replace("А.*, Б.Номер", "А.Ключ, Б.*"))).singleElement().satisfies(diagnostic ->
      assertField(diagnostic, "Код", Ranges.create(2, 38, 41)));
  }

  @Test
  void indexReadsTheNewTable() {
    var indexed = DEFINITION + " ИНДЕКСИРОВАТЬ ПО Код; " + READER;
    assertThat(query(indexed)).isEmpty();
    assertThat(query(indexed.replace("ПО Код", "ПО Ключ"))).singleElement().satisfies(diagnostic ->
      assertField(diagnostic, "Код", Ranges.create(2, 38, 41)));
  }

  @ParameterizedTest
  @ValueSource(strings = {";", "; УНИЧТОЖИТЬ Т;"})
  void separatesLifetimes(String boundary) {
    var text = DEFINITION + ";\n|" + READER + boundary + "\n|" + DEFINITION + ";\n|ВЫБРАТЬ Т.Код ИЗ Т КАК Т";
    assertThat(query(text)).satisfiesExactly(first -> {
      assertField(first, "Код", Ranges.create(2, 38, 41));
      assertReader(first, Ranges.create(3, 19, 20));
    }, second -> {
      assertField(second, "Ключ", Ranges.create(4, 22, 26));
      assertReader(second, Ranges.create(5, 18, 19));
    });
  }

  @Test
  void followsIntermediateTables() {
    assertThat(query(DEFINITION + "; ВЫБРАТЬ Т.Ключ КАК Ид ПОМЕСТИТЬ Промежуточная ИЗ Т КАК Т; "
      + "ВЫБРАТЬ П.Ид ИЗ Промежуточная КАК П")).singleElement().satisfies(diagnostic ->
        assertField(diagnostic, "Код", Ranges.create(2, 38, 41)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Справочник.Номенклатура", "&Данные"})
  void skipsSourcesWithoutExplicitAliases(String source) {
    var text = "ВЫБРАТЬ Ссылка КАК Ключ, Код КАК Код ПОМЕСТИТЬ Т ИЗ " + source;
    assertThat(query(text + "; " + READER)).isEmpty();
    assertThat(query(text + " КАК Н; " + READER)).singleElement().satisfies(diagnostic ->
      assertField(diagnostic, "Код", Ranges.create(2, 34, 37)));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "ВЫБРАТЬ 1 КАК Число",
    "УНИЧТОЖИТЬ Т",
    "ВЫБРАТЬ * ИЗ Т",
    "ВЫБРАТЬ А.* ИЗ Т КАК А",
    "ВЫБРАТЬ РАЗЛИЧНЫЕ Т.Ключ ИЗ Т КАК Т",
    "ВЫБРАТЬ Т.НетПоля ИЗ Т КАК Т",
    "ВЫБРАТЬ Д.Ключ ИЗ Т КАК Т",
    "ВЫБРАТЬ Ключ ИЗ Т КАК Т, Т КАК Д",
    "ВЫБРАТЬ А.Ключ ИЗ Т КАК А, Т КАК А",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т ОБЪЕДИНИТЬ ВСЕ ВЫБРАТЬ 1",
    "ВЫБРАТЬ П.Ключ ИЗ (ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т) КАК П",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т, РегистрНакопления.Товары.Остатки() КАК Р",
    "ВЫБРАТЬ Т.Ключ ИЗ Т КАК Т ГДЕ"
  })
  void skipsDeadOrUnresolvedTables(String reader) {
    assertThat(query(DEFINITION + "; " + reader)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "ВЫБРАТЬ 1 КАК Ключ, 2",
    "ВЫБРАТЬ 1 КАК Ключ, 2 КАК ключ",
    "ВЫБРАТЬ РАЗЛИЧНЫЕ 1 КАК Ключ, 2 КАК Код"
  })
  void skipsAmbiguousProjections(String fields) {
    assertThat(query(fields + " ПОМЕСТИТЬ Т; " + READER)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "Перем Запрос; Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Запрос.Выполнить();",
    "Процедура П(Запрос) Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Запрос.Выполнить(); КонецПроцедуры",
    "Если Флаг Тогда Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Запрос.Выполнить(); КонецЕсли; Еще(Запрос);",
    "Запрос = ПолучитьЗапрос(); Запрос.Текст = \"%s\"; Запрос.Выполнить();",
    "Запрос = Новый Запрос; Запрос.МенеджерВременныхТаблиц = М; Запрос.Текст = \"%s\"; Запрос.Выполнить();",
    "Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Запрос.ВыполнитьПакетСПромежуточнымиДанными();",
    "Запрос = Новый Запрос; Запрос.Текст = \"%s\" + ЕщеТекст; Запрос.Выполнить();",
    "Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Запрос.Текст = Запрос.Текст + Еще; Запрос.Выполнить();",
    "Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Дополнить(Запрос); Запрос.Выполнить();",
    "Запрос = Новый Запрос; Запрос.Текст = \"%s\"; Запрос.Выполнить(); Дополнить(Запрос);",
    "Запрос = Новый Запрос; Запрос.Текст = \"%s\";"
  })
  void requiresClosedBatch(String code) {
    assertThat(diagnostics(code.formatted(DEFINITION + "; " + READER))).isEmpty();
  }

  @Test
  void sslPerformanceMeasurement() {
    var code = """
      Запрос = Новый Запрос;
      Запрос.Текст =
      "ВЫБРАТЬ
      | Таблица.ИмяКлючевойОперации КАК ИмяКлючевойОперации,
      | Таблица.ЦелевоеВремя КАК ЦелевоеВремя
      |ПОМЕСТИТЬ Таблица ИЗ &Таблица КАК Таблица;
      |ВЫБРАТЬ ЕСТЬNULL(КлючевыеОперации.Ссылка, ЗНАЧЕНИЕ(Справочник.КлючевыеОперации.ПустаяСсылка)) КАК Ссылка,
      | Таблица.ИмяКлючевойОперации КАК ИмяКлючевойОперации,
      | Таблица.ЦелевоеВремя КАК ЦелевоеВремя
      |ИЗ Таблица КАК Таблица
      | ЛЕВОЕ СОЕДИНЕНИЕ Справочник.КлючевыеОперации КАК КлючевыеОперации
      | ПО Таблица.ИмяКлючевойОперации = КлючевыеОперации.Имя";
      Запрос.УстановитьПараметр("Таблица", Таблица);
      РезультатЗапроса = Запрос.Выполнить();
      """;
    assertThat(diagnostics(code)).isEmpty();
    assertThat(diagnostics(code.replace("ПОМЕСТИТЬ", ", 1 КАК Лишнее ПОМЕСТИТЬ")))
      .singleElement().satisfies(diagnostic -> assertField(diagnostic, "Лишнее", Ranges.create(5, 9, 15)));
  }

  @Test
  void englishQuery() {
    assertThat(diagnostics("""
      Q = New Query;
      Q.Text = "SELECT 1 AS Id, 2 AS Extra INTO Tmp; SELECT T.Id FROM Tmp AS T";
      Q.Execute();
      """)).singleElement().satisfies(diagnostic -> assertField(diagnostic, "Extra", Ranges.create(1, 31, 36)));
  }

  private static void assertField(Diagnostic diagnostic, String name, Range range) {
    assertThat(diagnostic.getMessage().getLeft()).contains(name);
    assertThat(diagnostic.getRange()).isEqualTo(range);
  }

  private static void assertReader(Diagnostic diagnostic, Range range) {
    assertThat(diagnostic.getRelatedInformation()).singleElement().satisfies(related ->
      assertThat(related.getLocation().getRange()).isEqualTo(range));
  }

  private List<Diagnostic> query(String text) {
    return diagnostics("""
      Запрос = Новый Запрос;
      Запрос.Текст =
      "%s";
      Запрос.Выполнить();
      """.formatted(text));
  }

  private List<Diagnostic> diagnostics(String code) {
    return getDiagnostics(TestUtils.getDocumentContext(code, context));
  }
}
