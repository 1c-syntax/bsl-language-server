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
package com.github._1c_syntax.bsl.languageserver.codelenses;

import com.github._1c_syntax.bsl.languageserver.client.ClientCapabilitiesHolder;
import com.github._1c_syntax.bsl.languageserver.events.LanguageServerInitializedEvent;
import org.eclipse.lsp4j.ClientInfo;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.services.LanguageServer;
import org.springframework.context.ApplicationEventPublisher;

import static org.mockito.Mockito.mock;

/**
 * Подключение клиента в тестах линз раннера тестов: линзы показываются только VS Code-подобным
 * клиентам и узнают о клиенте из {@link LanguageServerInitializedEvent}.
 */
final class CodeLensTestClients {

  private CodeLensTestClients() {
  }

  /**
   * Сообщить серверу, что подключился клиент с указанным именем.
   *
   * @param clientCapabilitiesHolder хранилище сведений о клиенте
   * @param eventPublisher           публикатор событий
   * @param clientName               имя клиента
   */
  static void initializeClient(
    ClientCapabilitiesHolder clientCapabilitiesHolder,
    ApplicationEventPublisher eventPublisher,
    String clientName
  ) {
    var clientInfo = new ClientInfo(clientName, "1.0.0");
    var initializeParams = new InitializeParams();
    initializeParams.setClientInfo(clientInfo);

    clientCapabilitiesHolder.setClientInfo(clientInfo);

    eventPublisher.publishEvent(new LanguageServerInitializedEvent(mock(LanguageServer.class), initializeParams));
  }
}
