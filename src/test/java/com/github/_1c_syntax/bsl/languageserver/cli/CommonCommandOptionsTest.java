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
package com.github._1c_syntax.bsl.languageserver.cli;

import com.github._1c_syntax.bsl.languageserver.MainApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import picocli.CommandLine;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Общие опции команд CLI объявлены у всех одинаково: справка и файл конфигурации сервера.
 */
@SpringBootTest
class CommonCommandOptionsTest {

  @Autowired
  private MainApplication mainApplication;
  @Autowired
  private AnalyzeCommand analyzeCommand;
  @Autowired
  private FormatCommand formatCommand;
  @Autowired
  private LanguageServerStartCommand languageServerStartCommand;
  @Autowired
  private McpCommand mcpCommand;
  @Autowired
  private WebsocketCommand websocketCommand;
  @Autowired
  private CommandLine.IFactory factory;

  @Test
  void everyCommandDeclaresTheSameHelpOption() {
    for (var command : List.of(mainApplication, analyzeCommand, formatCommand, languageServerStartCommand,
      mcpCommand, websocketCommand)) {
      var help = new CommandLine(command, factory).getCommandSpec().findOption("--help");

      assertThat(help).as(command.getClass().getSimpleName()).isNotNull();
      assertThat(help.names()).containsExactly("-h", "--help");
      assertThat(help.usageHelp()).isTrue();
      assertThat(help.description()).containsExactly("Show this help message and exit");
    }
  }

  @Test
  void configuredCommandsDeclareTheSameConfigurationOption() {
    for (var command : List.of(mainApplication, analyzeCommand, languageServerStartCommand, mcpCommand,
      websocketCommand)) {
      var configuration = new CommandLine(command, factory).getCommandSpec().findOption("--configuration");

      assertThat(configuration).as(command.getClass().getSimpleName()).isNotNull();
      assertThat(configuration.names()).containsExactly("-c", "--configuration");
      assertThat(configuration.paramLabel()).isEqualTo("<path>");
      assertThat(configuration.description()).containsExactly("Path to language server configuration file");
      assertThat(configuration.defaultValue()).isEmpty();
    }
  }
}
