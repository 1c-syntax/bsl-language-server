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
package com.github._1c_syntax.bsl.languageserver.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Javadoc, который не стоит вплотную к объявлению. Такой комментарий остаётся, когда объявление
 * переносят или удаляют, а описание забывают: следующий за ним javadoc перекрывает его, и
 * {@code -Xdoclint} не видит ни его, ни битых ссылок в нём. Описание при этом продолжает
 * утверждать про код то, чего в нём уже нет.
 */
class DocCommentPlacementTest {

  private static final List<Path> ROOTS = List.of(
    Path.of("src/main/java"),
    Path.of("src/test/java"),
    Path.of("src/jmh/java"));

  /** Javadoc, за которым идёт пустая строка или ещё один javadoc. */
  private static final Pattern DETACHED_DOC_COMMENT =
    Pattern.compile("/\\*\\*(?:(?!\\*/).)*?\\*/[ \\t]*\\R[ \\t]*(?:\\R|/\\*\\*)", Pattern.DOTALL);

  @Test
  void everyDocCommentIsAttachedToTheDeclarationRightAfterIt() throws IOException {
    // given
    var detached = new TreeSet<String>();

    // when
    for (var root : ROOTS) {
      if (!Files.isDirectory(root)) {
        continue;
      }
      try (var files = Files.walk(root)) {
        files.filter(file -> file.toString().endsWith(".java")).forEach((Path file) -> {
          var content = read(file);
          var matcher = DETACHED_DOC_COMMENT.matcher(content);
          while (matcher.find()) {
            detached.add(file.toString().replace('\\', '/') + ":" + lineOf(content, matcher.start()));
          }
        });
      }
    }

    // then
    assertThat(detached)
      .as("javadoc, отделённый от объявления пустой строкой или другим javadoc")
      .isEmpty();
  }

  private static int lineOf(String content, int offset) {
    var line = 1;
    for (var i = 0; i < offset; i++) {
      if (content.charAt(i) == '\n') {
        line++;
      }
    }
    return line;
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
