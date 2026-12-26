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

import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.mdo.Form;
import com.github._1c_syntax.bsl.mdo.storage.FormData;
import com.github._1c_syntax.bsl.mdo.storage.form.FormEventHandler;
import com.github._1c_syntax.bsl.mdo.support.FormType;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.utils.Absolute;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class ServerCallsOnFormOpeningDiagnosticTest extends AbstractDiagnosticTest<ServerCallsOnFormOpeningDiagnostic> {

  private static final Path CONFIGURATION = Path.of("src/test/resources/metadata/serverCallsOnFormOpening");

  @ParameterizedTest
  @EnumSource(Language.class)
  void reportsDirectCallsInBoundHandlers(Language language) {
    var document = reportForm();
    configuration.setLanguage(language);
    diagnosticInstance.getInfo().refresh();

    var diagnostics = getDiagnostics(document);
    assertThat(diagnostics).hasSize(6);
    var open = language == Language.RU
      ? "Вызов из обработчика события «ПриОткрытии» может добавить обращение к серверу."
      : "This call in the “OnOpen” event handler can add a server round trip.";
    var reopen = language == Language.RU
      ? "Вызов из обработчика события «ПриПовторномОткрытии» может добавить обращение к серверу."
      : "This call in the “OnReopen” event handler can add a server round trip.";
    assertThat(diagnostics, true)
      .hasMessageOnRange(open, 2, 4, 2, 18)
      .hasMessageOnRange(open, 3, 13, 3, 28)
      .hasMessageOnRange(open, 3, 40, 3, 46)
      .hasMessageOnRange(open, 11, 4, 11, 18)
      .hasMessageOnRange(open, 13, 15, 13, 20)
      .hasMessageOnRange(reopen, 18, 4, 18, 21);
  }

  @Test
  void reportsDirectCallsThroughThisObject() {
    var document = reportForm();
    var content = document.getContent()
      .replace("Procedure PopulateServer()", "Procedure PopulateServer() Export")
      .replace("Function ReadServerValue(Value)", "Function ReadServerValue(Value) Export")
      .replace("    RpcService.Fetch();", """
            RpcService.Fetch();
            ЭтотОбъект.PopulateServer();
            Result = ThisObject.ReadServerValue(1);
            ЭтотОбъект.Other.PopulateServer();
            Other.PopulateServer();
            ThisObject.ForwardClient();
            ЭтотОбъект.ЗагрузитьБезФормы();
        """);
    context.rebuildDocument(document, content, 1);

    var diagnostics = getDiagnostics(document);
    assertThat(diagnostics).hasSize(8);
    assertThat(diagnostics, true)
      .hasRange(14, 15, 29)
      .hasRange(15, 24, 39);
  }

  @Test
  void ignoresServerSideHandlerEvenWithAnOpeningBinding() {
    var document = reportForm();
    var content = document.getContent().replace("&НаКлиенте\nПроцедура ОбновитьПанель",
      "&НаСервере\nПроцедура ОбновитьПанель");
    assertThat(content).isNotEqualTo(document.getContent());
    context.rebuildDocument(document, content, 1);

    assertThat(getDiagnostics(document)).hasSize(5);
  }

  @Test
  void ignoresOrdinaryForm() {
    var document = spy(reportForm());
    var ordinaryForm = mock(Form.class);
    when(ordinaryForm.getFormType()).thenReturn(FormType.ORDINARY);
    doReturn(Optional.of(ordinaryForm)).when(document).getMdObject();

    assertThat(getDiagnostics(document)).isEmpty();
  }

  @Test
  void ignoresMissingMetadata() {
    var document = spy(reportForm());
    doReturn(Optional.empty()).when(document).getMdObject();

    assertThat(getDiagnostics(document)).isEmpty();
  }

  @Test
  void ignoresAmbiguousOpeningBinding() {
    var document = spy(reportForm());
    var form = (Form) document.getMdObject().orElseThrow();
    var bindings = new ArrayList<>(form.getData().getEventHandlers());
    bindings.add(new FormEventHandler("OnOpen", "ПриОткрытии"));
    var ambiguousData = mock(FormData.class);
    when(ambiguousData.getEventHandlers()).thenReturn(bindings);
    var ambiguousForm = mock(Form.class);
    when(ambiguousForm.getFormType()).thenReturn(FormType.MANAGED);
    when(ambiguousForm.getData()).thenReturn(ambiguousData);
    doReturn(Optional.of(ambiguousForm)).when(document).getMdObject();

    var diagnostics = getDiagnostics(document);
    assertThat(diagnostics).hasSize(1);
    assertThat(diagnostics, true).hasRange(18, 4, 21);
  }

  private DocumentContext reportForm() {
    var root = Absolute.path(CONFIGURATION.toString());
    initServerContext(root);
    var document = context.getDocument("Report.Sample.Form.Main", ModuleType.FormModule).orElseThrow();
    context.rebuildDocument(document);
    return document;
  }
}
