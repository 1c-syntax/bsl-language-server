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
package com.github._1c_syntax.bsl.languageserver.diagnostics.infrastructure;

import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.diagnostics.BSLDiagnostic;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.Map;

@Slf4j
@Component
public class DiagnosticBeanPostProcessor implements BeanPostProcessor {

  private final LanguageServerConfiguration configuration;
  private final DiagnosticInfos diagnosticInfos;

  @Lazy
  public DiagnosticBeanPostProcessor(
    LanguageServerConfiguration configuration,
    DiagnosticInfos diagnosticInfos
  ) {
    this.configuration = configuration;
    this.diagnosticInfos = diagnosticInfos;
  }

  @Override
  public Object postProcessBeforeInitialization(Object bean, String beanName) {
    if (!BSLDiagnostic.class.isAssignableFrom(bean.getClass())) {
      return bean;
    }

    var diagnostic = (BSLDiagnostic) bean;

    var info = diagnosticInfos.getByClass().get(diagnostic.getClass());
    diagnostic.setInfo(info);

    return diagnostic;
  }

  @Override
  public Object postProcessAfterInitialization(Object bean, String beanName) {

    if (!BSLDiagnostic.class.isAssignableFrom(bean.getClass())) {
      return bean;
    }

    BSLDiagnostic diagnostic = (BSLDiagnostic) bean;

    Either<Boolean, Map<String, Object>> diagnosticConfiguration =
      configuration.getDiagnosticsOptions().getParameters().get(diagnostic.getInfo().getCode().getStringValue());

    if (diagnosticConfiguration != null && diagnosticConfiguration.isRight()) {
      try {
        diagnostic.configure(diagnosticConfiguration.getRight());
      } catch (RuntimeException e) {
        LOGGER.warn(
          "Failed to configure diagnostic '{}', reverting to default parameters",
          diagnostic.getInfo().getCode().getStringValue(),
          e
        );
        resetToDefaultConfiguration(diagnostic);
      }
    }

    return diagnostic;
  }

  private static void resetToDefaultConfiguration(BSLDiagnostic diagnostic) {
    try {
      diagnostic.configure(diagnostic.getInfo().getDefaultConfiguration());
    } catch (RuntimeException e) {
      LOGGER.debug(
        "Failed to reset diagnostic '{}' to default parameters",
        diagnostic.getInfo().getCode().getStringValue(),
        e
      );
    }
  }

}
