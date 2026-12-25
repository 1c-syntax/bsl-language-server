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
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.references.model.OccurrenceType;
import com.github._1c_syntax.bsl.languageserver.references.model.Reference;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Тип переменной зависит от места использования: присваивание перекрывает прежний тип,
 * а в точках слияния путей типы объединяются.
 */
@CleanupContextBeforeClassAndAfterClass
class FlowSensitiveVariableTypeTest extends AbstractServerContextAwareTest {

  @Autowired
  private TypeService typeService;

  @Test
  void typeBeforeReassignmentIsTheFirstOne() {
    // given / when
    var types = at("Первое = Значение", "Первое = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Число");
  }

  @Test
  void typeAfterReassignmentIsTheSecondOne() {
    // given / when
    var types = at("Второе = Значение", "Второе = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Булево");
  }

  @Test
  void typesOfBranchesAreJoinedAfterCondition() {
    // given / when
    var types = at("ПослеВетвления = Данные", "ПослеВетвления = ".length());

    // then
    assertThat(qnames(types)).containsExactlyInAnyOrder("Число", "Строка");
  }

  @Test
  void assignmentInsideBranchIsNotVisibleBeforeIt() {
    // given / when
    var types = at("ДоВетвления = Счётчик", "ДоВетвления = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Число");
  }

  @Test
  void typeAfterOptionalBranchJoinsBothPaths() {
    // given / when
    var types = at("ПослеВетвления = Счётчик", "ПослеВетвления = ".length());

    // then
    assertThat(qnames(types)).containsExactlyInAnyOrder("Число", "Строка");
  }

  @Test
  void structureFieldIsNotVisibleBeforeItsInsert() {
    // given / when
    var types = at("ПослеПервойВставки = Данные", "ПослеПервойВставки = ".length());

    // then: вторая вставка идёт ниже по коду и здесь ещё не случилась.
    assertThat(fieldNames(types)).containsExactly("Первое");
  }

  @Test
  void structureFieldsAccumulateInStatementOrder() {
    // given / when
    var types = at("ПослеВторойВставки = Данные", "ПослеВторойВставки = ".length());

    // then
    assertThat(fieldNames(types)).containsExactlyInAnyOrder("Первое", "Второе");
  }

  @Test
  void valueTableColumnIsNotVisibleBeforeItsAdd() {
    // given / when
    var types = at("ПослеПервойКолонки = Таблица", "ПослеПервойКолонки = ".length());

    // then
    assertThat(columnNames(types)).containsExactly("Номенклатура");
  }

  @Test
  void valueTableColumnsAccumulateInStatementOrder() {
    // given / when
    var types = at("ПослеВторойКолонки = Таблица", "ПослеВторойКолонки = ".length());

    // then
    assertThat(columnNames(types)).containsExactlyInAnyOrder("Номенклатура", "Количество");
  }

  @Test
  void fieldInsertedInBranchIsVisibleAfterJoin() {
    // given: поле добавлено только в одной ветке — после слияния путей оно возможно.
    // when
    var types = at("ПослеВетвления = Набор", "ПослеВетвления = ".length());

    // then
    assertThat(fieldNames(types)).containsExactly("ИзВетки");
  }

  @Test
  void danglingDotDoesNotOfferFieldsInsertedBelow() {
    // given: автодополнение на `ЧтоТо.` выше по коду, чем вставки полей.
    var documentContext = TestUtils.getDocumentContextFromFile(
      "./src/test/resources/types/FlowAccumulationDanglingDot.bsl");
    var content = documentContext.getContent();
    var markerStart = content.indexOf("ЧтоТо.\n");
    assertThat(markerStart).as("висячая точка найдена в фикстуре").isNotNegative();
    var line = content.substring(0, markerStart).split("\n").length - 1;
    var lineStart = content.lastIndexOf('\n', markerStart - 1) + 1;
    var position = new Position(line, markerStart - lineStart + "ЧтоТо.".length());

    // when
    var types = typeService.receiverTypesAt(documentContext, position);

    // then: вставки ниже по коду здесь ещё не случились.
    assertThat(fieldNames(types)).isEmpty();
  }

  @Test
  void typeAtReferenceIsTakenAtThatOccurrence() {
    // given: тем же путём тип берёт hover — через ссылку, без узла дерева разбора.
    var documentContext = doc();
    var symbolTree = documentContext.getSymbolTree();
    var method = symbolTree.getMethodSymbol("ПоляСтруктурыНакапливаютсяПоПорядку").orElseThrow();
    var variable = symbolTree.getVariableSymbol("Данные", method).orElseThrow();
    var declaration = new Reference(
      variable, variable, documentContext.getUri(), variable.getSelectionRange(), OccurrenceType.DEFINITION);

    // when
    var types = typeService.typesAt(declaration);

    // then: в точке объявления вставок ещё не было.
    assertThat(fieldNames(types)).isEmpty();
  }

