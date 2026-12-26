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

import java.util.List;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

class IncorrectUseOfStrTemplateDiagnosticTest extends AbstractDiagnosticTest<IncorrectUseOfStrTemplateDiagnostic> {
  IncorrectUseOfStrTemplateDiagnosticTest() {
    super(IncorrectUseOfStrTemplateDiagnostic.class);
  }

  @Test
  void test() {

    List<Diagnostic> diagnostics = getDiagnostics();

    assertThat(diagnostics, true)
      .hasRange(2, 8, 45)
      .hasRange(4, 8, 49)
      .hasRange(6, 8, 51)
      .hasRange(8, 8, 50)
      .hasRange(10, 8, 71)
      .hasRange(13, 8, 66)
      .hasRange(16, 8, 44)
      .hasRange(20, 8, 45)
      .hasRange(24, 8, 45)
      .hasRange(27, 10, 116)
      .hasRange(29, 8, 38)
      .hasRange(58, 8, 58)
    ;
    assertThat(diagnostics).hasSize(12);

  }

  @Test
  void reportsKnownTemplate() {
    var cases = List.of(
      "Т = \"%1 / %2\";",
      "Т = \"%1 / %2\"; Сообщить(Т);",
      "Т = \"%1 / %2\"; Message(Т);",
      "Перем Т; Т = \"%1 / %2\"; Верно = СтрШаблон(Т, Имя, Вид);",
      "Исходный = \"%1 / %2\"; Т = исходный; Исходный = ПолучитьШаблон();",
      "Если Флаг Тогда Т = \"%1 / %2\"; Иначе т = \"%1 / %2\"; КонецЕсли;",
      "Если Флаг Тогда Возврат; Иначе Т = \"%1 / %2\"; КонецЕсли;",
      "Т = \"%1 / %2\"; Пока Флаг Цикл Т = \"%1 / %2\"; КонецЦикла;",
      "Т = \"%1 / %2\"; Пока Флаг Цикл Буфер = Т; Т = Буфер; КонецЦикла;",
      "Т = \"%1 / %2\"; Изменить(Т); Т = \"%(1) / %2 %%3\";"
    );
    assertThat(cases).allSatisfy(statements ->
      assertThat(checkTemplate(statements), true).hasRange(2, 14, 31).hasSize(1));
  }

  @Test
  void skipsUnknownOrMatchingTemplate() {
    var cases = List.of(
      "Т = \"%1 / %2\"; Т = ПолучитьШаблон();",
      "Т = \"%1 / %2\"; Т = Т + \"%3\";",
      "Т = \"%1 / %2\"; Изменить(т);",
      "Т = \"%1 / %2\"; Ответ = Вызвать(Изменить(Т));",
      "Т = \"%1 / %2\"; Объект.Изменить(Т);",
      "Т = \"%1 / %2\"; Объект.Сообщить(Т);",
      "Т = \"%1 / %2\"; Попытка Т = ПолучитьШаблон(); Возврат; Исключение КонецПопытки;",
      "Т = \"%1 / %2\"; Если Изменить(Т) Тогда Возврат; КонецЕсли;",
      "Если Флаг Тогда Т = \"%1 / %2\"; Иначе Т = \"%1 и %2\"; КонецЕсли;",
      "Если Флаг Тогда Т = \"%1 / %2\"; КонецЕсли;",
      "Пока Флаг Цикл Т = \"%1 / %2\"; КонецЦикла;",
      "Т = \"%1 / %2\"; Пока Флаг Цикл Т = ПолучитьШаблон(); КонецЦикла;",
      "Т = \"%1 / %2\"; Для Каждого Т Из Коллекция Цикл КонецЦикла;",
      "Т = \"%1 / %2\"; Для Т = 1 По 10 Цикл КонецЦикла;",
      "Т = \"%1 / %2\"; Выполнить(Код);",
      "Т = \"%(1) %%2\";"
    );
    assertThat(cases).allSatisfy(statements -> assertThat(checkTemplate(statements)).isEmpty());
  }

