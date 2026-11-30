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
package com.github._1c_syntax.bsl.languageserver.diagnostics;

import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.apache.commons.io.FileUtils;
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

@CleanupContextBeforeClassAndAfterClass
class TransferringParametersBetweenClientAndServerDiagnosticTest extends AbstractDiagnosticTest<TransferringParametersBetweenClientAndServerDiagnostic> {
  private static final Path METADATA = Path.of("src/test/resources/metadata/commonModuleCalls");
  private static final String SERVER_CALL_MODULE = "СерверныйМодульВызовСервера";
  private static final String EXPORTED_PROCEDURE = """
    Procedure PublicEntry(Input, Val Copy, Result) Export
        Result = Input;
    EndProcedure
    """;

  TransferringParametersBetweenClientAndServerDiagnosticTest() {
    super(TransferringParametersBetweenClientAndServerDiagnostic.class);
  }

  @Test
  void test() {

    List<Diagnostic> diagnostics = getDiagnostics();

    assertThat(diagnostics, true)
      .hasMessageOnRange(getMessage("Парам1", "Сервер1"), 6, 18, 24)
      .hasSize(1);
  }

  @Test
  void testWithCachedValues() {
    var code = """
      &НаКлиенте
      Перем КэшированныеЗначения;
      
      &НаКлиенте
      Процедура Клиент1()
          Сервер1(2);
      КонецПроцедуры
      
      &НаСервере
      Процедура Сервер1(КэшированныеЗначения) // не ошибка - есть переменная &НаКлиенте
          Метод(КэшированныеЗначения);
      КонецПроцедуры
      
      &НаКлиенте
      Процедура Клиент2()
          Сервер2(2);
      КонецПроцедуры
      
      &НаСервере
      Процедура Сервер2(ДругойПарам) // ошибка - нет переменной с таким именем
          Метод(ДругойПарам);
      КонецПроцедуры
      
      &НаСервере
      Процедура Метод(Парам)
      КонецПроцедуры
      """;

    var documentContext = TestUtils.getDocumentContext(code);

    Map<String, Object> configuration = diagnosticInstance.getInfo().getDefaultConfiguration();
    configuration.put("cachedValueNames", "КэшированныеЗначения");
    diagnosticInstance.configure(configuration);

    var diagnostics = getDiagnostics(documentContext);

    assertThat(diagnostics, true)
      .hasMessageOnRange(getMessage("ДругойПарам", "Сервер2"), 19, 18, 29)
      .hasSize(1);
  }

  @Test
  void testWithCachedValuesButNoVariable() {
    var code = """
      &НаКлиенте
      Процедура Клиент1()
          Сервер1(2);
      КонецПроцедуры
      
      &НаСервере
      Процедура Сервер1(КэшированныеЗначения) // ошибка - нет переменной &НаКлиенте
          Метод(КэшированныеЗначения);
      КонецПроцедуры
      
      &НаСервере
      Процедура Метод(Парам)
      КонецПроцедуры
      """;

    var documentContext = TestUtils.getDocumentContext(code);

    Map<String, Object> configuration = diagnosticInstance.getInfo().getDefaultConfiguration();
    configuration.put("cachedValueNames", "КэшированныеЗначения");
    diagnosticInstance.configure(configuration);

    var diagnostics = getDiagnostics(documentContext);

    assertThat(diagnostics, true)
      .hasMessageOnRange(getMessage("КэшированныеЗначения", "Сервер1"), 6, 18, 38)
      .hasSize(1);
  }

  @Test
  void testWithCachedValuesButNotClientVariable() {
    var code = """
      &НаСервере
      Перем КэшированныеЗначения;
      
      &НаКлиенте
      Процедура Клиент1()
          Сервер1(2);
      КонецПроцедуры
      
      &НаСервере
      Процедура Сервер1(КэшированныеЗначения) // ошибка - переменная не &НаКлиенте
          Метод(КэшированныеЗначения);
      КонецПроцедуры
      
      &НаСервере
      Процедура Метод(Парам)
      КонецПроцедуры
      """;

    var documentContext = TestUtils.getDocumentContext(code);

    Map<String, Object> configuration = diagnosticInstance.getInfo().getDefaultConfiguration();
    configuration.put("cachedValueNames", "КэшированныеЗначения");
    diagnosticInstance.configure(configuration);

    var diagnostics = getDiagnostics(documentContext);

    assertThat(diagnostics, true)
      .hasMessageOnRange(getMessage("КэшированныеЗначения", "Сервер1"), 9, 18, 38)
      .hasSize(1);
  }