  @Test
  void loopBindingGivesElementType() {
    // given: связывание в «Для Каждого» — присваивание, которого нет отдельным оператором.
    // when
    var types = at("ВнутриЦикла = Элемент", "ВнутриЦикла = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void typesAfterBrokenCountedLoopAreNotLost() {
    // given: «Для Х Из Коллекция» без «Каждого» разбирается как счётный цикл без границ.
    // when
    var types = at("ПослеСломанногоЦикла = Значение", "ПослеСломанногоЦикла = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Число");
  }

  @Test
  void labelMergesTypesFromAllJumps() {
    // given: к метке ведут два пути — переход из ветки и обычное продолжение.
    // when
    var types = at("ПослеМетки = Значение", "ПослеМетки = ".length());

    // then
    assertThat(qnames(types)).containsExactlyInAnyOrder("Число", "Строка");
  }

  @Test
  void typeInsideIfConditionIsFlowSensitive() {
    // given: обращение стоит в самом условии — это самое частое место, где спрашивают тип.
    // when
    var types = at("Если СтрДлина(Значение) > 0", "Если СтрДлина(".length());

    // then: не объединение по области видимости, где было бы ещё и Число.
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void typeInsideWhileConditionIsFlowSensitive() {
    // given / when
    var types = at("Пока СтрДлина(Значение) > 100", "Пока СтрДлина(".length());

    // then
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void typeFlowsThroughAnotherVariable() {
    // given: тип «Вторая» получается из «Первой», которую перед этим переприсвоили.
    // Расчёт по потоку спрашивает тип «Первой» посреди расчёта того же тела.
    // when
    var types = at("ПослеЦепочки = Вторая", "ПослеЦепочки = ".length());

    // then: не объединение по области видимости, где было бы ещё и Число.
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void parameterReassignmentIsFlowSensitive() {
    // given: у параметра позиция символа — это имя в подписи метода, а не присваивание.
    // Раньше её принимали за присваивание, не находили в графе и выбрасывали параметр из
    // расчёта целиком.
    // when
    var before = at("ДоПереприсваивания = Заголовок", "ДоПереприсваивания = ".length());
    var after = at("ПослеПереприсваивания = Заголовок", "ПослеПереприсваивания = ".length());

    // then
    assertThat(qnames(before)).containsExactly("Строка");
    assertThat(qnames(after)).containsExactly("Число");
  }

  @Test
  void declaredVariableIsFlowSensitive() {
    // given: у объявленной через «Перем» позиция символа — сама запись объявления, тоже не
    // оператор графа.
    // when
    var types = at("ПослеОбъявленной = Объявленная", "ПослеОбъявленной = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void selfAssignmentAfterTypeChangeReadsOnlyPreviousType() {
    // given: правая часть читает ту же переменную, тип которой считается. Раньше такой
    // повторный вход уходил на объединение по области видимости, и к строке примешивалось
    // число от первого присваивания.
    // when
    var types = at("ПослеСамоприсваивания = Копилка", "ПослеСамоприсваивания = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void selfAssignmentReadsPreviousType() {
    // given / when
    var types = at("Накопитель = Накопитель + \"хвост\"", "Накопитель = ".length());

    // then
    assertThat(qnames(types)).containsExactly("Строка");
  }

  @Test
  void undefinedFromDeclarationSurvivesMergeWithBranchAssignment() {
    // given: «Перем ТолькоВВетке;», присваивание только внутри условия.
    // when
    var types = at("ПослеУсловия = ТолькоВВетке", "ПослеУсловия = ".length());

    // then: путь мимо ветки приносит значение от объявления, поэтому после слияния
    // видны оба состояния.
    assertThat(qnames(types)).containsExactlyInAnyOrder("Неопределено", "Булево");
  }

  @Test
  void incompleteForEachLoopWithoutInDoesNotBreakFlowOrModuleCells() {
    // given: недописанные «Для Каждого Причина;» и «Для Каждого;» без «Из» и выражения коллекции
    // (expression() == null), плюс модульная переменная для прохода через CellWriterInputs.controlReads.
    var documentContext = TestUtils.getDocumentContext("""
      Перем Модульная;

      Процедура НедописанныйЦикл()
      \tМодульная = 1;
      \tЗначение = 1;
      \tЗначение = "строка";
      \tДоЦикла = Значение;
      \tДля Каждого Причина;
      \tПослеЦикла = Значение;
      \tДля Каждого;
      КонецПроцедуры

      Процедура ЧтениеМодульной()
      \tИзМодуля = Модульная;
      КонецПроцедуры
      """);

    assertThat(Trees.findAllRuleNodes(documentContext.getAst(), BSLParser.RULE_forEachStatement))
      .hasSize(2)
      .allSatisfy(loop -> assertThat(((BSLParser.ForEachStatementContext) loop).expression()).isNull());

    // when
    var beforeTypes = at(documentContext, "ДоЦикла = Значение", "ДоЦикла = ".length());
    var afterTypes = at(documentContext, "ПослеЦикла = Значение", "ПослеЦикла = ".length());
    var moduleTypes = at(documentContext, "ИзМодуля = Модульная", "ИзМодуля = ".length());

    // then: раскладка не падает с NPE, диагностики и вывод типов отрабатывают штатно.
    assertThat(qnames(beforeTypes)).containsExactly("Строка");
    assertThat(qnames(afterTypes)).containsExactly("Строка");
    assertThat(qnames(moduleTypes)).containsExactlyInAnyOrder("Неопределено", "Число");
    assertThat(documentContext.getDiagnostics()).isNotNull();
  }

  @Test
  void incompleteForEachLoopWithoutCollectionPreservesBodySlots() {
    // given: «Для Каждого Причина Из Цикл» без выражения коллекции, но с телом цикла
    // (пустой оператор «;» не даёт ANTLR проглотить присваивание тела как выражение коллекции).
    var documentContext = TestUtils.getDocumentContext("""
      Процедура ЦиклБезКоллекции()
      \tЗначение = 1;
      \tДля Каждого Причина Из Цикл
      \t\t;
      \t\tЗначение = "строка";
      \t\tВнутриЦикла = Значение;
      \tКонецЦикла;
      КонецПроцедуры
      """);

    assertThat(Trees.findAllRuleNodes(documentContext.getAst(), BSLParser.RULE_forEachStatement))
      .singleElement()
      .satisfies(node -> {
        var loop = (BSLParser.ForEachStatementContext) node;
        assertThat(loop.codeBlock()).isNotNull();
        assertThat(loop.codeBlock().getStart().getLine()).isGreaterThan(loop.getStart().getLine());
      });

    // when
    var insideTypes = at(documentContext, "ВнутриЦикла = Значение", "ВнутриЦикла = ".length());

    // then: слот заголовка не перекрывает тело цикла и не срывает расчёт по потоку.
    assertThat(qnames(insideTypes)).containsExactly("Строка");
    assertThat(documentContext.getDiagnostics()).isNotNull();
  }

  @Test
  void emptyIfAndWhileConditionsDoNotBreakFlowLayout() {
    // given: пустые условия на разных строках, где ANTLR отдаёт stop раньше start
    // (пустой оператор «;» не даёт ANTLR проглотить присваивание тела как условие «Если»).
    var documentContext = TestUtils.getDocumentContext("""
      Процедура ПустыеУсловия()
      \tЗначение = 1;
      \tЕсли
      \tТогда
      \t\t;
      \t\tЗначение = "строка";
      \t\tВнутриЕсли = Значение;
      \tКонецЕсли;

      \tПока
      \tЦикл
      \t\tПрервать;
      \tКонецЦикла;
      \tПослеПока = Значение;
      КонецПроцедуры
      """);

    // when
    var insideIf = at(documentContext, "ВнутриЕсли = Значение", "ВнутриЕсли = ".length());
    var afterWhile = at(documentContext, "ПослеПока = Значение", "ПослеПока = ".length());

    // then
    assertThat(qnames(insideIf)).containsExactly("Строка");
    assertThat(qnames(afterWhile)).containsExactlyInAnyOrder("Число", "Строка");
    assertThat(documentContext.getDiagnostics()).isNotNull();
  }

  private TypeSet at(String marker, int offsetInMarker) {
    return at(doc(), marker, offsetInMarker);
  }

  private TypeSet at(DocumentContext documentContext, String marker, int offsetInMarker) {
    var content = documentContext.getContent();
    var markerStart = content.indexOf(marker);
    assertThat(markerStart).as("маркер '%s' найден в фикстуре", marker).isNotNegative();
    var targetOffset = markerStart + offsetInMarker;
    var lineStart = content.lastIndexOf('\n', targetOffset) + 1;
    var line = content.substring(0, targetOffset).split("\n").length - 1;
    var charInLine = targetOffset - lineStart;
    return typeService.expressionTypesAt(documentContext, new Position(line, charInLine + 1));
  }

  private static DocumentContext doc() {
    return TestUtils.getDocumentContextFromFile(
      "./src/test/resources/types/FlowSensitiveVariableTypes.bsl");
  }

  private static List<String> qnames(TypeSet types) {
    return types.refs().stream().map(ref -> ref.qualifiedName()).toList();
  }

  /** Имена полей «открытого» объекта данных — того единственного типа, что в наборе. */
  private static List<String> fieldNames(TypeSet types) {
    assertThat(types.refs()).hasSize(1);
    return List.copyOf(types.getLocalFields(types.refs().iterator().next()).keySet());
  }

  /** Имена колонок таблицы значений — поля типа строки, привязанного элементом. */
  private static List<String> columnNames(TypeSet types) {
    assertThat(types.refs()).hasSize(1);
    var tableRef = types.refs().iterator().next();
    var rowTypes = types.getElementTypes(tableRef);
    assertThat(rowTypes.refs()).hasSize(1);
    return List.copyOf(rowTypes.getLocalFields(rowTypes.refs().iterator().next()).keySet());
  }
}
