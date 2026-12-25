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
package com.github._1c_syntax.bsl.languageserver.configuration.watcher;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github._1c_syntax.bsl.languageserver.configuration.GlobalLanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static org.assertj.core.api.Assertions.assertThat;

class ConfigurationFileChangeListenerTest {

  @TempDir
  Path tempDir;

  @Test
  void onGlobalChangeLogsReloadOnlyWhenUpdateApplied() throws Exception {
    var globalConfig = new GlobalLanguageServerConfiguration();
    var listener = new ConfigurationFileChangeListener(globalConfig);
    var configFile = tempDir.resolve("global.json");

    var logger = (Logger) LoggerFactory.getLogger(ConfigurationFileChangeListener.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      Files.writeString(configFile, "{ broken");
      listener.onGlobalChange(configFile.toFile(), ENTRY_MODIFY);
      assertThat(globalConfig.getLanguage()).isEqualTo(Language.DEFAULT_LANGUAGE);
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel() == Level.INFO && event.getFormattedMessage().contains("reloaded"));

      Files.writeString(configFile, "{\"language\": \"en\"}");
      listener.onGlobalChange(configFile.toFile(), ENTRY_MODIFY);
      assertThat(globalConfig.getLanguage()).isEqualTo(Language.EN);
      assertThat(appender.list)
        .anyMatch(event -> event.getLevel() == Level.INFO && event.getFormattedMessage().contains("reloaded"));

      listener.onGlobalChange(configFile.toFile(), ENTRY_DELETE);
      assertThat(globalConfig.getLanguage()).isEqualTo(Language.RU);
      assertThat(appender.list)
        .anyMatch(event -> event.getLevel() == Level.INFO && event.getFormattedMessage().contains("using defaults"));
    } finally {
      logger.detachAppender(appender);
    }
  }

  @Test
  void onWorkspaceChangeLogsReloadOnlyWhenUpdateApplied() throws Exception {
    var globalConfig = new GlobalLanguageServerConfiguration();
    var workspaceConfig = new LanguageServerConfiguration();
    var listener = new ConfigurationFileChangeListener(globalConfig);
    var configFile = tempDir.resolve(".bsl-language-server.json");
    var workspaceUri = URI.create("file:///workspace");

    var logger = (Logger) LoggerFactory.getLogger(ConfigurationFileChangeListener.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      Files.writeString(configFile, "");
      listener.onWorkspaceChange(configFile.toFile(), ENTRY_MODIFY, workspaceConfig, workspaceUri);
      assertThat(workspaceConfig.getLanguage()).isEqualTo(Language.DEFAULT_LANGUAGE);
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel() == Level.INFO && event.getFormattedMessage().contains("reloaded"));

      Files.writeString(configFile, "{\"language\": \"en\"}");
      listener.onWorkspaceChange(configFile.toFile(), ENTRY_MODIFY, workspaceConfig, workspaceUri);
      assertThat(workspaceConfig.getLanguage()).isEqualTo(Language.EN);
      assertThat(appender.list)
        .anyMatch(event -> event.getLevel() == Level.INFO && event.getFormattedMessage().contains("reloaded"));

      listener.onWorkspaceChange(configFile.toFile(), ENTRY_DELETE, workspaceConfig, workspaceUri);
      assertThat(workspaceConfig.getLanguage()).isEqualTo(Language.DEFAULT_LANGUAGE);
      assertThat(appender.list)
        .anyMatch(event -> event.getLevel() == Level.INFO && event.getFormattedMessage().contains("using defaults"));
    } finally {
      logger.detachAppender(appender);
    }
  }
}
