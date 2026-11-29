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
package com.github._1c_syntax.bsl.languageserver.types.registry;

import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Табличные коллекции платформы, у которых колонки лежат полями строки: таблица и дерево
 * значений.
 */
public final class TableCollections {

  /** Имя типа таблицы значений. */
  public static final String VALUE_TABLE = "ТаблицаЗначений";

  /** Имя типа строки таблицы значений. */
  public static final String VALUE_TABLE_ROW = "СтрокаТаблицыЗначений";

  private static final Map<String, String> ROWS = Map.of(
    VALUE_TABLE, VALUE_TABLE_ROW,
    "ДеревоЗначений", "СтрокаДереваЗначений");

  private TableCollections() {
  }

  /**
   * Тип строки табличной коллекции.
   *
   * @param collection полное имя типа коллекции
   * @return полное имя типа её строки; {@code null}, если у типа нет строк с колонками
   */
  public static @Nullable String rowTypeOf(String collection) {
    return ROWS.get(collection);
  }
}
