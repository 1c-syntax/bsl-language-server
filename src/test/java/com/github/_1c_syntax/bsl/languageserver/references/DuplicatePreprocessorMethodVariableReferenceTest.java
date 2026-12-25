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
package com.github._1c_syntax.bsl.languageserver.references;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.diagnostics.UnusedLocalVariableDiagnostic;
import com.github._1c_syntax.bsl.languageserver.references.model.OccurrenceType;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.ExpressionTypeInferencer;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

@CleanupContextBeforeClassAndAfterClass
class DuplicatePreprocessorMethodVariableReferenceTest extends AbstractServerContextAwareTest {

  private static final String DUPLICATE_METHOD_CODE = """
    #Если МобильноеПриложениеСервер Тогда
    Процедура Отправить(Объект, Отказ)
      Отказ = Ложь;
      Если Отказ Тогда
        Сообщить(Объект);
      КонецЕсли;
    КонецПроцедуры
    #Иначе
    Процедура Отправить(Объект, Отказ)
      Остановить = Ложь;
      Если Остановить Тогда
        Остановить = Истина;
        Сообщить(Объект);
      КонецЕсли;
    КонецПроцедуры
    #КонецЕсли
    """;

  private static final String DUPLICATE_VARIABLE_IN_SAME_METHOD_CODE = """
    Процедура Проверить()
      #Если Сервер Тогда
      Перем Флаг;
      #Иначе
      Перем Флаг;
      #КонецЕсли
      Флаг = Истина;
      Если Флаг Тогда
        Сообщить(Флаг);
      КонецЕсли;
    КонецПроцедуры
    """;

  @Autowired
  private ReferenceIndex referenceIndex;

  @Autowired
  private TypeService typeService;

  @Autowired
  private ApplicationContext applicationContext;

  @Test
  void localVariablesInDuplicatePreprocessorMethodsResolveByPosition() {
    // given
    var documentContext = TestUtils.getDocumentContext(DUPLICATE_METHOD_CODE, context);
    var uri = documentContext.getUri();
    var symbolTree = documentContext.getSymbolTree();
    var methods = symbolTree.getMethods();
    assertThat(methods).hasSize(2);

    var firstMethod = methods.get(0);
    var secondMethod = methods.get(1);
    var firstObject = symbolTree.getVariableSymbol("Объект", firstMethod).orElseThrow();
    var secondObject = symbolTree.getVariableSymbol("Объект", secondMethod).orElseThrow();
    var secondStop = symbolTree.getVariableSymbol("Остановить", secondMethod).orElseThrow();
    assertThat(firstObject).isNotEqualTo(secondObject);

    var firstObjectUsage = new Position(4, 15);
    var secondStopUsage = new Position(10, 9);
    var secondStopReassignment = new Position(11, 6);
    var secondObjectUsage = new Position(12, 15);

    // when / then
    assertThat(referenceIndex.getReference(uri, firstObjectUsage)).get().satisfies(ref -> {
      assertThat(ref.from()).isEqualTo(firstMethod);
      assertThat(ref.symbol()).isEqualTo(firstObject);
    });
    assertThat(referenceIndex.getTargetSymbol(uri, firstObjectUsage)).contains(firstObject);

    assertThat(referenceIndex.getReference(uri, secondObjectUsage)).get().satisfies(ref -> {
      assertThat(ref.from()).isEqualTo(secondMethod);
      assertThat(ref.symbol()).isEqualTo(secondObject);
    });
    assertThat(referenceIndex.getTargetSymbol(uri, secondObjectUsage)).contains(secondObject);

    assertThat(referenceIndex.getReference(uri, secondStopReassignment)).get().satisfies(ref -> {
      assertThat(ref.from()).isEqualTo(secondMethod);
      assertThat(ref.symbol()).isEqualTo(secondStop);
      assertThat(ref.occurrenceType()).isEqualTo(OccurrenceType.DEFINITION);
    });
    assertThat(referenceIndex.getTargetSymbol(uri, secondStopReassignment)).contains(secondStop);

    assertThat(referenceIndex.getReference(uri, secondStopUsage)).get().satisfies(ref -> {
      assertThat(ref.from()).isEqualTo(secondMethod);
      assertThat(ref.symbol()).isEqualTo(secondStop);
      assertThat(ref.occurrenceType()).isEqualTo(OccurrenceType.REFERENCE);
    });
    assertThat(referenceIndex.getTargetSymbol(uri, secondStopUsage)).contains(secondStop);
  }

