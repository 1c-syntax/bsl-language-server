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

import com.github._1c_syntax.utils.Absolute;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * Утилиты нормализации и классификации URI документов.
 * <p>
 * При нормализации канонизируется базовая часть URI без {@code query} и {@code fragment}
 * через {@link Absolute#uri(String)} / {@link Absolute#uri(URI)}, а сами компоненты
 * {@code ?query} и {@code #fragment} сохраняются на результирующем {@link URI}.
 */
@UtilityClass
public final class Uris {

  private static final String FILE_SCHEME = "file";
  private static final String ALLOWED_COMPONENT_MARKS = "-_.!~*'();/?:@&=+$,";
  private static final char[] HEX_DIGITS = "0123456789ABCDEF".toCharArray();

  /**
   * Нормализовать строковый URI с сохранением компонентов {@code query} и {@code fragment}.
   * <p>
   * Для URI без {@code ?} и {@code #} полностью эквивалентно {@link Absolute#uri(String)}.
   * При наличии {@code query} и/или {@code fragment} канонизируется базовая часть URI,
   * после чего компоненты добавляются обратно с percent-кодированием недопустимых символов
   * и сохранением уже закодированных последовательностей {@code %XX}.
   *
   * @param uri строковое представление URI
   * @return нормализованный URI
   */
  public URI normalize(String uri) {
    int hashIndex = uri.indexOf('#');
    int queryLimit = hashIndex >= 0 ? hashIndex : uri.length();
    int queryIndex = findQueryIndex(uri, queryLimit);
    if (hashIndex < 0 && queryIndex < 0) {
      return Absolute.uri(uri);
    }

    int baseEnd = queryIndex >= 0 ? queryIndex : hashIndex;
    var baseUri = uri.substring(0, baseEnd);
    var rawQuery = queryIndex >= 0 ? uri.substring(queryIndex + 1, queryLimit) : null;
    var rawFragment = hashIndex >= 0 ? uri.substring(hashIndex + 1) : null;

    var normalizedBase = Absolute.uri(baseUri);
    return appendQueryAndFragment(normalizedBase, rawQuery, rawFragment);
  }

  /**
   * Нормализовать {@link URI} с сохранением компонентов {@code query} и {@code fragment}.
   * <p>
   * Операция идемпотентна: повторный вызов на результате возвращает равный {@link URI}.
   * Для URI без {@code query} и {@code fragment} полностью эквивалентно {@link Absolute#uri(URI)}.
   *
   * @param uri исходный URI
   * @return нормализованный URI
   */
  public URI normalize(URI uri) {
    if (!hasQueryOrFragment(uri)) {
      return Absolute.uri(uri);
    }
    return normalize(uri.toString());
  }

  /**
   * Проверить, содержит ли URI компонент {@code query} или {@code fragment}.
   *
   * @param uri URI для проверки
   * @return {@code true}, если задан {@code rawQuery} или {@code rawFragment}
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

  private int findQueryIndex(String uri, int limit) {
    int idx = uri.indexOf('?');
    return idx >= 0 && idx < limit ? idx : -1;
  }

  private URI appendQueryAndFragment(
    URI baseUri,
    @Nullable String rawQuery,
    @Nullable String rawFragment
  ) {
    var builder = new StringBuilder(baseUri.toString());
    if (rawQuery != null) {
      builder.append('?').append(encodeComponent(rawQuery));
    }
    if (rawFragment != null) {
      builder.append('#').append(encodeComponent(rawFragment));
    }
    return URI.create(builder.toString());
  }

  private String encodeComponent(String value) {
    var out = new StringBuilder(value.length());
    int i = 0;
    while (i < value.length()) {
      if (value.charAt(i) == '%' && isPercentEncodedPair(value, i)) {
        out.append(value, i, i + 3);
        i += 3;
      } else {
        int codePoint = value.codePointAt(i);
        if (isAllowedComponentAscii(codePoint)) {
          out.append((char) codePoint);
        } else {
          appendUtf8PercentEncoded(out, codePoint);
        }
        i += Character.charCount(codePoint);
      }
    }
    return out.toString();
  }

  private boolean isPercentEncodedPair(String value, int index) {
    return index + 2 < value.length()
      && isHexDigit(value.charAt(index + 1))
      && isHexDigit(value.charAt(index + 2));
  }

  private boolean isHexDigit(char ch) {
    return (ch >= '0' && ch <= '9')
      || (ch >= 'A' && ch <= 'F')
      || (ch >= 'a' && ch <= 'f');
  }

  private boolean isAllowedComponentAscii(int codePoint) {
    if (codePoint >= 'a' && codePoint <= 'z') {
      return true;
    }
    if (codePoint >= 'A' && codePoint <= 'Z') {
      return true;
    }
    if (codePoint >= '0' && codePoint <= '9') {
      return true;
    }
    return codePoint < 128 && ALLOWED_COMPONENT_MARKS.indexOf(codePoint) >= 0;
  }

  private void appendUtf8PercentEncoded(StringBuilder out, int codePoint) {
    byte[] bytes = Character.toString(codePoint).getBytes(StandardCharsets.UTF_8);
    for (byte b : bytes) {
      int unsigned = b & 0xFF;
      out.append('%')
        .append(HEX_DIGITS[unsigned >>> 4])
        .append(HEX_DIGITS[unsigned & 0x0F]);
    }
  }
}
