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
package com.github._1c_syntax.bsl.languageserver.types.inferencer;

import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.index.InferredExpressionTypeIndex;
import com.github._1c_syntax.bsl.languageserver.types.index.MethodReturnTypeIndexer;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.types.registry.ConfigurationTypesProvider;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import static com.github._1c_syntax.bsl.languageserver.util.TestUtils.PATH_TO_METADATA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

@CleanupContextBeforeClassAndAfterClass
@TestPropertySource(properties = "app.platform-context.enabled=false")
class ModuleVariableVisibilityTest extends AbstractServerContextAwareTest {
  @Autowired
  private ExpressionTypeInferencer inferencer;
  @Autowired
  private VariableFlowAnalyzer analyzer;
  @Autowired
  private MethodReturnTypeIndexer indexer;
  @Autowired
  private InferredExpressionTypeIndex expressions;
  @Autowired
  private TypeService typeService;
  @Autowired
  private TypeRegistry typeRegistry;
  @Autowired
  private ConfigurationTypesProvider configurationTypes;
  @Autowired
  private ApplicationEventPublisher publisher;

  @BeforeEach
  void setUp() {
    initServerContext();
  }

  @Test
  void preparationPublishesCompleteCellsWithoutPublishingMethodReturns() {
    var document = document("""
      Var Shared;
      Procedure Fill()
        Shared = Seed();
      EndProcedure
      Function Seed()
        Return "ready";
      EndFunction
      """);
    var tree = document.getSymbolTree();
    var seed = tree.getMethodSymbol("Seed").orElseThrow();
    var shared = tree.getModuleVariableVisibleFromMethods("Shared").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var neutral = InferenceContext.neutral(document);
    neutral.contextualReturns.preparingCells = true;

    TypeSet value = ReflectionTestUtils.invokeMethod(target, "methodReturnType", seed, neutral);

    assertThat(value.refs()).extracting(TypeRef::qualifiedName).containsExactly("Строка");
    assertThat(indexer.isIndexed(seed)).isFalse();

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(shared));

