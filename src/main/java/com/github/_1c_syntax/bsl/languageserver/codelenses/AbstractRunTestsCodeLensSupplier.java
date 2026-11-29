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
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.events.LanguageServerInitializedEvent;
import lombok.RequiredArgsConstructor;
import org.eclipse.lsp4j.Command;
import org.springframework.context.event.EventListener;

import java.net.URI;
import java.util.List;
import java.util.Map;

@RequiredArgsConstructor
public abstract class AbstractRunTestsCodeLensSupplier<T extends CodeLensData>
  implements CodeLensSupplier<T> {

  protected final LanguageServerConfiguration configuration;
  private final ClientCapabilitiesHolder clientCapabilitiesHolder;
  private final TestSourcesProvider testSourcesProvider;

  private boolean clientIsSupported;

  /**
   * Обработчик события {@link LanguageServerInitializedEvent}.
   * <p>
   * Анализирует тип подключенного клиента и управляет применимостью линзы.
   *
   * @param event Событие
   */
  @EventListener
  public void handleEvent(LanguageServerInitializedEvent event) {
    clientIsSupported = clientCapabilitiesHolder.isVsCodeLikeClient();
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public boolean isApplicable(DocumentContext documentContext) {
    var uri = documentContext.getUri();
    var testSources = testSourcesProvider.getTestSources(documentContext.getServerContext().getConfigurationRoot());

    return clientIsSupported
      && documentContext.getFileType() == FileType.OS
      && testSources.stream().anyMatch(testSource -> isInside(uri, testSource));
  }

  /**
   * Команда клиента, передающая ему командную строку внешнего раннера тестов.
   * <p>
   * Командная строка — исполняемый файл раннера для текущей ОС и шаблон аргументов, в который
   * подставлены {@code arguments}; клиент получает её единственным аргументом команды
   * в поле {@code text}.
   *
   * @param commandId         Идентификатор команды клиента.
   * @param title             Заголовок команды.
   * @param tooltip           Подсказка команды.
   * @param argumentsTemplate Шаблон аргументов раннера (формат {@link String#formatted}).
   * @param arguments         Значения для шаблона аргументов.
   * @return Команда клиента.
   */
  protected Command runnerCommand(
    String commandId,
    String title,
    String tooltip,
    String argumentsTemplate,
    Object... arguments
  ) {
    var options = configuration.getCodeLensOptions().getTestRunnerAdapterOptions();
    var commandLine = (options.getExecutableForCurrentOS() + " " + argumentsTemplate).formatted(arguments);

    var command = new Command(title, commandId, List.of(Map.of("text", commandLine)));
    command.setTooltip(tooltip);
    return command;
  }

  private static boolean isInside(URI childURI, URI parentURI) {
    return !parentURI.relativize(childURI).isAbsolute();
  }
}
