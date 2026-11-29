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
package com.github._1c_syntax.bsl.languageserver.lsp;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.net.URI;

/**
 * Файлы на диске за URI документов, о которых сообщает клиент.
 */
@Slf4j
@UtilityClass
class FileUris {

  /**
   * Файл или каталог за URI.
   *
   * @param uri URI документа или каталога
   * @return файл; {@code null}, если URI не задаёт путь в файловой системе (другая схема,
   *     file-URI с authority вне Windows)
   */
  @Nullable File toFile(URI uri) {
    try {
      return Paths.get(uri).toFile();
    } catch (IllegalArgumentException | FileSystemNotFoundException e) {
      LOGGER.debug("Не удалось преобразовать URI в путь файловой системы: {}", uri, e);
      return null;
    }
  }

  /**
   * Пропал ли с диска файл или каталог за URI.
   *
   * @param uri URI документа или каталога
   * @return {@code true}, если URI задаёт путь в файловой системе и по нему ничего нет;
   *     {@code false} для URI, не задающего путь
   */
  boolean isGone(URI uri) {
    var file = toFile(uri);
    return file != null && Files.notExists(file.toPath());
  }
}
