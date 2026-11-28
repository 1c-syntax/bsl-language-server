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
package com.github._1c_syntax.bsl.languageserver.context.computer;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.parser.BSLParserBaseListener;
import com.github._1c_syntax.utils.StringInterner;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.eclipse.lsp4j.Range;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Общий каркас вычислителей сложности: обход модуля, подсчёт по методам и по коду модуля вне
 * методов, вторичные места с величиной каждого приращения.
 * <p>
 * Сложность копится в счётчике текущего блока: метода либо участка кода модуля вне методов.
 * На выходе из блока она добавляется к сложности файла, у метода — ещё и запоминается за ним,
 * у кода модуля — прибавляется к сложности кода модуля. Рекурсивный вызов текущего метода и
 * {@code Перейти} — по единице. Остальные правила задаёт наследник.
 * <p>
 * Экземпляр — на одно вычисление.
 */
@RequiredArgsConstructor
abstract class AbstractComplexityComputer
  extends BSLParserBaseListener
  implements Computer<ComplexityData> {

  protected final DocumentContext documentContext;

  @Setter(onMethod_ = {@Autowired}, value = AccessLevel.PACKAGE)
  private StringInterner stringInterner;

  private int fileComplexity;
  private int fileCodeBlockComplexity;
  private final List<ComplexitySecondaryLocation> fileBlockComplexitySecondaryLocations = new ArrayList<>();
  private final Map<MethodSymbol, Integer> methodsComplexity = new HashMap<>();
  private final Map<MethodSymbol, List<ComplexitySecondaryLocation>> methodsComplexitySecondaryLocations =
    new HashMap<>();

  private @Nullable MethodSymbol currentMethod;
  private int complexity;

  @Override
  public ComplexityData compute() {
    new ParseTreeWalker().walk(this, documentContext.getAst());

    return new ComplexityData(
      fileComplexity,
      fileCodeBlockComplexity,
      fileBlockComplexitySecondaryLocations,
      methodsComplexity,
      methodsComplexitySecondaryLocations
    );
  }

  @Override
  public void enterSub(BSLParser.SubContext ctx) {
    var methodSymbol = documentContext.getSymbolTree().getMethodSymbol(ctx);
    if (methodSymbol.isEmpty()) {
      return;
    }
    resetBlockCounters();
    currentMethod = methodSymbol.get();
    onEnterMethod(currentMethod);

    super.enterSub(ctx);
  }

  @Override
  public void exitSub(BSLParser.SubContext ctx) {
    fileComplexity += complexity;
    if (currentMethod != null) {
      methodsComplexity.put(currentMethod, complexity);
    }
    currentMethod = null;
    onBlockExit();
    super.exitSub(ctx);
  }

  @Override
  public void enterFileCodeBlockBeforeSub(BSLParser.FileCodeBlockBeforeSubContext ctx) {
    resetBlockCounters();
    super.enterFileCodeBlockBeforeSub(ctx);
  }

  @Override
  public void exitFileCodeBlockBeforeSub(BSLParser.FileCodeBlockBeforeSubContext ctx) {
    exitFileCodeBlock();
    super.exitFileCodeBlockBeforeSub(ctx);
  }

  @Override
  public void enterFileCodeBlock(BSLParser.FileCodeBlockContext ctx) {
    resetBlockCounters();
    super.enterFileCodeBlock(ctx);
  }

  @Override
  public void exitFileCodeBlock(BSLParser.FileCodeBlockContext ctx) {
    exitFileCodeBlock();
    super.exitFileCodeBlock(ctx);
  }

  @Override
  public void enterGlobalMethodCall(BSLParser.GlobalMethodCallContext ctx) {
    var methodNameContext = ctx.methodName();
    if (methodNameContext != null && currentMethod != null
      && currentMethod.getName().equalsIgnoreCase(methodNameContext.getText())) {
      increment(methodNameContext.IDENTIFIER().getSymbol());
    }
    super.enterGlobalMethodCall(ctx);
  }

  @Override
  public void enterGotoStatement(BSLParser.GotoStatementContext ctx) {
    increment(ctx.GOTO_KEYWORD().getSymbol());
    super.enterGotoStatement(ctx);
  }

  /**
   * Вход в метод, у которого есть символ; счётчики блока уже сброшены.
   *
   * @param method символ метода
   */
  protected void onEnterMethod(MethodSymbol method) {
    // по умолчанию — ничего
  }

  /**
   * Сброс счётчиков на входе в блок (метод или код модуля вне методов).
   */
  protected void resetBlockCounters() {
    complexity = 0;
  }

  /**
   * Выход из блока (метода или кода модуля вне методов) после учёта его сложности.
   */
  protected void onBlockExit() {
    // по умолчанию — ничего
  }

  /**
   * Приращение на единицу с вторичным местом на токене.
   *
   * @param token токен, давший приращение
   */
  protected void increment(Token token) {
    increment(Ranges.create(token), 1, 0);
  }

  /**
   * Приращение с вторичным местом: {@code +N}, при вложенности — {@code +N (nesting = M)}.
   *
   * @param range     место приращения
   * @param increment величина приращения
   * @param nesting   уровень вложенности, вошедший в приращение; 0 — без вложенности
   */
  protected void increment(Range range, int increment, int nesting) {
    complexity += increment;

    String message;
    if (nesting > 0) {
      message = "+%d (nesting = %d)".formatted(increment, nesting);
    } else {
      message = "+%d".formatted(increment);
    }
    var secondaryLocation = new ComplexitySecondaryLocation(range, stringInterner.intern(message));
    List<ComplexitySecondaryLocation> locations;
    if (currentMethod != null) {
      locations = methodsComplexitySecondaryLocations.computeIfAbsent(
        currentMethod,
        (MethodSymbol methodSymbol) -> new ArrayList<>()
      );
    } else {
      locations = fileBlockComplexitySecondaryLocations;
    }
    locations.add(secondaryLocation);
  }

  private void exitFileCodeBlock() {
    fileComplexity += complexity;
    fileCodeBlockComplexity += complexity;
    onBlockExit();
  }
}
