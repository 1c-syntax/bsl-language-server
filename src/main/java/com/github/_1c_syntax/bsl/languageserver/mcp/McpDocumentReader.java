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
package com.github._1c_syntax.bsl.languageserver.mcp;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.utils.Absolute;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URI;
import java.util.function.Function;

/**
 * Доступ MCP-инструментов к документам через общий {@link ServerContextProvider} —
 * тот же, что наполняет LSP-сессия (и {@code analyze}/{@code format}).
 * <p>
 * Никакого отдельного состояния: документ ищется в зарегистрированных рабочих
 * папках провайдера. Чтение выполняется в контексте рабочей папки
 * ({@link WorkspaceContextHolder}) и под блокировкой документа — так же, как обработчики
 * LSP-запросов (см. {@code BSLTextDocumentService#withFreshDocumentContext}).
 * <p>
 * Доступ различается по тому, нужен ли инструменту свежий AST:
 * <ul>
 *   <li>{@link #read} — для вычисленных данных (дерево символов, индекс ссылок), которые
 *       переживают очистку AST: уже проиндексированный документ читается как есть,
 *       без повторного разбора;</li>
 *   <li>{@link #analyze} — для диагностик: AST пересобирается из файла, после чтения
 *       освобождается ({@link ServerContext#tryClearDocument});</li>
 *   <li>открытый в редакторе документ в обоих случаях читается «живым» под read-lock'ом
 *       и никогда не очищается.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class McpDocumentReader {

  private final ServerContextProvider serverContextProvider;

  /**
   * Прочитать вычисленные данные документа (дерево символов, ссылки) без повторного разбора AST.
   *
   * @param path Путь к файлу (абсолютный или относительный) либо его {@code file:}-URI.
   * @param action Действие над контекстом документа.
   * @param <T> Тип результата.
   * @return Результат действия.
   */
  public <T> T read(String path, Function<DocumentContext, T> action) {
    return access(path, action, false);
  }

  /**
   * Прочитать данные, требующие свежего AST (диагностики).
   * <p>
   * Не открытый в редакторе документ пересобирается из файла, после чтения AST освобождается.
   * Открытый в редакторе документ читается «живым» (как в LSP) — содержимое буфера может
   * отличаться от файла на диске.
   *
   * @param path Путь к файлу (абсолютный или относительный) либо его {@code file:}-URI.
   * @param action Действие над контекстом документа.
   * @param <T> Тип результата.
   * @return Результат действия.
   */
  public <T> T analyze(String path, Function<DocumentContext, T> action) {
    return access(path, action, true);
  }

  private <T> T access(String path, Function<DocumentContext, T> action, boolean requireFreshAst) {
    var uri = path.startsWith("file:") ? Absolute.uri(path) : Absolute.uri(new File(path));
    var serverContext = serverContextProvider.getServerContext(uri)
      .orElseThrow(() -> new IllegalArgumentException(
        "File is not part of any registered workspace folder: " + path + ". "
          + McpWorkspaceFolders.registrationHint(serverContextProvider.getAllContexts().keySet())));

    var lock = serverContext.getDocumentLock(uri);
    var readLock = lock.readLock();
    readLock.lock();
    try {
      if (serverContext.isCurrentDocumentLock(uri, lock)) {
        var existing = serverContext.getDocumentNoLock(uri);
        // Для индексного чтения достаточно существующего документа. Диагностики открытого
        // документа работают с буфером редактора.
        if (existing != null && (!requireFreshAst || serverContext.isDocumentOpened(existing))) {
          return applyInWorkspace(serverContext, existing, action);
        }
      }
    } finally {
      readLock.unlock();
    }

    return buildAndAnalyze(serverContext, uri, action, requireFreshAst);
  }

  // AST строим и освобождаем под writeLock, но само действие выполняем под readLock: диагностики и
  // ленивые индексы (например, Autumn) реентрантно читают документы через ServerContext.getDocument
  // (readLock). Под writeLock того же документа это приводило к дедлоку, когда рабочий поток
  // диагностики читал сам анализируемый файл. Ветка read-доступа в access даёт ту же гарантию.
  private static <T> T buildAndAnalyze(ServerContext serverContext, URI uri,
                                       Function<DocumentContext, T> action, boolean requireFreshAst) {
    while (true) {
      var lock = serverContext.getDocumentLock(uri);
      var writeLock = lock.writeLock();
      var readLock = lock.readLock();
      PreparedDocument document;
      writeLock.lock();
      try {
        if (!serverContext.isCurrentDocumentLock(uri, lock)) {
          continue;
        }
        document = prepareDocument(serverContext, uri, requireFreshAst);
        readLock.lock();
      } finally {
        writeLock.unlock();
      }

      try {
        return applyInWorkspace(serverContext, document.context(), action);
      } finally {
        readLock.unlock();
        if (document.rebuilt()) {
          clearDocumentQuietly(serverContext, document.context());
        }
      }
    }
  }

  private static PreparedDocument prepareDocument(ServerContext serverContext, URI uri, boolean requireFreshAst) {
    try (var ignored = WorkspaceContextHolder.forUri(serverContext.getWorkspaceUri())) {
      var existing = serverContext.getDocumentNoLock(uri);
      var document = existing == null ? serverContext.addDocument(uri) : existing;
      var rebuild = existing == null || (requireFreshAst && !serverContext.isDocumentOpened(existing));
      if (rebuild) {
        serverContext.rebuildDocument(document);
      }
      return new PreparedDocument(document, rebuild);
    }
  }

  private static <T> T applyInWorkspace(ServerContext serverContext, DocumentContext document,
                                        Function<DocumentContext, T> action) {
    try (var ignored = WorkspaceContextHolder.forUri(serverContext.getWorkspaceUri())) {
      return action.apply(document);
    }
  }

  // Освобождаем AST, построенный под этот запрос, чтобы память не росла без границ (как в
  // AnalyzeCommand). Между отпусканием readLock вызывающей стороной и этим захватом writeLock есть
  // краткое окно, но очистка — best-effort управление памятью (tryClearDocument пропускает открытые
  // в редакторе документы, live-буферы LSP не затрагиваются, глобальный индекс ссылок переживает
  // очистку), поэтому гонка безвредна.
  private static void clearDocumentQuietly(ServerContext serverContext, DocumentContext documentContext) {
    var uri = documentContext.getUri();
    serverContext.runUnderDocumentWriteLock(uri, () -> {
      if (serverContext.getDocumentNoLock(uri) == documentContext) {
        WorkspaceContextHolder.run(serverContext.getWorkspaceUri(), () -> serverContext.tryClearDocument(documentContext));
      }
    });
  }

  private record PreparedDocument(DocumentContext context, boolean rebuilt) {
  }
}
