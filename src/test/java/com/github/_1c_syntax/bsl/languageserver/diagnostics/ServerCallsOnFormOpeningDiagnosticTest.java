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
 * License along with BSL Language Server.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.github._1c_syntax.bsl.languageserver.diagnostics;

import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.mdo.Form;
import com.github._1c_syntax.bsl.mdo.storage.FormData;
import com.github._1c_syntax.bsl.mdo.storage.form.FormEventHandler;
import com.github._1c_syntax.bsl.mdo.support.FormType;
import com.github._1c_syntax.utils.Absolute;
import org.eclipse.lsp4j.Diagnostic;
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
  private static final String FORM_MODULE = "Reports/Sample/Forms/Main/Ext/Form/Module.bsl";

  @ParameterizedTest
  @EnumSource(Language.class)
  void reportsDirectCallsInBoundHandlers(Language language) {
    var document = reportForm();
    configuration.setLanguage(language);
    diagnosticInstance.getInfo().refresh();

    var diagnostics = getDiagnostics(document);
    assertThat(diagnostics).hasSize(5);
    assertThat(diagnostics, true)
      .hasRange(2, 4, 18)
      .hasRange(3, 13, 28)
      .hasRange(3, 40, 46)
      .hasRange(11, 4, 18)
      .hasRange(17, 4, 21);

    var open = language == Language.RU
      ? "В обработчике события «ПриОткрытии» выполняется дополнительное обращение к серверу."
      : "The “OnOpen” event handler makes an additional server call.";
    var reopen = language == Language.RU
      ? "В обработчике события «ПриПовторномОткрытии» выполняется дополнительное обращение к серверу."
      : "The “OnReopen” event handler makes an additional server call.";
    assertThat(diagnostics).extracting(Diagnostic::getMessage).containsExactlyInAnyOrder(open, open, open, open, reopen);
  }

  @Test
  void ignoresServerSideHandlerEvenWithAnOpeningBinding() {
    var document = reportForm();
    var content = document.getContent().replace("&НаКлиенте\nПроцедура ОбновитьПанель",
      "&НаСервере\nПроцедура ОбновитьПанель");
    assertThat(content).isNotEqualTo(document.getContent());
    context.rebuildDocument(document, content, 1);

    assertThat(getDiagnostics(document)).hasSize(4);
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
    assertThat(diagnostics, true).hasRange(17, 4, 21);
  }

  private DocumentContext reportForm() {
    var root = Absolute.path(CONFIGURATION.toString());
    initServerContext(root);
    return context.getDocument(Absolute.uri(root.resolve(FORM_MODULE).toUri())).orElseThrow();
  }
}
