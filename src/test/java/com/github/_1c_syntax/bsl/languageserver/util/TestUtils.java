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
package com.github._1c_syntax.bsl.languageserver.util;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.utils.Absolute;
import lombok.SneakyThrows;
import org.apache.commons.io.FileUtils;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

public class TestUtils {

  public static final URI FAKE_DOCUMENT_URI = Absolute.path("src/test/resources/empty-workspace/fake-uri.bsl").toUri();
  public static final URI FAKE_OSCRIPT_DOCUMENT_URI = Absolute.path("src/test/resources/empty-workspace/fake-uri.os").toUri();
  public static final String PATH_TO_METADATA = "src/test/resources/metadata/designer";
  private static final String TEST_WORKSPACE_NAME = "test-metadata-workspace";

  /**
   * Получить ServerContext, зарегистрированный в ServerContextProvider.
   * Регистрирует workspace для PATH_TO_METADATA если ещё не зарегистрирован.
   *
   * @return ServerContext, связанный с тестовым workspace
   */
  private static ServerContext getServerContext() {
    var provider = TestApplicationContext.getBean(ServerContextProvider.class);
    var metadataPath = Absolute.path(PATH_TO_METADATA);

    // Check if workspace already registered
    var existingContext = provider.getServerContext(metadataPath.toUri());
    if (existingContext.isPresent()) {
      return existingContext.get();
    }

    // Register new workspace
    var workspaceFolder = new WorkspaceFolder(metadataPath.toUri().toString(), TEST_WORKSPACE_NAME);
    var context = provider.addWorkspace(workspaceFolder);
    context.awaitPreparation();
    context.setConfigurationRoot(metadataPath);
    return context;
  }

  /**
   * Получить ServerContext, зарегистрированный в ServerContextProvider.
   * Регистрирует workspace для PATH_TO_METADATA если ещё не зарегистрирован.
   *
   * @return ServerContext, связанный с тестовым workspace
   */
  public static ServerContext getRegisteredServerContext() {
    return getServerContext();
  }

  /**
   * Получить ServerContext для файла.
   * <p>
   * Логика:
   * - 0 контекстов в провайдере → создаёт новый для родительской директории файла
   * - 1 контекст → возвращает его (файл будет добавлен туда)
   * - >1 контекстов → выбрасывает исключение (тест должен явно указать контекст)
   */
  private static ServerContext getServerContextForFile(Path filePath) {
    var provider = TestApplicationContext.getBean(ServerContextProvider.class);
    var allContexts = provider.getAllContexts();

    if (allContexts.isEmpty()) {
      // No contexts registered - create new one for parent directory
      var absolutePath = Absolute.path(filePath);
      var parentDir = absolutePath.getParent();
      if (parentDir == null) {
        parentDir = absolutePath;
      }
      var workspaceFolder = new WorkspaceFolder(parentDir.toUri().toString(), "test-" + parentDir.getFileName());
      var context = provider.addWorkspace(workspaceFolder);
      context.awaitPreparation();
      return context;
    } else if (allContexts.size() == 1) {
      // Single context - use it
      return allContexts.values().iterator().next();
    } else {
      // Multiple contexts - test must explicitly specify which one to use
      throw new IllegalStateException(
        "Multiple ServerContexts registered. Use getDocumentContextFromFile(path, serverContext) to specify target context."
      );
    }
  }

  /**
   * Загрузить файл и добавить его в ServerContext.
   * <p>
   * Если контекстов нет — создаёт новый для родительской директории файла.
   * Если один контекст — добавляет туда.
   * Если больше одного — выбрасывает исключение (тест должен явно указать контекст).
   */
  @SneakyThrows
  public static DocumentContext getDocumentContextFromFile(String filePath) {
    String fileContent = FileUtils.readFileToString(
      new File(filePath),
      StandardCharsets.UTF_8
    );

    var path = Path.of(filePath);
    var context = getServerContextForFile(path);
    return getDocumentContext(path.toUri(), fileContent, context);
  }

  /**
   * Загрузить файл и добавить его в указанный ServerContext.
   */
  @SneakyThrows
  public static DocumentContext getDocumentContextFromFile(String filePath, ServerContext serverContext) {
    String fileContent = FileUtils.readFileToString(
      new File(filePath),
      StandardCharsets.UTF_8
    );

    var path = Path.of(filePath);
    return getDocumentContext(path.toUri(), fileContent, serverContext);
  }

  public static DocumentContext getDocumentContext(URI uri, String fileContent) {
    return getDocumentContext(uri, fileContent, getServerContextForUri(uri));
  }

