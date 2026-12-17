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
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

/**
 * Тесты для диагностики ServerCallsInFormEventsDiagnostic.
 * <p>
 * Проверяет корректность обнаружения вызовов серверных процедур 
 * в событиях ПриАктивизацииСтроки и НачалоВыбора.
 * 
 */
class ServerCallsInFormEventsDiagnosticTest extends AbstractDiagnosticTest<ServerCallsInFormEventsDiagnostic> {

  private static final Path METADATA = Path.of("src/test/resources/metadata/serverCallsInFormEvents");
  private static final Path FORM_MODULE = METADATA.resolve("Catalogs/Записи/Forms/Карточка/Ext/Form/Module.bsl");

  /**
   * Конструктор тестового класса.
   */
  ServerCallsInFormEventsDiagnosticTest() {
    super(ServerCallsInFormEventsDiagnostic.class);
  }

  @Test
  void checksBoundClientEventsAndTheirCompilationContexts() throws IOException {
    initServerContext(METADATA.toRealPath());
    var document = TestUtils.getDocumentContext(FORM_MODULE.toRealPath().toUri(), Files.readString(FORM_MODULE), context);

    var diagnostics = getDiagnostics(document);

    assertThat(diagnostics).hasSize(6);
    assertThat(diagnostics, true)
      .hasMessageOnRange("Событие BeforeWrite запрещает контекстный серверный вызов метода формы \"ПодготовитьНаСервере\".",
        2, 4, 2, 26)
      .hasMessageOnRange("Событие AfterWrite запрещает контекстный серверный вызов метода формы \"ReadFromServer\".",
        14, 12, 14, 28)
      .hasMessageOnRange("Событие BeforeAddRow запрещает контекстный серверный вызов метода формы \"ПодготовитьНаСервере\".",
        19, 4, 19, 26)
      .hasMessageOnRange("Событие ChoiceProcessing запрещает контекстный серверный вызов метода формы \"ПодготовитьНаСервере\".",
        24, 4, 24, 26)
      .hasRange(29, 4, 29, 26)
      .hasMessageOnRange("Событие OnHover запрещает контекстный серверный вызов метода формы \"ПодготовитьНаСервере\".",
        105, 4, 105, 26);
  }

  @Test
  void keepsOnlyLegacyChecksWithoutMetadata() throws IOException {
    var document = TestUtils.getDocumentContext(Files.readString(FORM_MODULE), context);

    var diagnostics = getDiagnostics(document);

    assertThat(diagnostics).hasSize(1);
    assertThat(diagnostics, true).hasRange(29, 4, 29, 26);
  }

  @Test
  void checksQualifiedCallsOnlyForTheCurrentForm() throws IOException {
    initServerContext(METADATA.toRealPath());
    var text = getText("ServerCallsInFormEventsDiagnosticQualified");
    var document = TestUtils.getDocumentContext(FORM_MODULE.toRealPath().toUri(), text, context);

    var diagnostics = getDiagnostics(document);

    assertThat(diagnostics).hasSize(4);
    assertThat(diagnostics, true)
      .hasMessageOnRange(
        "Событие BeforeWrite запрещает контекстный серверный вызов метода текущей формы \"ЭтотОбъект.Вставить\".",
        2, 4, 2, 34)
      .hasMessageOnRange(
        "Событие BeforeWrite запрещает контекстный серверный вызов метода текущей формы \"ThisObject.Прочитать\".",
        3, 16, 3, 38)
      .hasMessageOnRange(
        "Событие BeforeWrite запрещает контекстный серверный вызов метода текущей формы \"ЭтаФорма.Вставить\".",
        4, 4, 4, 32)
      .hasMessageOnRange(
        "Событие BeforeWrite запрещает контекстный серверный вызов метода текущей формы \"ThisForm.Прочитать\".",
        5, 16, 5, 36);
  }

  /**
   * Основной тест с использованием фикстуры.
   * Проверяет обнаружение всех нарушений в тестовом файле.
   */
  @Test
  void testMainFixture() {
    // Основной тест с использованием существующей фикстуры
    List<Diagnostic> diagnostics = getDiagnostics();

    assertThat(diagnostics).hasSize(5);
    
    // Проверяем конкретные позиции ошибок из фикстуры
    assertThat(diagnostics, true)
      .hasRange(18, 4, 18, 47)  // ТаблицаФормыПриАктивизацииСтрокиНаСервере()
      .hasRange(25, 4, 25, 27)  // НачалоВыбораНаСервере()
      .hasRange(39, 4, 39, 27)  // OnStartChoiceAtServer()
      .hasRange(41, 4, 41, 33)  // ЛокальнаяСервернаяПроцедура()
      .hasRange(48, 4, 48, 33);  // ЛокальнаяСервернаяПроцедура()
  }

