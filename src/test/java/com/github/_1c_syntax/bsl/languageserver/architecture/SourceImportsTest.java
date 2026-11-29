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

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Зависимости, которых нет в байткоде. ArchUnit ({@link ArchitectureTest}) видит только байткод, а
 * javac встраивает значение {@code public static final} константы примитива или строки в место
 * использования: ссылка на чужую константу оставляет зависимость в исходниках, но не в классе, и
 * карта слоёв её пропускает. Поэтому каждое ребро между пакетами по {@code import} обязано быть и в
 * байткоде — тогда карта слоёв остаётся единственным местом правил и видит всё.
 */
class SourceImportsTest {

  private static final Path SOURCES = Path.of("src/main/java/com/github/_1c_syntax/bsl/languageserver");

  private static final String ROOT_PACKAGE = "com.github._1c_syntax.bsl.languageserver";

  private static final Pattern PROJECT_IMPORT =
    Pattern.compile("(?m)^import (?:static )?com\\.github\\._1c_syntax\\.bsl\\.languageserver\\.([a-z_]+)\\.");

  @Test
  void everySourceDependencyBetweenPackagesIsVisibleToArchitectureRules() throws IOException {
    // given — рёбра «пакет верхнего уровня → пакет верхнего уровня» по байткоду (их проверяет
    // карта слоёв ArchitectureTest)
    var classes = new ClassFileImporter()
      .withImportOption(new ImportOption.DoNotIncludeTests())
      .importPackages(ROOT_PACKAGE);
    var bytecodeEdges = new HashSet<String>();
    for (var javaClass : classes) {
      var from = topLevelPackage(javaClass.getPackageName());
      javaClass.getDirectDependenciesFromSelf().forEach(dependency -> {
        var to = topLevelPackage(dependency.getTargetClass().getPackageName());
        bytecodeEdges.add(from + " -> " + to);
      });
    }

    // when — те же рёбра по import в исходниках
    var hidden = new TreeSet<String>();
    try (var files = Files.walk(SOURCES)) {
      files.filter(file -> file.toString().endsWith(".java")).forEach((Path file) -> {
        var relative = SOURCES.relativize(file);
        var from = relative.getNameCount() > 1 ? relative.getName(0).toString() : "";
        var imports = PROJECT_IMPORT.matcher(read(file));
        while (imports.find()) {
          var to = imports.group(1);
          var edge = from + " -> " + to;
          if (!from.equals(to) && !bytecodeEdges.contains(edge)) {
            hidden.add(edge + " (" + relative.toString().replace('\\', '/') + ")");
          }
        }
      });
    }

    // then — у каждого ребра исходников есть ребро в байткоде, т.е. карта слоёв его видит
    assertThat(hidden)
      .as("зависимости, которые есть только в исходниках (встроенная константа, import для javadoc)")
      .isEmpty();
  }

  private static String topLevelPackage(String packageName) {
    if (!packageName.startsWith(ROOT_PACKAGE)) {
      return "<external>";
    }
    var rest = packageName.substring(ROOT_PACKAGE.length());
    if (rest.isEmpty()) {
      return "";
    }
    var end = rest.indexOf('.', 1);
    return end < 0 ? rest.substring(1) : rest.substring(1, end);
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
