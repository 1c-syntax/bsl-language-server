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

import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;
import static org.mockito.Mockito.when;

@CleanupContextBeforeClassAndAfterEachTestMethod
class CommonModuleInvalidTypeDiagnosticTest extends AbstractCommonModuleDiagnosticTest<CommonModuleInvalidTypeDiagnostic> {
  CommonModuleInvalidTypeDiagnosticTest() {
    super(CommonModuleInvalidTypeDiagnostic.class);
  }

  @Test
  void testUnknown() {

    initCommonModule();

    // given
    when(module.getName()).thenReturn("СОшибкой");
    when(module.isServer()).thenReturn(Boolean.TRUE);
    when(module.isServerCall()).thenReturn(Boolean.TRUE);
    when(module.isExternalConnection()).thenReturn(Boolean.FALSE);
    when(module.isClientOrdinaryApplication()).thenReturn(Boolean.FALSE);
    when(module.isClientManagedApplication()).thenReturn(Boolean.TRUE);
    when(documentContext.getMdObject()).thenReturn(Optional.of(module));

    // when
    List<Diagnostic> diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    //then
    assertThat(diagnostics).hasSize(1);
    assertThat(diagnostics, true)
      .hasRange(1, 0, 13);

  }

  @Test
  void testClientServer() {

    initCommonModule();

    // given
    when(module.getName()).thenReturn("ПростоКлиентСервер");
    when(module.isServer()).thenReturn(Boolean.TRUE);
    when(module.isServerCall()).thenReturn(Boolean.FALSE);
    when(module.isExternalConnection()).thenReturn(Boolean.TRUE);
    when(module.isClientOrdinaryApplication()).thenReturn(Boolean.TRUE);
    when(module.isClientManagedApplication()).thenReturn(Boolean.TRUE);
    when(documentContext.getMdObject()).thenReturn(Optional.of(module));

    // when
    List<Diagnostic> diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    //then
    assertThat(diagnostics).isEmpty();
  }

  @Test
  void testServerCall() {

    initCommonModule();

    // given
    when(module.getName()).thenReturn("ПростоВызовСервера");
    when(module.isServer()).thenReturn(Boolean.TRUE);
    when(module.isServerCall()).thenReturn(Boolean.TRUE);
    when(module.isExternalConnection()).thenReturn(Boolean.FALSE);
    when(module.isClientOrdinaryApplication()).thenReturn(Boolean.FALSE);
    when(module.isClientManagedApplication()).thenReturn(Boolean.FALSE);
    when(documentContext.getMdObject()).thenReturn(Optional.of(module));

    // when
    List<Diagnostic> diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    //then
    assertThat(diagnostics).isEmpty();

  }

  @Test
  void testServer() {

    initCommonModule();

    // given
    when(module.getName()).thenReturn("ПростоСервер");
    when(module.isServer()).thenReturn(Boolean.TRUE);
    when(module.isServerCall()).thenReturn(Boolean.FALSE);
    when(module.isExternalConnection()).thenReturn(Boolean.TRUE);
    when(module.isClientOrdinaryApplication()).thenReturn(Boolean.TRUE);
    when(module.isClientManagedApplication()).thenReturn(Boolean.FALSE);
    when(documentContext.getMdObject()).thenReturn(Optional.of(module));

    // when
    List<Diagnostic> diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    //then
    assertThat(diagnostics).isEmpty();

  }

  @Test
  void testClient() {

    initCommonModule();

    // given
    when(module.getName()).thenReturn("ПростоКлиент");
    when(module.isServer()).thenReturn(Boolean.FALSE);
    when(module.isServerCall()).thenReturn(Boolean.FALSE);
    when(module.isExternalConnection()).thenReturn(Boolean.FALSE);
    when(module.isClientManagedApplication()).thenReturn(Boolean.TRUE);
    when(module.isClientOrdinaryApplication()).thenReturn(Boolean.TRUE);
    when(documentContext.getMdObject()).thenReturn(Optional.of(module));

    // when
    List<Diagnostic> diagnostics = diagnosticInstance.getDiagnostics(documentContext);

    //then
    assertThat(diagnostics).isEmpty();

  }
}

