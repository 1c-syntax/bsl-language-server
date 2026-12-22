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

import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import com.github._1c_syntax.utils.Absolute;
import org.apache.commons.io.FileUtils;
import org.eclipse.lsp4j.CreateFilesParams;
import org.eclipse.lsp4j.DeleteFilesParams;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.FileChangeType;
import org.eclipse.lsp4j.FileCreate;
import org.eclipse.lsp4j.FileDelete;
import org.eclipse.lsp4j.FileEvent;
import org.eclipse.lsp4j.FileRename;
import org.eclipse.lsp4j.FoldingRangeRequestParams;
import org.eclipse.lsp4j.RenameFilesParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.WorkspaceFoldersChangeEvent;
import org.eclipse.lsp4j.WorkspaceSymbolParams;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.core.Ordered;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Тесты для {@link BSLWorkspaceService}.
 */
@SpringBootTest
@CleanupContextBeforeClassAndAfterEachTestMethod
class BSLWorkspaceServiceTest {

  private static final File FIXTURE_BSL = new File("./src/test/resources/cli/test.bsl");
  private static final File FIXTURE_FORMATTABLE_BSL = new File("./src/test/resources/providers/format.bsl");

  @Autowired
  private BSLWorkspaceService workspaceService;

  @Autowired
  private BSLTextDocumentService textDocumentService;

  @Autowired
  private ServerContextProvider serverContextProvider;

  @Autowired
  private ConfigurableApplicationContext applicationContext;

  @TempDir
  Path tempDir;

  @BeforeEach
  void setUp() {
    // Register workspace for temp directory
    var workspaceFolder = new org.eclipse.lsp4j.WorkspaceFolder(tempDir.toUri().toString(), "test-workspace");
    serverContextProvider.addWorkspace(workspaceFolder).awaitPreparation();
  }

