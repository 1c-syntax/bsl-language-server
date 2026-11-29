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
import org.eclipse.lsp4j.Diagnostic;

import java.util.List;

/**
 * Вычислитель диагностик документа: прогоняет зарегистрированные анализаторы и возвращает
 * найденные проблемы в виде протокольных диагностик.
 */
public interface DiagnosticComputer {

  /**
   * Источник ({@link Diagnostic#getSource()}) всех диагностик, которые вычисляет сервер: по нему
   * свои замечания отличают от чужих.
   */
  String SOURCE = "bsl-language-server";

  /**
   * Вычислить все диагностики для документа.
   *
   * @param documentContext контекст анализируемого документа
   * @return список найденных диагностик
   */
  List<Diagnostic> compute(DocumentContext documentContext);
}
