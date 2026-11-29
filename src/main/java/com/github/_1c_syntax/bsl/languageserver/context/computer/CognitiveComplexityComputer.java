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
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.beans.factory.config.BeanDefinition.SCOPE_PROTOTYPE;

// Based on Cognitive Complexity white-paper, version 1.4.
// See https://www.sonarsource.com/docs/CognitiveComplexity.pdf for details.

/**
 * Вычислитель когнитивной сложности кода.
 * <p>
 * Вычисляет метрику когнитивной сложности (Cognitive Complexity)
 * для файла и каждого метода с указанием вторичных локаций.
 * Основан на методике SonarSource.
 */
@Component
@Scope(SCOPE_PROTOTYPE)
public class CognitiveComplexityComputer extends AbstractComplexityComputer {

  private int nestedLevel;
  private final Set<ParserRuleContext> ignoredContexts = new HashSet<>();

  public CognitiveComplexityComputer(DocumentContext documentContext) {
    super(documentContext);
  }

  @Override
  protected void resetBlockCounters() {
    super.resetBlockCounters();
    nestedLevel = 0;
  }

  @Override
  protected void onBlockExit() {
    ignoredContexts.clear();
  }

  @Override
  public void enterIfBranch(BSLParser.IfBranchContext ctx) {
    structuralIncrement(ctx.IF_KEYWORD().getSymbol());
    super.enterIfBranch(ctx);
  }

  @Override
  public void exitIfBranch(BSLParser.IfBranchContext ctx) {
    nestedLevel--;
    super.exitIfBranch(ctx);
  }

  @Override
  public void enterElsifBranch(BSLParser.ElsifBranchContext ctx) {
    hybridIncrement(ctx.ELSIF_KEYWORD().getSymbol());
    super.enterElsifBranch(ctx);
  }

  @Override
  public void exitElsifBranch(BSLParser.ElsifBranchContext ctx) {
    nestedLevel--;
    super.exitElsifBranch(ctx);
  }

  @Override
  public void enterElseBranch(BSLParser.ElseBranchContext ctx) {
    hybridIncrement(ctx.ELSE_KEYWORD().getSymbol());
    super.enterElseBranch(ctx);
  }

  @Override
  public void exitElseBranch(BSLParser.ElseBranchContext ctx) {
    nestedLevel--;
    super.exitElseBranch(ctx);
  }

  @Override
  public void enterTernaryOperator(BSLParser.TernaryOperatorContext ctx) {
    structuralIncrement(ctx.QUESTION().getSymbol());
    super.enterTernaryOperator(ctx);
  }

  @Override
  public void exitTernaryOperator(BSLParser.TernaryOperatorContext ctx) {
    nestedLevel--;
    super.exitTernaryOperator(ctx);
  }

  @Override
  public void enterForEachStatement(BSLParser.ForEachStatementContext ctx) {
    structuralIncrement(ctx.FOR_KEYWORD().getSymbol());
    super.enterForEachStatement(ctx);
  }

  @Override
  public void exitForEachStatement(BSLParser.ForEachStatementContext ctx) {
    nestedLevel--;
    super.exitForEachStatement(ctx);
  }

  @Override
  public void enterForStatement(BSLParser.ForStatementContext ctx) {
    structuralIncrement(ctx.FOR_KEYWORD().getSymbol());
    super.enterForStatement(ctx);
  }

  @Override
  public void exitForStatement(BSLParser.ForStatementContext ctx) {
    nestedLevel--;
    super.exitForStatement(ctx);
  }

  @Override
  public void enterWhileStatement(BSLParser.WhileStatementContext ctx) {
    structuralIncrement(ctx.WHILE_KEYWORD().getSymbol());
    super.enterWhileStatement(ctx);
  }

  @Override
  public void exitWhileStatement(BSLParser.WhileStatementContext ctx) {
    nestedLevel--;
    super.exitWhileStatement(ctx);
  }

  @Override
  public void enterExceptCodeBlock(BSLParser.ExceptCodeBlockContext ctx) {
    structuralIncrement(((BSLParser.TryStatementContext) ctx.getParent()).EXCEPT_KEYWORD().getSymbol());
    super.enterExceptCodeBlock(ctx);
  }

  @Override
  public void exitExceptCodeBlock(BSLParser.ExceptCodeBlockContext ctx) {
    nestedLevel--;
    super.exitExceptCodeBlock(ctx);
  }

  @Override
  public void enterExpression(BSLParser.ExpressionContext ctx) {

    if (ignoredContexts.contains(ctx)) {
      return;
    }

    // Вложенные выражения уже разложены вместе с внешним — повторно их не считаем.
    final List<Token> flattenExpression = BoolOperationSequence.of(ctx, ignoredContexts::add);

    int emptyTokenType = BoolOperationSequence.SPLITTER_TYPE;
    var lastOperationType = new AtomicInteger(emptyTokenType);

    flattenExpression.forEach((Token token) -> {
      int currentOperationType = token.getType();
      if (lastOperationType.get() != currentOperationType) {
        lastOperationType.set(currentOperationType);
        if (currentOperationType != emptyTokenType) {
          increment(token);
        }
      }
    });

    super.enterExpression(ctx);
  }

  private void structuralIncrement(Token token) {
    increment(Ranges.create(token), 1 + nestedLevel, nestedLevel);
    nestedLevel++;
  }

  private void hybridIncrement(Token token) {
    increment(token);
    nestedLevel++;
  }
}
