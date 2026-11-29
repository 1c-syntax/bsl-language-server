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
package com.github._1c_syntax.bsl.languageserver.semantictokens;

import com.github._1c_syntax.bsl.languageserver.client.ClientCapabilitiesHolder;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.events.LanguageServerInitializedEvent;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.SemanticTokensCapabilities;
import org.eclipse.lsp4j.TextDocumentClientCapabilities;
import org.eclipse.lsp4j.services.LanguageServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Поставщики семантических токенов берут поддержку многострочных токенов из возможностей клиента,
 * сохранённых в {@link ClientCapabilitiesHolder}, а не из параметров события инициализации.
 */
@SpringBootTest
@CleanupContextBeforeClassAndAfterEachTestMethod
class MultilineTokenCapabilityTest {

  private static final String CONSECUTIVE_COMMENTS = """
    // Параметры:
    //  Параметр - Строка - описание
    //    Первая строка продолжения.
    //    Вторая строка продолжения.
    Процедура Тест(Параметр)
      // Первый комментарий
      // Второй комментарий
    КонецПроцедуры
    """;

  @Autowired
  private ClientCapabilitiesHolder clientCapabilitiesHolder;

  @Autowired
  private CommentSemanticTokensSupplier commentSupplier;

  @Autowired
  private BslDocSemanticTokensSupplier bslDocSupplier;

  @AfterEach
  void forgetCapabilities() {
    clientCapabilitiesHolder.setCapabilities(null);
  }

  @Test
  void commentSupplierTakesMultilineSupportFromClientCapabilities() {
    assertTakesMultilineSupportFromClientCapabilities(commentSupplier::setMultilineTokenSupport,
      commentSupplier::onClientCapabilitiesChanged, commentSupplier::getSemanticTokens);
  }

  @Test
  void bslDocSupplierTakesMultilineSupportFromClientCapabilities() {
    assertTakesMultilineSupportFromClientCapabilities(bslDocSupplier::setMultilineTokenSupport,
      bslDocSupplier::onClientCapabilitiesChanged, bslDocSupplier::getSemanticTokens);
  }

  private void assertTakesMultilineSupportFromClientCapabilities(
    Consumer<Boolean> setMultilineTokenSupport,
    Consumer<LanguageServerInitializedEvent> onInitialized,
    Function<DocumentContext, List<SemanticTokenEntry>> tokens
  ) {
    // given
    var documentContext = TestUtils.getDocumentContext(CONSECUTIVE_COMMENTS);
    setMultilineTokenSupport.accept(true);
    var multiline = tokens.apply(documentContext);
    setMultilineTokenSupport.accept(false);
    assertThat(tokens.apply(documentContext)).as("фикстура различает режимы").isNotEqualTo(multiline);
    clientCapabilitiesHolder.setCapabilities(capabilitiesWithMultilineTokens());

    // when
    onInitialized.accept(new LanguageServerInitializedEvent(mock(LanguageServer.class), new InitializeParams()));

    // then
    assertThat(tokens.apply(documentContext)).isEqualTo(multiline);
  }

  private static ClientCapabilities capabilitiesWithMultilineTokens() {
    var semanticTokens = new SemanticTokensCapabilities();
    semanticTokens.setMultilineTokenSupport(Boolean.TRUE);
    var textDocument = new TextDocumentClientCapabilities();
    textDocument.setSemanticTokens(semanticTokens);
    var capabilities = new ClientCapabilities();
    capabilities.setTextDocument(textDocument);
    return capabilities;
  }
}