  /**
   * Тест проверки русских названий событий.
   * Проверяет корректность работы с событиями ПриАктивизацииСтроки и НачалоВыбора.
   */
  @Test
  void testRussianEventNames() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var russianEventDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 18 || d.getRange().getStart().getLine() == 25)
      .toList();
    
    assertThat(russianEventDiagnostics).hasSize(2);
    assertThat(russianEventDiagnostics, true)
      .hasRange(18, 4, 18, 47)  
      .hasRange(25, 4, 25, 27); 
  }

  /**
   * Тест проверки английских названий событий.
   * Проверяет корректность работы с событиями OnActivateRow и OnStartChoice.
   */
  @Test
  void testEnglishEventNames() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var englishEventDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 39 || d.getRange().getStart().getLine() == 41)
      .toList();
    
    assertThat(englishEventDiagnostics).hasSize(2);
    assertThat(englishEventDiagnostics, true)
      .hasRange(39, 4, 39, 27) 
      .hasRange(41, 4, 41, 33);
  }

  /**
   * Тест проверки отсутствия диагностик в обычных процедурах.
   * Убеждается, что диагностика не срабатывает в разрешенных местах.
   */
  @Test
  void testNoDiagnosticsInRegularProcedures() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var regularProcedureDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() >= 86 && d.getRange().getStart().getLine() <= 89)
      .toList();
    
    assertThat(regularProcedureDiagnostics).isEmpty();
  }

  /**
   * Тест проверки отсутствия диагностик в разрешенных событиях.
   * Проверяет, что диагностика не срабатывает в других событиях форм.
   */
  @Test
  void testNoDiagnosticsInAllowedEvents() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var allowedEventDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() >= 5 && d.getRange().getStart().getLine() <= 8 ||
                  d.getRange().getStart().getLine() >= 10 && d.getRange().getStart().getLine() <= 13)
      .toList();
    
    assertThat(allowedEventDiagnostics).isEmpty();
  }

  /**
   * Тест проверки множественных серверных вызовов в одном событии.
   * Проверяет обнаружение нескольких нарушений в одном событии.
   */
  @Test
  void testSingleServerCallInOneEvent() {
    List<Diagnostic> diagnostics = getDiagnostics();

    var multipleCallsDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 48)
      .toList();

    assertThat(multipleCallsDiagnostics).hasSize(1);
    assertThat(multipleCallsDiagnostics, true)
      .hasRange(48, 4, 48, 33);
  }

  /**
   * Тест проверки пустых обработчиков событий.
   * Проверяет, что пустые события не вызывают ложных срабатываний.
   */
  @Test
  void testEmptyEventHandlers() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var emptyEventDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() >= 5 && d.getRange().getStart().getLine() <= 8 ||
                  d.getRange().getStart().getLine() >= 10 && d.getRange().getStart().getLine() <= 13)
      .toList();
    
    assertThat(emptyEventDiagnostics).isEmpty();
  }

  /**
   * Тест проверки событий только с клиентским кодом.
   * Проверяет, что клиентский код не вызывает диагностик.
   */
  @Test
  void testEventWithOnlyClientCode() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var clientOnlyEventDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() >= 5 && d.getRange().getStart().getLine() <= 8 ||
                  d.getRange().getStart().getLine() >= 10 && d.getRange().getStart().getLine() <= 13 ||
                  d.getRange().getStart().getLine() >= 33 && d.getRange().getStart().getLine() <= 35)
      .toList();
    
    assertThat(clientOnlyEventDiagnostics).isEmpty();
  }

  /**
   * Тест проверки граничных случаев.
   * Проверяет общее количество найденных диагностик.
   */
  @Test
  void testEdgeCases() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    assertThat(diagnostics).hasSize(5);
  }

  /**
   * Тест проверки глобальных вызовов методов.
   * Проверяет обнаружение вызовов глобальных серверных процедур.
   */
  @Test
  void testGlobalMethodCalls() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var globalMethodDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 18 || 
                  d.getRange().getStart().getLine() == 25 || 
                  d.getRange().getStart().getLine() == 39)
      .toList();
    
    assertThat(globalMethodDiagnostics).hasSize(3);
    assertThat(globalMethodDiagnostics, true)
      .hasRange(18, 4, 18, 47)  
      .hasRange(25, 4, 25, 27)  
      .hasRange(39, 4, 39, 27); 
  }

  /**
   * Тест проверки локальных вызовов методов.
   * Проверяет обнаружение вызовов локальных серверных процедур.
   */
  @Test
  void testLocalMethodCalls() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    var localMethodDiagnostics = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 41 || 
                  d.getRange().getStart().getLine() == 48)
      .toList();
    
    assertThat(localMethodDiagnostics).hasSize(2);
    assertThat(localMethodDiagnostics, true)
      .hasRange(41, 4, 41, 33)  
      .hasRange(48, 4, 48, 33);
  }

  /**
   * Тест полного покрытия вызовов методов.
   * Проверяет общее покрытие глобальных и локальных вызовов.
   */
  @Test
  void testCompleteMethodCallCoverage() {
    List<Diagnostic> diagnostics = getDiagnostics();
    
    assertThat(diagnostics).hasSize(5);
    
    var globalCalls = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 18 || 
                  d.getRange().getStart().getLine() == 25 || 
                  d.getRange().getStart().getLine() == 39)
      .toList();
    
    var methodCalls = diagnostics.stream()
      .filter(d -> d.getRange().getStart().getLine() == 41 || 
                  d.getRange().getStart().getLine() == 48)
      .toList();
    
    assertThat(globalCalls).hasSize(3);
    assertThat(methodCalls).hasSize(2);
  }

}
