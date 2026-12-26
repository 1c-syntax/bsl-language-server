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
import com.github._1c_syntax.bsl.languageserver.types.registry.QueryTableResolver;
import com.github._1c_syntax.bsl.parser.SDBLParser;
import com.github._1c_syntax.bsl.types.StdAttributeNames;
import lombok.RequiredArgsConstructor;

@DiagnosticMetadata(
  type = DiagnosticType.CODE_SMELL,
  severity = DiagnosticSeverity.MAJOR,
  minutesToFix = 10,
  tags = {
    DiagnosticTag.STANDARD,
    DiagnosticTag.SQL,
    DiagnosticTag.PERFORMANCE
  }
)
@RequiredArgsConstructor
public class QueryNestedFieldsByDotDiagnostic extends AbstractSDBLListenerDiagnostic {

  private final QueryTableResolver tableResolver;

  //Флаг обработки параметров виртуальной таблицы
  private boolean isVirtualTable = false;

  @Override
  public void enterQuery(SDBLParser.QueryContext ctx) {
    isVirtualTable = false; //Сбрасываем флаг при начале обработки запроса
    super.enterQuery(ctx);
  }

  @Override
  public void enterVirtualTableParameter(SDBLParser.VirtualTableParameterContext ctx) {
    isVirtualTable = true; // Взводим флаг при начале обработки параметров виртуальной таблицы
    super.enterVirtualTableParameter(ctx);
  }

  @Override
  public void exitVirtualTableParameter(SDBLParser.VirtualTableParameterContext ctx) {
    isVirtualTable = false; // Сбрасываем флаг при окончании обработки параметров виртуальной таблицы
    super.exitVirtualTableParameter(ctx);
  }

  @Override
  public void enterFunctionCall(SDBLParser.FunctionCallContext ctx) {
    //Контролируем разыменование в функциях (ВЫРАЗИТЬ, ЕСТЬNULL и т.д.)
    if (ctx.identifier != null && ctx.columnNames.size() > 1) {
      diagnosticStorage.addDiagnostic(ctx);
    }
    super.enterFunctionCall(ctx);
  }

  @Override
  public void enterColumn(SDBLParser.ColumnContext ctx) {
    if (isVirtualTable && ctx.mdoName != null && !ctx.columnNames.isEmpty()) {
      diagnosticStorage.addDiagnostic(ctx);
    } else if (ctx.columnNames.size() > 1) {
      checkNestedField(ctx);
    }
    super.enterColumn(ctx);
  }

  private void checkNestedField(SDBLParser.ColumnContext ctx) {
    var field = ctx.columnNames.getLast().getText();
    if (StdAttributeNames.REF.getRu().equalsIgnoreCase(field) || StdAttributeNames.REF.getEn().equalsIgnoreCase(field)) {
      diagnosticStorage.addDiagnostic(ctx);
      return;
    }
    var owners = tableResolver.countNestedFieldOwners(ctx);
    if (owners == 0) {
      diagnosticStorage.addDiagnostic(ctx);
    } else if (owners > 1) {
      diagnosticStorage.addDiagnostic(ctx, info.getResourceString("multipleOwners"));
    }
  }
}
