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
package com.github._1c_syntax.bsl.languageserver.types.index;

import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.events.ConfigurationTypesRegisteredEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentClearedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentClosedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentRemovedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent;
import com.github._1c_syntax.bsl.languageserver.references.model.OccurrenceType;
import com.github._1c_syntax.bsl.languageserver.references.model.Reference;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.ExpressionTypeInferencer;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.ExpressionTreeBuildingVisitor;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.eclipse.lsp4j.Location;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import java.net.URI;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class InferredExpressionTypeIndexTest extends AbstractServerContextAwareTest {

  @Autowired
  private InferredExpressionTypeIndex index;

  @Autowired
  private ExpressionTypeInferencer inferencer;

  @Autowired
  private ApplicationEventPublisher eventPublisher;

  @Test
  void cachesByNodeAndInvalidatesByUriEvents() {
    // given — документ и произвольный AST-узел в качестве ключа.
    var documentContext = TestUtils.getDocumentContext("""
      Процедура Тест()
          ТЗ = Новый ТаблицаЗначений;
          А = ТЗ.Колонки;
      КонецПроцедуры
      """);
    var serverContext = documentContext.getServerContext();
    var uri = documentContext.getUri();
    var node = documentContext.getAst();
    var types = TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "ТаблицаЗначений"));

    assertThat(index.get(uri, node)).as("до записи кэш пуст").isNull();

    index.put(uri, node, types, Set.of());
    assertThat(index.get(uri, node)).as("после записи тип возвращается").isEqualTo(types);

    // изменение содержимого сбрасывает кэш по URI.
    eventPublisher.publishEvent(new DocumentContextContentChangedEvent(documentContext));
    assertThat(index.get(uri, node)).as("сброс на изменение содержимого").isNull();

    // освобождение вторичных данных сбрасывает кэш по URI.
    index.put(uri, node, types, Set.of());
    eventPublisher.publishEvent(new ServerContextDocumentClearedEvent(serverContext, documentContext));
    assertThat(index.get(uri, node)).as("сброс на освобождение вторичных данных").isNull();

    // закрытие документа сбрасывает кэш по URI.
    index.put(uri, node, types, Set.of());
    eventPublisher.publishEvent(new ServerContextDocumentClosedEvent(serverContext, documentContext));
    assertThat(index.get(uri, node)).as("сброс на закрытие документа").isNull();

    // удаление файла сбрасывает кэш по URI.
    index.put(uri, node, types, Set.of());
    eventPublisher.publishEvent(new ServerContextDocumentRemovedEvent(serverContext, uri));
    assertThat(index.get(uri, node)).as("сброс на удаление файла").isNull();
  }

  @Test
  void fullyClearsOnConfigurationTypesRegistered() {
    // given — записи по двум разным документам.
    var doc1 = TestUtils.getDocumentContext("Процедура Тест1() КонецПроцедуры");
    var doc2 = TestUtils.getDocumentContext("Процедура Тест2() КонецПроцедуры");
    var types = TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка"));
    index.put(doc1.getUri(), doc1.getAst(), types, Set.of());
    index.put(doc2.getUri(), doc2.getAst(), types, Set.of());
    assertThat(index.get(doc1.getUri(), doc1.getAst())).isNotNull();
    assertThat(index.get(doc2.getUri(), doc2.getAst())).isNotNull();

    // when — зарегистрированы конфигурационные типы.
    eventPublisher.publishEvent(new ConfigurationTypesRegisteredEvent(doc1.getServerContext()));

    // then — полный сброс: конфигурационные член-доступы, инферившиеся в пусто,
    // должны быть пересчитаны с заполненным реестром.
    assertThat(index.get(doc1.getUri(), doc1.getAst())).as("полный сброс, doc1").isNull();
    assertThat(index.get(doc2.getUri(), doc2.getAst())).as("полный сброс, doc2").isNull();
  }

  @Test
  void invalidatesDependentsOfChangedDocument() {
    // given — типы в doc1 построены на doc2, а типы в doc3 — на doc1.
    var doc1 = TestUtils.getDocumentContext("Процедура Тест1() КонецПроцедуры");
    var doc2 = TestUtils.getDocumentContext("Процедура Тест2() КонецПроцедуры");
    var doc3 = TestUtils.getDocumentContext("Процедура Тест3() КонецПроцедуры");
    var types = TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка"));
    index.put(doc1.getUri(), doc1.getAst(), types, Set.of(doc2.getUri()));
    index.put(doc3.getUri(), doc3.getAst(), types, Set.of(doc1.getUri()));

    // when — изменился документ, на котором построена цепочка.
    eventPublisher.publishEvent(new DocumentContextContentChangedEvent(doc2));

    // then — сброшены и прямой потребитель, и потребитель потребителя.
    assertThat(index.get(doc1.getUri(), doc1.getAst())).as("прямой потребитель").isNull();
    assertThat(index.get(doc3.getUri(), doc3.getAst())).as("потребитель по цепочке").isNull();
  }

  @Test
  void rejectsNeutralResultComputedBeforeDependencyChange() {
    var document = TestUtils.getDocumentContext("Процедура Тест() КонецПроцедуры");
    var dependency = java.net.URI.create("file:///dependency.bsl");
    var node = document.getAst();
    var types = TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка"));
    var revision = index.inputRevision();

    index.clear(dependency);
    index.put(document.getUri(), node, types, Set.of(dependency), revision);

    assertThat(index.get(document.getUri(), node)).isNull();
    index.put(document.getUri(), node, types, Set.of(dependency), index.inputRevision());
    assertThat(index.get(document.getUri(), node)).isEqualTo(types);
    index.clear(dependency);
    assertThat(index.get(document.getUri(), node)).isNull();
  }

  @Test
  void survivesCircularDependencies() {
    // given — документы ссылаются друг на друга.
    var doc1 = TestUtils.getDocumentContext("Процедура Тест1() КонецПроцедуры");
    var doc2 = TestUtils.getDocumentContext("Процедура Тест2() КонецПроцедуры");
    var types = TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка"));
    index.put(doc1.getUri(), doc1.getAst(), types, Set.of(doc2.getUri()));
    index.put(doc2.getUri(), doc2.getAst(), types, Set.of(doc1.getUri()));

    // when
    eventPublisher.publishEvent(new DocumentContextContentChangedEvent(doc1));

    // then — обход круговой зависимости завершается и сбрасывает обе записи.
    assertThat(index.get(doc1.getUri(), doc1.getAst())).isNull();
    assertThat(index.get(doc2.getUri(), doc2.getAst())).isNull();
  }

  @Test
  void dataClearedDoesNotInvalidateOtherDocumentsRevisionOrPublications() {
    var doc1 = TestUtils.getDocumentContext(URI.create("file:///doc1.bsl"), "Функция Ф1() Возврат 1; КонецФункции");
    var doc2 = TestUtils.getDocumentContext(URI.create("file:///doc2.bsl"), "Функция Ф2() Возврат 2; КонецФункции");
    var types = TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число"));
    var method1 = doc1.getSymbolTree().getMethods().getFirst();
    var mode = ExecutionContext.SERVER;

    var revisionBefore = index.inputRevision();
    var neutral1 = index.neutralQuery(doc1.getUri(), doc1.getAst());
    var contextual1 = index.contextualQuery(doc1.getUri(), doc1.getAst(), mode);
    var methodQuery1 = index.contextualMethodQuery(doc1.getUri(), method1, mode);
    var neutral2 = index.neutralQuery(doc2.getUri(), doc2.getAst());

    // Освобождение вторичных данных другого документа не двигает общую ревизию и не мешает публикации doc1.
    eventPublisher.publishEvent(new ServerContextDocumentClearedEvent(doc2.getServerContext(), doc2));
    assertThat(index.inputRevision()).isEqualTo(revisionBefore);

    index.put(neutral1, types, Set.of());
    index.put(contextual1, types, Set.of());
    index.put(methodQuery1, new InferredExpressionTypeIndex.SettledContextualReturn(
      types, Set.of(), Set.of(doc2.getUri()), Set.of(), 4, false, false));
    // Устаревший запрос для очищенного doc2 отклоняется по идентичности бакета.
    index.put(neutral2, types, Set.of());

    assertThat(index.get(doc1.getUri(), doc1.getAst())).isEqualTo(types);
    assertThat(index.contextualQuery(doc1.getUri(), doc1.getAst(), mode).cached()).isEqualTo(types);
    assertThat(index.contextualMethodQuery(doc1.getUri(), method1, mode).cached()).isNotNull();
    assertThat(index.get(doc2.getUri(), doc2.getAst())).isNull();

    // Реальная правка зависимости doc2 сбрасывает кэш методов doc1.
    eventPublisher.publishEvent(new DocumentContextContentChangedEvent(doc2));
    assertThat(index.inputRevision()).isGreaterThan(revisionBefore);
    assertThat(index.contextualMethodQuery(doc1.getUri(), method1, mode).cached()).isNull();
  }

  @Test
  void inferencerReusesSettledContextualReturnAcrossUnrelatedDocumentClear() {
    var doc1 = TestUtils.getDocumentContext(URI.create("file:///settled-doc1.bsl"), """
      Функция ВернутьЧисло()
          #Если Сервер Тогда
              Возврат 42;
          #Иначе
              Возврат "текст";
          #КонецЕсли
      КонецФункции

      Процедура Проверка()
          Первый = ВернутьЧисло();
          Второй = ВернутьЧисло();
      КонецПроцедуры
      """);
    var doc2 = TestUtils.getDocumentContext(URI.create("file:///settled-doc2.bsl"), """
      Функция Другая()
          Возврат Истина;
      КонецФункции
      """);
    eventPublisher.publishEvent(new ServerContextPopulatedEvent(doc1.getServerContext()));
    var method1 = doc1.getSymbolTree().getMethods().getFirst();
    var callExprs = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(doc1.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "ВернутьЧисло()".equals(expr.getText()))
      .toList();
    assertThat(callExprs).hasSize(2);

    var firstExpr = ExpressionTreeBuildingVisitor.buildExpressionTree(callExprs.getFirst());
    var secondExpr = ExpressionTreeBuildingVisitor.buildExpressionTree(callExprs.get(1));
    assertThat(firstExpr).isNotNull();
    assertThat(secondExpr).isNotNull();

    var first = inferencer.infer(firstExpr, doc1, ExecutionContext.SERVER);
    assertThat(first).isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число")));
    var cachedBefore = index.contextualMethodQuery(doc1.getUri(), method1, ExecutionContext.SERVER).cached();
    assertThat(cachedBefore).isNotNull();

    eventPublisher.publishEvent(new ServerContextDocumentClearedEvent(doc2.getServerContext(), doc2));

    var cachedAfterClear = index.contextualMethodQuery(doc1.getUri(), method1, ExecutionContext.SERVER).cached();
    assertThat(cachedAfterClear).isSameAs(cachedBefore);
    // Второй вызов — отдельный AST-узел, поэтому кеш корневых выражений промахивается и используется SettledContextualReturn.
    assertThat(inferencer.infer(secondExpr, doc1, ExecutionContext.SERVER))
      .isEqualTo(first);
    assertThat(index.contextualMethodQuery(doc1.getUri(), method1, ExecutionContext.SERVER).cached())
      .isSameAs(cachedBefore);

    eventPublisher.publishEvent(new DocumentContextContentChangedEvent(doc1));
    assertThat(index.contextualMethodQuery(doc1.getUri(), method1, ExecutionContext.SERVER).cached()).isNull();
  }

  @Test
  void requestLocalForeignContextualReadDoesNotPublishStaleSharedReturn() {
    var root = Path.of("src/test/resources/metadata/commonModuleCalls");
    initServerContext(root);
    var foreignUri = root.resolve("CommonModules/СерверныйМодульВызовСервера/Ext/Module.bsl").toUri();
    var foreignDoc = TestUtils.getDocumentContext(foreignUri, """
      Функция Значение() Экспорт
          Возврат 1;
      КонецФункции
      """, context);
    var callerDoc = TestUtils.getDocumentContext(root.resolve("CommonModules/СерверныйМодуль/Ext/Module.bsl").toUri(), """
      Функция Промежуточная()
          Возврат СерверныйМодульВызовСервера.Значение();
      КонецФункции

      Функция Потребитель()
          Возврат Промежуточная();
      КонецФункции

      Процедура Проверка()
          Первая = Промежуточная();
          Вторая = Потребитель();
      КонецПроцедуры
      """, context);
    eventPublisher.publishEvent(new ServerContextPopulatedEvent(context));

    var consumerMethod = callerDoc.getSymbolTree().getMethods().stream()
      .filter(method -> "Потребитель".equals(method.getName()))
      .findFirst()
      .orElseThrow();
    var secondVar = callerDoc.getSymbolTree().getVariables().stream()
      .filter(variable -> "Вторая".equals(variable.getName()))
      .findFirst()
      .orElseThrow();
    var ref = Reference.of(
      secondVar,
      secondVar,
      new Location(callerDoc.getUri().toString(), secondVar.getSelectionRange()),
      OccurrenceType.DEFINITION
    );

    assertThat(inferencer.inferVariableAt(ref, ExecutionContext.SERVER))
      .isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число")));
    assertThat(index.contextualMethodQuery(callerDoc.getUri(), consumerMethod, ExecutionContext.SERVER).cached())
      .isNull();

    // Правка чужого модуля обновляет возвращаемый тип без устаревшей записи в общем кеше.
    context.rebuildDocument(foreignDoc, """
      Функция Значение() Экспорт
          Возврат "строка";
      КонецФункции
      """, 2);
    var callExpr = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(callerDoc.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "Потребитель()".equals(expr.getText()))
      .findFirst()
      .orElseThrow();
    var expr = ExpressionTreeBuildingVisitor.buildExpressionTree(callExpr);
    assertThat(expr).isNotNull();
    assertThat(inferencer.infer(expr, callerDoc, ExecutionContext.SERVER))
      .isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка")));
  }

  @Test
  void cachedFlowFactsHitWithoutForeignDependencyDoesNotPublishStaleSharedReturn() {
    var root = Path.of("src/test/resources/metadata/commonModuleCalls");
    initServerContext(root, false);
    var foreignUri = root.resolve("CommonModules/СерверныйМодуль/Ext/Module.bsl").toUri();
    var callerUri = root.resolve("CommonModules/КлиентСерверныйМодуль/Ext/Module.bsl").toUri();
    var foreignDoc = TestUtils.getDocumentContext(foreignUri, """
      Функция ПолучитьЗначение() Экспорт
          Возврат 1;
      КонецФункции
      """, context);
    var callerDoc = TestUtils.getDocumentContext(callerUri, """
      Функция Внутренняя()
          Результат = СерверныйМодуль.ПолучитьЗначение();
          Возврат Результат;
      КонецФункции

      Функция Обертка()
          Возврат Внутренняя();
      КонецФункции

      Процедура Проверка()
          Выбор = ?(Истина, Внутренняя(), 0);
          Итог = Обертка();
      КонецПроцедуры
      """, context);
    eventPublisher.publishEvent(new ServerContextPopulatedEvent(context));

    var internalMethod = callerDoc.getSymbolTree().getMethods().stream()
      .filter(method -> "Внутренняя".equals(method.getName()))
      .findFirst()
      .orElseThrow();
    var resultVar = callerDoc.getSymbolTree().getVariables().stream()
      .filter(variable -> "Результат".equals(variable.getName()))
      .findFirst()
      .orElseThrow();
    var ref = Reference.of(
      resultVar,
      resultVar,
      new Location(callerDoc.getUri().toString(), resultVar.getSelectionRange()),
      OccurrenceType.DEFINITION
    );

    // Прогреваем кеш фактов потока Внутренняя() отдельным запросом переменной.
    assertThat(inferencer.inferVariableAt(ref, ExecutionContext.SERVER))
      .isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число")));

    var ternaryExpr = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(callerDoc.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> expr.getText().startsWith("?(Истина,Внутренняя()"))
      .findFirst()
      .orElseThrow();
    var ternaryTree = ExpressionTreeBuildingVisitor.buildExpressionTree(ternaryExpr);
    assertThat(ternaryTree).isNotNull();
    assertThat(inferencer.infer(ternaryTree, callerDoc, ExecutionContext.SERVER))
      .isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число")));
    assertThat(index.contextualMethodQuery(callerDoc.getUri(), internalMethod, ExecutionContext.SERVER).cached())
      .isNull();

    context.rebuildDocument(foreignDoc, """
      Функция ПолучитьЗначение() Экспорт
          Возврат "строка";
      КонецФункции
      """, 2);
    var wrapperCall = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(callerDoc.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "Обертка()".equals(expr.getText()))
      .findFirst()
      .orElseThrow();
    var wrapperTree = ExpressionTreeBuildingVisitor.buildExpressionTree(wrapperCall);
    assertThat(wrapperTree).isNotNull();
    assertThat(inferencer.infer(wrapperTree, callerDoc, ExecutionContext.SERVER))
      .isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка")));
  }

  @Test
  void externalCommentLinksInColdFlowDoNotPublishStaleSharedReturn() {
    var root = Path.of("src/test/resources/metadata/commonModuleCalls");
    initServerContext(root, false);
    var foreignUri = root.resolve("CommonModules/СерверныйМодуль/Ext/Module.bsl").toUri();
    var callerUri = root.resolve("CommonModules/КлиентСерверныйМодуль/Ext/Module.bsl").toUri();
    var foreignDoc = TestUtils.getDocumentContext(foreignUri, """
      // Возвращаемое значение:
      //  Число - число
      Функция ПолучитьЗначение() Экспорт
          Возврат 1;
      КонецФункции
      """, context);
    var callerDoc = TestUtils.getDocumentContext(callerUri, """
      Функция ЧерезКомментарийПрисваивания()
          Результат = 1; // см. СерверныйМодуль.ПолучитьЗначение
          Возврат Результат;
      КонецФункции

      Функция ОберткаПрисваивания()
          Возврат ЧерезКомментарийПрисваивания();
      КонецФункции

      // Параметры:
      //  Парам - см. СерверныйМодуль.ПолучитьЗначение - вход
      Функция ЧерезКомментарийПараметра(Парам = Неопределено)
          Возврат Парам;
      КонецФункции

      Функция ОберткаПараметра()
          Возврат ЧерезКомментарийПараметра();
      КонецФункции

      Процедура Проверка()
          Выбор1 = ?(Истина, ЧерезКомментарийПрисваивания(), 0);
          Выбор2 = ?(Истина, ЧерезКомментарийПараметра(), 0);
          Итог1 = ОберткаПрисваивания();
          Итог2 = ОберткаПараметра();
      КонецПроцедуры
      """, context);
    eventPublisher.publishEvent(new ServerContextPopulatedEvent(context));

    var assignMethod = callerDoc.getSymbolTree().getMethods().stream()
      .filter(method -> "ЧерезКомментарийПрисваивания".equals(method.getName()))
      .findFirst()
      .orElseThrow();
    var paramMethod = callerDoc.getSymbolTree().getMethods().stream()
      .filter(method -> "ЧерезКомментарийПараметра".equals(method.getName()))
      .findFirst()
      .orElseThrow();
    var choice1Var = callerDoc.getSymbolTree().getVariables().stream()
      .filter(variable -> "Выбор1".equals(variable.getName()))
      .findFirst()
      .orElseThrow();
    var choice2Var = callerDoc.getSymbolTree().getVariables().stream()
      .filter(variable -> "Выбор2".equals(variable.getName()))
      .findFirst()
      .orElseThrow();

    assertThat(inferencer.inferVariableAt(Reference.of(
      choice1Var, choice1Var,
      new Location(callerDoc.getUri().toString(), choice1Var.getSelectionRange()),
      OccurrenceType.DEFINITION
    ), ExecutionContext.SERVER)).isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число")));
    assertThat(inferencer.inferVariableAt(Reference.of(
      choice2Var, choice2Var,
      new Location(callerDoc.getUri().toString(), choice2Var.getSelectionRange()),
      OccurrenceType.DEFINITION
    ), ExecutionContext.SERVER)).isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Число")));

    assertThat(index.contextualMethodQuery(callerDoc.getUri(), assignMethod, ExecutionContext.SERVER).cached())
      .isNull();
    assertThat(index.contextualMethodQuery(callerDoc.getUri(), paramMethod, ExecutionContext.SERVER).cached())
      .isNull();

    context.rebuildDocument(foreignDoc, """
      // Возвращаемое значение:
      //  Строка - строка
      Функция ПолучитьЗначение() Экспорт
          Возврат "строка";
      КонецФункции
      """, 2);

    var assignWrapperCall = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(callerDoc.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "ОберткаПрисваивания()".equals(expr.getText()))
      .findFirst()
      .orElseThrow();
    var paramWrapperCall = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(callerDoc.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "ОберткаПараметра()".equals(expr.getText()))
      .findFirst()
      .orElseThrow();
    var assignTree = ExpressionTreeBuildingVisitor.buildExpressionTree(assignWrapperCall);
    var paramTree = ExpressionTreeBuildingVisitor.buildExpressionTree(paramWrapperCall);
    assertThat(assignTree).isNotNull();
    assertThat(paramTree).isNotNull();

    assertThat(inferencer.infer(assignTree, callerDoc, ExecutionContext.SERVER).refs())
      .containsExactlyInAnyOrder(
        new TypeRef(TypeKind.PRIMITIVE, "Число"),
        new TypeRef(TypeKind.PRIMITIVE, "Строка")
      );
    assertThat(inferencer.infer(paramTree, callerDoc, ExecutionContext.SERVER))
      .isEqualTo(TypeSet.of(new TypeRef(TypeKind.PRIMITIVE, "Строка")));
  }

  @Test
  void localCommentTypesRemainEligibleForSharedPublication() {
    var doc = TestUtils.getDocumentContext(URI.create("file:///local-comment-settled.bsl"), """
      Функция ЛокальноТипизированная()
          #Если Сервер Тогда
              Результат = 1; // Строка
              Возврат Результат;
          #Иначе
              Возврат Истина;
          #КонецЕсли
      КонецФункции

      Процедура Проверка()
          Итог = ЛокальноТипизированная();
      КонецПроцедуры
      """);
    eventPublisher.publishEvent(new ServerContextPopulatedEvent(doc.getServerContext()));
    var method = doc.getSymbolTree().getMethods().getFirst();
    var callExpr = Trees.<BSLParser.ExpressionContext>findAllRuleNodes(doc.getAst(), BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "ЛокальноТипизированная()".equals(expr.getText()))
      .findFirst()
      .orElseThrow();
    var exprTree = ExpressionTreeBuildingVisitor.buildExpressionTree(callExpr);
    assertThat(exprTree).isNotNull();

    assertThat(inferencer.infer(exprTree, doc, ExecutionContext.SERVER).refs())
      .containsExactlyInAnyOrder(
        new TypeRef(TypeKind.PRIMITIVE, "Число"),
        new TypeRef(TypeKind.PRIMITIVE, "Строка")
      );
    assertThat(index.contextualMethodQuery(doc.getUri(), method, ExecutionContext.SERVER).cached())
      .isNotNull();
  }
}
