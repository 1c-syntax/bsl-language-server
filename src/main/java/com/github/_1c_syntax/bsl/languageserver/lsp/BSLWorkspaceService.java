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
package com.github._1c_syntax.bsl.languageserver.lsp;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.providers.CommandProvider;
import com.github._1c_syntax.bsl.languageserver.providers.SymbolProvider;
import com.github._1c_syntax.bsl.languageserver.utils.BSLFiles;
import com.github._1c_syntax.bsl.languageserver.utils.PathExclusionUtils;
import com.github._1c_syntax.utils.Absolute;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.lsp4j.CreateFilesParams;
import org.eclipse.lsp4j.DeleteFilesParams;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.ExecuteCommandParams;
import org.eclipse.lsp4j.FileChangeType;
import org.eclipse.lsp4j.RenameFilesParams;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.WorkspaceSymbolParams;
import org.eclipse.lsp4j.jsonrpc.CompletableFutures;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.WorkspaceService;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * Сервис обработки запросов, связанных с рабочей областью.
 * <p>
 * Реализует интерфейс {@link WorkspaceService} из LSP4J и обрабатывает
 * запросы на уровне всей рабочей области (поиск символов, изменение конфигурации,
 * выполнение команд и мониторинг изменений файлов).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BSLWorkspaceService implements WorkspaceService {

  private final CommandProvider commandProvider;
  private final SymbolProvider symbolProvider;
  private final ServerContextProvider serverContextProvider;
  @Qualifier("workspaceServiceExecutor")
  private final AsyncTaskExecutor executor;
  @Qualifier("populateContextExecutor")
  private final ExecutorService populateContextExecutor;

  private final Object fileEventsLock = new Object();
  private final Map<URI, CompletableFuture<@Nullable Void>> fileEventsByWorkspace = new HashMap<>();

  private record WorkspaceFileAction(
    URI uri,
    List<ServerContext> contextsAtArrival,
    Consumer<ServerContext> handler
  ) {}

  private record WorkspaceBatch(
    ServerContext context,
    URI workspaceUri,
    List<WorkspaceFileAction> actions
  ) {}

  @Override
  public CompletableFuture<Either<List<? extends SymbolInformation>,List<? extends WorkspaceSymbol>>> symbol(WorkspaceSymbolParams params) {
    return CompletableFutures.computeAsync(
      executor,
      cancelChecker -> Either.forRight(symbolProvider.getSymbols(params, cancelChecker))
    );
  }

  @Override
  public void didChangeConfiguration(DidChangeConfigurationParams params) {
    // no-op: configuration is managed through .bsl-language-server.json files
  }

  @Override
  public void didChangeWatchedFiles(DidChangeWatchedFilesParams params) {
    var contextsAtArrival = snapshotActiveContexts();
    Map<URI, WorkspaceBatch> batchesByWorkspace = new LinkedHashMap<>();
    for (var fileEvent : params.getChanges()) {
      var uri = Absolute.uri(fileEvent.getUri());
      var type = fileEvent.getType();
      addWorkspaceAction(
        batchesByWorkspace,
        uri,
        contextsAtArrival,
        context -> handleWatchedFileEvent(context, uri, type)
      );
    }
    enqueueWorkspaceBatches(batchesByWorkspace);
  }

  /**
   * {@inheritDoc}
   * <p>
   * Обрабатывает уведомление {@code workspace/didCreateFiles}: для каждого URI добавляет
   * документ(ы) в контекст сервера аналогично событию создания в
   * {@code workspace/didChangeWatchedFiles}. Пути из {@code excludePaths} и открытые в редакторе
   * документы учитываются так же, как в существующих обработчиках.
   *
   * @param params параметры уведомления о созданных файлах
   */
  @Override
  public void didCreateFiles(CreateFilesParams params) {
    var contextsAtArrival = snapshotActiveContexts();
    Map<URI, WorkspaceBatch> batchesByWorkspace = new LinkedHashMap<>();
    for (var file : params.getFiles()) {
      var uri = Absolute.uri(file.getUri());
      addWorkspaceAction(
        batchesByWorkspace,
        uri,
        contextsAtArrival,
        context -> handleCreatedFileEvent(context, uri)
      );
    }
    enqueueWorkspaceBatches(batchesByWorkspace);
  }

  /**
   * {@inheritDoc}
   * <p>
   * Обрабатывает уведомление {@code workspace/didDeleteFiles}: для каждого URI удаляет
   * документ(ы) из контекста сервера. Для каталога удаление выполняется по префиксу URI
   * с границей {@code /} (переиспользуется логика обработки удаления каталога из
   * {@code workspace/didChangeWatchedFiles}).
   *
   * @param params параметры уведомления об удалённых файлах
   */
  @Override
  public void didDeleteFiles(DeleteFilesParams params) {
    var contextsAtArrival = snapshotActiveContexts();
    Map<URI, WorkspaceBatch> batchesByWorkspace = new LinkedHashMap<>();
    for (var file : params.getFiles()) {
      var uri = Absolute.uri(file.getUri());
      addWorkspaceAction(
        batchesByWorkspace,
        uri,
        contextsAtArrival,
        context -> handleDeletedFileEvent(context, uri)
      );
    }
    enqueueWorkspaceBatches(batchesByWorkspace);
  }

  /**
   * {@inheritDoc}
   * <p>
   * Обрабатывает уведомление {@code workspace/didRenameFiles}: каждое переименование
   * выполняется атомарно как удаление документа(ов) по старому URI и создание по новому,
   * включая переименование каталогов. Пути из {@code excludePaths} и открытые в редакторе
   * документы учитываются так же, как в существующих обработчиках.
   *
   * @param params параметры уведомления о переименованных файлах
   */
  @Override
  public void didRenameFiles(RenameFilesParams params) {
    var contextsAtArrival = snapshotActiveContexts();
    Map<URI, WorkspaceBatch> batchesByWorkspace = new LinkedHashMap<>();
    for (var file : params.getFiles()) {
      var oldUri = Absolute.uri(file.getOldUri());
      var newUri = Absolute.uri(file.getNewUri());
      appendRenameActions(batchesByWorkspace, oldUri, newUri, contextsAtArrival);
    }
    enqueueWorkspaceBatches(batchesByWorkspace);
  }

  private void handleWatchedFileEvent(ServerContext context, URI uri, FileChangeType type) {
    switch (type) {
      case Deleted -> handleDeletedFileEvent(context, uri);
      case Created -> handleCreatedFileEvent(context, uri);
      case Changed -> handleChangedFileEvent(context, uri);
    }
  }

  private void appendRenameActions(
    Map<URI, WorkspaceBatch> batchesByWorkspace,
    URI oldUri,
    URI newUri,
    List<ServerContext> contextsAtArrival
  ) {
    var deleteAction = new WorkspaceFileAction(
      oldUri,
      contextsAtArrival,
      context -> handleDeletedFileEvent(context, oldUri)
    );
    var createAction = new WorkspaceFileAction(
      newUri,
      contextsAtArrival,
      context -> handleCreatedFileEvent(context, newUri)
    );
    var oldContext = resolveBatchContext(oldUri);
    var newContext = resolveBatchContext(newUri);
    if (oldContext != null && newContext != null && oldContext != newContext) {
      enqueueWorkspaceBatches(batchesByWorkspace);
      batchesByWorkspace.clear();
      var deletedDone = enqueueSingleAction(oldContext, deleteAction, null);
      enqueueSingleAction(newContext, createAction, deletedDone);
      return;
    }
    if (oldContext != null) {
      appendToBatch(batchesByWorkspace, oldContext, deleteAction);
    }
    if (newContext != null) {
      appendToBatch(batchesByWorkspace, newContext, createAction);
    }
  }

  private List<ServerContext> snapshotActiveContexts() {
    return List.copyOf(serverContextProvider.getAllContexts().values());
  }

  @Nullable
  private ServerContext resolveBatchContext(URI uri) {
    var context = serverContextProvider.getServerContext(uri).orElse(null);
    if (context == null) {
      LOGGER.debug("No workspace found for file event, skipping: {}", uri);
      return null;
    }
    if (context.getWorkspaceUri() == null) {
      LOGGER.warn("No workspace URI for context, skipping file event: {}", uri);
      return null;
    }
    return context;
  }

  private void addWorkspaceAction(
    Map<URI, WorkspaceBatch> batchesByWorkspace,
    URI uri,
    List<ServerContext> contextsAtArrival,
    Consumer<ServerContext> handler
  ) {
    var context = resolveBatchContext(uri);
    if (context != null) {
      appendToBatch(batchesByWorkspace, context, new WorkspaceFileAction(uri, contextsAtArrival, handler));
    }
  }

  private void appendToBatch(
    Map<URI, WorkspaceBatch> batchesByWorkspace,
    ServerContext context,
    WorkspaceFileAction action
  ) {
    var workspaceUri = context.getWorkspaceUri();
    if (workspaceUri == null) {
      return;
    }
    var existing = batchesByWorkspace.get(workspaceUri);
    if (existing != null && existing.context() != context) {
      enqueueWorkspaceBatch(existing, null);
      batchesByWorkspace.remove(workspaceUri);
      existing = null;
    }
    if (existing == null) {
      var actions = new ArrayList<WorkspaceFileAction>();
      actions.add(action);
      batchesByWorkspace.put(workspaceUri, new WorkspaceBatch(context, workspaceUri, actions));
    } else {
      existing.actions().add(action);
    }
  }

  private void enqueueWorkspaceBatches(Map<URI, WorkspaceBatch> batchesByWorkspace) {
    for (var batch : batchesByWorkspace.values()) {
      enqueueWorkspaceBatch(batch, null);
    }
  }

  private CompletableFuture<@Nullable Void> enqueueSingleAction(
    ServerContext context,
    WorkspaceFileAction action,
    @Nullable CompletableFuture<@Nullable Void> prerequisite
  ) {
    var workspaceUri = context.getWorkspaceUri();
    if (workspaceUri == null) {
      return CompletableFuture.completedFuture(null);
    }
    return enqueueWorkspaceBatch(new WorkspaceBatch(context, workspaceUri, List.of(action)), prerequisite);
  }

  private CompletableFuture<@Nullable Void> enqueueWorkspaceBatch(
    WorkspaceBatch batch,
    @Nullable CompletableFuture<@Nullable Void> prerequisite
  ) {
    var workspaceUri = batch.workspaceUri();
    CompletableFuture<@Nullable Void> previous;
    var next = new CompletableFuture<@Nullable Void>();
    synchronized (fileEventsLock) {
      previous = fileEventsByWorkspace.getOrDefault(workspaceUri, CompletableFuture.completedFuture(null));
      fileEventsByWorkspace.put(workspaceUri, next);
    }
    var trigger = prerequisite == null ? previous : CompletableFuture.allOf(previous, prerequisite);
    trigger.thenRunAsync(() -> runQueuedFileEvents(batch, next), executor);
    return next;
  }

  private void runQueuedFileEvents(WorkspaceBatch batch, CompletableFuture<@Nullable Void> next) {
    var context = batch.context();
    var workspaceUri = batch.workspaceUri();
    try {
      for (var action : batch.actions()) {
        if (isContextActive(context, workspaceUri)) {
          runActionSafely(context, workspaceUri, action);
        } else {
          rerouteIfEligible(action);
        }
      }
    } finally {
      synchronized (fileEventsLock) {
        fileEventsByWorkspace.remove(workspaceUri, next);
      }
      next.complete(null);
    }
  }

  private void runActionSafely(ServerContext context, URI workspaceUri, WorkspaceFileAction action) {
    try {
      WorkspaceContextHolder.run(workspaceUri, () -> action.handler().accept(context));
    } catch (RuntimeException e) {
      if (isContextActive(context, workspaceUri)) {
        LOGGER.error("Failed to process workspace file event in {}", workspaceUri, e);
      } else {
        rerouteIfEligible(action);
      }
      return;
    }
    if (!isContextActive(context, workspaceUri)) {
      rerouteIfEligible(action);
    }
  }

  private void rerouteIfEligible(WorkspaceFileAction action) {
    var fallback = serverContextProvider.getServerContext(action.uri()).orElse(null);
    if (fallback == null || !containsIdentity(action.contextsAtArrival(), fallback)) {
      return;
    }
    var fallbackUri = fallback.getWorkspaceUri();
    if (fallbackUri == null || !isContextActive(fallback, fallbackUri)) {
      return;
    }
    enqueueWorkspaceBatch(new WorkspaceBatch(fallback, fallbackUri, List.of(action)), null);
  }

  private static boolean containsIdentity(List<ServerContext> contexts, ServerContext target) {
    for (var context : contexts) {
      if (context == target) {
        return true;
      }
    }
    return false;
  }

  private boolean isContextActive(ServerContext context) {
    var workspaceUri = context.getWorkspaceUri();
    return workspaceUri != null && isContextActive(context, workspaceUri);
  }

  private boolean isContextActive(ServerContext context, URI workspaceUri) {
    return !context.isClearing()
      && serverContextProvider.getAllContexts().get(workspaceUri) == context
      && WorkspaceContextHolder.isRegistered(workspaceUri);
  }

  @Override
  public CompletableFuture<Object> executeCommand(ExecuteCommandParams params) {
    var arguments = commandProvider.extractArguments(params);

    return CompletableFuture.supplyAsync(
      () -> commandProvider.executeCommand(arguments),
      executor
    );
  }

  @Override
  public void didChangeWorkspaceFolders(DidChangeWorkspaceFoldersParams params) {
    CompletableFuture.runAsync(
      () -> {
        var event = params.getEvent();

        // Remove old workspace folders
        event.getRemoved().forEach(serverContextProvider::removeWorkspace);

        // Add new workspace folders
        event.getAdded().forEach((WorkspaceFolder folder) -> {
          var uri = Absolute.uri(folder.getUri());
          var serverContext = serverContextProvider.addWorkspace(folder);
          WorkspaceContextHolder.run(uri,
            () -> CompletableFuture.runAsync(serverContext::populateContext, populateContextExecutor));
        });

        LOGGER.info("Workspace folders changed. Added: {}, Removed: {}",
          event.getAdded().size(), event.getRemoved().size());
      },
      executor
    );
  }

  /**
   * Обрабатывает событие удаления файла из файловой системы.
   * <p>
   * Полностью удаляет документ из контекста сервера, включая все связанные метаданные.
   * Открытый в редакторе документ не трогает (см. {@link #removeDocument}).
   * <p>
   * Если документ с таким URI в контексте отсутствует, URI трактуется как удаленный каталог:
   * клиенты (в т.ч. VS Code) при удалении каталога присылают одно событие Deleted с URI каталога
   * без событий по вложенным файлам.
   *
   * @param context контекст сервера
   * @param uri     URI удаленного файла или каталога
   */
  private void handleDeletedFileEvent(ServerContext context, URI uri) {
    var documentContext = context.getDocumentNoLock(uri);
    if (documentContext == null) {
      handleDeletedFolderEvent(context, uri);
      return;
    }

    removeDocument(context, documentContext);
  }

  /**
   * Обрабатывает событие удаления каталога из файловой системы.
   * <p>
   * Удаляет из контекста сервера все документы, расположенные внутри каталога.
   * Принадлежность каталогу определяется по префиксу URI с границей {@code /},
   * чтобы не зацепить каталог-«тёзку» с общим строковым префиксом.
   *
   * @param context   контекст сервера
   * @param folderUri URI удаленного каталога
   */
  private void handleDeletedFolderEvent(ServerContext context, URI folderUri) {
    var folderUriString = folderUri.toString();
    var prefix = folderUriString.endsWith("/") ? folderUriString : folderUriString + "/";

    var deletedDocuments = context.getDocuments().values().stream()
      .filter(documentContext -> documentContext.getUri().toString().startsWith(prefix))
      .toList();

    for (var documentContext : deletedDocuments) {
      if (!isContextActive(context)) {
        return;
      }
      removeDocument(context, documentContext);
    }
  }

  /**
   * Удаляет данный экземпляр документа из контекста сервера, если он по-прежнему
   * зарегистрирован по своему URI и не открыт в редакторе.
   * <p>
   * Содержимым открытого документа владеет клиент, а не файл на диске: редактор продолжает
   * его показывать и слать по нему запросы, и файл ещё может появиться снова (переключение
   * ветки, атомарная запись). Поэтому открытый документ остаётся в контексте, как и при
   * событиях создания и изменения файла.
   *
   * @param context         контекст сервера
   * @param documentContext контекст документа
   */
  private void removeDocument(ServerContext context, DocumentContext documentContext) {
    var uri = documentContext.getUri();
    if (!isContextActive(context)
      || context.getDocumentNoLock(uri) != documentContext
      || context.isDocumentOpened(documentContext)) {
      return;
    }
    context.runUnderDocumentWriteLock(uri, () -> {
      if (!isContextActive(context)) {
        return;
      }
      context.removeDocumentIfClosed(documentContext);
    });
  }

  /**
   * Под действующей блокировкой записи документа регистрирует URI (если его ещё нет),
   * перечитывает закрытый документ с диска, освобождает его вторичные данные, а если
   * файл успел пропасть с диска — удаляет документ в рамках той же критической секции.
   * Открытый в редакторе документ не затрагивается.
   *
   * @param context                  контекст сервера
   * @param uri                      URI документа
   * @param file                     файл на диске или {@code null}, если URI не указывает на файл
   * @param checkExclusionWhenAbsent проверять ли {@code excludePaths}, если документ отсутствует под локом
   */
  private void rebuildOrRemove(
    ServerContext context,
    URI uri,
    @Nullable File file,
    boolean checkExclusionWhenAbsent
  ) {
    if (!isContextActive(context)) {
      return;
    }
    context.runUnderDocumentWriteLock(uri, () -> {
      if (!isContextActive(context)) {
        return;
      }
      if (checkExclusionWhenAbsent
        && context.getDocumentNoLock(uri) == null
        && isExcludedPath(context, uri)) {
        return;
      }
      var documentContext = context.addDocument(uri);
      if (context.isDocumentOpened(documentContext)) {
        return;
      }
      context.rebuildDocument(documentContext);
      context.tryClearDocument(documentContext);
      if (isGone(file)) {
        context.removeDocumentIfClosed(documentContext);
      }
    });
  }

  /**
   * Пропал ли с диска файл или каталог, о котором сообщил клиент.
   *
   * @param file файл; {@code null}, если URI не указывает на путь в файловой системе
   * @return {@code true}, если путь в файловой системе есть и подтверждено, что файла по нему нет;
   * {@code false}, если файл есть или проверить это не удалось
   */
  private static boolean isGone(@Nullable File file) {
    return file != null && Files.notExists(file.toPath());
  }

  /**
   * Обрабатывает событие создания нового файла в файловой системе.
   * <p>
   * Добавляет файл в контекст сервера. Если файл не открыт в редакторе,
   * выполняет его парсинг и анализ, после чего сразу очищает вторичные данные
   * для экономии памяти. Для открытых файлов обработка пропускается,
   * т.к. их содержимое управляется через события textDocument/didOpen.
   * Пути, попадающие под {@code excludePaths} из конфигурации, пропускаются.
   * Если файла к моменту обработки уже нет, событие обрабатывается как его удаление.
   *
   * @param context контекст сервера
   * @param uri     URI созданного файла
   */
  private void handleCreatedFileEvent(ServerContext context, URI uri) {
    var file = toFile(uri);
    if (file != null && file.isDirectory()) {
      handleCreatedFolderEvent(context, file);
      return;
    }
    if (isGone(file)) {
      // Файл успели удалить, пока событие ждало очереди: для контекста это удаление.
      handleDeletedFileEvent(context, uri);
      return;
    }

    if (isExcludedPath(context, uri)) {
      return;
    }
    rebuildOrRemove(context, uri, file, false);
  }

  /**
   * Обрабатывает событие создания каталога в файловой системе.
   * <p>
   * Клиенты (в т.ч. VS Code) при создании или переименовании каталога присылают одно событие
   * с URI каталога без событий по вложенным файлам. Каталог рекурсивно обходится, и все найденные
   * BSL/OS-файлы добавляются в контекст сервера. Поиск файлов и учёт {@code excludePaths}
   * переиспользуют логику {@link BSLFiles#listBslFiles} — ту же,
   * что применяется при первичном наполнении контекста в {@link ServerContext#populateContext()}.
   *
   * @param context контекст сервера
   * @param folder  созданный каталог
   */
  private void handleCreatedFolderEvent(ServerContext context, File folder) {
    var excludePaths = getExcludePaths(context);
    var files = BSLFiles.listBslFiles(folder.toPath(), excludePaths);

    for (var file : files) {
      if (!isContextActive(context)) {
        return;
      }
      var fileUri = Absolute.uri(file.toURI());
      rebuildOrRemove(context, fileUri, file, false);
    }
  }

  /**
   * Преобразует URI в {@link File}, если это файловый URI.
   *
   * @param uri URI файла или каталога
   * @return {@link File} или {@code null}, если URI не указывает на путь в файловой системе
   */
  @Nullable
  private static File toFile(URI uri) {
    try {
      return Path.of(uri).toFile();
    } catch (IllegalArgumentException | FileSystemNotFoundException e) {
      LOGGER.debug("Не удалось преобразовать URI в путь файловой системы: {}", uri, e);
      return null;
    }
  }

  /**
   * Возвращает список {@code excludePaths} из конфигурации workspace {@code context}.
   *
   * @param context контекст сервера
   * @return список паттернов исключения
   */
  private static List<String> getExcludePaths(ServerContext context) {
    return context.getLanguageServerConfiguration().getExcludePaths();
  }

  /**
   * Обрабатывает событие изменения файла в файловой системе.
   * <p>
   * Если файл уже есть в контексте сервера и не открыт в редакторе,
   * перечитывает его содержимое с диска, выполняет повторный парсинг и анализ,
   * после чего очищает вторичные данные. Для открытых файлов обработка пропускается,
   * т.к. их актуальное содержимое управляется через события textDocument/didChange.
   * <p>
   * Если файл отсутствует в контексте, добавляет его и обрабатывает аналогично созданному;
   * при этом пути из {@code excludePaths} пропускаются. Если файла к моменту обработки уже
   * нет, событие обрабатывается как его удаление.
   *
   * @param context контекст сервера
   * @param uri     URI измененного файла
   */
  private void handleChangedFileEvent(ServerContext context, URI uri) {
    var file = toFile(uri);
    if (isGone(file)) {
      // Файл успели удалить, пока событие ждало очереди: для контекста это удаление.
      handleDeletedFileEvent(context, uri);
      return;
    }

    if (context.getDocumentNoLock(uri) == null && isExcludedPath(context, uri)) {
      return;
    }
    rebuildOrRemove(context, uri, file, true);
  }

  /** Проверяет, входит ли путь по uri в excludePaths конфигурации workspace {@code context}. */
  private boolean isExcludedPath(ServerContext context, URI uri) {
    var cfg = context.getLanguageServerConfiguration();
    if (cfg == null) {
      return false;
    }
    var patterns = cfg.getExcludePaths();
    if (patterns == null || patterns.isEmpty()) {
      return false;
    }
    try {
      var path = Absolute.path(Path.of(uri));
      return PathExclusionUtils.isExcluded(path, patterns);
    } catch (IllegalArgumentException e) {
      LOGGER.debug("Не удалось вычислить путь для проверки исключений, путь не считается исключённым: {}", uri, e);
      return false;
    }
  }
}
