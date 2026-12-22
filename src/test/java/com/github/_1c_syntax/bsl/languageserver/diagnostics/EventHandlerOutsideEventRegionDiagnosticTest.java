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

import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.diagnostics.infrastructure.DiagnosticObjectProvider;
import com.github._1c_syntax.bsl.languageserver.types.registry.EventHandlerResolver;
import com.github._1c_syntax.bsl.languageserver.types.registry.FormHandlerRoleIndex;
import com.github._1c_syntax.bsl.languageserver.util.EventHandlerResolverStubs;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.types.ModuleType;
import org.assertj.core.api.Assertions;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.mockito.ArgumentMatchers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

/**
 * Диагностика срабатывает по совпадению имени метода с событием owner-типа
 * модуля. Здесь подменяем {@link EventHandlerResolver}-бин на mock через
 * {@code @MockitoBean} и заглушаем ответы — это даёт unit-уровневую проверку
 * без необходимости поднимать полноценную тестовую конфигурацию с типами.
 */
class EventHandlerOutsideEventRegionDiagnosticTest
  extends AbstractDiagnosticTest<EventHandlerOutsideEventRegionDiagnostic> {

  @MockitoBean
  EventHandlerResolver eventHandlerResolver;

  @MockitoBean
  FormHandlerRoleIndex formHandlerRoleIndex;

  @Autowired
  private DiagnosticObjectProvider diagnosticObjectProvider;

  @Autowired
  private LanguageServerConfiguration configuration;

  private Language initialLanguage;

  EventHandlerOutsideEventRegionDiagnosticTest() {
    super(EventHandlerOutsideEventRegionDiagnostic.class);
  }

  @AfterEach
  void restoreLanguage() {
    configuration.setLanguage(initialLanguage);
  }

  @BeforeEach
  void resetResolver() {
    EventHandlerResolverStubs.delegateEventHandlersOfToIsEventHandler(eventHandlerResolver);
    initialLanguage = configuration.getLanguage();
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.anyString()))
      .thenReturn(false);
    // По умолчанию объявитель обработчика неизвестен: так ведёт себя модуль, чью
    // форму не удалось прочитать, — тогда годится любая из форменных областей.
    when(formHandlerRoleIndex.roleOf(ArgumentMatchers.any(), ArgumentMatchers.anyString()))
      .thenReturn(Optional.empty());
  }

  private void stubRole(String methodName, FormHandlerRoleIndex.Role role, String owner) {
    when(formHandlerRoleIndex.roleOf(ArgumentMatchers.any(), ArgumentMatchers.eq(methodName)))
      .thenReturn(Optional.of(new FormHandlerRoleIndex.Handler(role, owner)));
  }

  @Test
  void quickFixWorksOnAFreshDiagnosticInstance() {
    // Репорт: NPE в codeAction. Диагностика — prototype-бин, и quick fix прилетает
    // на экземпляр, который ещё ничего не проверял: документ там приходит аргументом,
    // а поле documentContext пустое.
    var src = """
      Процедура ПриОткрытии(Отказ, СтандартнаяОбработка) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриОткрытии")))
      .thenReturn(true);
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    Assertions.assertThat(diagnostics).hasSize(1);

    var freshInstance = diagnosticObjectProvider.get(EventHandlerOutsideEventRegionDiagnostic.class);
    var fixes = freshInstance.getQuickFixes(diagnostics, fakeParams(documentContext), documentContext);

    Assertions.assertThat(fixes).hasSize(1);
  }

  @Test
  void regionIsNamedInTheScriptVariantOfTheProject() {
    // Область называем в варианте встроенного языка проекта, а не по-русски всегда.
    // У одиночного файла конфигурации нет, поэтому вариант берётся с языка сервера.
    var src = """
      Процедура ПриОткрытии(Отказ, СтандартнаяОбработка) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриОткрытии")))
      .thenReturn(true);
    stubRole("ПриОткрытии", FormHandlerRoleIndex.Role.FORM_EVENT, "");
    configuration.setLanguage(Language.EN);
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);

    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    Assertions.assertThat(diagnostics).hasSize(1);
    Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
      .as("имя области в сообщении")
      .contains("FormEventHandlers")
      .doesNotContain("ОбработчикиСобытийФормы");

    var inserted = edits(getQuickFixes(diagnostics.getFirst(), documentContext).getFirst(), documentContext).stream()
      .map(TextEdit::getNewText)
      .filter(text -> text.contains("ПриОткрытии"))
      .findFirst()
      .orElseThrow();
    Assertions.assertThat(inserted)
      .as("и в создаваемой области — вместе с директивами")
      .contains("#Region FormEventHandlers")
      .contains("#EndRegion");
  }

  @Test
  void englishRegionCountsAsTheRightOne() {
    // Модуль назвал области по-английски — диагностика этого не замечает и молчит.
    var src = """
      #Region FormEventHandlers

      Процедура ПриОткрытии(Отказ, СтандартнаяОбработка) Экспорт
      КонецПроцедуры

      #EndRegion
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриОткрытии")))
      .thenReturn(true);
    stubRole("ПриОткрытии", FormHandlerRoleIndex.Role.FORM_EVENT, "");
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);

    Assertions.assertThat(diagnosticInstance.getDiagnostics(documentContext)).isEmpty();
  }

  @Test
  void commandHandlerBelongsToTheCommandsRegion() {
    var src = """
      #Область ОбработчикиКомандФормы

      Процедура ЗаполнитьКоманда(Команда) Экспорт
      КонецПроцедуры

      #КонецОбласти

      #Область ОбработчикиСобытийФормы

      Процедура ПечатьКоманда(Команда) Экспорт
      КонецПроцедуры

      #КонецОбласти
      """;
    stubAsEventHandlers(Set.of("ЗаполнитьКоманда", "ПечатьКоманда"));
    stubRole("ЗаполнитьКоманда", FormHandlerRoleIndex.Role.COMMAND, "Заполнить");
    stubRole("ПечатьКоманда", FormHandlerRoleIndex.Role.COMMAND, "Печать");
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);

    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    // Обработчик команды в области команд — на месте; в области событий формы — нет,
    // хотя эта область тоже «обработчиковая».
    Assertions.assertThat(diagnostics).hasSize(1);
    Assertions.assertThat(diagnostics.getFirst().getRange().getStart().getLine()).isEqualTo(9);
  }

  @Test
  void elementEventBelongsToTheRegionOfItsOwner() {
    var src = """
      #Область ОбработчикиСобытийЭлементовШапкиФормы

      Процедура ДатаПриИзменении(Элемент) Экспорт
      КонецПроцедуры

      #КонецОбласти

      #Область ОбработчикиСобытийЭлементовТаблицыФормыТовары

      Процедура ТоварыЦенаПриИзменении(Элемент) Экспорт
      КонецПроцедуры

      Процедура СкладПриИзменении(Элемент) Экспорт
      КонецПроцедуры

      #КонецОбласти
      """;
    stubAsEventHandlers(Set.of("ДатаПриИзменении", "ТоварыЦенаПриИзменении", "СкладПриИзменении"));
    stubRole("ДатаПриИзменении", FormHandlerRoleIndex.Role.HEADER_ITEM_EVENT, "Дата");
    stubRole("ТоварыЦенаПриИзменении", FormHandlerRoleIndex.Role.TABLE_ITEM_EVENT, "Товары");
    stubRole("СкладПриИзменении", FormHandlerRoleIndex.Role.HEADER_ITEM_EVENT, "Склад");
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);

    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    // Элемент шапки в области шапки и элемент таблицы в области своей таблицы — на
    // местах; элемент шапки в области таблицы — нет.
    Assertions.assertThat(diagnostics).hasSize(1);
    Assertions.assertThat(diagnostics.getFirst().getRange().getStart().getLine()).isEqualTo(12);
  }

  @Test
  void firesOnHandlerOutsideEventRegion() {
    stubAsEventHandlers(Set.of("ПриЗаписи", "ПередЗаписью", "ПриУдалении"));

    var documentContext = getDocumentContext();
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    // ПриЗаписи — в СлужебныеПроцедурыИФункции (срабатывает),
    // ПередЗаписью — в ОбработчикиСобытий (не срабатывает),
    // ПриУдалении — без region (срабатывает).
    assertThat(diagnostics).hasSize(2);
  }

  @Test
  void silentOnMethodsWithoutEventContract() {
    // Ничего не заглушаем — resolver возвращает пустые контракты для всех.
    var documentContext = getDocumentContext();
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    assertThat(diagnostics).isEmpty();
  }

  private void stubAsEventHandlers(Set<String> methodNames) {
    methodNames.forEach(name -> when(
        eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq(name)))
      .thenReturn(true));
  }

  @Test
  void quickFixMovesMethodIntoExistingRegion() {
    stubAsEventHandlers(Set.of("ПриЗаписи", "ПередЗаписью", "ПриУдалении"));
    var documentContext = getDocumentContext();
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    // Берём диагностику для ПриЗаписи — она в СлужебныеПроцедурыИФункции,
    // целевая область ОбработчикиСобытий в фикстуре уже есть.
    var diagnostic = diagnostics.stream()
      .filter(d -> d.getMessage().getLeft() != null && d.getMessage().getLeft().contains("ПриЗаписи"))
      .findFirst()
      .orElseThrow();

    List<CodeAction> quickFixes = getQuickFixes(diagnostic);

    Assertions.assertThat(quickFixes).hasSize(1);
    var edits = edits(quickFixes.getFirst(), documentContext);
    Assertions.assertThat(edits).hasSize(2);
  }

  @Test
  void quickFixCreatesRegionWhenAbsent() {
    // Метод не в нужной области и сама целевая область отсутствует.
    var src = """
      Процедура ПриЗаписи(Отказ) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    var documentContext = TestUtils.getDocumentContext(src);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    Assertions.assertThat(diagnostics).hasSize(1);

    List<CodeAction> quickFixes = getQuickFixes(diagnostics.getFirst(), documentContext);

    Assertions.assertThat(quickFixes).hasSize(1);
    var edits = edits(quickFixes.getFirst(), documentContext);
    var inserted = edits.stream()
      .map(TextEdit::getNewText)
      .filter(text -> text.contains("#Область"))
      .findFirst()
      .orElseThrow();
    Assertions.assertThat(inserted)
      .contains("#Область ОбработчикиСобытий")
      .contains("ПриЗаписи")
      .contains("#КонецОбласти");
  }

  @Test
  void quickFixFixAllGroupsMethodsIntoSingleRegion() {
    var src = """
      Процедура ПриЗаписи(Отказ) Экспорт
      КонецПроцедуры

      Процедура ПриУдалении(Отказ) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриУдалении")))
      .thenReturn(true);
    var documentContext = TestUtils.getDocumentContext(src);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    Assertions.assertThat(diagnostics).hasSize(2);

    var fixes = diagnosticInstance.getQuickFixes(diagnostics, fakeParams(documentContext), documentContext);

    Assertions.assertThat(fixes).hasSize(1);
    var edits = edits(fixes.getFirst(), documentContext);
    var inserts = edits.stream().map(TextEdit::getNewText).filter(t -> t.contains("#Область")).toList();
    // Одна вставка с одной #Область, в которой оба метода.
    Assertions.assertThat(inserts).hasSize(1);
    Assertions.assertThat(inserts.getFirst())
      .contains("ПриЗаписи")
      .contains("ПриУдалении");
  }

  private static List<TextEdit> edits(CodeAction action,
                                      DocumentContext documentContext) {
    return action.getEdit().getChanges().get(documentContext.getUri().toString());
  }

  private static CodeActionParams fakeParams(
    DocumentContext documentContext
  ) {
    var params = new CodeActionParams();
    params.setTextDocument(new TextDocumentIdentifier(documentContext.getUri().toString()));
    params.setRange(new Range(
      new Position(0, 0), new Position(0, 0)));
    return params;
  }

  @Test
  void quickFixDoesNothingForDiagnosticsOutsideAnyMethod() {
    var src = """
      Процедура ПриЗаписи() Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    var documentContext = TestUtils.getDocumentContext(src);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    var diagnostic = diagnostics.getFirst();
    // искусственно сместим range диагностики за пределы метода
    diagnostic.setRange(new Range(
      new Position(100, 0), new Position(100, 0)));
    Assertions.assertThat(getQuickFixes(diagnostic, documentContext)).isEmpty();
  }

  @Test
  void quickFixCreatesRegionAfterExistingRegionWhenTargetMissing() {
    // Уже есть какая-то область, но не «ОбработчикиСобытий» — новая создаётся
    // после неё (покрывает ветку newRegionInsertPosition с непустым списком).
    var src = """
      #Область Прочее
      #КонецОбласти

      Процедура ПриЗаписи(Отказ) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    var documentContext = TestUtils.getDocumentContext(src);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    Assertions.assertThat(diagnostics).hasSize(1);

    var fixes = getQuickFixes(diagnostics.getFirst(), documentContext);
    var inserted = fixes.getFirst().getEdit().getChanges()
      .get(documentContext.getUri().toString()).stream()
      .map(TextEdit::getNewText)
      .filter(t -> t.contains("#Область ОбработчикиСобытий"))
      .findFirst()
      .orElseThrow();
    Assertions.assertThat(inserted).contains("ПриЗаписи");
  }

  @Test
  void quickFixSkipsLeadingBlankWhenPreviousLineEmpty() {
    // Целевая область уже есть и перед #КонецОбласти — пустая строка:
    // leading "\n" должен НЕ добавляться (покрывает needsLeadingBlank=false).
    var src = """
      #Область ОбработчикиСобытий

      #КонецОбласти

      Процедура ПриЗаписи(Отказ) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    var documentContext = TestUtils.getDocumentContext(src);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    var fixes = getQuickFixes(diagnostics.getFirst(), documentContext);

    // Текстовый блок вставки начинается с самого метода (без leading \n).
    var insertText = fixes.getFirst().getEdit().getChanges()
      .get(documentContext.getUri().toString()).stream()
      .filter(e -> e.getNewText().contains("ПриЗаписи"))
      .findFirst()
      .orElseThrow()
      .getNewText();
    Assertions.assertThat(insertText).startsWith("Процедура");
  }

  @Test
  void quickFixCaptureLeadingDocComment() {
    // У метода прижатая шапка doc-комментарий — должна перенестись вместе с методом.
    var src = """
      // Шапка комментария.
      Процедура ПриЗаписи(Отказ) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    var documentContext = TestUtils.getDocumentContext(src);
    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    var fixes = getQuickFixes(diagnostics.getFirst(), documentContext);
    var inserted = fixes.getFirst().getEdit().getChanges()
      .get(documentContext.getUri().toString()).stream()
      .map(TextEdit::getNewText)
      .filter(t -> t.contains("#Область"))
      .findFirst()
      .orElseThrow();
    Assertions.assertThat(inserted).contains("Шапка комментария.");
  }

  @Test
  void formModuleAcceptsFormEventRegionPrefix() {
    // Для модуля формы область с префиксом из FORM_EVENT_REGION_PREFIXES
    // считается валидной — диагностика не срабатывает (ветка startsWith).
    // Несовпадающее имя области — диагностика срабатывает.
    var src = """
      #Область ОбработчикиСобытийЭлементовТаблицыФормыТовары

      Процедура ТоварыПриИзменении(Элемент) Экспорт
      КонецПроцедуры

      #КонецОбласти

      #Область Прочее

      Процедура ПриОткрытии(Отказ, СтандартнаяОбработка) Экспорт
      КонецПроцедуры

      #КонецОбласти
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ТоварыПриИзменении")))
      .thenReturn(true);
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриОткрытии")))
      .thenReturn(true);
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);

    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    // ТоварыПриИзменении в правильной области-префиксе → не срабатывает.
    // ПриОткрытии в неподходящей области → срабатывает.
    Assertions.assertThat(diagnostics).hasSize(1);
    Assertions.assertThat(diagnostics.getFirst().getMessage())
      .isInstanceOf(org.eclipse.lsp4j.jsonrpc.messages.Either.class);
  }

  @Test
  void quickFixSilentWhenContentEmpty() {
    // Если contentList пустой (defensive ветка extractMethodText L197) — quickfix
    // возвращает пустой список (L153).
    var src = """
      Процедура ПриЗаписи(Отказ) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриЗаписи")))
      .thenReturn(true);
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getContentList()).thenReturn(new String[0]);

    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    Assertions.assertThat(diagnostics).isNotEmpty();

    var fixes = getQuickFixes(diagnostics.getFirst(), documentContext);
    Assertions.assertThat(fixes).isEmpty();
  }

  @Test
  void formModuleQuickFixInsertsFormTargetRegion() {
    // В модуле формы цельная область создаётся как ОбработчикиСобытийФормы
    // (FORM_TARGET_REGION) — ветка documentContext.getModuleType() == FormModule
    // в quickfix.
    var src = """
      Процедура ПриОткрытии(Отказ, СтандартнаяОбработка) Экспорт
      КонецПроцедуры
      """;
    when(eventHandlerResolver.isEventHandler(ArgumentMatchers.any(), ArgumentMatchers.eq("ПриОткрытии")))
      .thenReturn(true);
    var documentContext = spy(TestUtils.getDocumentContext(src));
    when(documentContext.getModuleType()).thenReturn(ModuleType.FormModule);

    var diagnostics = diagnosticInstance.getDiagnostics(documentContext);
    Assertions.assertThat(diagnostics).hasSize(1);

    var fixes = getQuickFixes(diagnostics.getFirst(), documentContext);
    var inserted = fixes.getFirst().getEdit().getChanges()
      .get(documentContext.getUri().toString()).stream()
      .map(TextEdit::getNewText)
      .filter(t -> t.contains("#Область"))
      .findFirst()
      .orElseThrow();
    Assertions.assertThat(inserted).contains("#Область ОбработчикиСобытийФормы");
  }
}
