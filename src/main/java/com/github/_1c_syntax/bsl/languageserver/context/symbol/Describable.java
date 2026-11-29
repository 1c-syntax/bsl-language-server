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

import com.github._1c_syntax.bsl.parser.description.SourceDefinedSymbolDescription;

import java.util.Optional;

/**
 * Возможность сущности иметь описание.
 *
 * @see SourceDefinedSymbolDescription
 */
public interface Describable {

  /**
   * @return Описание символа в форме, поставляемой {@code bsl-parser}'ом
   *         (используется диагностиками, которые знают конкретные подтипы
   *         {@code MethodDescription}/{@code VariableDescription} и т.п.).
   */
  Optional<? extends SourceDefinedSymbolDescription> getDescription();

  /**
   * Унифицированное представление описания символа: подходит для hover'а,
   * completion'а и signature-help'а, не зависит от {@code bsl-parser}'ского
   * AST. По умолчанию строится из {@link #getDescription()} через
   * {@link SymbolDescription#of(String, boolean, String)}, что покрывает все BSL-doc-комментарии.
   * Сущности без parser-описания (платформенные члены, oscript-библиотеки,
   * MD-объекты конфигурации) переопределяют этот метод напрямую.
   *
   * @return унифицированное описание или {@link SymbolDescription#EMPTY}, если
   *         описание отсутствует.
   */
  default SymbolDescription getSymbolDescription() {
    return getDescription()
      .map(description -> SymbolDescription.of(
        description.getPurposeDescription(), description.isDeprecated(), description.getDeprecationInfo()))
      .orElse(SymbolDescription.EMPTY);
  }
}
