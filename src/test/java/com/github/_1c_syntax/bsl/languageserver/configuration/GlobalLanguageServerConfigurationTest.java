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
package com.github._1c_syntax.bsl.languageserver.configuration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class GlobalLanguageServerConfigurationTest {

  @TempDir
  Path tempDir;

  @Test
  void onApplicationReady_cwdConfigExists_loadsFromCwd() throws Exception {
    // given
    var cwdConfig = tempDir.resolve("cwd-config.json");
    Files.writeString(cwdConfig, "{\"language\": \"en\"}");

    var globalConfig = tempDir.resolve("global-config.json");
    Files.writeString(globalConfig, "{\"language\": \"ru\"}");

    var configuration = createConfiguration(
      cwdConfig.toString(),
      globalConfig.toString()
    );

    // when
    configuration.onApplicationReady();

    // then — CWD config takes priority
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);
    assertThat(configuration.getConfigurationFile())
      .isNotNull()
      .isEqualTo(cwdConfig.toFile());
  }

  @Test
  void onApplicationReady_cwdConfigMissing_fallsBackToGlobal() throws Exception {
    // given
    var globalConfig = tempDir.resolve("global-config.json");
    Files.writeString(globalConfig, "{\"language\": \"en\"}");

    var configuration = createConfiguration(
      tempDir.resolve("non-existent.json").toString(),
      globalConfig.toString()
    );

    // when
    configuration.onApplicationReady();

    // then — falls back to global
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);
    assertThat(configuration.getConfigurationFile())
      .isNotNull()
      .isEqualTo(globalConfig.toFile());
  }

  @Test
  void onApplicationReady_neitherExists_usesDefaults() throws Exception {
    // given
    var configuration = createConfiguration(
      tempDir.resolve("non-existent-cwd.json").toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    // when
    configuration.onApplicationReady();

    // then — defaults
    assertThat(configuration.getLanguage()).isEqualTo(Language.DEFAULT_LANGUAGE);
    assertThat(configuration.getSendErrors()).isEqualTo(SendErrorsMode.DEFAULT);
    assertThat(configuration.getConfigurationFile()).isNull();
  }

  @Test
  void onApplicationReady_capabilitiesPresent_loadsTextDocumentSyncKind() throws Exception {
    // given
    var cwdConfig = tempDir.resolve("cwd-config.json");
    Files.writeString(cwdConfig, """
      {
        "capabilities": {
          "textDocumentSync": {
            "change": "Full"
          }
        }
      }
      """);

    var configuration = createConfiguration(
      cwdConfig.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    // when
    configuration.onApplicationReady();

    // then
    assertThat(configuration.getCapabilities().getTextDocumentSync().getChange())
      .isEqualTo(TextDocumentSyncKind.Full);
  }

  @Test
  void onApplicationReady_capabilitiesMissing_usesDefaultSyncKind() throws Exception {
    // given
    var configuration = createConfiguration(
      tempDir.resolve("non-existent-cwd.json").toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    // when
    configuration.onApplicationReady();

    // then
    assertThat(configuration.getCapabilities().getTextDocumentSync().getChange())
      .isEqualTo(TextDocumentSyncKind.Incremental);
  }

  @Test
  void onApplicationReady_workspaceSymbolMissing_usesDefaultSyncFuzzySearch() throws Exception {
    // given
    var configuration = createConfiguration(
      tempDir.resolve("non-existent-cwd.json").toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    // when
    configuration.onApplicationReady();

    // then — syncFuzzySearch по умолчанию false
    assertThat(configuration.getWorkspaceSymbol().isSyncFuzzySearch()).isFalse();
  }

  @Test
  void onApplicationReady_workspaceSymbolPresent_loadsSyncFuzzySearch() throws Exception {
    // given
    var cwdConfig = tempDir.resolve("cwd-config.json");
    Files.writeString(cwdConfig, """
      {
        "workspaceSymbol": {
          "syncFuzzySearch": true
        }
      }
      """);

    var configuration = createConfiguration(
      cwdConfig.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    // when
    configuration.onApplicationReady();

    // then
    assertThat(configuration.getWorkspaceSymbol().isSyncFuzzySearch()).isTrue();
  }

  @Test
  void reset_restoresDefaultSyncFuzzySearch() throws Exception {
    // given — загружена конфигурация с syncFuzzySearch = true
    var cwdConfig = tempDir.resolve("cwd-config.json");
    Files.writeString(cwdConfig, """
      {
        "workspaceSymbol": {
          "syncFuzzySearch": true
        }
      }
      """);
    var configuration = createConfiguration(
      cwdConfig.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );
    configuration.onApplicationReady();
    assertThat(configuration.getWorkspaceSymbol().isSyncFuzzySearch()).isTrue();

    // when
    configuration.reset();

    // then — syncFuzzySearch вернулся к false
    assertThat(configuration.getWorkspaceSymbol().isSyncFuzzySearch()).isFalse();
  }

  @Test
  void onApplicationReady_blankOrMalformedConfig_usesDefaults() throws Exception {
    // given
    var emptyConfig = tempDir.resolve("empty-config.json");
    Files.writeString(emptyConfig, "");
    var configuration = createConfiguration(
      emptyConfig.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    // when / then
    assertThatCode(configuration::onApplicationReady).doesNotThrowAnyException();
    assertThat(configuration.getLanguage()).isEqualTo(Language.DEFAULT_LANGUAGE);

    var brokenConfig = tempDir.resolve("broken-config.json");
    Files.writeString(brokenConfig, "{ broken");
    var brokenConfiguration = createConfiguration(
      brokenConfig.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );

    assertThatCode(brokenConfiguration::onApplicationReady).doesNotThrowAnyException();
    assertThat(brokenConfiguration.getLanguage()).isEqualTo(Language.DEFAULT_LANGUAGE);
  }

  @Test
  void update_blankOrMalformedConfig_keepsPreviousConfiguration() throws Exception {
    // given
    var configFile = tempDir.resolve("config.json");
    Files.writeString(configFile, "{\"language\": \"en\"}");
    var configuration = createConfiguration(
      configFile.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );
    configuration.onApplicationReady();
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);

    // when / then: null/директория, пустой файл, UTF-8 BOM и битый JSON не сбрасывают и не роняют обновление
    assertThat(configuration.update(null)).isFalse();
    assertThat(configuration.update(tempDir.toFile())).isFalse();

    Files.writeString(configFile, "  \n ");
    assertThat(configuration.update(configFile.toFile())).isFalse();
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);

    var logger = (Logger) LoggerFactory.getLogger(GlobalLanguageServerConfiguration.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      Files.write(configFile, new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
      assertThat(configuration.update(configFile.toFile())).isFalse();
      assertThat(configuration.getLanguage()).isEqualTo(Language.EN);
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel() == Level.ERROR);
    } finally {
      logger.detachAppender(appender);
    }

    Files.writeString(configFile, "{ broken");
    assertThat(configuration.update(configFile.toFile())).isFalse();
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);

    // UTF-8 BOM + валидный JSON читается штатно
    Files.writeString(configFile, "\uFEFF{\"language\": \"ru\"}", StandardCharsets.UTF_8);
    assertThat(configuration.update(configFile.toFile())).isTrue();
    assertThat(configuration.getLanguage()).isEqualTo(Language.RU);
  }

  @Test
  void update_nullLiteralOrNullNestedOptions_doesNotThrow() throws Exception {
    // given
    var configFile = tempDir.resolve("config.json");
    Files.writeString(configFile, """
      {
        "language": "en",
        "capabilities": {
          "textDocumentSync": {
            "change": "Full"
          }
        },
        "workspaceSymbol": {
          "syncFuzzySearch": true
        }
      }
      """);
    var configuration = createConfiguration(
      configFile.toString(),
      tempDir.resolve("non-existent-global.json").toString()
    );
    configuration.onApplicationReady();
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);

    // when / then: литерал null сохраняет текущие настройки
    Files.writeString(configFile, "null");
    assertThat(configuration.update(configFile.toFile())).isFalse();
    assertThat(configuration.getLanguage()).isEqualTo(Language.EN);
    assertThat(configuration.getCapabilities().getTextDocumentSync().getChange())
      .isEqualTo(TextDocumentSyncKind.Full);
    assertThat(configuration.getWorkspaceSymbol().isSyncFuzzySearch()).isTrue();

    // when / then: null во вложенных секциях не бросает NPE и не портит вложенные опции
    Files.writeString(configFile, "{\"language\": \"ru\", \"capabilities\": null, \"workspaceSymbol\": null}");
    assertThat(configuration.update(configFile.toFile())).isTrue();
    assertThat(configuration.getLanguage()).isEqualTo(Language.RU);
    assertThat(configuration.getCapabilities().getTextDocumentSync().getChange())
      .isEqualTo(TextDocumentSyncKind.Full);
    assertThat(configuration.getWorkspaceSymbol().isSyncFuzzySearch()).isTrue();

    // when / then: null во вложенных полях capabilities пропускается и не нарушает non-null инварианты
    Files.writeString(configFile, "{\"capabilities\": {\"textDocumentSync\": null}}");
    assertThat(configuration.update(configFile.toFile())).isTrue();
    assertThat(configuration.getCapabilities().getTextDocumentSync()).isNotNull();
    assertThat(configuration.getCapabilities().getTextDocumentSync().getChange())
      .isEqualTo(TextDocumentSyncKind.Incremental);

    Files.writeString(configFile, "{\"capabilities\": {\"textDocumentSync\": {\"change\": null}}}");
    assertThat(configuration.update(configFile.toFile())).isTrue();
    assertThat(configuration.getCapabilities().getTextDocumentSync().getChange())
      .isEqualTo(TextDocumentSyncKind.Incremental);
  }

  private static GlobalLanguageServerConfiguration createConfiguration(
    String configurationFilePath,
    String globalConfigPath
  ) throws Exception {
    var config = new GlobalLanguageServerConfiguration();
    setField(config, "configurationFilePath", configurationFilePath);
    setField(config, "globalConfigPath", globalConfigPath);
    return config;
  }

  private static void setField(Object target, String fieldName, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }
}