  @Test
  void skipsTemplatePassedToLocalMethodWithPlatformName() {
    var document = TestUtils.getDocumentContext("""
      Процедура Сообщить(Текст)
        Текст = ПолучитьШаблон();
      КонецПроцедуры

      Процедура Проверить()
        Т = "%1 / %2";
        Сообщить(Т);
        Результат = СтрШаблон(Т, Имя);
      КонецПроцедуры
      """);

    assertThat(getDiagnostics(document)).isEmpty();
  }

  @Test
  void checksTheValueBeforeTheReadOnEveryIteration() {
    var document = TestUtils.getDocumentContext("""
      Процедура Проверить(Флаг)
        Т = "%1 / %2";
        Пока Флаг Цикл
          Результат = СтрШаблон(Т, Имя);
          Т = ПолучитьШаблон();
        КонецЦикла;
        Т = "%1 / %2";
        Т = СтрШаблон(Т, Имя);
        Т = "%1 / %2";
        Результат = Изменить(Т) + СтрШаблон(Т, Имя);
      КонецПроцедуры
      """);

    var diagnostics = getDiagnostics(document);
    assertThat(diagnostics).hasSize(1);
    assertThat(diagnostics, true).hasRange(7, 6, 23);
  }

  @Test
  void distinguishesPropertiesAndModuleVariables() {
    var document = TestUtils.getDocumentContext("""
      Перем ОбщийШаблон;
      Процедура Проверить()
        Объект.Другой = "%1 / %2";
        Результат = СтрШаблон(Объект.Шаблон, Имя);
        Объект.Шаблон = "%1 / %2";
        Результат = Изменить(Объект) + СтрШаблон(Объект.Шаблон, Имя);
        ОбщийШаблон = "%1 / %2";
        ВызватьМетод();
        Результат = СтрШаблон(ОбщийШаблон, Имя);
      КонецПроцедуры
      """);

    assertThat(getDiagnostics(document)).isEmpty();
  }

  @Test
  void keepsPreprocessorPathsInTheSameCompilationContext() {
    var source = """
      Процедура Проверить()
        #Если Сервер Тогда
          Т = "%%1 / %%2";
        #КонецЕсли
        #Если Не Сервер Тогда
          Т = %s;
        #КонецЕсли
        Результат = СтрШаблон(Т, Имя);
      КонецПроцедуры
      """;

    var same = TestUtils.getDocumentContext(source.formatted("\"%1 / %2\""));
    assertThat(getDiagnostics(same), true).hasRange(7, 14, 31).hasSize(1);
    var different = TestUtils.getDocumentContext(source.formatted("\"%1 и %2\""));
    assertThat(getDiagnostics(different)).isEmpty();
    var unknown = TestUtils.getDocumentContext(source.formatted("ПолучитьШаблон()"));
    assertThat(getDiagnostics(unknown)).isEmpty();
  }

  @Test
  void respectsCompilationContextAfterDocumentEdit() {
    var source = """
      Процедура Проверить()
        #Если Сервер Тогда
          Т = "ru='%(1) / %2'";
        #Иначе
          Т = "ru='%(1) %%2'";
        #КонецЕсли
        #Если Сервер Тогда
          Результат = СтрШаблон(НСтр(Т), Имя);
        #КонецЕсли
      КонецПроцедуры
      """;
    var document = TestUtils.getDocumentContext(source);
    var server = document.getServerContext();

    assertThat(getDiagnostics(document), true).hasRange(7, 16, 39).hasSize(1);
    var changed = source.replace("Сервер Тогда\n    Результат", "Клиент Тогда\n    Результат");
    server.rebuildDocument(document, changed, 1);
    assertThat(getDiagnostics(document)).isEmpty();
    server.rebuildDocument(document, changed.replace("%%2", "%2"), 2);
    assertThat(getDiagnostics(document), true).hasRange(7, 16, 39).hasSize(1);
  }

  private List<Diagnostic> checkTemplate(String statements) {
    return getDiagnostics(TestUtils.getDocumentContext("""
      Процедура Проверить(Флаг)
        %s
        Результат = СтрШаблон(Т, Имя);
      КонецПроцедуры
      """.formatted(statements)));
  }
}