  @Test
  void checksServerCallExportsEvenWithoutClientCalls() {
    var code = EXPORTED_PROCEDURE + """
      #If Server Then
      Function PublicQuery(Key) Export
          Return Key;
      EndFunction
      #EndIf

      Procedure PrivateEntry(Input)
      EndProcedure

      #If Client Then
      Procedure InClientBranch(Input) Export
      EndProcedure
      #EndIf

      #If ThickClientOrdinaryApplication Then
      Procedure InOrdinaryBranch(Input) Export
      EndProcedure
      #EndIf

      #If ExternalConnection Then
      Procedure InConnectionBranch(Input) Export
      EndProcedure
      #EndIf

      &AtClient
      Procedure WithClientDirective(Input) Export
      EndProcedure
      """;

    initServerContext(METADATA, false);
    var workspaceSettings = diagnosticInstance.getInfo().getDefaultConfiguration();
    workspaceSettings.put("cachedValueNames", "Input");
    diagnosticInstance.configure(workspaceSettings);
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(
      METADATA.resolve(commonModulePath(SERVER_CALL_MODULE)).toUri(), code, context));

    assertThat(diagnostics, true)
      .hasMessageOnRange(serverCallMessage("Input", "PublicEntry"), 0, 22, 27)
      .hasMessageOnRange(serverCallMessage("Key", "PublicQuery"), 4, 21, 24)
      .hasSize(2);
    assertThat(diagnostics).allSatisfy(diagnostic -> assertThat(diagnostic.getRelatedInformation()).isNull());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "CommonModules/СерверныйМодуль/Ext/Module.bsl",
    "CommonModules/КлиентскийМодуль/Ext/Module.bsl",
    "CommonForms/Тест/Ext/Form/Module.bsl"
  })
  void ignoresExportsWithoutServerCall(String modulePath) {
    initServerContext(METADATA, false);
    var document = TestUtils.getDocumentContext(METADATA.resolve(modulePath).toUri(), EXPORTED_PROCEDURE, context);

    assertThat(getDiagnostics(document)).isEmpty();
  }

  @Test
  void checksAssignmentOnlyWithinServerCallDeclaration() {
    var code = """
      #If Server Then
      Procedure PublicEntry(Input) Export
          Message(Input);
      EndProcedure
      #Else
      Procedure PublicEntry(Input) Export
          Input = 1;
      EndProcedure
      #EndIf
      """;
    initServerContext(METADATA, false);
    var document = TestUtils.getDocumentContext(
      METADATA.resolve(commonModulePath(SERVER_CALL_MODULE)).toUri(), code, context);

    assertThat(getDiagnostics(document), true)
      .hasMessageOnRange(serverCallMessage("Input", "PublicEntry"), 1, 22, 27)
      .hasSize(1);
  }

  @Test
  void checksAssignmentOnlyInServerCallContexts() {
    var code = """
      Procedure PublicEntry(Unchanged, Assigned) Export
      #If ExternalConnection Then
          Unchanged = 1;
      #EndIf
      #If Server Then
          Assigned = 1;
      #EndIf
      EndProcedure
      """;
    initServerContext(METADATA, false);
    var document = TestUtils.getDocumentContext(
      METADATA.resolve(commonModulePath(SERVER_CALL_MODULE)).toUri(), code, context);

    assertThat(getDiagnostics(document), true)
      .hasMessageOnRange(serverCallMessage("Unchanged", "PublicEntry"), 0, 22, 31)
      .hasSize(1);
  }

  @ParameterizedTest
  @CsvSource({
    "OrdinaryApplication, Server, true",
    "ManagedApplication, Server, false",
    "ManagedApplication, Global, true",
    "ManagedApplication, ClientManagedApplication, true"
  })
  void ignoresExportsOutsideManagedServerCall(String runMode, String flag, boolean enabled,
                                              @TempDir Path root) throws IOException {
    FileUtils.copyDirectory(METADATA.toFile(), root.toFile());
    var configurationFile = root.resolve("Configuration.xml");
    Files.writeString(configurationFile, Files.readString(configurationFile).replace(
      "<DefaultRunMode>ManagedApplication</DefaultRunMode>", "<DefaultRunMode>" + runMode + "</DefaultRunMode>"));
    var moduleMetadata = root.resolve("CommonModules").resolve(SERVER_CALL_MODULE + ".xml");
    Files.writeString(moduleMetadata, Files.readString(moduleMetadata).replace(
      "<" + flag + ">" + !enabled + "</" + flag + ">", "<" + flag + ">" + enabled + "</" + flag + ">"));
    initServerContext(root, false);
    var document = TestUtils.getDocumentContext(root.resolve(commonModulePath(SERVER_CALL_MODULE)).toUri(),
      EXPORTED_PROCEDURE, context);

    assertThat(getDiagnostics(document)).isEmpty();
  }

  private static Path commonModulePath(String name) {
    return Path.of("CommonModules", name, "Ext", "Module.bsl");
  }

  private static String serverCallMessage(String paramName, String methodName) {
    return ("Установите модификатор \"Знач\" для параметра %s экспортного метода %s"
      + " общего модуля с признаком \"Вызов сервера\"").formatted(paramName, methodName);
  }

  private String getMessage(String paramName, String methodName) {
    return "Установите модификатор \"Знач\" для параметра %s метода %s".formatted(
      paramName, methodName);
  }


}
