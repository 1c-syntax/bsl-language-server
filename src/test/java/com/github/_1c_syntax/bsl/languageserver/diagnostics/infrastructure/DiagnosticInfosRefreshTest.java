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

import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.File;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@CleanupContextBeforeClassAndAfterClass
class DiagnosticInfosRefreshTest extends AbstractServerContextAwareTest {

  @Autowired
  private DiagnosticsSelector diagnosticsSelector;

  @Test
  void configurationChangeRefreshesDiagnosticInfosOfTheWorkspace() {
    // given — описание диагностики ведёт на русскую документацию
    initServerContext();
    var documentContext = TestUtils.getDocumentContext("", context);
    var info = diagnosticsSelector.select(documentContext).getFirst().getInfo();
    assertThat(info.getDiagnosticCodeDescriptionHref()).doesNotContain("/en/");

    // when — язык конфигурации рабочей области сменился
    context.getLanguageServerConfiguration()
      .update(new File("./src/test/resources/.bsl-language-server-only-en-param.json"));

    // then — сведения о диагностиках обновлены по событию смены конфигурации
    assertThat(info.getDiagnosticCodeDescriptionHref()).contains("/en/");
  }
}
