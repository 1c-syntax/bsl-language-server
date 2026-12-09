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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.types.MemberAccessCheckKind;
import com.github._1c_syntax.bsl.languageserver.types.MemberAccessChecker;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver;
import com.github._1c_syntax.bsl.languageserver.types.registry.GlobalScopeProvider;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.mdo.Form;
import com.github._1c_syntax.bsl.mdo.support.FormType;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.utils.Absolute;
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MemberAccessUnavailableDiagnosticTest
  extends AbstractDiagnosticTest<MemberAccessUnavailableDiagnostic> {

  @Autowired
  private CompilationContextResolver contextResolver;
  @Autowired
  private TypeService typeService;
  @Autowired
  private GlobalScopeProvider globalScopeProvider;
  @Autowired
  @Qualifier("memberAccessHelperExecutor")
  private ExecutorService helperExecutor;

  MemberAccessUnavailableDiagnosticTest() {
    super(MemberAccessUnavailableDiagnostic.class);
  }

  @Test
  void testFormModule() {
    List<Diagnostic> diagnostics = getDiagnostics(documentContextOf(getDocumentContext(), ModuleType.FormModule));

    assertThat(diagnostics).hasSize(30)
      .allSatisfy(diagnostic -> assertThat(diagnostic.getRelatedInformation()).isNull());
    assertThat(diagnostics, true)
      .hasMessageOnRange("Метод \"Клиентская\" недоступен в контексте вызывающего метода (Сервер)", 40, 4, 40, 14)
      .hasRange(46, 9, 46, 23)
      .hasRange(48, 14, 48, 28)
      .hasRange(52, 4, 52, 14)
      .hasRange(57, 4, 57, 14)
      .hasRange(58, 4, 58, 13)
      .hasRange(59, 4, 59, 16)
      .hasRange(66, 4, 66, 14)
      .hasRange(67, 4, 67, 13)
      .hasRange(71, 4, 71, 14)
      .hasRange(83, 4, 83, 14)
      .hasRange(86, 4, 86, 14)
      .hasRange(89, 4, 89, 14)
      .hasRange(93, 4, 93, 14)
      .hasRange(110, 4, 110, 14)
      .hasRange(129, 4, 129, 13)
      .hasRange(138, 4, 138, 14)
      .hasRange(149, 4, 149, 14)
      .hasRange(151, 4, 151, 14);
  }

  @Test
  void testCommandModule() {
    var documentContext = getDocumentContext("MemberAccessUnavailableDiagnosticCommand");
    List<Diagnostic> diagnostics = getDiagnostics(documentContextOf(documentContext, ModuleType.CommandModule));

    assertThat(diagnostics).hasSize(3);
    assertThat(diagnostics, true)
      .hasRange(13, 4, 13, 14)
      .hasRange(20, 4, 20, 14)
      .hasRange(26, 4, 26, 14);
  }

  @Test
  void testOtherModule() {
    List<Diagnostic> diagnostics = getDiagnostics(documentContextOf(getDocumentContext(), ModuleType.CommonModule));

    assertThat(diagnostics).isEmpty();
  }

  @Test
  void testOrdinaryFormModule() {
    final var PATH_TO_METADATA = "src/test/resources/metadata/designer";
    initServerContext(Absolute.path(PATH_TO_METADATA));
    var form = spy((Form) context.getConfiguration().getPlainChildren().stream()
      .filter(mdo -> mdo.getName().equalsIgnoreCase("ФормаЭлемента"))
      .findFirst()
      .get());

    var documentContext = documentContextOf(getDocumentContext(), ModuleType.FormModule);
    when(form.getFormType()).thenReturn(FormType.ORDINARY);
    when(documentContext.getMdObject()).thenReturn(Optional.of(form));

    List<Diagnostic> diagnostics = getDiagnostics(documentContext);

    assertThat(diagnostics).isEmpty();
  }

  @Test
  void parallelBranchPreservesOrderedAvailabilityFindings() {
    initServerContext(TestUtils.PATH_TO_METADATA);
    var text = getText()
      + "\n&НаСервере\nПроцедура МногоОбращенийДляПроверки()\n"
      + "  Клиентская();\n".repeat(8_200)
      + "КонецПроцедуры\n";
    var formPath = Absolute.path(TestUtils.PATH_TO_METADATA)
      .resolve("Catalogs/Справочник1/Forms/ФормаЭлемента/Ext/Form/Module.bsl");
    var document = TestUtils.getDocumentContext(formPath.toUri(), text, context);
    assertThat(document.getModuleType()).isEqualTo(ModuleType.FormModule);
    assertThat(context.getDocumentNoLock(document.getUri())).isSameAs(document);
    var observedHelper = mock(ExecutorService.class, delegatesTo(helperExecutor));
    var serial = new MemberAccessChecker(contextResolver, typeService, globalScopeProvider);
    var parallel = new MemberAccessChecker(contextResolver, typeService, globalScopeProvider,
      observedHelper, serverContextProvider);
    var modes = EnumSet.of(ExecutionContext.SERVER, ExecutionContext.THIN_CLIENT);
    var checks = Set.of(MemberAccessCheckKind.AVAILABILITY);

    var expected = serial.check(document, modes, checks);
    var actual = parallel.check(document, modes, checks);

    assertThat(expected.size()).isGreaterThanOrEqualTo(8_200);
    assertThat(actual).containsExactlyElementsOf(expected);
    verify(observedHelper).submit(org.mockito.ArgumentMatchers.<Callable<List<MemberAccessChecker.Problem>>>any());
  }

  private static DocumentContext documentContextOf(DocumentContext documentContext, ModuleType moduleType) {
    var spied = spy(documentContext);
    when(spied.getModuleType()).thenReturn(moduleType);
    return spied;
  }
}