  /**
   * Получить или создать ServerContext для URI.
   */
  private static ServerContext getServerContextForUri(URI uri) {
    var provider = TestApplicationContext.getBean(ServerContextProvider.class);

    // Check if workspace already registered for this URI
    var existingContext = provider.getServerContext(uri);
    if (existingContext.isPresent()) {
      return existingContext.get();
    }

    // For file URIs, register workspace for parent directory
    if ("file".equalsIgnoreCase(uri.getScheme())) {
      var path = Path.of(uri);
      return getServerContextForFile(path);
    }

    // For non-file URIs (like fake URIs), use default metadata workspace
    return getServerContext();
  }

  public static DocumentContext getDocumentContext(String fileContent) {
    return getDocumentContext(FAKE_DOCUMENT_URI, fileContent);
  }

  public static DocumentContext getDocumentContext(String fileContent, @Nullable ServerContext context) {
    ServerContext passedContext = context;
    if (passedContext == null) {
      passedContext = getServerContext();
    }

    return getDocumentContext(FAKE_DOCUMENT_URI, fileContent, passedContext);
  }

  public static DocumentContext getDocumentContext(URI uri, String fileContent, ServerContext context) {
    var normalizedUri = Absolute.uri(uri);
    var documentContext = context.addDocument(normalizedUri);
    context.rebuildDocument(documentContext, fileContent, 0);
    return documentContext;
  }

  public static TextDocumentIdentifier getTextDocumentIdentifier(URI uri) {
    return new TextDocumentIdentifier(uri.toString());
  }

  /**
   * Полные имена типов набора в его порядке — удобная форма для сравнения в проверках.
   *
   * @param types набор типов
   * @return {@link TypeRef#qualifiedName()} каждого типа набора
   */
  public static List<String> qualifiedNames(TypeSet types) {
    return types.refs().stream().map(TypeRef::qualifiedName).toList();
  }

  /**
   * Позиция символа, отстоящего на {@code offsetInMarker} от начала первого вхождения
   * {@code marker} в текст документа.
   *
   * @param documentContext документ
   * @param marker          фрагмент текста, который должен встречаться в документе
   * @param offsetInMarker  смещение от начала фрагмента, в символах
   * @return позиция в документе
   * @throws AssertionError если фрагмента в документе нет
   */
  public static Position positionOf(DocumentContext documentContext, String marker, int offsetInMarker) {
    return positionOf(documentContext.getContent(), marker, offsetInMarker);
  }

  /**
   * Позиция символа, отстоящего на {@code offsetInMarker} от начала первого вхождения
   * {@code marker} в {@code content}.
   *
   * @param content        текст
   * @param marker         фрагмент текста, который должен встречаться в {@code content}
   * @param offsetInMarker смещение от начала фрагмента, в символах
   * @return позиция в тексте
   * @throws AssertionError если фрагмента в тексте нет
   */
  public static Position positionOf(String content, String marker, int offsetInMarker) {
    var markerStart = content.indexOf(marker);
    if (markerStart < 0) {
      throw new AssertionError("Фрагмент не найден в тексте: " + marker);
    }
    return positionAt(content, markerStart + offsetInMarker);
  }

  /**
   * Позиция символа с абсолютным смещением {@code offset} в {@code content}.
   *
   * @param content текст
   * @param offset  смещение от начала текста, в символах; {@code content.length()} — позиция за
   *                последним символом
   * @return позиция в тексте
   */
  public static Position positionAt(String content, int offset) {
    var line = (int) content.substring(0, offset).chars().filter(ch -> ch == '\n').count();
    var lineStart = content.lastIndexOf('\n', offset - 1) + 1;
    return new Position(line, offset - lineStart);
  }

  /**
   * Позиция последнего сегмента цепочки в правой части первого присваивания
   * {@code <assignedVar> = …;}: сразу за последней точкой правой части, а если точек нет — её
   * начало. Точки внутри строковых литералов не считаются: в
   * {@code ПолучитьФорму("Документ.Д1.Форма.Ф")} каретка иначе попала бы внутрь аргумента.
   *
   * @param content     текст
   * @param assignedVar имя переменной слева от {@code =}
   * @return позиция в тексте
   * @throws AssertionError если присваивания {@code <assignedVar> = } в тексте нет
   */
  public static Position positionOfLastSegmentOfRhs(String content, String assignedVar) {
    var marker = assignedVar + " = ";
    var markerStart = content.indexOf(marker);
    if (markerStart < 0) {
      throw new AssertionError("Присваивание не найдено в тексте: " + marker);
    }
    var rhsStart = markerStart + marker.length();
    var statementEnd = content.indexOf(';', rhsStart);
    var rhsEnd = statementEnd < 0 ? content.length() : statementEnd;
    var caret = rhsStart;
    var inLiteral = false;
    for (var i = rhsStart; i < rhsEnd; i++) {
      var c = content.charAt(i);
      if (c == '"') {
        inLiteral = !inLiteral;
      } else if (c == '.' && !inLiteral) {
        caret = i + 1;
      }
    }
    return positionAt(content, caret);
  }

}
