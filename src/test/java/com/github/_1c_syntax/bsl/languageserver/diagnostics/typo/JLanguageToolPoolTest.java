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
package com.github._1c_syntax.bsl.languageserver.diagnostics.typo;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.languagetool.JLanguageTool;
import org.languagetool.Languages;
import org.languagetool.rules.Rule;
import org.languagetool.rules.RuleMatch;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class JLanguageToolPoolTest {
  @ParameterizedTest
  @CsvSource({"en-US, mispeling", "ru, карова"})
  void dictionaryMatchesSurviveDisabledSuggestions(String languageCode, String text) throws IOException {
    var language = Languages.getLanguageForShortCode(languageCode);
    var languageTool = new JLanguageTool(language);
    languageTool.getAllRules().stream()
      .filter(rule -> !rule.isDictionaryBasedSpellingRule())
      .map(Rule::getId)
      .forEach(languageTool::disableRule);
    var baseline = languageTool.check(text, true, JLanguageTool.ParagraphHandling.ONLYNONPARA);
    var candidate = new JLanguageToolPool(language).create()
      .check(text, true, JLanguageTool.ParagraphHandling.ONLYNONPARA);

    assertThat(baseline).isNotEmpty();
    assertThat(candidate).extracting(JLanguageToolPoolTest::match)
      .containsExactlyElementsOf(baseline.stream().map(JLanguageToolPoolTest::match).toList());
    assertThat(candidate).allSatisfy(item -> assertThat(item.getSuggestedReplacements()).isEmpty());
  }

  private static Match match(RuleMatch result) {
    return new Match(result.getFromPos(), result.getToPos(), result.getRule().getId());
  }

  private record Match(int start, int stop, String rule) {
  }
}