  @Test
  void testDidChangeWatchedFiles_Created_NotOpened() throws IOException {
    // given
    var testFile = createTestFile("test_created.bsl");
    var uri = Absolute.uri(testFile.toURI());

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Created);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);
    await().until(() -> serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri)).orElse(null) != null);

    // then
    var documentContext = serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri)).orElse(null);
    assertThat(documentContext).isNotNull();
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.isDocumentOpened(documentContext)).orElse(false)).isFalse();
  }

  @Test
  void testDidChangeWatchedFiles_Created_AlreadyOpened() throws IOException {
    // given
    var testFile = createTestFile("test_created_opened.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var content = FileUtils.readFileToString(testFile, StandardCharsets.UTF_8);

    var ctx = serverContextProvider.getServerContext(uri).orElseThrow();
    var documentContext = ctx.addDocument(uri);
    ctx.openDocument(documentContext, content, 1);

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Created);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    assertThatCode(() -> workspaceService.didChangeWatchedFiles(params)).doesNotThrowAnyException();

    // then
    // Для открытого файла событие Created должно быть проигнорировано
    // Документ должен остаться в контексте
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isPresent();
  }

  @Test
  void testDidChangeWatchedFiles_Changed_NotOpened() throws IOException {
    // given
    var testFile = createTestFile("test_changed.bsl");
    var uri = Absolute.uri(testFile.toURI());

    var ctx = serverContextProvider.getServerContext(uri).orElseThrow();
    var documentContext = ctx.addDocument(uri);
    ctx.rebuildDocument(documentContext);
    ctx.tryClearDocument(documentContext);

    FileUtils.copyFile(FIXTURE_FORMATTABLE_BSL, testFile);

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Changed);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);

    // then
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isPresent();
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.isDocumentOpened(documentContext)).orElse(false)).isFalse();
  }

  @Test
  void testDidChangeWatchedFiles_Changed_Opened() throws IOException {
    // given
    var testFile = createTestFile("test_changed_opened.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var content = FileUtils.readFileToString(testFile, StandardCharsets.UTF_8);

    var ctx = serverContextProvider.getServerContext(uri).orElseThrow();
    var documentContext = ctx.addDocument(uri);
    ctx.openDocument(documentContext, content, 1);

    FileUtils.copyFile(FIXTURE_FORMATTABLE_BSL, testFile);

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Changed);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);

    // then
    // Для открытого файла событие Changed должно быть проигнорировано
    // Документ должен остаться в контексте
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isPresent();
  }

  @Test
  void testDidChangeWatchedFiles_Changed_UnknownFile() throws IOException {
    // given
    var testFile = createTestFile("test_changed_unknown.bsl");
    var uri = Absolute.uri(testFile.toURI());

    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isEmpty();

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Changed);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);
    await().until(() -> serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri)).orElse(null) != null);

    // then
    var documentContext = serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri)).orElse(null);
    assertThat(documentContext).isNotNull();
  }

  @Test
  void testDidChangeWatchedFiles_Deleted_NotOpened() throws IOException {
    // given
    var testFile = createTestFile("test_deleted.bsl");
    var uri = Absolute.uri(testFile.toURI());

    var ctx = serverContextProvider.getServerContext(uri).orElseThrow();
    var documentContext = ctx.addDocument(uri);
    ctx.rebuildDocument(documentContext);
    ctx.tryClearDocument(documentContext);

    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isPresent();

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Deleted);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);
    await().until(() -> serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri)).orElse(null) == null);

    // then
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isEmpty();
  }

  /**
   * Открытым документом владеет клиент: удаление файла его не выгружает, а выгружает
   * закрытие, если файла к тому времени так и нет.
   */
  @Test
  void testDidChangeWatchedFiles_Deleted_Opened() throws IOException {
    // given
    var testFile = createTestFile("test_deleted_opened.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var content = FileUtils.readFileToString(testFile, StandardCharsets.UTF_8);

    var ctx = serverContextProvider.getServerContext(uri).orElseThrow();
    var documentContext = ctx.addDocument(uri);
    ctx.openDocument(documentContext, content, 1);

    // Последним событием создаётся посторонний файл: события обрабатываются по порядку,
    // и его появление в контексте означает, что удаление уже обработано.
    var marker = createTestFile("test_deleted_opened_marker.bsl");
    var markerUri = Absolute.uri(marker.toURI());
    FileUtils.delete(testFile);

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
      new FileEvent(uri.toString(), FileChangeType.Deleted),
      new FileEvent(markerUri.toString(), FileChangeType.Created)
    )));
    await().until(() -> ctx.getDocument(markerUri) != null);

    // then: документ остался открытым и с содержимым из редактора
    assertThat(ctx.getDocument(uri)).isSameAs(documentContext);
    assertThat(ctx.isDocumentOpened(documentContext)).isTrue();
    assertThat(documentContext.getContent()).isEqualTo(content);

    // when: редактор закрыл документ, файла так и нет
    textDocumentService.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(uri.toString())));

    // then
    assertThat(ctx.getDocument(uri)).isNull();
  }

  /** Созданный файл, удалённый раньше, чем дошла очередь до события, в контекст не попадает. */
  @Test
  void createdFileGoneBeforeEventIsNotAdded() throws IOException {
    // given
    var testFile = createTestFile("test_created_gone.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var marker = createTestFile("test_created_gone_marker.bsl");
    var markerUri = Absolute.uri(marker.toURI());
    FileUtils.delete(testFile);
    var ctx = workspaceServerContext();

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
      new FileEvent(uri.toString(), FileChangeType.Created),
      new FileEvent(markerUri.toString(), FileChangeType.Created)
    )));
    await().until(() -> ctx.getDocument(markerUri) != null);

    // then
    assertThat(ctx.getDocument(uri)).isNull();
  }

  /** Изменённый файл, удалённый раньше, чем дошла очередь до события, убирается из контекста. */
  @Test
  void changedFileGoneBeforeEventIsRemoved() throws IOException {
    // given
    var testFile = createTestFile("test_changed_gone.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var ctx = workspaceServerContext();
    var documentContext = ctx.addDocument(uri);
    ctx.rebuildDocument(documentContext);
    ctx.tryClearDocument(documentContext);
    var marker = createTestFile("test_changed_gone_marker.bsl");
    var markerUri = Absolute.uri(marker.toURI());
    FileUtils.delete(testFile);

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
      new FileEvent(uri.toString(), FileChangeType.Changed),
      new FileEvent(markerUri.toString(), FileChangeType.Created)
    )));
    await().until(() -> ctx.getDocument(markerUri) != null);

    // then
    assertThat(ctx.getDocument(uri)).isNull();
  }

  /** Открытым документом владеет клиент: пропажа файла при изменении его не выгружает. */
  @Test
  void changedFileGoneKeepsOpenedDocument() throws IOException {
    // given
    var testFile = createTestFile("test_changed_gone_opened.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var content = FileUtils.readFileToString(testFile, StandardCharsets.UTF_8);
    var ctx = workspaceServerContext();
    var documentContext = ctx.addDocument(uri);
    ctx.openDocument(documentContext, content, 1);
    var marker = createTestFile("test_changed_gone_opened_marker.bsl");
    var markerUri = Absolute.uri(marker.toURI());
    FileUtils.delete(testFile);

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
      new FileEvent(uri.toString(), FileChangeType.Changed),
      new FileEvent(markerUri.toString(), FileChangeType.Created)
    )));
    await().until(() -> ctx.getDocument(markerUri) != null);

    // then
    assertThat(ctx.getDocument(uri)).isSameAs(documentContext);
    assertThat(documentContext.getContent()).isEqualTo(content);
  }

  /** Закрытие открытого документа, чей файл на месте, документ из контекста не убирает. */
  @Test
  void didCloseKeepsDocumentWhoseFileExists() throws IOException {
    // given
    var testFile = createTestFile("test_closed_existing.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var content = FileUtils.readFileToString(testFile, StandardCharsets.UTF_8);
    textDocumentService.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri.toString(), "bsl", 1, content)));
    var ctx = workspaceServerContext();

    // when
    textDocumentService.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(uri.toString())));

    // then
    var documentContext = ctx.getDocument(uri);
    assertThat(documentContext).isNotNull();
    assertThat(ctx.isDocumentOpened(documentContext)).isFalse();
  }

  /** Документ не из файловой системы при закрытии остаётся: файла, который мог пропасть, у него нет. */
  @Test
  void didCloseKeepsDocumentNotFromFileSystem() {
    // given
    var uri = Absolute.uri(URI.create("untitled:///Untitled-1.bsl"));
    textDocumentService.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri.toString(), "bsl", 1, "")));
    var ctx = serverContextProvider.resolveContextForDocument(uri);

    // when
    textDocumentService.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(uri.toString())));

    // then
    assertThat(ctx.getDocument(uri)).isNotNull();
  }

  /**
   * У file-URI с authority (UNC) путь строится не везде: вне Windows {@code Path.of} его не
   * принимает. Закрытие такого документа не должно падать. На Windows путь строится, и проверка
   * недоступной сетевой папки ждёт сетевой таймаут — там тест не гоняется.
   */
  @Test
  @DisabledOnOs(OS.WINDOWS)
  void didCloseOfDocumentWithUriAuthorityDoesNotThrow() {
    // given
    var uri = Absolute.uri(URI.create("file://192.168.113.131/share/does-not-exist.bsl"));
    textDocumentService.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri.toString(), "bsl", 1, "")));

    // when-then
    assertThatCode(() ->
      textDocumentService.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(uri.toString())))
    ).doesNotThrowAnyException();
  }

  @Test
  void testDidChangeWatchedFiles_Deleted_UnknownFile() {
    // given
    var uri = URI.create("file:///nonexistent.bsl");

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Deleted);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    assertThatCode(() -> workspaceService.didChangeWatchedFiles(params)).doesNotThrowAnyException();

    // then
    // Не должно быть исключений
    assertThat(serverContextProvider.getServerContext(uri).map(c -> c.getDocument(uri))).isEmpty();
  }

  /**
   * Клиенты (VS Code) при удалении каталога присылают одно событие Deleted с URI каталога,
   * без событий по вложенным файлам. Все документы внутри каталога должны быть выгружены
   * из контекста, а документы каталога-«тёзки» с общим строковым префиксом — остаться.
   */
  @Test
  void testDidChangeWatchedFiles_Deleted_Folder() throws IOException {
    // given
    var objectModule = createTestFile("Catalogs/Goods/Ext/ObjectModule.bsl");
    var formModule = createTestFile("Catalogs/Goods/Forms/ItemForm/Ext/Form/Module.bsl");
    var namesakeModule = createTestFile("Catalogs/GoodsArchive/Ext/ObjectModule.bsl");

    var objectModuleUri = Absolute.uri(objectModule.toURI());
    var formModuleUri = Absolute.uri(formModule.toURI());
    var namesakeModuleUri = Absolute.uri(namesakeModule.toURI());

    var ctx = workspaceServerContext();
    for (var uri : List.of(objectModuleUri, formModuleUri, namesakeModuleUri)) {
      var documentContext = ctx.addDocument(uri);
      ctx.rebuildDocument(documentContext);
      ctx.tryClearDocument(documentContext);
    }

    var deletedFolder = tempDir.resolve("Catalogs").resolve("Goods").toFile();
    FileUtils.deleteDirectory(deletedFolder);
    var folderUri = Absolute.uri(deletedFolder.toURI());

    var fileEvent = new FileEvent(folderUri.toString(), FileChangeType.Deleted);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);
    await().until(() -> ctx.getDocument(objectModuleUri) == null);

    // then
    assertThat(ctx.getDocument(objectModuleUri)).isNull();
    assertThat(ctx.getDocument(formModuleUri)).isNull();
    assertThat(ctx.getDocument(namesakeModuleUri)).isNotNull();
  }

  /**
   * Открытый в редакторе документ внутри удалённого каталога остаётся до закрытия,
   * остальные документы каталога выгружаются сразу.
   */
  @Test
  void testDidChangeWatchedFiles_Deleted_FolderWithOpenedDocument() throws IOException {
    // given
    var openedModule = createTestFile("Catalogs/Products/Ext/ObjectModule.bsl");
    var openedModuleUri = Absolute.uri(openedModule.toURI());
    var content = FileUtils.readFileToString(openedModule, StandardCharsets.UTF_8);
    var closedModule = createTestFile("Catalogs/Products/Ext/ManagerModule.bsl");
    var closedModuleUri = Absolute.uri(closedModule.toURI());

    var ctx = workspaceServerContext();
    var documentContext = ctx.addDocument(openedModuleUri);
    ctx.openDocument(documentContext, content, 1);
    var closedDocument = ctx.addDocument(closedModuleUri);
    ctx.rebuildDocument(closedDocument);
    ctx.tryClearDocument(closedDocument);

    var deletedFolder = tempDir.resolve("Catalogs").resolve("Products").toFile();
    FileUtils.deleteDirectory(deletedFolder);
    var folderUri = Absolute.uri(deletedFolder.toURI());

    var fileEvent = new FileEvent(folderUri.toString(), FileChangeType.Deleted);
    var params = new DidChangeWatchedFilesParams(List.of(fileEvent));

    // when
    workspaceService.didChangeWatchedFiles(params);
    await().until(() -> ctx.getDocument(closedModuleUri) == null);

    // then
    assertThat(ctx.getDocument(openedModuleUri)).isSameAs(documentContext);
    assertThat(ctx.isDocumentOpened(documentContext)).isTrue();

    // when: редактор закрыл документ
    textDocumentService.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(openedModuleUri.toString())));

    // then
    assertThat(ctx.getDocument(openedModuleUri)).isNull();
  }

  /**
   * Файл, открытый в редакторе, пересоздают на диске — удаляют и создают заново (так делают
   * переключение ветки и атомарная запись файла). Редактор держит документ открытым и
   * продолжает слать запросы, поэтому сервер должен их обслуживать.
   */
  @Test
  void openedDocumentRecreatedOnDiskStaysServed() throws IOException {
    // given
    var file = tempDir.resolve("recreated_opened.bsl");
    var content = "Процедура Тест()\nКонецПроцедуры\n";
    Files.writeString(file, content);
    var uri = Absolute.uri(file.toUri());
    textDocumentService.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri.toString(), "bsl", 1, content)));

    // Последним событием создаётся посторонний файл: события обрабатываются по порядку,
    // и его появление в контексте означает, что пересоздание уже обработано.
    var marker = createTestFile("recreated_marker.bsl");
    var markerUri = Absolute.uri(marker.toURI());
    var ctx = workspaceServerContext();

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
      new FileEvent(uri.toString(), FileChangeType.Deleted),
      new FileEvent(uri.toString(), FileChangeType.Created),
      new FileEvent(markerUri.toString(), FileChangeType.Created)
    )));
    await().until(() -> ctx.getDocument(markerUri) != null);

    // then
    var ranges = textDocumentService
      .foldingRange(new FoldingRangeRequestParams(new TextDocumentIdentifier(uri.toString())))
      .join();
    assertThat(ranges).hasSize(1);
  }

  @Test
  void testDidChangeWatchedFiles_MultipleEvents() throws IOException {
    // given
    var file1 = createTestFile("test_multiple_1.bsl");
    var file2 = createTestFile("test_multiple_2.bsl");
    var file3 = createTestFile("test_multiple_3.bsl");

    var uri1 = Absolute.uri(file1.toURI());
    var uri2 = Absolute.uri(file2.toURI());
    var uri3 = Absolute.uri(file3.toURI());

    var ctx = serverContextProvider.getServerContext(uri2).orElseThrow();
    var documentContext2 = ctx.addDocument(uri2);
    ctx.rebuildDocument(documentContext2);

    // file3 добавляем в контекст, чтобы проверить его удаление
    var documentContext3 = ctx.addDocument(uri3);
    ctx.rebuildDocument(documentContext3);

    var events = List.of(
      new FileEvent(uri1.toString(), FileChangeType.Created),
      new FileEvent(uri2.toString(), FileChangeType.Changed),
      new FileEvent(uri3.toString(), FileChangeType.Deleted)
    );
    var params = new DidChangeWatchedFilesParams(events);

    // when
    workspaceService.didChangeWatchedFiles(params);
    await().until(() ->
      serverContextProvider.getServerContext(uri1).map(c -> c.getDocument(uri1)).orElse(null) != null &&
      serverContextProvider.getServerContext(uri2).map(c -> c.getDocument(uri2)).orElse(null) != null &&
      serverContextProvider.getServerContext(uri3).map(c -> c.getDocument(uri3)).orElse(null) == null
    );

    // then
    assertThat(serverContextProvider.getServerContext(uri1).map(c -> c.getDocument(uri1))).isPresent();
    assertThat(serverContextProvider.getServerContext(uri2).map(c -> c.getDocument(uri2))).isPresent();
    assertThat(serverContextProvider.getServerContext(uri3).map(c -> c.getDocument(uri3))).isEmpty();
  }

  /** Событие создания файла внутри excluded-каталога не приводит к добавлению его в контекст. */
  @Test
  void testDidChangeWatchedFiles_Created_ExcludedPath() throws IOException {
    // given
    var workspaceUri = Absolute.uri(tempDir.toUri());
    WorkspaceContextHolder.run(workspaceUri, () -> {
      var wsCtx = workspaceServerContext();
      wsCtx.setConfigurationRoot(tempDir);
      wsCtx.getLanguageServerConfiguration().setExcludePaths(List.of(".git"));
    });

    var excludedDir = tempDir.resolve(".git").toFile();
    assertThat(excludedDir.mkdirs()).isTrue();
    var testFile = new File(excludedDir, "excluded.bsl");
    FileUtils.copyFile(FIXTURE_BSL, testFile);
    var uri = Absolute.uri(testFile.toURI());

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Created);

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(fileEvent)));

    // then
    await()
      .atMost(Duration.ofSeconds(2))
      .during(Duration.ofMillis(300))
      .until(() -> workspaceServerContext().getDocument(uri) == null);
  }

  /** Событие изменения для неизвестного файла внутри excluded-каталога — файл не добавляется. */
  @Test
  void testDidChangeWatchedFiles_Changed_ExcludedPathNotAdded() throws IOException {
    // given
    var workspaceUri = Absolute.uri(tempDir.toUri());
    WorkspaceContextHolder.run(workspaceUri, () -> {
      var wsCtx = workspaceServerContext();
      wsCtx.setConfigurationRoot(tempDir);
      wsCtx.getLanguageServerConfiguration().setExcludePaths(List.of(".git"));
    });

    var excludedDir = tempDir.resolve(".git").toFile();
    assertThat(excludedDir.mkdirs()).isTrue();
    var testFile = new File(excludedDir, "excluded_changed.bsl");
    FileUtils.copyFile(FIXTURE_BSL, testFile);
    var uri = Absolute.uri(testFile.toURI());

    assertThat(workspaceServerContext().getDocument(uri)).isNull();

    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Changed);

    // when
    workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(fileEvent)));

    // then
    await()
      .atMost(Duration.ofSeconds(2))
      .during(Duration.ofMillis(300))
      .until(() -> workspaceServerContext().getDocument(uri) == null);
  }

  @Test
  void testDidChangeConfiguration_WithNullSettings() {
    // given
    var params = mock(DidChangeConfigurationParams.class);
    when(params.getSettings()).thenReturn(null);

    // when / then
    assertThatCode(() -> workspaceService.didChangeConfiguration(params))
      .doesNotThrowAnyException();
  }

  @Test
  void testDidChangeWorkspaceFolders_AddWorkspace() {
    // given
    var newWorkspaceDir = tempDir.resolve("new-workspace").toFile();
    newWorkspaceDir.mkdir();
    var workspaceFolder = new WorkspaceFolder(newWorkspaceDir.toURI().toString(), "new-workspace");

    var event = new WorkspaceFoldersChangeEvent(
      List.of(workspaceFolder),
      List.of()
    );
    var params = new DidChangeWorkspaceFoldersParams(event);

    // when
    workspaceService.didChangeWorkspaceFolders(params);
    await().pollDelay(Duration.ofMillis(100)).until(() -> true);

    // then
    var uri = Absolute.uri(newWorkspaceDir.toURI());
    assertThat(serverContextProvider.getServerContext(uri)).isPresent();

    // cleanup
    serverContextProvider.removeWorkspace(workspaceFolder);
  }

  @Test
  void testDidChangeWorkspaceFolders_RemoveWorkspace() {
    // given
    var workspaceFolder = new WorkspaceFolder(tempDir.toUri().toString(), "test-workspace");

    var event = new WorkspaceFoldersChangeEvent(
      List.of(),
      List.of(workspaceFolder)
    );
    var params = new DidChangeWorkspaceFoldersParams(event);

    // when
    workspaceService.didChangeWorkspaceFolders(params);
    await().pollDelay(Duration.ofMillis(100)).until(() -> true);

    // then
    var uri = Absolute.uri(tempDir.toUri());
    assertThat(serverContextProvider.getServerContext(uri)).isEmpty();
  }

  @Test
  void testDidChangeWorkspaceFolders_AddAndRemove() {
    // given
    var newWorkspaceDir = tempDir.resolve("new-workspace-2").toFile();
    newWorkspaceDir.mkdir();
    var workspaceFolderToAdd = new WorkspaceFolder(newWorkspaceDir.toURI().toString(), "new-workspace-2");
    var workspaceFolderToRemove = new WorkspaceFolder(tempDir.toUri().toString(), "test-workspace");

    var event = new WorkspaceFoldersChangeEvent(
      List.of(workspaceFolderToAdd),
      List.of(workspaceFolderToRemove)
    );
    var params = new DidChangeWorkspaceFoldersParams(event);

    // when
    workspaceService.didChangeWorkspaceFolders(params);
    await().pollDelay(Duration.ofMillis(100)).until(() -> true);

    // then
    var uriAdded = Absolute.uri(newWorkspaceDir.toURI());
    var uriRemoved = Absolute.uri(tempDir.toUri());
    assertThat(serverContextProvider.getServerContext(uriAdded)).isPresent();
    assertThat(serverContextProvider.getServerContext(uriRemoved)).isEmpty();

    // cleanup
    serverContextProvider.removeWorkspace(workspaceFolderToAdd);
  }

  /**
   * Воспроизводит ScopeNotActiveException из Sentry:
   * при обработке файловых событий через didChangeWatchedFiles workspace-контекст
   * должен быть установлен на треде, иначе workspace-scoped proxy beans не резолвятся
   * в @EventListener методах (например, AnnotationReferenceFinder).
   */
  @Test
  void didChangeWatchedFiles_Created_setsWorkspaceContextForEventListeners() throws IOException, InterruptedException {
    // given
    var capturedWorkspaceUri = new AtomicReference<URI>();
    var eventFired = new CountDownLatch(1);

    // Регистрируем высокоприоритетный слушатель, чтобы получить контекст до AnnotationReferenceFinder
    var listener = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return DocumentContextContentChangedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        capturedWorkspaceUri.set(WorkspaceContextHolder.get());
        eventFired.countDown();
      }
    };
    applicationContext.addApplicationListener(listener);

    var testFile = createTestFile("test_scope_bug.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var fileEvent = new FileEvent(uri.toString(), FileChangeType.Created);

    try {
      // when
      workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(fileEvent)));

      // then - ждём что событие сработало и проверяем контекст
      assertThat(eventFired.await(5, TimeUnit.SECONDS))
        .as("DocumentContextContentChangedEvent should be fired within 5 seconds")
        .isTrue();
      assertThat(capturedWorkspaceUri.get())
        .as("Workspace context must be set on the thread when DocumentContextContentChangedEvent fires "
          + "(otherwise workspace-scoped beans like AnnotationRepository cannot be resolved)")
        .isNotNull()
        .isEqualTo(Absolute.uri(tempDir.toUri()));
    } finally {
      applicationContext.removeApplicationListener(listener);
    }
  }

  /**
   * Регрессия на ScopeNotActiveException из issue #4123: запрос {@code workspace/symbol}
   * выполняется на потоке {@code workspaceServiceExecutor}, а JSON-RPC диспетчер не устанавливает
   * workspace-контекст вызывающего потока. Раньше {@code workspaceSymbolIndex} был {@code @WorkspaceScope}
   * и без контекста не резолвился ({@code ScopeNotActiveException: Scope 'workspace' is not active}).
   * После де-скопинга индекс — обычный синглтон, поэтому запрос обслуживается с любого потока без
   * установленного workspace-контекста.
   */
  @Test
  void symbol_worksFromThreadWithoutWorkspaceContext() throws Exception {
    // given
    var workspaceUri = Absolute.uri(tempDir.toUri());
    var testFile = tempDir.resolve("symbol_index_module.bsl").toFile();
    FileUtils.writeStringToFile(
      testFile,
      "Процедура ТестоваяПроцедураПоискаСимволов() КонецПроцедуры",
      StandardCharsets.UTF_8
    );
    var uri = Absolute.uri(testFile.toURI());

    // Наполняем индекс: rebuildDocument синхронно публикует DocumentContextContentChangedEvent.
    WorkspaceContextHolder.run(workspaceUri, () -> {
      var ctx = workspaceServerContext();
      var documentContext = ctx.addDocument(uri);
      ctx.rebuildDocument(documentContext);
    });

    // Воспроизводим прод-условие: вызывающий поток (JSON-RPC диспетчер) без workspace-контекста.
    WorkspaceContextHolder.clear();

    var params = new WorkspaceSymbolParams("ТестоваяПроцедураПоискаСимволов");

    // when
    var symbols = workspaceService.symbol(params).get().getRight();

    // then
    assertThat(symbols)
      .as("workspace/symbol должен обслуживаться с потока без workspace-контекста (индекс — синглтон)")
      .anyMatch(symbol -> symbol.getName().equals("ТестоваяПроцедураПоискаСимволов"));
  }

  @Test
  void testDidCreateFiles_AddsDocument() throws IOException {
    // given
    var testFile = createTestFile("created_via_fileops.bsl");
    var uri = Absolute.uri(testFile.toURI());

    var fileCreate = new FileCreate(uri.toString());
    var params = new CreateFilesParams(List.of(fileCreate));

    // when
    workspaceService.didCreateFiles(params);
    await().until(() -> workspaceServerContext().getDocument(uri) != null);

    // then
    var documentContext = workspaceServerContext().getDocument(uri);
    assertThat(documentContext).isNotNull();
    assertThat(workspaceServerContext().isDocumentOpened(documentContext)).isFalse();
  }

  /** Создание файла внутри excluded-каталога через didCreateFiles не добавляет его в контекст. */
  @Test
  void testDidCreateFiles_ExcludedPath() throws IOException {
    // given
    var workspaceUri = Absolute.uri(tempDir.toUri());
    WorkspaceContextHolder.run(workspaceUri, () -> {
      var wsCtx = workspaceServerContext();
      wsCtx.setConfigurationRoot(tempDir);
      wsCtx.getLanguageServerConfiguration().setExcludePaths(List.of(".git"));
    });

    var excludedDir = tempDir.resolve(".git").toFile();
    assertThat(excludedDir.mkdirs()).isTrue();
    var testFile = new File(excludedDir, "excluded_fileops.bsl");
    FileUtils.copyFile(FIXTURE_BSL, testFile);
    var uri = Absolute.uri(testFile.toURI());

    var params = new CreateFilesParams(List.of(new FileCreate(uri.toString())));

    // when
    workspaceService.didCreateFiles(params);

    // then
    await()
      .atMost(Duration.ofSeconds(2))
      .during(Duration.ofMillis(300))
      .until(() -> workspaceServerContext().getDocument(uri) == null);
  }

  @Test
  void testDidDeleteFiles_RemovesDocument() throws IOException {
    // given
    var testFile = createTestFile("deleted_via_fileops.bsl");
    var uri = Absolute.uri(testFile.toURI());

    var ctx = workspaceServerContext();
    var documentContext = ctx.addDocument(uri);
    ctx.rebuildDocument(documentContext);
    ctx.tryClearDocument(documentContext);

    assertThat(ctx.getDocument(uri)).isNotNull();

    var params = new DeleteFilesParams(List.of(new FileDelete(uri.toString())));

    // when
    workspaceService.didDeleteFiles(params);
    await().until(() -> workspaceServerContext().getDocument(uri) == null);

    // then
    assertThat(workspaceServerContext().getDocument(uri)).isNull();
  }

  /**
   * При удалении каталога через didDeleteFiles присылается один URI каталога без вложенных файлов.
   * Все документы внутри каталога должны быть выгружены, а каталог-«тёзка» — остаться.
   */
  @Test
  void testDidDeleteFiles_Folder() throws IOException {
    // given
    var objectModule = createTestFile("Catalogs/Wares/Ext/ObjectModule.bsl");
    var namesakeModule = createTestFile("Catalogs/WaresArchive/Ext/ObjectModule.bsl");

    var objectModuleUri = Absolute.uri(objectModule.toURI());
    var namesakeModuleUri = Absolute.uri(namesakeModule.toURI());

    var ctx = workspaceServerContext();
    for (var uri : List.of(objectModuleUri, namesakeModuleUri)) {
      var documentContext = ctx.addDocument(uri);
      ctx.rebuildDocument(documentContext);
      ctx.tryClearDocument(documentContext);
    }

    var deletedFolder = tempDir.resolve("Catalogs").resolve("Wares").toFile();
    FileUtils.deleteDirectory(deletedFolder);
    var folderUri = Absolute.uri(deletedFolder.toURI());

    var params = new DeleteFilesParams(List.of(new FileDelete(folderUri.toString())));

    // when
    workspaceService.didDeleteFiles(params);
    await().until(() -> ctx.getDocument(objectModuleUri) == null);

    // then
    assertThat(ctx.getDocument(objectModuleUri)).isNull();
    assertThat(ctx.getDocument(namesakeModuleUri)).isNotNull();
  }

  @Test
  void testDidRenameFiles_MovesDocument() throws IOException {
    // given
    var oldFile = createTestFile("rename_old.bsl");
    var oldUri = Absolute.uri(oldFile.toURI());

    var ctx = workspaceServerContext();
    var documentContext = ctx.addDocument(oldUri);
    ctx.rebuildDocument(documentContext);
    ctx.tryClearDocument(documentContext);

    var newFile = tempDir.resolve("rename_new.bsl").toFile();
    FileUtils.moveFile(oldFile, newFile);
    var newUri = Absolute.uri(newFile.toURI());

    var fileRename = new FileRename(oldUri.toString(), newUri.toString());
    var params = new RenameFilesParams(List.of(fileRename));

    // when
    workspaceService.didRenameFiles(params);
    await().until(() -> workspaceServerContext().getDocument(newUri) != null
      && workspaceServerContext().getDocument(oldUri) == null);

    // then
    assertThat(workspaceServerContext().getDocument(oldUri)).isNull();
    assertThat(workspaceServerContext().getDocument(newUri)).isNotNull();
  }

  /**
   * Клиенты (VS Code) при создании каталога присылают одно событие с URI каталога без событий
   * по вложенным файлам. Все BSL/OS-файлы внутри каталога должны быть добавлены в контекст.
   */
  @Test
  void testDidCreateFiles_Folder() throws IOException {
    // given
    var objectModule = createTestFile("Catalogs/Items/Ext/ObjectModule.bsl");
    var formModule = createTestFile("Catalogs/Items/Forms/ItemForm/Ext/Form/Module.bsl");

    var objectModuleUri = Absolute.uri(objectModule.toURI());
    var formModuleUri = Absolute.uri(formModule.toURI());

    var ctx = workspaceServerContext();
    assertThat(ctx.getDocument(objectModuleUri)).isNull();
    assertThat(ctx.getDocument(formModuleUri)).isNull();

    var createdFolder = tempDir.resolve("Catalogs").resolve("Items").toFile();
    var folderUri = Absolute.uri(createdFolder.toURI());

    var params = new CreateFilesParams(List.of(new FileCreate(folderUri.toString())));

    // when
    workspaceService.didCreateFiles(params);
    await().until(() -> ctx.getDocument(objectModuleUri) != null && ctx.getDocument(formModuleUri) != null);

    // then
    assertThat(ctx.getDocument(objectModuleUri)).isNotNull();
    assertThat(ctx.getDocument(formModuleUri)).isNotNull();
  }

  /**
   * При переименовании каталога присылается один FileRename с URI каталога без вложенных файлов.
   * Документы внутри каталога должны появиться в контексте по новым URI и исчезнуть по старым.
   */
  @Test
  void testDidRenameFiles_Folder() throws IOException {
    // given
    var oldObjectModule = createTestFile("Catalogs/Orders/Ext/ObjectModule.bsl");
    var oldFormModule = createTestFile("Catalogs/Orders/Forms/ItemForm/Ext/Form/Module.bsl");

    var oldObjectModuleUri = Absolute.uri(oldObjectModule.toURI());
    var oldFormModuleUri = Absolute.uri(oldFormModule.toURI());

    var ctx = workspaceServerContext();
    for (var uri : List.of(oldObjectModuleUri, oldFormModuleUri)) {
      var documentContext = ctx.addDocument(uri);
      ctx.rebuildDocument(documentContext);
      ctx.tryClearDocument(documentContext);
    }

    var oldFolder = tempDir.resolve("Catalogs").resolve("Orders").toFile();
    var newFolder = tempDir.resolve("Catalogs").resolve("Documents").toFile();
    FileUtils.moveDirectory(oldFolder, newFolder);

    var oldFolderUri = Absolute.uri(oldFolder.toURI());
    var newFolderUri = Absolute.uri(newFolder.toURI());

    var newObjectModuleUri = Absolute.uri(newFolder.toPath()
      .resolve("Ext").resolve("ObjectModule.bsl").toUri());
    var newFormModuleUri = Absolute.uri(newFolder.toPath()
      .resolve("Forms").resolve("ItemForm").resolve("Ext").resolve("Form").resolve("Module.bsl").toUri());

    var params = new RenameFilesParams(List.of(
      new FileRename(oldFolderUri.toString(), newFolderUri.toString())
    ));

    // when
    workspaceService.didRenameFiles(params);
    await().until(() -> ctx.getDocument(newObjectModuleUri) != null
      && ctx.getDocument(newFormModuleUri) != null
      && ctx.getDocument(oldObjectModuleUri) == null
      && ctx.getDocument(oldFormModuleUri) == null);

    // then
    assertThat(ctx.getDocument(oldObjectModuleUri)).isNull();
    assertThat(ctx.getDocument(oldFormModuleUri)).isNull();
    assertThat(ctx.getDocument(newObjectModuleUri)).isNotNull();
    assertThat(ctx.getDocument(newFormModuleUri)).isNotNull();
  }

  /**
   * Раздельные уведомления didDeleteFiles и didCreateFiles по одному URI обрабатываются
   * последовательно в порядке поступления внутри workspace: пересозданный закрытый документ
   * остаётся в контексте.
   */
  @Test
  void separateDeleteAndCreateNotificationsKeepRecreatedClosedDocument() throws IOException {
    // given
    var testFile = createTestFile("recreated_closed.bsl");
    var uri = Absolute.uri(testFile.toURI());
    var marker = createTestFile("recreated_closed_marker.bsl");
    var markerUri = Absolute.uri(marker.toURI());

    var ctx = workspaceServerContext();
    var initial = ctx.addDocument(uri);
    ctx.rebuildDocument(initial);
    ctx.tryClearDocument(initial);

    // when
    workspaceService.didDeleteFiles(new DeleteFilesParams(List.of(new FileDelete(uri.toString()))));
    workspaceService.didCreateFiles(new CreateFilesParams(List.of(
      new FileCreate(uri.toString()),
      new FileCreate(markerUri.toString())
    )));
    await().until(() -> ctx.getDocument(markerUri) != null);

    // then
    var recreated = ctx.getDocument(uri);
    assertThat(recreated).isNotNull().isNotSameAs(initial);
    assertThat(ctx.isDocumentOpened(recreated)).isFalse();
  }

  /**
   * Если вложенный workspace удалён посреди уже запущенного батча файловых событий,
   * оставшиеся действия перенаправляются в уже существовавший охватывающий workspace,
   * а в documentIndex не остаётся ссылок на удалённый контекст.
   */
  @Test
  void removingNestedWorkspaceMidBatchReroutesEventsToEnclosingWorkspace() throws IOException {
    // given
    var enclosingContext = workspaceServerContext();
    var nestedDir = tempDir.resolve("nested");
    Files.createDirectories(nestedDir);
    var nestedFolder = new WorkspaceFolder(nestedDir.toUri().toString(), "nested-workspace");
    var nestedContext = serverContextProvider.addWorkspace(nestedFolder);
    nestedContext.awaitPreparation();

    var blockerFile = createTestFile("nested/blocker.bsl");
    var blockerUri = Absolute.uri(blockerFile.toURI());
    var targetFile = createTestFile("nested/target.bsl");
    var targetUri = Absolute.uri(targetFile.toURI());

    var nestedWorkspaceUri = nestedContext.getWorkspaceUri();
    WorkspaceContextHolder.run(nestedWorkspaceUri, () -> {
      nestedContext.addDocument(blockerUri);
      nestedContext.addDocument(targetUri);
    });

    var blockerLock = (ReentrantReadWriteLock) nestedContext.getDocumentLock(blockerUri);
    CompletableFuture<Void> removeFuture;
    blockerLock.writeLock().lock();
    try {
      // when
      workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
        new FileEvent(blockerUri.toString(), FileChangeType.Changed),
        new FileEvent(targetUri.toString(), FileChangeType.Changed)
      )));
      await().until(blockerLock::hasQueuedThreads);

      removeFuture = CompletableFuture.runAsync(() -> serverContextProvider.removeWorkspace(nestedFolder));
      await().until(nestedContext::isClearing);
    } finally {
      blockerLock.writeLock().unlock();
    }
    removeFuture.join();

    // then
    await().until(() -> enclosingContext.getDocument(blockerUri) != null
      && enclosingContext.getDocument(targetUri) != null);
    assertThat(nestedContext.getDocuments()).isEmpty();
    assertThat(serverContextProvider.getServerContext(blockerUri)).containsSame(enclosingContext);
    assertThat(serverContextProvider.getServerContext(targetUri)).containsSame(enclosingContext);
  }

  /**
   * Если корень workspace удалён и зарегистрирован заново посреди уже запущенного батча,
   * события старого контекста не затрагивают замещающий контекст и не загрязняют documentIndex.
   */
  @Test
  void replacingSameWorkspaceRootMidBatchSkipsPreReplacementEvents() throws IOException {
    // given
    var oldContext = workspaceServerContext();
    var workspaceFolder = new WorkspaceFolder(tempDir.toUri().toString(), "test-workspace");
    var blockerFile = createTestFile("replace_blocker.bsl");
    var blockerUri = Absolute.uri(blockerFile.toURI());
    var targetFile = createTestFile("replace_target.bsl");
    var targetUri = Absolute.uri(targetFile.toURI());
    var markerFile = createTestFile("replace_marker.bsl");
    var markerUri = Absolute.uri(markerFile.toURI());

    var blockerLock = (ReentrantReadWriteLock) oldContext.getDocumentLock(blockerUri);
    ServerContext newContext;
    blockerLock.writeLock().lock();
    try {
      // when
      workspaceService.didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(
        new FileEvent(blockerUri.toString(), FileChangeType.Created),
        new FileEvent(targetUri.toString(), FileChangeType.Deleted)
      )));
      await().until(blockerLock::hasQueuedThreads);

      serverContextProvider.removeWorkspace(workspaceFolder);
      newContext = serverContextProvider.addWorkspace(workspaceFolder);
      newContext.awaitPreparation();
      WorkspaceContextHolder.run(newContext.getWorkspaceUri(), () -> {
        var doc = newContext.addDocument(targetUri);
        newContext.rebuildDocument(doc);
        newContext.tryClearDocument(doc);
      });
    } finally {
      blockerLock.writeLock().unlock();
    }

    workspaceService.didCreateFiles(new CreateFilesParams(List.of(new FileCreate(markerUri.toString()))));
    await().until(() -> newContext.getDocument(markerUri) != null);

    // then
    assertThat(newContext.getDocument(targetUri)).isNotNull();
    assertThat(oldContext.getDocuments()).isEmpty();
    assertThat(serverContextProvider.getServerContext(blockerUri)).containsSame(newContext);
  }

  /**
   * Переименование файла между двумя разными workspace удаляет исходный документ
   * раньше, чем индексирует файл в целевом workspace.
   */
  @Test
  void crossWorkspaceRenameDeletesSourceBeforeIndexingDestination(@TempDir Path secondRoot) throws IOException {
    // given
    var firstContext = workspaceServerContext();
    var secondFolder = new WorkspaceFolder(secondRoot.toUri().toString(), "second-workspace");
    var secondContext = serverContextProvider.addWorkspace(secondFolder);
    secondContext.awaitPreparation();

    var sourceFile = createTestFile("cross_source.bsl");
    var oldUri = Absolute.uri(sourceFile.toURI());
    var initial = firstContext.addDocument(oldUri);
    firstContext.rebuildDocument(initial);
    firstContext.tryClearDocument(initial);

    var destFile = secondRoot.resolve("cross_dest.bsl").toFile();
    FileUtils.moveFile(sourceFile, destFile);
    var newUri = Absolute.uri(destFile.toURI());

    var sourceLock = (ReentrantReadWriteLock) firstContext.getDocumentLock(oldUri);
    sourceLock.writeLock().lock();
    try {
      // when
      workspaceService.didRenameFiles(new RenameFilesParams(List.of(
        new FileRename(oldUri.toString(), newUri.toString())
      )));
      await().until(sourceLock::hasQueuedThreads);

      // then — пока удаление в исходном workspace не завершилось, целевой не индексирует файл
      assertThat(secondContext.getDocumentNoLock(newUri)).isNull();
    } finally {
      sourceLock.writeLock().unlock();
    }

    await().until(() -> firstContext.getDocument(oldUri) == null
      && secondContext.getDocument(newUri) != null);
    assertThat(firstContext.getDocument(oldUri)).isNull();
    assertThat(secondContext.getDocument(newUri)).isNotNull();
  }

  private ServerContext workspaceServerContext() {
    return serverContextProvider.getServerContext(Absolute.uri(tempDir.toUri())).orElseThrow();
  }

  /**
   * Создаёт временный BSL-файл из фикстуры {@code cli/test.bsl}.
   *
   * @param fileName имя файла во временном каталоге
   * @return созданный файл
   */
  private File createTestFile(String fileName) throws IOException {
    var file = tempDir.resolve(fileName).toFile();
    FileUtils.copyFile(FIXTURE_BSL, file);
    return file;
  }
}

