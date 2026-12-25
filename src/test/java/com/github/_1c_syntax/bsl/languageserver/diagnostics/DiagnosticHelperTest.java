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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.diagnostics.info.DiagnosticInfo;
import com.github._1c_syntax.utils.StringInterner;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticHelperTest {

  private final LanguageServerConfiguration configuration = new LanguageServerConfiguration();
  private final StringInterner stringInterner = new StringInterner();

  @Test
  void configuresTypedAndConvertibleParameters() {
    // given
    var lineLength = createDiagnostic(new LineLengthDiagnostic());
    var commentedCode = createDiagnostic(new CommentedCodeDiagnostic());
    var multilingual = createDiagnostic(new MultilingualStringHasAllDeclaredLanguagesDiagnostic());

    // when: null and empty configs are safe no-ops
    DiagnosticHelper.configureDiagnostic(lineLength, null);
    DiagnosticHelper.configureDiagnostic(lineLength, Map.of());

    DiagnosticHelper.configureDiagnostic(lineLength, Map.of(
      "maxLineLength", "140",
      "checkMethodDescription", "false",
      "excludeTrailingComments", "true"
    ));
    DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", 0.75d));
    DiagnosticHelper.configureDiagnostic(multilingual, Map.of("declaredLanguages", "ru,en"));

    // then
    assertThat(ReflectionTestUtils.getField(lineLength, "maxLineLength")).isEqualTo(140);
    assertThat(ReflectionTestUtils.getField(lineLength, "checkMethodDescription")).isEqualTo(false);
    assertThat(ReflectionTestUtils.getField(lineLength, "excludeTrailingComments")).isEqualTo(true);
    assertThat(ReflectionTestUtils.getField(commentedCode, "threshold")).isEqualTo(0.75f);
    assertThat(ReflectionTestUtils.getField(multilingual, "declaredLanguages")).isEqualTo("ru,en");

    // exact float, stringified float, exact boolean, and filtered overload
    DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", 0.8f));
    assertThat(ReflectionTestUtils.getField(commentedCode, "threshold")).isEqualTo(0.8f);

    DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", " 0.5 "));
    DiagnosticHelper.configureDiagnostic(
      lineLength,
      Map.of("maxLineLength", 160, "excludeTrailingComments", false),
      "maxLineLength", "missingParameter"
    );
    assertThat(ReflectionTestUtils.getField(commentedCode, "threshold")).isEqualTo(0.5f);
    assertThat(ReflectionTestUtils.getField(lineLength, "maxLineLength")).isEqualTo(160);
    assertThat(ReflectionTestUtils.getField(lineLength, "excludeTrailingComments")).isEqualTo(true);

    DiagnosticHelper.configureDiagnostic(lineLength, Map.of("excludeTrailingComments", false));
    assertThat(ReflectionTestUtils.getField(lineLength, "excludeTrailingComments")).isEqualTo(false);
  }

  @Test
  void ignoresInvalidAndNullParameterValuesWithWarningAndKeepsDefaults() {
    // given
    var lineLength = createDiagnostic(new LineLengthDiagnostic());
    var commentedCode = createDiagnostic(new CommentedCodeDiagnostic());
    var multilingual = createDiagnostic(new MultilingualStringHasAllDeclaredLanguagesDiagnostic());

    var logger = (Logger) LoggerFactory.getLogger(DiagnosticHelper.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);

    try {
      Map<String, Object> invalidLineLengthConfig = new HashMap<>();
      invalidLineLengthConfig.put("maxLineLength", "secret-invalid-int");
      invalidLineLengthConfig.put("checkMethodDescription", "yes");
      invalidLineLengthConfig.put("excludeTrailingComments", null);

      // when
      DiagnosticHelper.configureDiagnostic(lineLength, invalidLineLengthConfig);
      DiagnosticHelper.configureDiagnostic(lineLength, Map.of(
        "maxLineLength", 140.5d,
        "checkMethodDescription", 123
      ));
      DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", Float.NaN));
      DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", Double.NaN));
      DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", Double.POSITIVE_INFINITY));
      DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", "not-a-float"));
      DiagnosticHelper.configureDiagnostic(commentedCode, Map.of("threshold", List.of(0.5f)));
      DiagnosticHelper.configureDiagnostic(multilingual, Map.of("declaredLanguages", List.of("ru", "en")));

      // then
      assertThat(ReflectionTestUtils.getField(lineLength, "maxLineLength")).isEqualTo(120);
      assertThat(ReflectionTestUtils.getField(lineLength, "checkMethodDescription")).isEqualTo(true);
      assertThat(ReflectionTestUtils.getField(lineLength, "excludeTrailingComments")).isEqualTo(false);
      assertThat(ReflectionTestUtils.getField(commentedCode, "threshold")).isEqualTo(0.9f);
      assertThat(ReflectionTestUtils.getField(multilingual, "declaredLanguages")).isEqualTo("ru");

      assertThat(appender.list)
        .anyMatch(event -> event.getLevel() == Level.WARN)
        .noneMatch(event -> event.getLevel() == Level.ERROR)
        .noneMatch(event -> event.getFormattedMessage().contains("secret-invalid-int"));
    } finally {
      logger.detachAppender(appender);
    }
  }

  private <T extends BSLDiagnostic> T createDiagnostic(T diagnostic) {
    diagnostic.setInfo(new DiagnosticInfo(diagnostic.getClass(), configuration, stringInterner));
    return diagnostic;
  }
}
