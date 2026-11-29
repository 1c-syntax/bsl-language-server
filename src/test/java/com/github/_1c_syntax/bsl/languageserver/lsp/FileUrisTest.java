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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class FileUrisTest {

  @Test
  void existingFileAndFolderAreNotGone(@TempDir Path tempDir) throws IOException {
    var file = Files.createFile(tempDir.resolve("Модуль.bsl"));

    assertThat(FileUris.isGone(file.toUri())).isFalse();
    assertThat(FileUris.isGone(tempDir.toUri())).isFalse();
    assertThat(FileUris.toFile(file.toUri())).isEqualTo(file.toFile());
  }

  @Test
  void missingFileIsGone(@TempDir Path tempDir) {
    var missing = tempDir.resolve("Удалённый.bsl").toUri();

    assertThat(FileUris.isGone(missing)).isTrue();
  }

  @Test
  void uriWithoutFileSystemPathIsNeverGone() {
    var untitled = URI.create("untitled:Untitled-1");

    assertThat(FileUris.toFile(untitled)).isNull();
    assertThat(FileUris.isGone(untitled)).isFalse();
  }
}
