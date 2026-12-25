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
package com.github._1c_syntax.bsl.languageserver.diagnostics.infrastructure;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.diagnostics.BSLDiagnostic;
import com.github._1c_syntax.bsl.languageserver.diagnostics.BadWordsDiagnostic;
import com.github._1c_syntax.bsl.languageserver.diagnostics.CommentedCodeDiagnostic;
import com.github._1c_syntax.bsl.languageserver.diagnostics.LineLengthDiagnostic;
import com.github._1c_syntax.bsl.languageserver.diagnostics.info.DiagnosticInfo;
import com.github._1c_syntax.utils.StringInterner;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DiagnosticBeanPostProcessorTest {

  private final StringInterner stringInterner = new StringInterner();

  @Test
  void brokenCustomConfigureDoesNotThrowAndRevertsToDefaults() {
    // given
    var configuration = new LanguageServerConfiguration();
    configuration.getDiagnosticsOptions().setParameters(Map.of(
      "BadWords", Either.forRight(Map.of("badWords", "[unclosed")),
      "CommentedCode", Either.forRight(Map.of("threshold", "invalid"))
    ));
    var processor = new DiagnosticBeanPostProcessor(configuration, mock(DiagnosticInfos.class));

    var badWords = createDiagnostic(new BadWordsDiagnostic(), configuration);
    var commentedCode = createDiagnostic(new CommentedCodeDiagnostic(), configuration);

    var logger = (Logger) LoggerFactory.getLogger(DiagnosticBeanPostProcessor.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);

    try {
      // when
      processor.postProcessAfterInitialization(badWords, "badWordsDiagnostic");
      processor.postProcessAfterInitialization(commentedCode, "commentedCodeDiagnostic");

      // then
      var badWordsPattern = (Pattern) ReflectionTestUtils.getField(badWords, "badWords");
      assertThat(badWordsPattern).isNotNull();
      assertThat(badWordsPattern.pattern()).isEmpty();
      assertThat(ReflectionTestUtils.getField(commentedCode, "threshold")).isEqualTo(0.9f);

      assertThat(appender.list)
        .filteredOn(event -> event.getLevel() == Level.WARN)
        .hasSize(2);
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel() == Level.ERROR);
    } finally {
      logger.detachAppender(appender);
    }
  }

  @Test
  void partialMutationBeforeCustomConfigureFailureIsRevertedToDefaults() {
    // given
    var configuration = new LanguageServerConfiguration();
    configuration.getDiagnosticsOptions().setParameters(Map.of(
      "BadWords", Either.forRight(Map.of("badWords", "forbidden", "findInComments", "not-a-boolean")),
      "CommentedCode", Either.forRight(Map.of("threshold", 0.5d, "exclusionPrefixes", 123))
    ));
    var processor = new DiagnosticBeanPostProcessor(configuration, mock(DiagnosticInfos.class));

    var badWords = createDiagnostic(new BadWordsDiagnostic(), configuration);
    var commentedCode = createDiagnostic(new CommentedCodeDiagnostic(), configuration);

    // when
    processor.postProcessAfterInitialization(badWords, "badWordsDiagnostic");
    processor.postProcessAfterInitialization(commentedCode, "commentedCodeDiagnostic");

    // then
    var badWordsPattern = (Pattern) ReflectionTestUtils.getField(badWords, "badWords");
    assertThat(badWordsPattern).isNotNull();
    assertThat(badWordsPattern.pattern()).isEmpty();
    assertThat(ReflectionTestUtils.getField(badWords, "findInComments")).isEqualTo(true);
    assertThat(ReflectionTestUtils.getField(commentedCode, "threshold")).isEqualTo(0.9f);
  }

  @Test
  void validConfigurationIsApplied() {
    // given
    var configuration = new LanguageServerConfiguration();
    configuration.getDiagnosticsOptions().setParameters(Map.of(
      "LineLength", Either.forRight(Map.of("maxLineLength", 150))
    ));
    var processor = new DiagnosticBeanPostProcessor(configuration, mock(DiagnosticInfos.class));
    var lineLength = createDiagnostic(new LineLengthDiagnostic(), configuration);

    // when
    processor.postProcessAfterInitialization(lineLength, "lineLengthDiagnostic");

    // then
    assertThat(ReflectionTestUtils.getField(lineLength, "maxLineLength")).isEqualTo(150);
  }

  private <T extends BSLDiagnostic> T createDiagnostic(T diagnostic, LanguageServerConfiguration configuration) {
    diagnostic.setInfo(new DiagnosticInfo(diagnostic.getClass(), configuration, stringInterner));
    return diagnostic;
  }
}
