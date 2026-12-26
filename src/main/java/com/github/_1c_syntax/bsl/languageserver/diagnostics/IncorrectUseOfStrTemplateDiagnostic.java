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

import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticSeverity;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticTag;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticType;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.StringLiteralResolver;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.github._1c_syntax.bsl.languageserver.utils.MultilingualStringAnalyser.NSTR_METHOD_NAME_PATTERN;
import static com.github._1c_syntax.bsl.languageserver.utils.MultilingualStringAnalyser.TEMPLATE_METHOD_NAME_PATTERN;

@DiagnosticMetadata(
  type = DiagnosticType.ERROR,
  severity = DiagnosticSeverity.BLOCKER,
  minutesToFix = 1,
  tags = {
    DiagnosticTag.BRAINOVERLOAD,
    DiagnosticTag.SUSPICIOUS,
    DiagnosticTag.UNPREDICTABLE
  }

)

public class IncorrectUseOfStrTemplateDiagnostic extends AbstractFindMethodDiagnostic {

  // https://regex101.com/r/9segNm/3
  private static final Pattern paramsPattern = Pattern.compile("(?<!%)%(?:(10|[1-9])(?!\\d)|\\((10|[1-9])\\))");
  // https://regex101.com/r/s4y7Nz/2
  private static final Pattern wrongNumbersPattern = Pattern.compile(
    "(?<!%)%(?:(1[1-9]\\d*|[2-9]\\d+|0|10\\d+)(?!\\d)|\\((1[1-9]\\d*|[2-9]\\d+|0|10\\d+)\\))");
  private static final Pattern TWO_PERCENT_PATTERN = Pattern.compile("%%");

  private final StringLiteralResolver strings;

  public IncorrectUseOfStrTemplateDiagnostic(StringLiteralResolver strings) {
    super(TEMPLATE_METHOD_NAME_PATTERN);
    this.strings = strings;
  }

  private boolean paramsAreDifferent(BSLParser.GlobalMethodCallContext ctx) {
    var params = ctx.doCall().callParamList().callParam();

    if (params.isEmpty()) {
      return false;
    }

    var templateString = getTemplateString(params.getFirst());
    if (templateString == null) {
      return false;
    }
    int usedParamsCount = params.size() - 1;
    return isWrongTemplate(templateString, usedParamsCount);
  }

  private static boolean isWrongTemplate(String templateString, int usedParamsCount) {
    final var isWrongCall = compareTemplateAndParams(templateString, usedParamsCount);
    if (!isWrongCall) {
      return false;
    }
    var str = TWO_PERCENT_PATTERN.matcher(templateString).replaceAll("");
    return compareTemplateAndParams(str, usedParamsCount);
  }

  private static boolean compareTemplateAndParams(String templateString, int usedParamsCount) {
    boolean haveParams = usedParamsCount > 0;

    var matcher = paramsPattern.matcher(templateString);
    boolean matches = matcher.find();

    return (matches && !haveParams)
      || (!matches && haveParams)
      || (matches && variousParams(usedParamsCount, matcher))
      || wrongNumbersPattern.matcher(templateString).find();
  }

  private @Nullable String getTemplateString(BSLParser.CallParamContext param) {
    var expression = param.expression();
    if (expression == null || expression.getChildCount() != 1 || expression.member(0) == null
      || expression.member(0).getChildCount() != 1) {
      return null;
    }
    var identifier = expression.member(0).complexIdentifier();
    if (identifier != null && identifier.modifier().isEmpty() && identifier.globalMethodCall() != null) {
      var call = identifier.globalMethodCall();
      var args = call.doCall().callParamList().callParam();
      if (!NSTR_METHOD_NAME_PATTERN.matcher(call.methodName().getText()).matches() || args.isEmpty()) {
        return null;
      }
      expression = args.getFirst().expression();
    }
    var literal = strings.resolve(documentContext, expression);
    return literal == null || literal.length() <= 2 ? null : literal.substring(1, literal.length() - 1);
  }

  private static boolean variousParams(int usedParamsCount, Matcher matcher) {
    final var templateParams = new HashSet<Integer>();
    matcher.reset();
    while (matcher.find()) {
      String group = matcher.group(1);
      // может быть null в случае %(цифра)цифра
      if (group == null) {
        group = matcher.group(2);
      }
      var index = Integer.parseInt(group);
      if (index > usedParamsCount) {
        return true;
      }
      templateParams.add(index);
    }
    for (var i = 1; i <= usedParamsCount; i++) {
      if (!templateParams.contains(i)) {
        return true;
      }
    }
    return false;
  }

  @Override
  protected boolean checkMethodCall(BSLParser.MethodCallContext ctx) {
    return false;
  }

  @Override
  protected boolean checkGlobalMethodCall(BSLParser.GlobalMethodCallContext ctx) {

    if (super.checkGlobalMethodCall(ctx) && paramsAreDifferent(ctx)) {
      diagnosticStorage.addDiagnostic(ctx);
    }
    return false;

  }
}
