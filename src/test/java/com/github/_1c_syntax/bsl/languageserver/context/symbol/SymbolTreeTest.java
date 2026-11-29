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
package com.github._1c_syntax.bsl.languageserver.context.symbol;

import com.github._1c_syntax.bsl.languageserver.context.symbol.annotations.AnnotationKind;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.tree.ParseTree;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SymbolTreeTest {

  @Test
  void findSymbolBySelectionRangeResolvesEveryDeclarationName() {
    // given — модуль с областью, двумя переменными на одной строке и методом.
    var documentContext = TestUtils.getDocumentContext("""
      #Область МояОбласть
      Перем ПеременнаяА, ПеременнаяБ;
      Процедура Тест()
      КонецПроцедуры
      #КонецОбласти
      """);
    var symbolTree = documentContext.getSymbolTree();

    // then — на начале имени каждого символа резолвится именно он (парити с
    // прежним линейным сканом getChildrenFlat().filter(containsPosition)).
    for (var symbol : symbolTree.getChildrenFlat()) {
      var nameStart = symbol.getSelectionRange().getStart();
      assertThat(symbolTree.findSymbolBySelectionRange(nameStart))
        .as("символ на начале своего имени: %s", symbol.getName())
        .contains(symbol);
    }
  }

  @Test
  void parameterVariableIsTheChildDeclaredAtParameterStart() {
    // given — у метода два параметра и локальная переменная с тем же именем, что у параметра
    // другого метода.
    var documentContext = TestUtils.getDocumentContext("""
      Процедура Первый(Знач А, Б)
        В = 1;
      КонецПроцедуры
      Процедура Второй(В)
      КонецПроцедуры
      """);
    var symbolTree = documentContext.getSymbolTree();
    var first = symbolTree.getMethodSymbol("Первый").orElseThrow();
    var second = symbolTree.getMethodSymbol("Второй").orElseThrow();

    // then — переменная параметра — та, чьё имя стоит в начале параметра.
    for (var parameter : first.getParameters()) {
      var variable = first.getParameterVariable(parameter).orElseThrow();
      assertThat(variable.getName()).isEqualTo(parameter.getName());
      assertThat(variable.getSelectionRange().getStart()).isEqualTo(parameter.getRange().getStart());
    }
    // параметр другого метода среди детей этого не находится
    assertThat(first.getParameterVariable(second.getParameters().getFirst())).isEmpty();
  }

  @Test
  void symbolDescriptionComesFromDocComment() {
    // given
    var documentContext = TestUtils.getDocumentContext("""
      // Устарела. Используйте Новый.
      // Считает итог.
      Процедура Старый()
      КонецПроцедуры

      Процедура БезОписания()
      КонецПроцедуры
      """);
    var symbolTree = documentContext.getSymbolTree();

    // when
    var described = symbolTree.getMethodSymbol("Старый").orElseThrow().getSymbolDescription();
    var undescribed = symbolTree.getMethodSymbol("БезОписания").orElseThrow().getSymbolDescription();

    // then
    assertThat(described.getPurposeDescription()).contains("Считает итог");
    assertThat(described.isDeprecated()).isTrue();
    assertThat(described.getDeprecationInfo()).contains("Используйте Новый");
    assertThat(undescribed.getPurposeDescription()).isEmpty();
    assertThat(undescribed.isDeprecated()).isFalse();
    assertThat(undescribed.getDeprecationInfo()).isEmpty();
  }

  @Test
  void methodHasAnnotationOfItsKindOnly() {
    // given
    var documentContext = TestUtils.getDocumentContext("""
      &ИзменениеИКонтроль("Исходный")
      Процедура Расш_Исходный()
      КонецПроцедуры

      Процедура Обычный()
      КонецПроцедуры
      """);
    var symbolTree = documentContext.getSymbolTree();
    var annotated = symbolTree.getMethodSymbol("Расш_Исходный").orElseThrow();
    var plain = symbolTree.getMethodSymbol("Обычный").orElseThrow();

    // then
    assertThat(annotated.hasAnnotation(AnnotationKind.CHANGEANDVALIDATE)).isTrue();
    assertThat(annotated.hasAnnotation(AnnotationKind.BEFORE)).isFalse();
    assertThat(plain.hasAnnotation(AnnotationKind.CHANGEANDVALIDATE)).isFalse();
  }

  @Test
  void parameterDefinitionIsFoundByNameIgnoringCase() {
    // given
    var documentContext = TestUtils.getDocumentContext("""
      Процедура Первый(Знач Альфа, Бета = 1)
        Гамма = 1;
      КонецПроцедуры
      """);
    var method = documentContext.getSymbolTree().getMethodSymbol("Первый").orElseThrow();
    var parameters = method.getParameters();

    // then — регистр имени не важен; локальная переменная параметром не является.
    assertThat(method.getParameterDefinition("альфа")).containsSame(parameters.get(0));
    assertThat(method.getParameterDefinition("БЕТА")).containsSame(parameters.get(1));
    assertThat(method.getParameterDefinition("Гамма")).isEmpty();
  }

  @Test
  void getMethodSymbolAtPositionFindsMethodThroughNestedSymbols() {
    // given — переменная модуля, метод с областью и локальной переменной внутри.
    var documentContext = TestUtils.getDocumentContext("""
      Перем ПеременнаяМодуля;
      Процедура Тест()
        #Область Внутри
        Локальная = 1;
        #КонецОбласти
      КонецПроцедуры
      А = 1;
      """);
    var symbolTree = documentContext.getSymbolTree();
    var method = symbolTree.getMethodSymbol("Тест").orElseThrow();

    // then
    assertThat(symbolTree.getMethodSymbolAtPosition(new Position(1, 12))).contains(method);
    assertThat(symbolTree.getMethodSymbolAtPosition(new Position(3, 4))).contains(method);
    assertThat(symbolTree.getMethodSymbolAtPosition(new Position(0, 8))).isEmpty();
    assertThat(symbolTree.getMethodSymbolAtPosition(new Position(6, 0))).isEmpty();
  }

  @Test
  void findSymbolBySelectionRangeDisambiguatesTwoDeclarationsOnSameLine() {
    // given — два объявления переменных на одной строке в разных колонках.
    var documentContext = TestUtils.getDocumentContext("""
      Перем ПеременнаяА, ПеременнаяБ;
      """);
    var symbolTree = documentContext.getSymbolTree();
    var varA = variable(symbolTree, "ПеременнаяА");
    var varB = variable(symbolTree, "ПеременнаяБ");

    // sanity — обе на одной строке.
    assertThat(varA.getSelectionRange().getStart().getLine())
      .isEqualTo(varB.getSelectionRange().getStart().getLine());

    // then — по колонке имени возвращается нужная переменная, а не первая по порядку.
    assertThat(symbolTree.findSymbolBySelectionRange(varA.getSelectionRange().getStart())).contains(varA);
    assertThat(symbolTree.findSymbolBySelectionRange(varB.getSelectionRange().getStart())).contains(varB);
  }

  @Test
  void findSymbolBySelectionRangeEmptyWhenNotOnDeclaration() {
    // given
    var documentContext = TestUtils.getDocumentContext("""
      Процедура Тест()
          А = 1;
      КонецПроцедуры
      """);
    var symbolTree = documentContext.getSymbolTree();
    var method = symbolTree.getMethods().getFirst();

    // позиция на ключевом слове «Процедура» (0,0) — не на имени какого-либо
    // символа (имя метода начинается в колонке 10) → empty.
    var onKeyword = new Position(0, 0);
    assertThat(Ranges.containsPosition(method.getSelectionRange(), onKeyword)).isFalse();
    assertThat(symbolTree.findSymbolBySelectionRange(onKeyword)).isEmpty();

    // позиция на несуществующей строке — empty.
    assertThat(symbolTree.findSymbolBySelectionRange(new Position(999, 0))).isEmpty();
  }

  @Test
  void getMethodSymbolAndGetVariableSymbolResolveByDeclarationContext() {
    // given — модуль с переменной уровня модуля и процедурой с локальной переменной.
    var documentContext = TestUtils.getDocumentContext("""
      Перем ПеременнаяМодуля;
      Процедура Тест()
          Перем ЛокальнаяПеременная;
      КонецПроцедуры
      """);
    var symbolTree = documentContext.getSymbolTree();
    var ast = documentContext.getAst();

    // when/then — по контексту объявления метода резолвится именно его символ.
    var subContext = (BSLParser.SubContext) firstRuleNode(ast, BSLParser.RULE_sub);
    assertThat(symbolTree.getMethodSymbol(subContext))
      .map(MethodSymbol::getName)
      .contains("Тест");

    // when/then — по контексту объявления переменной модуля резолвится её символ.
    var moduleVarDeclaration =
      (BSLParser.ModuleVarDeclarationContext) firstRuleNode(ast, BSLParser.RULE_moduleVarDeclaration);
    assertThat(symbolTree.getVariableSymbol(moduleVarDeclaration))
      .map(VariableSymbol::getName)
      .contains("ПеременнаяМодуля");

    // when/then — по контексту объявления локальной переменной резолвится её символ.
    var subVarDeclaration =
      (BSLParser.SubVarDeclarationContext) firstRuleNode(ast, BSLParser.RULE_subVarDeclaration);
    assertThat(symbolTree.getVariableSymbol(subVarDeclaration))
      .map(VariableSymbol::getName)
      .contains("ЛокальнаяПеременная");
  }

  @Test
  void enclosingMethodIsTheOneWhoseDeclarationContainsTheNode() {
    // given — вызов в теле функции, вызов в теле модуля
    var documentContext = TestUtils.getDocumentContext("""
      Функция Тест()
          Сообщить(1);
      КонецФункции
      Сообщить(2);
      """);
    var symbolTree = documentContext.getSymbolTree();
    var calls = new ArrayList<>(Trees.findAllRuleNodes(documentContext.getAst(), BSLParser.RULE_globalMethodCall));
    var sub = (BSLParser.SubContext) firstRuleNode(documentContext.getAst(), BSLParser.RULE_sub);

    // when/then
    assertThat(symbolTree.getEnclosingMethodSymbol((BSLParser.GlobalMethodCallContext) calls.get(0)))
      .map(MethodSymbol::getName)
      .contains("Тест");
    assertThat(symbolTree.getEnclosingMethodSymbol(sub)).map(MethodSymbol::getName).contains("Тест");
    assertThat(symbolTree.getEnclosingMethodSymbol((BSLParser.GlobalMethodCallContext) calls.get(1))).isEmpty();
  }

  @Test
  void containsPositionAnswersLikeRangeOfEverySymbol() {
    // given — переменная в колонке за пределами short (её символ хранит диапазон в int),
    // область, переменные модуля, метод с параметром и локальной переменной.
    var text = " ".repeat(Short.MAX_VALUE + 1) + "Перем Дальняя;\n" + """
      #Область МояОбласть
      Перем ПеременнаяА, ПеременнаяБ;
      Процедура Тест(Параметр)
          Перем Локальная;
          Локальная = Параметр;
      КонецПроцедуры
      #КонецОбласти
      """;
    var documentContext = TestUtils.getDocumentContext(text);
    var lines = text.split("\n", -1);
    var symbols = documentContext.getSymbolTree().getChildrenFlat();
    assertThat(symbols)
      .hasAtLeastOneElementOfType(RegionSymbol.class)
      .hasAtLeastOneElementOfType(MethodSymbol.class)
      .hasAtLeastOneElementOfType(ShortBasedVariableSymbol.class)
      .hasAtLeastOneElementOfType(IntBasedVariableSymbol.class);

    // when — каждый символ во всех позициях документа, включая колонку за концом строки.
    var mismatches = new ArrayList<String>();
    for (var symbol : symbols) {
      for (var line = 0; line < lines.length; line++) {
        for (var character = 0; character <= lines[line].length() + 1; character++) {
          var position = new Position(line, character);
          if (symbol.containsPosition(position) != Ranges.containsPosition(symbol.getRange(), position)) {
            mismatches.add(symbol.getName() + " " + line + ":" + character);
          }
        }
      }
    }

    // then — ответ тот же, что у проверки по диапазону.
    assertThat(mismatches).isEmpty();
  }

  private static ParseTree firstRuleNode(ParseTree ast, int ruleIndex) {
    return Trees.<ParseTree>findAllRuleNodes(ast, ruleIndex).stream()
      .findFirst()
      .orElseThrow();
  }

  private static SourceDefinedSymbol variable(SymbolTree symbolTree, String name) {
    return symbolTree.getVariables().stream()
      .filter(v -> v.getName().equalsIgnoreCase(name))
      .findFirst()
      .orElseThrow();
  }
}
