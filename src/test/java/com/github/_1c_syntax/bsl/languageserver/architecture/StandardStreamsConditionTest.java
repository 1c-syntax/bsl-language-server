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
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Условие {@link ArchitectureTest#STANDARD_STREAMS} ловит то же, что библиотечное
 * {@code GeneralCodingRules.ACCESS_STANDARD_STREAMS}: обращение к {@code System.out},
 * {@code System.err} и вызов {@code printStackTrace()}.
 */
class StandardStreamsConditionTest {

  @SuppressWarnings("java:S106")
  static class WritesToOut {
    void run() {
      System.out.println("x");
    }
  }

  @SuppressWarnings("java:S106")
  static class WritesToErr {
    void run() {
      System.err.println("x");
    }
  }

  @SuppressWarnings("java:S1148")
  static class PrintsStackTrace {
    void run(Exception e) {
      e.printStackTrace();
    }
  }

  static class Clean {
    String run() {
      return String.valueOf(System.currentTimeMillis());
    }
  }

  @Test
  void eachKindOfStandardStreamAccessIsAViolation() {
    for (var sample : new Class<?>[]{WritesToOut.class, WritesToErr.class, PrintsStackTrace.class}) {
      var classes = new ClassFileImporter().importClasses(sample);
      assertThatThrownBy(() -> noClasses().should(ArchitectureTest.STANDARD_STREAMS).check(classes))
        .as(sample.getSimpleName())
        .isInstanceOf(AssertionError.class);
    }
  }

  @Test
  void classWithoutStandardStreamsPasses() {
    var classes = new ClassFileImporter().importClasses(Clean.class);
    assertThatCode(() -> noClasses().should(ArchitectureTest.STANDARD_STREAMS).check(classes))
      .doesNotThrowAnyException();
  }
}