    assertThat(preparedCells(document).get(shared).refs()).extracting(TypeRef::qualifiedName)
      .containsExactlyInAnyOrder("Строка", "Неопределено");
    assertThat(indexer.isIndexed(seed)).isFalse();
  }

  @Test
  void preparationDoesNotPublishCellsAfterDepthCut() {
    var source = new StringBuilder("""
      Var Shared;
      Procedure Fill()
        Shared = Step0();
      EndProcedure
      """);
    for (var i = 0; i < 64; i++) {
      source.append("Function Step%d()%n".formatted(i));
      source.append(i == 63 ? "Return \"ready\";\n" : "Return Step%d();%n".formatted(i + 1));
      source.append("EndFunction\n");
    }
    var document = document(source.toString());
    var tree = document.getSymbolTree();
    var shared = tree.getModuleVariableVisibleFromMethods("Shared").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(shared));

    assertThat(preparedCells(document)).doesNotContainKey(shared);
    assertThat(tree.getMethods()).noneMatch(indexer::isIndexed);
  }

  @Test
  void preparationDoesNotPublishCellsAfterCuttingARecursiveReturn() {
    var document = document("""
      Var Shared;
      Procedure Fill()
        Shared = Seed();
      EndProcedure
      Function Seed()
        Return ?(True, Seed(), "ready");
      EndFunction
      """);
    var tree = document.getSymbolTree();
    var shared = tree.getModuleVariableVisibleFromMethods("Shared").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(shared));

    assertThat(preparedCells(document)).doesNotContainKey(shared);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void deferredResolutionOnlySharesCompletePreparedCells(boolean complete) {
    var configuration = Path.of("src/test/resources/metadata/commonModuleCalls");
    initServerContext(configuration, false);
    context.getConfiguration();
    configurationTypes.tryRegister();
    var consumer = configuration.resolve("CommonModules/КлиентСерверныйМодуль/Ext/Module.bsl").toUri();
    var document = TestUtils.getDocumentContext(consumer, """
      Перем Кэш;

      Процедура Заполнить()
        Кэш = Семя();
      КонецПроцедуры

      Функция Семя()
        Возврат %s;
      КонецФункции

      Функция ПрочитатьКэш()
        Возврат Кэш;
      КонецФункции

      Функция Вход1() Экспорт
      #Если Сервер Тогда
        Возврат ?(Истина, ПрочитатьКэш(), СерверныйМодуль.Маркер());
      #КонецЕсли
      КонецФункции

      Функция Вход2() Экспорт
      #Если Сервер Тогда
        Возврат ?(Истина, ПрочитатьКэш(), СерверныйМодуль.Маркер());
      #КонецЕсли
      КонецФункции
      """.formatted(complete ? "1" : "?(Истина, Семя(), 1)"), context);
    var tree = document.getSymbolTree();
    var shared = tree.getModuleVariableVisibleFromMethods("Кэш").orElseThrow();
    var entryPoints = List.of(tree.getMethodSymbol("Вход1").orElseThrow(), tree.getMethodSymbol("Вход2").orElseThrow());
    assertThat(entryPoints).noneMatch(indexer::isIndexed);

    var supplier = configuration.resolve("CommonModules/СерверныйМодуль/Ext/Module.bsl").toUri();
    TestUtils.getDocumentContext(supplier, """
      Функция Маркер() Экспорт
        Возврат "готово";
      КонецФункции
      """, context);
    analyzer.clear(document.getUri());
    var attempts = new AtomicInteger();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    VariableFlowAnalyzer flow = AopTestUtils.getUltimateTargetObject(analyzer);
    var observed = spy(flow);
    doAnswer(invocation -> {
      List<VariableSymbol> variables = invocation.getArgument(1);
      FlowInputs inputs = invocation.getArgument(2);
      if (inputs.executionContext() == ExecutionContext.SERVER && variables.contains(shared)) {
        attempts.incrementAndGet();
      }
      return invocation.callRealMethod();
    }).when(observed).ensureCellsFor(eq(document), anyList(), any(FlowInputs.class), any(BooleanSupplier.class));
    ReflectionTestUtils.setField(target, "variableFlowAnalyzer", observed);
    try {
      publisher.publishEvent(new ServerContextPopulatedEvent(context));
    } finally {
      ReflectionTestUtils.setField(target, "variableFlowAnalyzer", analyzer);
    }

    var expectedReturnTypes = complete ? List.of("Строка", "Число") : List.of("Строка");
    assertThat(entryPoints).allSatisfy(method -> assertThat(typeService.getReturnTypes(method).refs())
      .extracting(TypeRef::qualifiedName).containsAll(expectedReturnTypes));
    if (complete) {
      assertThat(attempts).hasValue(1);
      assertThat(preparedCells(document)).hasEntrySatisfying(shared, types -> assertThat(types.refs())
        .extracting(TypeRef::qualifiedName).contains("Число"));
    } else {
      assertThat(attempts.get()).isPositive();
      assertThat(preparedCells(document)).doesNotContainKey(shared);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preparationDoesNotPublishCellsWithAnExternalTypeComment(boolean onDeclaration) {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    var link = " // См. ОбщегоНазначения.ЗначениеВМассиве";
    var document = document("""
      Перем Общая;%s
      Процедура Заполнить()
        Общая = 1;%s
      КонецПроцедуры
      """.formatted(onDeclaration ? link : "", onDeclaration ? "" : link));
    var shared = document.getSymbolTree().getModuleVariableVisibleFromMethods("Общая").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(shared));

    assertThat(preparedCells(document)).doesNotContainKey(shared);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preparationFollowsLocalCommentLinksToTheirReturnDescription(boolean externalReturn) {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    var returnDescription = externalReturn ? "См. ОбщегоНазначения.ЗначениеВМассиве" : "Строка";
    var document = document("""
      Перем Общая;
      Процедура Заполнить()
        Общая = 1; // См. ТипЗначения
      КонецПроцедуры
      // Возвращаемое значение:
      //  %s
      Функция ТипЗначения()
        Возврат "готово";
      КонецФункции
      """.formatted(returnDescription));
    var shared = document.getSymbolTree().getModuleVariableVisibleFromMethods("Общая").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(shared));

    if (externalReturn) {
      assertThat(preparedCells(document)).doesNotContainKey(shared);
    } else {
      assertThat(preparedCells(document).get(shared).refs()).extracting(TypeRef::qualifiedName).contains("Строка");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preparationChecksTypeLinksOfParametersReadByTheWriter(boolean externalType) {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    var parameterType = externalType ? "См. ОбщегоНазначения.ЗначениеВМассиве" : "Число";
    var document = document("""
      Перем Общая;
      Процедура Заполнить()
        Общая = ЗначениеДляЗаписи(1);
      КонецПроцедуры
      // Параметры:
      //  Источник - %s
      Функция ЗначениеДляЗаписи(Источник)
        Возврат Источник;
      КонецФункции
      """.formatted(parameterType));
    var shared = document.getSymbolTree().getModuleVariableVisibleFromMethods("Общая").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(shared));

    if (externalType) {
      assertThat(preparedCells(document)).doesNotContainKey(shared);
    } else {
      assertThat(preparedCells(document).get(shared).refs()).extracting(TypeRef::qualifiedName).contains("Число");
    }
  }

  @Test
  void preparationChecksTheTypeCommentOfAnOwnExportedProperty() {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    TestUtils.getDocumentContextFromFile(PATH_TO_METADATA + "/CommonModules/ОбщегоНазначения/Ext/Module.bsl");
    var document = TestUtils.getDocumentContextFromFile(PATH_TO_METADATA
      + "/Catalogs/СправочникСМенеджером/Ext/ObjectModule.bsl");
    var owner = typeRegistry.resolve("СправочникОбъект.СправочникСМенеджером").orElseThrow();
    var members = typeRegistry.getMembers(owner, document.getFileType());
    var external = members.stream().filter(member -> member.matches("ИтогРасчёта")).findFirst().orElseThrow();
    var local = members.stream().filter(member -> member.matches("Данные")).findFirst().orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var isolated = new InferenceContext(document, ExecutionContext.SERVER);
    isolated.contextualReturns.preparingCells = true;

    TypeSet localTypes = ReflectionTestUtils.invokeMethod(target, "typesOfMember", local, "Данные",
      MemberKind.PROPERTY, TypeSet.EMPTY, isolated);
    assertThat(localTypes.refs()).extracting(TypeRef::qualifiedName).containsExactly("Структура");
    assertThat(isolated.sawMissing()).isFalse();

    TypeSet externalTypes = ReflectionTestUtils.invokeMethod(target, "typesOfMember", external, "ИтогРасчёта",
      MemberKind.PROPERTY, TypeSet.EMPTY, isolated);
    assertThat(externalTypes.refs()).extracting(TypeRef::qualifiedName).containsExactly("Массив");
    assertThat(isolated.sawMissing()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void preparationCanShareOnlyIndependentlySettledInputs(boolean independent) {
    var root = Path.of("src/test/resources/metadata/commonModuleCalls");
    initServerContext(root, false);
    context.getConfiguration();
    configurationTypes.tryRegister();
    var supplier = root.resolve("CommonModules/СерверныйМодуль/Ext/Module.bsl").toUri();
    TestUtils.getDocumentContext(supplier, """
      Функция Маркер() Экспорт
        Возврат "готово";
      КонецФункции
      """, context);
    var consumer = root.resolve("CommonModules/КлиентСерверныйМодуль/Ext/Module.bsl").toUri();
    var document = TestUtils.getDocumentContext(consumer, """
      Перем Источник;
      Перем Кэш;

      Процедура ЗаполнитьИсточник()
        Источник = %s;
      КонецПроцедуры

      Процедура ЗаполнитьКэш()
        Кэш = Источник;
      КонецПроцедуры
      """.formatted(independent ? "\"готово\"" : "СерверныйМодуль.Маркер()"), context);
    var tree = document.getSymbolTree();
    var source = tree.getModuleVariableVisibleFromMethods("Источник").orElseThrow();
    var cache = tree.getModuleVariableVisibleFromMethods("Кэш").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var request = new InferenceContext(document, ExecutionContext.SERVER);
    if (independent) {
      ReflectionTestUtils.invokeMethod(target, "prepareCells", request, List.of(source));
    } else {
      FlowInputs ordinary = ReflectionTestUtils.invokeMethod(target, "flowInputs", source, request);
      VariableFlowAnalyzer flow = AopTestUtils.getUltimateTargetObject(analyzer);
      flow.ensureCellsFor(document, List.of(source), ordinary, null);
    }
    assertThat(preparedCells(document)).hasEntrySatisfying(source, types -> assertThat(types.refs())
      .extracting(TypeRef::qualifiedName).contains("Строка")).doesNotContainKey(cache);

    ReflectionTestUtils.invokeMethod(target, "prepareCells",
      new InferenceContext(document, ExecutionContext.SERVER), List.of(cache));

    if (independent) {
      assertThat(preparedCells(document)).hasEntrySatisfying(cache, types -> assertThat(types.refs())
        .extracting(TypeRef::qualifiedName).contains("Строка"));
    } else {
      assertThat(preparedCells(document)).doesNotContainKey(cache);
    }
  }

  private Map<VariableSymbol, TypeSet> preparedCells(DocumentContext document) {
    VariableFlowAnalyzer target = AopTestUtils.getUltimateTargetObject(analyzer);
    Map<VariableSymbol, VariableFlowAnalyzer.SettledCell> cells =
      ReflectionTestUtils.invokeMethod(target, "cellsOf", document, ExecutionContext.SERVER);
    return cells.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().types()));
  }

  @Test
  void computingOneCellDoesNotEvaluateAnUnrelatedWriteInTheSameProcedure() {
    var document = document("""
      Var Needed;
      Var Other;
      Procedure WriteState()
        Value = "ready";
        Prepared = Value;
        Needed = Prepared;
        Unused = Recursive();
        Other = Recursive();
      EndProcedure
      Function Recursive()
        Result = New Structure;
        Result.Insert("Next", Recursive());
        Return Result;
      EndFunction
      Function Independent()
        Result = Needed;
        Return Result;
      EndFunction
      """);
    var method = document.getSymbolTree().getMethodSymbol("Independent").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var original = (ReturnTypeFromBodyInference) ReflectionTestUtils.getField(target, "returnTypeFromBodyInference");
    var counted = spy(original);
    var unrelatedCalls = new AtomicInteger();
    doAnswer(invocation -> {
      var called = (MethodSymbol) invocation.getArgument(0);
      if (called.getName().equals("Recursive")) {
        unrelatedCalls.incrementAndGet();
      }
      return invocation.callRealMethod();
    }).when(counted).of(any(), any(), any(), any());
    ReflectionTestUtils.setField(target, "returnTypeFromBodyInference", counted);
    try {
      assertThat(inferencer.computeReturnTypes(method).types().refs())
        .extracting(TypeRef::qualifiedName).contains("Строка");
      assertThat(unrelatedCalls.get()).as("the other module write and unused local are not inputs of Needed").isZero();
    } finally {
      ReflectionTestUtils.setField(target, "returnTypeFromBodyInference", original);
    }
  }

  @Test
  void aReadCellKeepsItsValueAtTheAssignmentRatherThanItsWholeScopeUnion() {
    var document = document("""
      Var Needed;
      Var Other;
      Procedure WriteState()
        Other = "ready";
        Needed = Other;
      EndProcedure
      Procedure WriteNumber()
        Other = 1;
      EndProcedure
      Function Read()
        Result = Needed;
        Return Result;
      EndFunction
      """);

    assertThat(inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow())
      .types().refs()).extracting(TypeRef::qualifiedName).contains("Строка").doesNotContain("Число");
  }

  @Test
  void moduleInitializationDoesNotReadEveryVisibleCell() {
    var document = document("""
      Var Needed;
      Var Other;
      Procedure WriteOther()
        Other = Recursive();
      EndProcedure
      Function Recursive()
        Result = New Structure;
        Result.Insert("Next", Recursive());
        Return Result;
      EndFunction
      Function Independent()
        Result = Needed;
        Return Result;
      EndFunction
      Needed = "ready";
      """);

    assertThat(recursiveBodiesForIndependent(document)).isZero();
  }

  @Test
  void aReverseCellChainReachesItsFixedPointBeforePublication() {
    var source = new StringBuilder();
    for (var i = 0; i < 20; i++) {
      source.append("Var V%02d;%n".formatted(i));
    }
    for (var i = 0; i < 20; i++) {
      source.append("Procedure Write%02d()%n".formatted(i));
      source.append(i == 19 ? "V19 = \"ready\";\n" : "V%02d = V%02d;%n".formatted(i, i + 1));
      source.append("EndProcedure\n");
    }
    source.append("Function Read() Result = V00; Return Result; EndFunction\n");
    var document = document(source.toString());
    var result = inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow());

    assertThat(result.types().refs()).extracting(TypeRef::qualifiedName).contains("Строка");
    assertThat(result.incomplete()).isFalse();
  }

  @Test
  void anExpandingCellIsNotReportedAsACompleteReturnType() {
    var document = document("""
      Var Shared;
      Procedure Grow()
        Shared = New Structure("Next", Shared);
      EndProcedure
      Function Read()
        Result = Shared;
        Return Result;
      EndFunction
      """);
    var result = inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow());

    assertThat(result.incomplete()).isTrue();
    assertThat(result.incompleteMethodReturns()).as("a capped cell is not a missing method-return cycle").isNull();
    var repeated = inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow());
    assertThat(repeated.incomplete()).as("the previous partial cells must not become a settled cache hit").isTrue();
  }

  @Test
  void recursiveReturnKeepsNestedFieldTypesWhenReadThroughAModuleCell() {
    var document = document("""
      Var Shared;
      Procedure Write()
        Shared = Outer();
      EndProcedure
      Function Read()
        Result = Shared;
        Return Result;
      EndFunction
      Function Outer()
        Result = New Structure("Name", "ready");
        Result.Insert("Next", Branch());
        Return Result;
      EndFunction
      Function Branch()
        Existing = Shared;
        If Flag Then
          Return Outer();
        EndIf;
        Return Existing = Undefined;
      EndFunction
      """);
    var method = document.getSymbolTree().getMethodSymbol("Read").orElseThrow();

    var result = inferencer.computeReturnTypes(method);

    assertThat(result.types().getFieldTypes("Name").refs()).extracting(TypeRef::qualifiedName)
      .containsExactly("Строка");
    assertThat(result.types().getFieldTypes("Next").refs()).extracting(TypeRef::qualifiedName)
      .contains("Структура");
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"ready\"", "\"Unrelated\"", "Receiver.Unrelated", "Receiver.Child.Unrelated",
    "Receiver[\"Unrelated\"]", "Unrelated()"})
  void localResultDoesNotAnalyzeUnrelatedModuleState(String expression) {
    var document = document("""
      Var Unrelated;
      Procedure Initialize()
        Unrelated = Recursive();
      EndProcedure
      Function Recursive()
        Result = New Structure;
        Result.Insert("Next", Recursive());
        Return Result;
      EndFunction
      Function Unrelated()
        Return "ready";
      EndFunction
      Function Independent()
        // Unrelated is a name in a comment, not a variable read.
        Receiver = New Structure("Unrelated, Child", "ready", New Structure("Unrelated", "ready"));
        Result = %s;
        Return Result;
      EndFunction
      """.formatted(expression));

    assertThat(recursiveBodiesForIndependent(document)).isZero();
  }

  @Test
  void localDeclarationShadowsTheModuleVariable() {
    var document = document("""
      Var Unrelated;
      Procedure Initialize()
        Unrelated = Recursive();
      EndProcedure
      Function Recursive()
        Return 1;
      EndFunction
      Function Independent()
        Var Unrelated;
        Unrelated = "ready";
        Return Unrelated;
      EndFunction
      """);

    assertThat(recursiveBodiesForIndependent(document)).isZero();
  }

  @Test
  void variableUsedInsideAnIndexExpressionKeepsItsWriters() {
    var source = """
      Var Unrelated;
      Procedure Initialize()
        Unrelated = Recursive();
      EndProcedure
      Function Recursive()
        Return 0;
      EndFunction
      Function Independent()
        Receiver = New Array;
        Receiver.Add("ready");
        Result = Receiver[Unrelated];
        Return Result;
      EndFunction
      """;
    var document = document(source);
    var line = source.substring(0, source.indexOf("Result = Receiver[")).lines().count() - 1;

    assertThat(typeService.expressionTypesAt(document,
      new Position((int) line, "  Result = Receiver[".length() + 1)).refs())
      .extracting(TypeRef::qualifiedName).contains("Число");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void cellWriterDistinguishesMemberNamesFromIndexVariables(boolean indexAccess) {
    var receiver = indexAccess
      ? "Receiver = New Array; Receiver.Add(\"ready\");"
      : "Receiver = New Structure(\"Unrelated\", \"ready\");";
    var access = indexAccess ? "Receiver[Unrelated]" : "Receiver.Unrelated";
    var document = document("""
      Var Needed;
      Procedure WriteNeeded()
        Var Unrelated;
        Needed = "ready";
        Unrelated = Recursive();
        %s
        Needed = %s;
      EndProcedure
      Function Recursive()
        Return 0;
      EndFunction
      Function Independent()
        Value = Needed;
        Return Value;
      EndFunction
      """.formatted(receiver, access));

    assertThat(recursiveBodiesForIndependent(document, "Строка", "Неопределено") > 0)
      .as("whether the access reads the variable Unrelated")
      .isEqualTo(indexAccess);
  }

  private int recursiveBodiesForIndependent(DocumentContext document) {
    return recursiveBodiesForIndependent(document, "Строка");
  }

  private int recursiveBodiesForIndependent(DocumentContext document, String... expectedTypes) {
    var method = document.getSymbolTree().getMethodSymbol("Independent").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var original = (ReturnTypeFromBodyInference) ReflectionTestUtils.getField(target, "returnTypeFromBodyInference");
    var counted = spy(original);
    var unrelatedCalls = new AtomicInteger();
    doAnswer(invocation -> {
      var called = (MethodSymbol) invocation.getArgument(0);
      if (called.getName().equals("Recursive")) {
        unrelatedCalls.incrementAndGet();
      }
      return invocation.callRealMethod();
    }).when(counted).of(any(), any(), any(), any());
    ReflectionTestUtils.setField(target, "returnTypeFromBodyInference", counted);
    try {
      assertThat(inferencer.computeReturnTypes(method).types().refs())
        .extracting(TypeRef::qualifiedName).containsExactlyInAnyOrder(expectedTypes);
      return unrelatedCalls.get();
    } finally {
      ReflectionTestUtils.setField(target, "returnTypeFromBodyInference", original);
    }
  }

  @Test
  void forCounterDefinesTheModuleVariable() {
    var document = document("""
      Var Counter;
      Procedure Write()
        For Counter = 1 To 3 Do
        EndDo;
      EndProcedure
      Function Read()
        Result = Counter;
        Return Result;
      EndFunction
      """);

    assertThat(inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow())
      .types().refs()).extracting(TypeRef::qualifiedName).contains("Число");
  }

  @ParameterizedTest
  @ValueSource(strings = {"For Unrelated = 1 To 3 Do", "For Each Unrelated In New Array Do"})
  void loopBindingDoesNotReadItsOtherWriters(String loop) {
    var document = document(loopWriterSource(loop));

    assertThat(recursiveBodiesForIndependent(document, "Строка", "Неопределено")).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"For Unrelated = Unrelated To 3 Do",
    "For Each Unrelated In Unrelated Do", "For Counter = 1 To Unrelated Do",
    "For Counter = 1 To 3 Do\n Log(Unrelated);"})
  void loopInputStillReadsItsWriters(String loop) {
    var document = document(loopWriterSource(loop));

    assertThat(recursiveBodiesForIndependent(document, "Строка", "Неопределено")).isPositive();
  }

  private static String loopWriterSource(String loop) {
    return """
      Var Needed;
      Var Unrelated;
      Procedure WriteOther()
        Unrelated = Recursive();
      EndProcedure
      Function Recursive()
        Return 1;
      EndFunction
      Procedure WriteNeeded()
        Needed = "ready";
        %s
          Needed = "ready";
        EndDo;
      EndProcedure
      Function Independent()
        Result = Needed;
        Return Result;
      EndFunction
      """.formatted(loop);
  }

  @Test
  void foreachBindingDefinesTheModuleVariable() {
    var document = document("""
      Var Item;
      Procedure Write()
        For Each Item In New Structure("Key", 1) Do
        EndDo;
      EndProcedure
      Function Read()
        Result = Item;
        Return Result;
      EndFunction
      """);

    assertThat(inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow())
      .types().refs()).extracting(TypeRef::qualifiedName).contains("КлючИЗначение");
  }

  @Test
  void nonMutatingCallStatementKeepsTheModuleReceiver() {
    var source = """
      Var Shared;
      Procedure Write()
        Shared = New Structure("Key", 1);
      EndProcedure
      Procedure Read()
        Shared.Count();
      EndProcedure
      """;
    var document = document(source);
    var line = source.substring(0, source.indexOf("Shared.Count")).lines().count() - 1;
    var shared = document.getSymbolTree().getModuleVariableVisibleFromMethods("Shared").orElseThrow();

    assertThat(typeService.typesOfVariableAt(shared, new Position((int) line, 3)).refs())
      .extracting(TypeRef::qualifiedName).contains("Структура");
  }

  @Test
  void provisionalReturnTracksModuleCellGrowth() {
    var document = document("""
      Var ZResult;
      Var ASeed;
      Procedure Initialize()
        ZResult = GetSeed();
      EndProcedure
      Function GetSeed()
        Return ASeed;
      EndFunction
      Function Read()
        Return ZResult;
      EndFunction
      ASeed = "ready";
      """);
    var method = document.getSymbolTree().getMethodSymbol("Read").orElseThrow();

    var result = inferencer.computeReturnTypes(method);

    assertThat(result.types().refs()).extracting(TypeRef::qualifiedName).contains("Строка");
    assertThat(result.incomplete()).isFalse();
    assertThat(inferencer.computeReturnTypes(method).types()).isEqualTo(result.types());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void newlyDiscoveredInputsDoNotLeaveTemporaryArithmeticTypes(boolean numericWriter) {
    var document = document("""
      Var ZResult;
      Var ASeed;
      Procedure Initialize()
        ZResult = GetSeed();
      EndProcedure
      Function GetSeed()
        Return ASeed + "!";
      EndFunction
      Function Read()
        Return ZResult;
      EndFunction
      %s
      ASeed = "ready";
      """.formatted(numericWriter ? "Procedure Numeric() ZResult = 42; EndProcedure" : ""));

    var result = inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow());

    assertThat(result.types().refs()).extracting(TypeRef::qualifiedName).contains("Строка");
    assertThat(result.types().refs().stream().anyMatch(type -> type.qualifiedName().equals("Число")))
      .as("only a real numeric writer contributes Number").isEqualTo(numericWriter);
    assertThat(result.incomplete()).isFalse();
  }

  @Test
  void moduleVariableReadsAreCaseInsensitive() {
    var document = document("""
      Var Shared;
      Procedure Initialize()
        Shared = StringValue();
      EndProcedure
      Function StringValue()
        Return "ready";
      EndFunction
      Function Read()
        Result = sHaReD;
        Return Result;
      EndFunction
      """);

    assertThat(inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow())
      .types().refs()).extracting(TypeRef::qualifiedName).contains("Строка");
  }

  @Test
  void moduleVariableMutationsStillContributeToTheResult() {
    var document = document("""
      Var Shared;
      Procedure Initialize()
        Shared = New Structure;
      EndProcedure
      Function Read()
        Shared.Insert("Answer", 42);
        Result = Shared.Answer;
        Return Result;
      EndFunction
      """);

    assertThat(inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Read").orElseThrow())
      .types().refs()).extracting(TypeRef::qualifiedName).containsExactly("Число");
  }

  @Test
  void unusedModuleStateRemainsAvailableAtItsDeclaration() {
    var document = document("""
      Var Shared;
      Procedure WriteNumber()
        Shared = 1;
      EndProcedure
      Function Independent()
        Result = "ready";
        Return Result;
      EndFunction
      Shared = False;
      """);
    assertThat(inferencer.computeReturnTypes(document.getSymbolTree().getMethodSymbol("Independent").orElseThrow())
      .types().refs()).extracting(TypeRef::qualifiedName).containsExactly("Строка");
    var shared = document.getSymbolTree().getVariablesOfScope(document.getSymbolTree().getModule()).stream()
      .filter(variable -> variable.getName().equals("Shared")).findFirst().orElseThrow();

    assertThat(typeService.typesOfVariableAt(shared, shared.getSelectionRange().getStart()).refs())
      .extracting(TypeRef::qualifiedName).contains("Булево", "Число");
  }

  @Test
  void aNestedReturnReadingAnUnpublishedCellStaysProvisional() {
    var document = document("""
      Var Shared;
      Function ReadCell()
        Return Shared;
      EndFunction
      Function Independent()
        Shared = 20;
        Result = "ready";
        Return Result;
      EndFunction
      Shared = 10;
      """);
    var tree = document.getSymbolTree();
    var shared = tree.getVariablesOfScope(tree.getModule()).getFirst();
    var reader = tree.getMethodSymbol("ReadCell").orElseThrow();
    var independent = tree.getMethodSymbol("Independent").orElseThrow();
    var caller = InferenceContext.neutral(document);
    caller.noteMissingData();

    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    ReflectionTestUtils.invokeMethod(target, "variableTypeAt", shared, shared.getSelectionRange().getStart(),
      false, caller);
    assertThat(caller.flowSession.cellsIncomplete()).as("the solver finished, but its inputs were incomplete").isFalse();

    ReflectionTestUtils.invokeMethod(target, "methodReturnType", reader, caller);
    ReflectionTestUtils.invokeMethod(target, "methodReturnType", independent, caller);

    assertThat(indexer.isIndexed(reader)).as("a nested reader must not publish the approximation as final").isFalse();
    assertThat(indexer.isIndexed(independent)).as("writing a cell does not require its previous value").isTrue();

    ReflectionTestUtils.invokeMethod(target, "methodReturnType", reader, InferenceContext.neutral(document));
    assertThat(indexer.isIndexed(reader)).as("a later complete cell calculation can publish the return").isTrue();
  }

  @Test
  void cyclicOpenDataModuleVariablesConvergeQuicklyWithoutExplosion() {
    var source = new StringBuilder();
    for (var i = 0; i < 16; i++) {
      source.append("Перем Ячейка").append(i).append(";\n");
    }
    for (var i = 0; i < 16; i++) {
      var next = (i + 1) % 16;
      var jump = (i + 3) % 16;
      source.append("""
        Процедура Обновить%d(Список)
          Ячейка%d = Новый Структура("Следующий,Запасной", Ячейка%d, Ячейка%d);
          Для Каждого Элемент Из Список Цикл
            Ячейка%d.Вставить("Цикл", Ячейка%d);
            Ячейка%d.Вставить("Петля", Ячейка%d);
          КонецЦикла;
        КонецПроцедуры
        """.formatted(i, i, next, jump, i, next, next, i));
    }
    source.append("""
      Процедура Проверка()
        Результат = Ячейка0;
      КонецПроцедуры
      """);
    var document = document(source.toString());
    var tree = document.getSymbolTree();
    var cell0 = tree.getVariablesOfScope(tree.getModule()).stream()
      .filter(variable -> variable.getName().equals("Ячейка0"))
      .findFirst()
      .orElseThrow();

    var types = org.junit.jupiter.api.Assertions.assertTimeout(
      java.time.Duration.ofSeconds(5),
      () -> typeService.typesOfVariableAt(cell0, cell0.getSelectionRange().getStart())
    );
    assertThat(types.refs()).extracting(TypeRef::qualifiedName).contains("Структура");
    var structRef = types.refs().stream()
      .filter(ref -> "Структура".equals(ref.qualifiedName()))
      .findFirst()
      .orElseThrow();
    assertThat(types.localFields().get(structRef)).containsKey("Следующий");
  }

  @Test
  void mutuallyRecursiveMultiContextModuleWritersReuseRootCellsAfterPopulation() {
    var document = document("""
      Перем Первая;
      Перем Вторая;

      &НаСервере
      Процедура ШагА()
        Первая = Новый Структура("Значение", Вторая);
        #Если Сервер Тогда
          ШагБ();
        #КонецЕсли
      КонецПроцедуры

      &НаСервере
      Процедура ШагБ()
        Вторая = Новый Структура("Значение", Первая);
        #Если Сервер Тогда
          ШагА();
        #КонецЕсли
      КонецПроцедуры

      &НаСервере
      Процедура Проверка()
        А = Первая;
        Б = Вторая;
      КонецПроцедуры
      """);
    publisher.publishEvent(new com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent(context));
    var exprs = com.github._1c_syntax.bsl.languageserver.utils.Trees
      .<com.github._1c_syntax.bsl.parser.BSLParser.ExpressionContext>findAllRuleNodes(
        document.getAst(), com.github._1c_syntax.bsl.parser.BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "Первая".equals(expr.getText()) || "Вторая".equals(expr.getText()))
      .toList();
    assertThat(exprs).hasSizeGreaterThanOrEqualTo(2);

    org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(5), () -> {
      for (var expr : exprs) {
        var treeNode = com.github._1c_syntax.bsl.languageserver.utils.expressiontree.ExpressionTreeBuildingVisitor
          .buildExpressionTree(expr);
        assertThat(treeNode).isNotNull();
        var inferred = inferencer.infer(treeNode, document, ExecutionContext.SERVER);
        assertThat(inferred.refs()).extracting(TypeRef::qualifiedName).contains("Структура");
      }
    });

    VariableFlowAnalyzer target = AopTestUtils.getUltimateTargetObject(analyzer);
    Map<VariableSymbol, VariableFlowAnalyzer.SettledCell> settled =
      ReflectionTestUtils.invokeMethod(target, "cellsOf", document, ExecutionContext.SERVER);
    assertThat(settled).isNotEmpty();
    assertThat(settled.values()).allSatisfy(cell -> assertThat(cell.incomplete()).isTrue());
  }

  @Test
  void neutralMultiCycleFunctionsWithCyclicModuleVariablesConvergeQuickly() {
    var source = new StringBuilder();
    for (var i = 1; i <= 10; i++) {
      source.append("Перем Р").append(i).append(";\n");
    }
    for (var i = 1; i <= 10; i++) {
      var next = (i % 10) + 1;
      var jump = ((i + 3) % 10) + 1;
      source.append("Функция Ф").append(i).append("(Аргумент = Неопределено, Флаг = Ложь)\n");
      source.append("  Если Флаг Тогда\n    Возврат 1;\n  КонецЕсли;\n");
      source.append("  Р").append(i).append(".Вставить(\"Поле\", Ф").append(next).append("(Р").append(jump).append("));\n");
      for (var k = 0; k < 10; k++) {
        source.append("  Лок").append(k).append(" = Ф").append(jump).append("(Р").append(next).append(");\n");
      }
      source.append("  Возврат Лок0;\n");
      source.append("КонецФункции\n");
    }
    source.append("Процедура Заполнить()\n");
    for (var i = 1; i <= 10; i++) {
      source.append("  Р").append(i).append(" = Новый Структура;\n");
    }
    source.append("КонецПроцедуры\n");
    source.append("Процедура ТочкаВхода()\n  А = Ф1();\n  Б = Ф5();\nКонецПроцедуры\n");

    var document = document(source.toString());
    publisher.publishEvent(new com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent(context));
    var calls = com.github._1c_syntax.bsl.languageserver.utils.Trees
      .<com.github._1c_syntax.bsl.parser.BSLParser.ExpressionContext>findAllRuleNodes(
        document.getAst(), com.github._1c_syntax.bsl.parser.BSLParser.RULE_expression)
      .stream()
      .filter(expr -> "Ф1()".equals(expr.getText()) || "Ф5()".equals(expr.getText()))
      .toList();
    assertThat(calls).hasSize(2);

    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var original = (ReturnTypeFromBodyInference) ReflectionTestUtils.getField(target, "returnTypeFromBodyInference");
    var counted = spy(original);
    ReflectionTestUtils.setField(target, "returnTypeFromBodyInference", counted);
    try {
      org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(5), () -> {
        try (var ignored = new DiagnosticDeclarationSession().open()) {
          for (var call : calls) {
            var treeNode = com.github._1c_syntax.bsl.languageserver.utils.expressiontree.ExpressionTreeBuildingVisitor
              .buildExpressionTree(call);
            assertThat(treeNode).isNotNull();
            var inferred = inferencer.infer(treeNode, document);
            assertThat(inferred.refs()).extracting(TypeRef::qualifiedName).contains("Число");
          }
        }
      });
      var bodyEvaluations = org.mockito.Mockito.mockingDetails(counted).getInvocations().stream()
        .filter(call -> call.getMethod().getName().equals("of") && call.getMethod().getParameterCount() == 4)
        .count();
      assertThat(bodyEvaluations)
        .as("mutually recursive neutral functions with cyclic module variables must converge in bounded evaluations")
        .isBetween(1L, 400L);
    } finally {
      ReflectionTestUtils.setField(target, "returnTypeFromBodyInference", original);
    }
  }

  @Test
  void crossDocumentReentryDetectsActiveFlowBodyFromRegisteredSession() {
    var docA = TestUtils.getDocumentContext(
      java.net.URI.create("file:///cross-doc-a.bsl"),
      """
      Функция МетодА(Флаг) Экспорт
        Результат = 1;
        Если Флаг Тогда
          Возврат Результат;
        КонецЕсли;
        Возврат Результат;
      КонецФункции
      """,
      context
    );
    var docB = TestUtils.getDocumentContext(
      java.net.URI.create("file:///cross-doc-b.bsl"),
      """
      Функция МетодБ() Экспорт
        Возврат 2;
      КонецФункции
      """,
      context
    );
    var methodA = docA.getSymbolTree().getMethodSymbol("МетодА").orElseThrow();
    var bodyA = VariableFlowAnalyzer.bodyAt(docA, methodA.getSubNameRange().getStart());
    assertThat(bodyA).isNotNull();

    var ctxA = new InferenceContext(docA, ExecutionContext.SERVER);
    var pass = mock(VariableFlowPass.class);
    var active = (Map<Object, Object>) ReflectionTestUtils.getField(ctxA.flowSession, "active");
    assertThat(active).isNotNull();
    active.put(bodyA, pass);
    try {
      var ctxB = ctxA.nested(docB, ExecutionContext.SERVER);
      assertThat(ctxB.flowSession).isNotSameAs(ctxA.flowSession);
      assertThat(ctxB.flowSession.computing()).isFalse();

      Boolean inFlow = ReflectionTestUtils.invokeMethod(ExpressionTypeInferencer.class, "bodyInFlow", methodA, ctxB);
      assertThat(inFlow).isTrue();

      var guard = ctxB.contextualReturns.guard(new ContextualReturnKey(methodA, ExecutionContext.SERVER), ctxB);
      assertThat(guard.activeBodies())
        .contains(new com.github._1c_syntax.bsl.languageserver.types.index.InferredExpressionTypeIndex.FlowBodyKey(
          docA.getUri(), bodyA.getStart().getTokenIndex()));
      assertThat(guard.activeMethods()).contains(methodA);
    } finally {
      active.remove(bodyA);
    }
  }

  @Test
  void externallyCutMutuallyRecursiveHelperDoesNotStayPendingOrPoisonIndex() {
    var document = document("""
      Функция Первая(Флаг = Ложь) Экспорт
        Если Флаг Тогда
          Возврат 1;
        КонецЕсли;
        Возврат Вторая(Ложь);
      КонецФункции

      Функция Вторая(Флаг = Ложь) Экспорт
        Если Флаг Тогда
          Возврат "ок";
        КонецЕсли;
        Возврат Первая(Ложь);
      КонецФункции
      """);
    var tree = document.getSymbolTree();
    var first = tree.getMethodSymbol("Первая").orElseThrow();
    var second = tree.getMethodSymbol("Вторая").orElseThrow();

    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);
    var firstTypes = (TypeSet) ReflectionTestUtils.invokeMethod(
      target, "methodReturnType", first, InferenceContext.neutral(document));
    assertThat(firstTypes.refs()).extracting(TypeRef::qualifiedName).containsExactlyInAnyOrder("Число", "Строка");
    assertThat(indexer.isIndexed(second))
      .as("externally cut helper must not be published as complete from caller's cut stack")
      .isFalse();

    Object indexerTarget = AopTestUtils.getUltimateTargetObject(indexer);
    var pending = (java.util.Collection<?>) ReflectionTestUtils.getField(indexerTarget, "pending");
    assertThat(pending).isNotNull();
    assertThat(pending.contains(second))
      .as("externally cut helper must not be queued into deferred pending waves")
      .isFalse();

    var secondTypes = (TypeSet) ReflectionTestUtils.invokeMethod(
      target, "methodReturnType", second, InferenceContext.neutral(document));
    assertThat(secondTypes.refs()).extracting(TypeRef::qualifiedName).containsExactlyInAnyOrder("Число", "Строка");
    assertThat(indexer.isIndexed(second)).isTrue();
  }

  @Test
  void flowDecorationCapSkipsAllocationWithinDepthLimitAndCapsOverflow() {
    var structRef = new TypeRef(com.github._1c_syntax.bsl.languageserver.types.model.TypeKind.PLATFORM, "Структура");
    var leaf = TypeSet.of(new TypeRef(com.github._1c_syntax.bsl.languageserver.types.model.TypeKind.PRIMITIVE, "Число"));
    var d1 = TypeSet.of(structRef).withField(structRef, "Поле", leaf).withUnknownAlternative(true);
    var d2 = TypeSet.of(structRef).withField(structRef, "Поле", d1);
    var d3 = TypeSet.of(structRef).withField(structRef, "Поле", d2);
    var d4 = TypeSet.of(structRef).withField(structRef, "Поле", d3).withUnknownAlternative(true);

    assertThat(FlowDecorationCap.cap(d3)).isSameAs(d3);

    var capped = FlowDecorationCap.cap(d4);
    assertThat(capped).isNotSameAs(d4);
    assertThat(capped.hasUnknownAlternative()).isTrue();
    var cappedLeaf = capped.getFieldTypes("Поле").getFieldTypes("Поле").getFieldTypes("Поле");
    assertThat(cappedLeaf).isEqualTo(TypeSet.of(structRef).withUnknownAlternative(true));
    assertThat(FlowDecorationCap.cap(capped)).isSameAs(capped);
  }

  @Test
  void nonCacheableTargetFlowReusesFactsWithinSessionForSameVisitedStack() {
    var document = document("""
      Функция Помощник(Флаг)
        Результат = 1;
        Если Флаг Тогда
          Возврат Результат;
        КонецЕсли;
        Возврат Результат;
      КонецФункции
      """);
    var tree = document.getSymbolTree();
    var helper = tree.getMethodSymbol("Помощник").orElseThrow();
    var resultVar = tree.getVariableSymbol("Результат", helper).orElseThrow();
    var body = VariableFlowAnalyzer.bodyAt(document, helper.getSubNameRange().getStart());
    assertThat(body).isNotNull();

    var returns = new java.util.ArrayList<>(com.github._1c_syntax.bsl.languageserver.utils.Trees.findAllRuleNodes(
      body, com.github._1c_syntax.bsl.parser.BSLParser.RULE_returnStatement));
    assertThat(returns).hasSize(2);

    var session = new VariableFlowAnalyzer.FlowSession();
    var assignedCalls = new AtomicInteger();
    var visited = new java.util.ArrayList<Object>(List.of("rootA", helper));
    var numberType = TypeSet.of(
      new TypeRef(com.github._1c_syntax.bsl.languageserver.types.model.TypeKind.PRIMITIVE, "Число"));
    var noNarrowing = new VariableFlowAnalyzer.GuardNarrowing() {
      @Override
      public TypeSet narrow(
        com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol variable,
        com.github._1c_syntax.bsl.parser.BSLParser.ExpressionContext condition,
        boolean whenTrue,
        TypeSet incoming
      ) {
        return incoming;
      }

      @Override
      public java.util.Set<? extends com.github._1c_syntax.bsl.languageserver.context.symbol.SourceDefinedSymbol>
        variablesOf(com.github._1c_syntax.bsl.parser.BSLParser.ExpressionContext condition) {
        return java.util.Set.of();
      }

      @Override
      public TypeSet narrowBefore(
        com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol variable,
        com.github._1c_syntax.bsl.parser.BSLParser.ExpressionContext condition,
        org.eclipse.lsp4j.Position usePosition,
        TypeSet incoming
      ) {
        return incoming;
      }
    };
    var inputs = new FlowInputs(
      session,
      ignored -> {},
      false,
      ExecutionContext.SERVER,
      ignored -> java.util.Optional.of(java.util.Set.of(ExecutionContext.SERVER)),
      () -> false,
      ignored -> List.of(resultVar),
      ignored -> java.util.Set.of(),
      ignored -> false,
      ignored -> TypeSet.EMPTY,
      variable -> List.of(variable.getSelectionRange().getStart()),
      ignored -> List.of(),
      (variable, statement, position) -> {
        assignedCalls.incrementAndGet();
        return numberType;
      },
      (variable, position, incoming) -> incoming,
      noNarrowing,
      () -> {},
      null,
      false,
      false,
      () -> true,
      () -> List.copyOf(visited)
    );

    var first = analyzer.typeAt(document, (org.antlr.v4.runtime.ParserRuleContext) returns.get(0), resultVar, inputs);
    var second = analyzer.typeAt(document, (org.antlr.v4.runtime.ParserRuleContext) returns.get(1), resultVar, inputs);
    assertThat(first.refs()).extracting(TypeRef::qualifiedName).containsExactly("Число");
    assertThat(second.refs()).extracting(TypeRef::qualifiedName).containsExactly("Число");
    assertThat(assignedCalls.get()).isEqualTo(1);

    visited.set(0, "rootB");
    var third = analyzer.typeAt(document, (org.antlr.v4.runtime.ParserRuleContext) returns.get(1), resultVar, inputs);
    assertThat(third.refs()).extracting(TypeRef::qualifiedName).containsExactly("Число");
    assertThat(assignedCalls.get()).isEqualTo(2);

    session.markCellsIncomplete();
    var fourth = analyzer.typeAt(document, (org.antlr.v4.runtime.ParserRuleContext) returns.get(1), resultVar, inputs);
    assertThat(fourth.refs()).extracting(TypeRef::qualifiedName).containsExactly("Число");
    assertThat(assignedCalls.get()).isEqualTo(3);
  }

  @Test
  void largeFormExportRecomputationConvergesWithCappedCellsAndRefinement() {
    var source = new StringBuilder("""
      Перем СостояниеФормы;
      Перем ВспомогательныйКэш;

      Процедура Инициализировать()
        СостояниеФормы = Новый Структура;
        СостояниеФормы.Вставить("Узел", СостояниеФормы);
        СостояниеФормы.Вставить("Значение", РекурсивныйПомощник(Истина));
        ВспомогательныйКэш = СамозаписывающийПомощник(Истина);
      КонецПроцедуры

      Функция СамозаписывающийПомощник(Флаг)
        Если Флаг Тогда
          ВспомогательныйКэш = СамозаписывающийПомощник(Ложь);
        Иначе
          ВспомогательныйКэш = СостояниеФормы;
        КонецЕсли;
        Возврат ВспомогательныйКэш;
      КонецФункции

      Функция РекурсивныйПомощник(Флаг)
        Результат = Новый Структура;
        #Если Клиент Тогда
          Если Флаг Тогда
            Результат.Вставить("Вложенный", РекурсивныйПомощник(Ложь));
          Иначе
            Результат.Вставить("Кэш", СостояниеФормы);
          КонецЕсли;
        #Иначе
          Результат.Вставить("Кэш", ВспомогательныйКэш);
        #КонецЕсли
        Возврат Результат;
      КонецФункции

      &НаКлиенте
      Функция КлиентскийДоступ()
        Возврат РекурсивныйПомощник(Истина);
      КонецФункции

      &НаСервере
      Функция СерверныйДоступ()
        Возврат РекурсивныйПомощник(Ложь);
      КонецФункции
      """);
    for (var i = 0; i < 12; i++) {
      if (i % 2 == 0) {
        source.append("""

          Функция ЭкспортныйМетод%d() Экспорт
            Лок = СостояниеФормы;
            Возврат Лок;
          КонецФункции
          """.formatted(i));
      } else {
        source.append("""

          &НаКлиенте
          Функция ЭкспортныйМетод%d() Экспорт
            Возврат КлиентскийДоступ();
          КонецФункции
          """.formatted(i));
      }
    }

    var document = document(source.toString());
    var started = System.nanoTime();
    indexer.handleContentChanged(new com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent(document));
    VariableFlowAnalyzer flowTarget = AopTestUtils.getUltimateTargetObject(analyzer);
    Map<VariableSymbol, VariableFlowAnalyzer.SettledCell> neutralCells =
      ReflectionTestUtils.invokeMethod(flowTarget, "cellsOf", document, null);
    Map<VariableSymbol, VariableFlowAnalyzer.SettledCell> clientCells =
      ReflectionTestUtils.invokeMethod(flowTarget, "cellsOf", document, ExecutionContext.THIN_CLIENT);
    assertThat(neutralCells).isNotEmpty();
    assertThat(clientCells).isNotEmpty();
    publisher.publishEvent(new ServerContextPopulatedEvent(context));
    var elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

    assertThat(elapsedMillis).isLessThan(10_000L);
    var directExport = document.getSymbolTree().getMethodSymbol("ЭкспортныйМетод0").orElseThrow();
    var indirectExport = document.getSymbolTree().getMethodSymbol("ЭкспортныйМетод1").orElseThrow();
    assertThat(inferencer.inferReturnTypes(directExport).refs())
      .extracting(TypeRef::qualifiedName)
      .contains("Структура");
    assertThat(inferencer.inferReturnTypes(indirectExport).refs())
      .extracting(TypeRef::qualifiedName)
      .contains("Структура");
  }

  @Test
  void nestedFlowSessionIsolatesCutStateAndReusesWithinSameCut() {
    var document = document("""
      Функция Тест()
        Возврат 1;
      КонецФункции
      """);
    var method = document.getSymbolTree().getMethodSymbol("Тест").orElseThrow();
    var root = InferenceContext.neutral(document);

    var cleanFirst = root.nested(document, ExecutionContext.SERVER);
    var cleanSecond = root.nested(document, ExecutionContext.SERVER);
    assertThat(cleanSecond.flowSession).isSameAs(cleanFirst.flowSession);

    root.inProgress.put(method, TypeSet.EMPTY);
    var cutFirst = root.nested(document, ExecutionContext.SERVER);
    var cutSecond = root.nested(document, ExecutionContext.SERVER);
    assertThat(cutFirst.flowSession).isNotSameAs(cleanFirst.flowSession);
    assertThat(cutSecond.flowSession).isSameAs(cutFirst.flowSession);

    var refining = root.forRefinement();
    refining.refining = true;
    refining.inProgress.put(method, TypeSet.EMPTY);
    var refiningServer1 = refining.nested(document, ExecutionContext.SERVER);
    var refiningServer2 = refining.nested(document, ExecutionContext.SERVER);
    assertThat(refiningServer2.flowSession).isSameAs(refiningServer1.flowSession);
  }

  @Test
  void callOrderDoesNotDropCutModuleCellTypesWhenRootComputationIsSkippedOnMissingInputs() {
    var document = document("""
      Перем ЯчейкаА;
      Перем ЯчейкаБ;

      #Если Сервер Тогда
      Процедура РаздутьА(Список)
        ЯчейкаА = Новый Структура("Следующий", ЯчейкаА);
        Для Каждого Элемент Из Список Цикл
          ЯчейкаА = Новый Структура("Следующий", ЯчейкаА);
        КонецЦикла;
      КонецПроцедуры

      Процедура ЗаполнитьБ()
        ЯчейкаБ = F(Истина);
      КонецПроцедуры

      Функция F(Флаг)
        Первая = ЯчейкаА;
        Вторая = ЯчейкаБ;
        Если Флаг Тогда
          Возврат 1;
        КонецЕсли;
        Если Первая = Неопределено Тогда
          Возврат Вторая;
        КонецЕсли;
        Возврат 1;
      КонецФункции

      Функция G()
        Возврат ЯчейкаБ;
      КонецФункции

      Функция СерверСначалаF()
        Результат = Новый Структура("F, G", F(Ложь), G());
        Возврат Результат;
      КонецФункции

      Функция СерверСначалаG()
        Результат = Новый Структура("G, F", G(), F(Ложь));
        Возврат Результат;
      КонецФункции
      #КонецЕсли

      Функция СначалаF()
        Возврат Новый Структура("F, G", F(Ложь), G());
      КонецФункции

      Функция СначалаG()
        Возврат Новый Структура("G, F", G(), F(Ложь));
      КонецФункции
      """);
    var uri = document.getUri();
    var tree = document.getSymbolTree();
    var methodG = tree.getMethodSymbol("G").orElseThrow();
    var firstF = tree.getMethodSymbol("СначалаF").orElseThrow();
    var firstG = tree.getMethodSymbol("СначалаG").orElseThrow();
    var serverFirstF = tree.getMethodSymbol("СерверСначалаF").orElseThrow();
    var serverFirstG = tree.getMethodSymbol("СерверСначалаG").orElseThrow();

    clearCaches(uri);
    var freshG = inferencer.inferReturnTypes(methodG);
    assertThat(freshG.refs()).extracting(TypeRef::qualifiedName).contains("Число");

    clearCaches(uri);
    var neutralFThenG = inferencer.inferReturnTypes(firstF);
    clearCaches(uri);
    var neutralGThenF = inferencer.inferReturnTypes(firstG);
    assertThat(structureFieldTypes(neutralFThenG, "G")).isEqualTo(freshG);
    assertThat(structureFieldTypes(neutralGThenF, "G")).isEqualTo(freshG);
    assertThat(structureFieldTypes(neutralFThenG, "F")).isEqualTo(structureFieldTypes(neutralGThenF, "F"));

    clearCaches(uri);
    var serverFThenG = inferencer.inferReturnTypes(serverFirstF);
    clearCaches(uri);
    var serverGThenF = inferencer.inferReturnTypes(serverFirstG);
    assertThat(structureFieldTypes(serverFThenG, "G")).isEqualTo(freshG);
    assertThat(structureFieldTypes(serverGThenF, "G")).isEqualTo(freshG);
    assertThat(structureFieldTypes(serverFThenG, "F")).isEqualTo(structureFieldTypes(serverGThenF, "F"));
  }

  @Test
  void bypassedRootComputationDuringCellPreparationPreservesOrderIndependentSiblingReturns() {
    var document = document("""
      Перем ЯчейкаА;
      Перем Кэш;

      #Если Сервер Тогда
      Процедура РаздутьА(Список)
        ЯчейкаА = Новый Структура("Следующий", ЯчейкаА);
        Для Каждого Элемент Из Список Цикл
          ЯчейкаА = Новый Структура("Следующий", ЯчейкаА);
        КонецЦикла;
      КонецПроцедуры

      Процедура Заполнить()
        Кэш = Новый Структура("Числовое", F(Истина));
      КонецПроцедуры

      Функция F(Флаг)
        Если Флаг Тогда
          Возврат 1;
        КонецЕсли;
        Если ЯчейкаА = Неопределено Тогда
          Возврат Кэш;
        КонецЕсли;
        Возврат Кэш;
      КонецФункции

      Функция G()
        Возврат Кэш;
      КонецФункции
      #КонецЕсли

      Функция СначалаF()
        Возврат Новый Структура("F, G", F(Ложь), G());
      КонецФункции

      Функция СначалаG()
        Возврат Новый Структура("G, F", G(), F(Ложь));
      КонецФункции
      """);
    var uri = document.getUri();
    var tree = document.getSymbolTree();
    var methodG = tree.getMethodSymbol("G").orElseThrow();
    var firstF = tree.getMethodSymbol("СначалаF").orElseThrow();
    var firstG = tree.getMethodSymbol("СначалаG").orElseThrow();
    ExpressionTypeInferencer target = AopTestUtils.getUltimateTargetObject(inferencer);

    clearCaches(uri);
    var freshG = invokeMethodReturnInPreparingCells(target, methodG, InferenceContext.neutral(document));
    assertThat(structureFieldTypes(freshG, "Числовое").refs())
      .extracting(TypeRef::qualifiedName).contains("Число");

    clearCaches(uri);
    var callerFThenG = InferenceContext.neutral(document);
    var fThenG = invokeMethodReturnInPreparingCells(target, firstF, callerFThenG);
    assertThat(callerFThenG.nested(document, ExecutionContext.SERVER).flowSession.cellsIncomplete()).isFalse();

    clearCaches(uri);
    var callerGThenF = InferenceContext.neutral(document);
    var gThenF = invokeMethodReturnInPreparingCells(target, firstG, callerGThenF);
    assertThat(callerGThenF.nested(document, ExecutionContext.SERVER).flowSession.cellsIncomplete()).isFalse();

    assertThat(structureFieldTypes(fThenG, "G")).isEqualTo(freshG);
    assertThat(structureFieldTypes(gThenF, "G")).isEqualTo(freshG);
    assertThat(structureFieldTypes(fThenG, "F")).isEqualTo(structureFieldTypes(gThenF, "F"));
  }

  private void clearCaches(java.net.URI uri) {
    analyzer.clear(uri);
    indexer.clear(uri);
    expressions.clear(uri);
  }

  private static TypeSet invokeMethodReturnInPreparingCells(
    ExpressionTypeInferencer target,
    com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol method,
    InferenceContext caller
  ) {
    caller.contextualReturns.preparingCells = true;
    TypeSet result = ReflectionTestUtils.invokeMethod(target, "methodReturnType", method, caller);
    assertThat(result).isNotNull();
    return result;
  }

  private static TypeSet structureFieldTypes(TypeSet structure, String fieldName) {
    return structure.localFields().values().stream()
      .map(fields -> fields.get(fieldName))
      .filter(java.util.Objects::nonNull)
      .findFirst()
      .orElseThrow()
      .types();
  }

  private DocumentContext document(String source) {
    var document = TestUtils.getDocumentContext(source, context);
    analyzer.clear(document.getUri());
    indexer.clear(document.getUri());
    expressions.clear(document.getUri());
    return document;
  }
}