  @Test
  void referencesToDiagnosticsAndTypesAreIsolatedAcrossDuplicatePreprocessorMethods() {
    // given
    var documentContext = TestUtils.getDocumentContext(DUPLICATE_METHOD_CODE, context);
    var symbolTree = documentContext.getSymbolTree();
    var methods = symbolTree.getMethods();
    var firstObject = symbolTree.getVariableSymbol("Объект", methods.get(0)).orElseThrow();
    var secondObject = symbolTree.getVariableSymbol("Объект", methods.get(1)).orElseThrow();
    var secondStop = symbolTree.getVariableSymbol("Остановить", methods.get(1)).orElseThrow();

    // when / then: getReferencesTo isolates variables of the first and second methods
    var refsToFirstObject = referenceIndex.getReferencesTo(firstObject);
    assertThat(refsToFirstObject)
      .isNotEmpty()
      .allSatisfy(ref -> assertThat(ref.symbol()).isEqualTo(firstObject))
      .noneMatch(ref -> ref.selectionRange().getStart().getLine() == 12);

    var refsToSecondObject = referenceIndex.getReferencesTo(secondObject);
    assertThat(refsToSecondObject)
      .isNotEmpty()
      .allSatisfy(ref -> assertThat(ref.symbol()).isEqualTo(secondObject))
      .anyMatch(ref -> ref.selectionRange().getStart().getLine() == 12)
      .noneMatch(ref -> ref.selectionRange().getStart().getLine() == 4);

    var refsToSecondStop = referenceIndex.getReferencesTo(secondStop);
    assertThat(refsToSecondStop)
      .allSatisfy(ref -> assertThat(ref.symbol()).isEqualTo(secondStop))
      .anyMatch(ref -> ref.occurrenceType() == OccurrenceType.REFERENCE
        && ref.selectionRange().getStart().getLine() == 10)
      .anyMatch(ref -> ref.occurrenceType() == OccurrenceType.DEFINITION
        && ref.selectionRange().getStart().getLine() == 11);

    // UnusedLocalVariableDiagnostic does not falsely flag Остановить
    var diagnostic = applicationContext.getBean(UnusedLocalVariableDiagnostic.class);
    assertThat(diagnostic.getDiagnostics(documentContext)).isEmpty();

    // TypeService expression type inference emits no ERROR logs on duplicate method variables
    var logger = (Logger) LoggerFactory.getLogger(ExpressionTypeInferencer.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      assertThat(typeService.expressionTypesAt(documentContext, new Position(10, 9)).isEmpty()).isFalse();
      typeService.expressionTypesAt(documentContext, new Position(12, 15));
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel() == Level.ERROR);
    } finally {
      logger.detachAppender(appender);
    }
  }

  @Test
  void duplicateVariableDeclarationsInSameMethodPreprocessorBranchesShareReferences() {
    // given
    var documentContext = TestUtils.getDocumentContext(DUPLICATE_VARIABLE_IN_SAME_METHOD_CODE, context);
    var flagDeclarations = documentContext.getSymbolTree().getVariables().stream()
      .filter(variable -> variable.getName().equalsIgnoreCase("Флаг"))
      .toList();

    // when / then
    assertThat(flagDeclarations).hasSize(2);
    for (var declaration : flagDeclarations) {
      assertThat(referenceIndex.getReferencesTo(declaration))
        .anyMatch(ref -> ref.occurrenceType() == OccurrenceType.REFERENCE);
    }

    var diagnostic = applicationContext.getBean(UnusedLocalVariableDiagnostic.class);
    assertThat(diagnostic.getDiagnostics(documentContext)).isEmpty();
  }
}
