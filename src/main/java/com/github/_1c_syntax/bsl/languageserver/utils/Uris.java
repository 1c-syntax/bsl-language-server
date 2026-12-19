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
package com.github._1c_syntax.bsl.languageserver.utils;

import lombok.experimental.UtilityClass;

import java.net.URI;

/**
 * Утилиты классификации URI документов.
 */
@UtilityClass
public final class Uris {

  private static final String FILE_SCHEME = "file";

  /**
   * Проверить, содержит ли URI компонент {@code query} или {@code fragment}.
   *
   * @param uri URI для проверки
   * @return {@code true}, если задан {@code rawQuery}, {@code rawFragment} или {@code ?} в opaque URI
   */
  public boolean hasQueryOrFragment(URI uri) {
    if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
      return true;
    }
    return uri.isOpaque() && uri.getRawSchemeSpecificPart().indexOf('?') >= 0;
  }

  /**
   * Проверить, указывает ли URI на обычный файл файловой системы (иерархическая схема {@code file}
   * без {@code query} и {@code fragment}).
   *
   * @param uri URI для проверки
   * @return {@code true}, если URI иерархический со схемой {@code file} и без {@code query} и {@code fragment}
   */
  public boolean isPlainFileUri(URI uri) {
    return FILE_SCHEME.equals(uri.getScheme()) && !uri.isOpaque() && !hasQueryOrFragment(uri);
  }
}
