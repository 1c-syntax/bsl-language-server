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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.mdo.CommonModule;
import com.github._1c_syntax.utils.Absolute;

import java.nio.file.Path;

import static org.mockito.Mockito.spy;

/**
 * Тест диагностики общего модуля на модуле {@code ПервыйОбщийМодуль} выгрузки конфигуратора.
 * <p>
 * Документ и объект метаданных модуля — шпионы: тест подменяет у них имя, флаги модуля и привязку
 * документа к объекту метаданных.
 *
 * @param <T> тип проверяемой диагностики
 */
abstract class AbstractCommonModuleDiagnosticTest<T extends BSLDiagnostic> extends AbstractDiagnosticTest<T> {

  private static final String PATH_TO_METADATA = "src/test/resources/metadata/designer";
  private static final String PATH_TO_MODULE_FILE =
    PATH_TO_METADATA + "/CommonModules/ПервыйОбщийМодуль/Ext/Module.bsl";

  /** Объект метаданных общего модуля; заполняется {@link #initCommonModule()}. */
  protected CommonModule module;

  /** Документ модуля; заполняется {@link #initCommonModule()}. */
  protected DocumentContext documentContext;

  protected AbstractCommonModuleDiagnosticTest(Class<T> diagnosticClass) {
    super(diagnosticClass);
  }

  /**
   * Поднять контекст выгрузки и заполнить {@link #documentContext} и {@link #module} шпионами.
   */
  protected void initCommonModule() {
    initServerContext(Absolute.path(PATH_TO_METADATA));
    var testFile = Path.of(PATH_TO_MODULE_FILE).toAbsolutePath();
    documentContext = spy(TestUtils.getDocumentContextFromFile(testFile.toString(), context));
    module = spy((CommonModule) context.getConfiguration().findChild(documentContext.getUri()).orElseThrow());
  }
}
