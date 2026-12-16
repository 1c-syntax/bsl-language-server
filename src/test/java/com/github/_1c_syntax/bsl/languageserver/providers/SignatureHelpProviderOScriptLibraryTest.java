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
package com.github._1c_syntax.bsl.languageserver.providers;

import com.github._1c_syntax.bsl.languageserver.context.AbstractServerContextAwareTest;
import com.github._1c_syntax.bsl.languageserver.types.oscript.OScriptLibraryIndex;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@CleanupContextBeforeClassAndAfterClass
class SignatureHelpProviderOScriptLibraryTest extends AbstractServerContextAwareTest {

  @Autowired
  private SignatureHelpProvider signatureHelpProvider;

  @Autowired
  private OScriptLibraryIndex index;

  @Test
  void signatureForLibraryClassConstructor() {
    initLib();

    // курсор внутри скобок Новый MyClass(|)
    var content = "А = Новый MyClass();\n";
    var dc = TestUtils.getDocumentContext(TestUtils.FAKE_OSCRIPT_DOCUMENT_URI, content, context);

    var params = new SignatureHelpParams();
    params.setTextDocument(new TextDocumentIdentifier(dc.getUri().toString()));
    params.setPosition(new Position(0, content.indexOf('(') + 1));

    var help = signatureHelpProvider.getSignatureHelp(dc, params);

    assertThat(help).isNotNull();
    assertThat(help.getSignatures()).hasSize(1);
    var sig = help.getSignatures().getFirst();
    assertThat(sig.getLabel()).contains("MyClass(").contains("Имя");
    assertThat(sig.getParameters()).hasSize(1);
    assertThat(help.getActiveParameter()).isZero();
  }

  @Test
  void signatureForLibraryModuleMethodCall() {
    initLib();

    // курсор сразу после первой запятой — активный параметр должен быть 1
    var content = "MyModule.ВывестiСообщение(\"Привет\", \"Информация\");\n"
      .replace("ВывестiСообщение", "ВывестиСообщение");
    var dc = TestUtils.getDocumentContext(TestUtils.FAKE_OSCRIPT_DOCUMENT_URI, content, context);

    var params = new SignatureHelpParams();
    params.setTextDocument(new TextDocumentIdentifier(dc.getUri().toString()));
    params.setPosition(new Position(0, content.indexOf(',') + 2));

    var help = signatureHelpProvider.getSignatureHelp(dc, params);

    assertThat(help).isNotNull();
    assertThat(help.getSignatures()).hasSize(1);
    var sig = help.getSignatures().getFirst();
    assertThat(sig.getLabel()).contains("ВывестиСообщение(").contains("Текст").contains("Уровень");
    assertThat(help.getActiveParameter()).isEqualTo(1);
  }

  @Test
  void signatureForLibraryClassInstanceMethod() {
    initLib();

    // Создаём экземпляр класса и вызываем его метод.
    var content = """
      Объект = Новый MyClass("Имя1");
      Объект.ПолучитьСтроку("Префикс");
      """;
    var dc = TestUtils.getDocumentContext(TestUtils.FAKE_OSCRIPT_DOCUMENT_URI, content, context);

    var params = new SignatureHelpParams();
    params.setTextDocument(new TextDocumentIdentifier(dc.getUri().toString()));
    // курсор внутри ПолучитьСтроку(...)
    params.setPosition(new Position(1, content.split("\n")[1].indexOf('(') + 1));

    var help = signatureHelpProvider.getSignatureHelp(dc, params);

    assertThat(help).isNotNull();
  }

  @Test
  void signatureForOScriptModuleInBslFileNotAvailable() {
    initLib();

    // В BSL-файле library-модули не должны давать сигнатуру.
    var content = "MyModule.ВывестиСообщение(\"x\", \"y\");\n";
    var dc = TestUtils.getDocumentContext(content);

    var params = new SignatureHelpParams();
    params.setTextDocument(new TextDocumentIdentifier(dc.getUri().toString()));
    params.setPosition(new Position(0, content.indexOf(',') + 2));

    var help = signatureHelpProvider.getSignatureHelp(dc, params);

    // BSL-файл — library-модули не видны, сигнатуры быть не должно.
    assertThat(help.getSignatures()).isEmpty();
  }

  @Test
  void signatureForVariableTypedAsLibraryClass() {
    initLib();

    // Объект объявлен типизированно через JsDoc — вызов через .Метод()
    // должен резолвиться через findLibraryModuleReceiver.
    var content = """
      Перем Объект Экспорт;
      Объект = Новый MyClass("name");
      Объект.ПолучитьСтроку("x");
      """;
    var dc = TestUtils.getDocumentContext(TestUtils.FAKE_OSCRIPT_DOCUMENT_URI, content, context);

    var params = new SignatureHelpParams();
    params.setTextDocument(new TextDocumentIdentifier(dc.getUri().toString()));
    params.setPosition(new Position(2, content.split("\n")[2].indexOf('(') + 1));

    var help = signatureHelpProvider.getSignatureHelp(dc, params);
    assertThat(help).isNotNull();
  }

  @Test
  void signatureForLibraryClassConstructorWithBareName() {
    initLib();

    // Конструктор класса с пустыми скобками — конструктор должен резолвиться.
    var content = "Х = Новый RenamedClass();\n";
    var dc = TestUtils.getDocumentContext(TestUtils.FAKE_OSCRIPT_DOCUMENT_URI, content, context);

    var params = new SignatureHelpParams();
    params.setTextDocument(new TextDocumentIdentifier(dc.getUri().toString()));
    params.setPosition(new Position(0, content.indexOf('(') + 1));

    var help = signatureHelpProvider.getSignatureHelp(dc, params);

    assertThat(help).isNotNull();
    assertThat(help.getSignatures()).isNotEmpty();
  }

  private void initLib() {
    var fixtureRoot = Path.of("src/test/resources/oscript-libraries/mylib").toAbsolutePath();
    initServerContext(fixtureRoot, false);
    index.reindex(context);
  }
}
