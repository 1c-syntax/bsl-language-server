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

import com.github._1c_syntax.bsl.languageserver.completion.CompletionData;
import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.configuration.diagnostics.ComputeTrigger;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.DocumentState;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentAddedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentClosedEvent;
import com.github._1c_syntax.bsl.languageserver.events.WorkspaceRemovedEvent;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.jsonrpc.DiagnosticParams;
import com.github._1c_syntax.bsl.languageserver.client.ClientCapabilitiesHolder;
import com.github._1c_syntax.bsl.languageserver.providers.CompletionProvider;
import com.github._1c_syntax.bsl.languageserver.providers.DefinitionProvider;
import com.github._1c_syntax.bsl.languageserver.providers.DiagnosticProvider;
import com.github._1c_syntax.bsl.languageserver.providers.HoverProvider;
import com.github._1c_syntax.bsl.languageserver.providers.LinkedEditingRangeProvider;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.utils.Absolute;
import org.apache.commons.io.FileUtils;
import org.eclipse.lsp4j.CallHierarchyIncomingCallsParams;
import org.eclipse.lsp4j.CallHierarchyItem;
import org.eclipse.lsp4j.CallHierarchyOutgoingCallsParams;
import org.eclipse.lsp4j.CallHierarchyPrepareParams;
import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.CodeActionContext;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.CodeLensParams;
import org.eclipse.lsp4j.ColorPresentationParams;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.DiagnosticCapabilities;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentColorParams;
import org.eclipse.lsp4j.DocumentDiagnosticParams;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.DocumentHighlightParams;
import org.eclipse.lsp4j.DocumentLinkParams;
import org.eclipse.lsp4j.DocumentRangeFormattingParams;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.FoldingRangeRequestParams;
import org.eclipse.lsp4j.FormattingOptions;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.ImplementationParams;
import org.eclipse.lsp4j.InlayHintParams;
import org.eclipse.lsp4j.LinkedEditingRangeParams;
import org.eclipse.lsp4j.LinkedEditingRanges;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.PrepareRenameParams;
import org.eclipse.lsp4j.ReferenceContext;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.RenameParams;
import org.eclipse.lsp4j.SelectionRangeParams;
import org.eclipse.lsp4j.SemanticTokensDeltaParams;
import org.eclipse.lsp4j.SemanticTokensParams;
import org.eclipse.lsp4j.SemanticTokensRangeParams;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentClientCapabilities;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.TypeHierarchyItem;
import org.eclipse.lsp4j.TypeHierarchyPrepareParams;
import org.eclipse.lsp4j.TypeHierarchySubtypesParams;
import org.eclipse.lsp4j.TypeHierarchySupertypesParams;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.WorkspaceFoldersChangeEvent;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
// didOpen/didChange-тесты оставляют документ в индексе провайдера; *UnknownFile-тесты
// предполагают, что фикстура НЕ открыта. Per-method liteCleanup сбрасывает workspace-state
// между методами, изолируя интра-классовые мутации.
@CleanupContextBeforeClassAndAfterEachTestMethod
class BSLTextDocumentServiceTest {

  /**
   * Workspace тестов — каталог с единственной .bsl-фикстурой, а не весь
   * {@code src/test/resources}.
   * <p>
   * Per-method cleanup сносит workspace после каждого тест-метода, поэтому {@code @BeforeEach}
   * регистрирует его заново — а регистрация индексирует OneScript-библиотеки workspace'а
   * (чтение + полный разбор каждого .os). На всём {@code src/test/resources} это ~90 файлов
   * на каждый из 70+ методов: класс становился самым долгим в сборке (на windows-раннере
   * ~5.5 мин, треть времени всех тестов). Узкий каталог оставляет индексацию пустой.
   * <p>
   * Тестам, которым нужны настоящие .os-библиотеки, см. {@link OScriptRouting} — они
   * регистрируют только каталоги нужных библиотек.
   */
  private static final String WORKSPACE_PATH = "./src/test/resources/lsp/text-document-service";

  @Autowired
  private BSLTextDocumentService textDocumentService;
  @MockitoSpyBean(name = "textDocumentServiceExecutor")
  private AsyncTaskExecutor textRequestExecutor;
  @Autowired
  private BSLWorkspaceService workspaceService;
  @Autowired
  private ServerContextProvider serverContextProvider;
  @Autowired
  private ConfigurableApplicationContext applicationContext;
  @MockitoSpyBean
  private DiagnosticProvider diagnosticProvider;
  @MockitoSpyBean
  private ClientCapabilitiesHolder clientCapabilitiesHolder;
  @MockitoSpyBean
  private HoverProvider hoverProvider;
  @MockitoSpyBean
  private DefinitionProvider definitionProvider;
  @MockitoSpyBean
  private LinkedEditingRangeProvider linkedEditingRangeProvider;
  @MockitoSpyBean
  private CompletionProvider completionProvider;

  @BeforeEach
  void setUp() {
    // Register workspace for test resources
    var workspacePath = new File(WORKSPACE_PATH).getAbsoluteFile();
    var workspaceFolder = new WorkspaceFolder(workspacePath.toURI().toString(), "test-workspace");
    serverContextProvider.addWorkspace(workspaceFolder).awaitPreparation();
  }

  private static URI expectedWorkspaceUri() {
    return Absolute.uri(new File(WORKSPACE_PATH).getAbsoluteFile().toURI());
  }

  @Test
  void opensDocumentsInFallbackWhileLastFolderIsBeingRemoved() throws IOException {
    var workspaceUri = expectedWorkspaceUri();
    var closing = serverContextProvider.getServerContext(workspaceUri).orElseThrow();
    var item = getTextDocumentItem();
    var uri = Absolute.uri(item.getUri());
    WorkspaceContextHolder.run(workspaceUri, () -> closing.addDocument(uri));

    var entered = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var removed = new CompletableFuture<Void>();
    var listener = GenericApplicationListener.forEventType(WorkspaceRemovedEvent.class, event -> {
      if (workspaceUri.equals(Absolute.uri(event.getWorkspaceUri()))) {
        removed.complete(null);
      }
    });
    applicationContext.addApplicationListener(listener);
    var work = CompletableFuture.runAsync(() -> closing.runBackgroundWork(() -> {
      entered.complete(null);
      assertThat(release).succeedsWithin(Duration.ofSeconds(10));
    }));

    var folder = new WorkspaceFolder(workspaceUri.toString(), "test-workspace");
    var change = new DidChangeWorkspaceFoldersParams(new WorkspaceFoldersChangeEvent(List.of(), List.of(folder)));
    try {
      assertThat(entered).succeedsWithin(Duration.ofSeconds(10));
      workspaceService.didChangeWorkspaceFolders(change);
      await().atMost(Duration.ofSeconds(10)).until(closing::isBackgroundWorkStopped);
      assertThat(removed).isNotDone();

      textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
      var document = serverContextProvider.getDocument(uri).orElseThrow();
      assertThat(document.getServerContext().getWorkspaceUri()).isEqualTo(ServerContextProvider.DEFAULT_WORKSPACE_URI);

      var untitled = new TextDocumentItem("untitled:DuringRemoval", "bsl", 1, "A = 0;");
      textDocumentService.didOpen(new DidOpenTextDocumentParams(untitled));
      var untitledDocument = serverContextProvider.getDocumentUnsafe(untitled.getUri()).orElseThrow();
      assertThat(untitledDocument.getServerContext()).isSameAs(document.getServerContext());
    } finally {
      release.complete(null);
      try {
        assertThat(work).succeedsWithin(Duration.ofSeconds(10));
        assertThat(removed).succeedsWithin(Duration.ofSeconds(10));
      } finally {
        applicationContext.removeApplicationListener(listener);
      }
    }

    var changeParams = new DidChangeTextDocumentParams(
      new VersionedTextDocumentIdentifier(item.getUri(), 2),
      List.of(new TextDocumentContentChangeEvent("A = 1;"))
    );
    textDocumentService.didChange(changeParams);
    await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
      assertThat(serverContextProvider.getDocument(uri).orElseThrow().getVersion()).isEqualTo(2)
    );
  }

  @Test
  void workspaceRemovalWaitsForDocumentChangeAlreadyInProgress() throws IOException {
    var item = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
    var document = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow();
    var context = document.getServerContext();
    var entered = new CompletableFuture<Void>();
    var resumeChange = new CompletableFuture<Void>();
    var listener = GenericApplicationListener.forEventType(DocumentContextContentChangedEvent.class, event -> {
      if (event.getSource() == document && event.isContentChanged()) {
        entered.complete(null);
        resumeChange.orTimeout(10, TimeUnit.SECONDS).join();
      }
    });
    applicationContext.addApplicationListener(listener);

    var folder = new WorkspaceFolder(context.getWorkspaceUri().toString(), "test-workspace");
    CompletableFuture<Void> removal = null;
    try {
      var change = new DidChangeTextDocumentParams(
        new VersionedTextDocumentIdentifier(item.getUri(), 2),
        List.of(new TextDocumentContentChangeEvent("A = 1;"))
      );
      textDocumentService.didChange(change);
      assertThat(entered).succeedsWithin(Duration.ofSeconds(10));

      var pendingRemoval = CompletableFuture.runAsync(() -> serverContextProvider.removeWorkspace(folder));
      removal = pendingRemoval;
      await().atMost(Duration.ofSeconds(10)).until(context::isBackgroundWorkStopped);
      await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !pendingRemoval.isDone());
    } finally {
      resumeChange.complete(null);
      try {
        if (removal != null) {
          assertThat(removal).succeedsWithin(Duration.ofSeconds(10));
        }
      } finally {
        applicationContext.removeApplicationListener(listener);
      }
    }

    assertThat(context.getDocuments()).isEmpty();
  }

  @Test
  void workspaceRemovalWaitsUntilAnAcceptedChangeIsQueued() throws IOException {
    var item = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
    var context = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow().getServerContext();

    var copyingChanges = new CompletableFuture<Void>();
    var resumeSubmission = new CompletableFuture<Void>();
    var replacement = List.of(new TextDocumentContentChangeEvent("A = 2;"));
    var changes = new AbstractList<TextDocumentContentChangeEvent>() {
      @Override
      public TextDocumentContentChangeEvent get(int index) {
        copyingChanges.complete(null);
        resumeSubmission.orTimeout(10, TimeUnit.SECONDS).join();
        return replacement.get(index);
      }

      @Override
      public int size() {
        return replacement.size();
      }
    };
    var notification = new DidChangeTextDocumentParams(
      new VersionedTextDocumentIdentifier(item.getUri(), 2), changes
    );
    var change = CompletableFuture.runAsync(() -> textDocumentService.didChange(notification));
    var folder = new WorkspaceFolder(context.getWorkspaceUri().toString(), "test-workspace");
    CompletableFuture<Void> removal = null;
    CompletableFuture<?> hover;
    try {
      assertThat(copyingChanges).succeedsWithin(Duration.ofSeconds(10));
      hover = textDocumentService.hover(new HoverParams(getTextDocumentIdentifier(), new Position(0, 0)));
      assertThat(hover).isNotDone();

      var pendingRemoval = CompletableFuture.runAsync(() -> serverContextProvider.removeWorkspace(folder));
      removal = pendingRemoval;

      await().atMost(Duration.ofSeconds(10)).until(context::isBackgroundWorkStopped);
      await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !pendingRemoval.isDone());
    } finally {
      resumeSubmission.complete(null);
      assertThat(change).succeedsWithin(Duration.ofSeconds(10));
      if (removal != null) {
        assertThat(removal).succeedsWithin(Duration.ofSeconds(10));
      }
    }

    assertThatThrownBy(() -> hover.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(CancellationException.class);
    assertThat(context.getDocuments()).isEmpty();
  }

  @Test
  void didOpenRetriesWhenRetirementStartsBeforeTheAddEventIsIndexed() {
    var item = new TextDocumentItem("untitled:OpenDuringRetirement", "bsl", 1, "Перем Буфер;");
    var uri = Absolute.uri(item.getUri());
    var retiring = serverContextProvider.resolveContextForDocument(uri);
    var folder = new WorkspaceFolder(retiring.getWorkspaceUri().toString(), "test-workspace");
    var entered = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var listener = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return ServerContextDocumentAddedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        if (event instanceof ServerContextDocumentAddedEvent added && added.getSource() == retiring
          && uri.equals(added.getUri())) {
          entered.complete(null);
          release.orTimeout(10, TimeUnit.SECONDS).join();
        }
      }
    };
    applicationContext.addApplicationListener(listener);
    try {
      var opening = CompletableFuture.runAsync(() -> textDocumentService.didOpen(new DidOpenTextDocumentParams(item)));
      assertThat(entered).succeedsWithin(Duration.ofSeconds(10));
      var removal = CompletableFuture.runAsync(() -> serverContextProvider.removeWorkspaceKeepingFallback(folder));
      await().atMost(Duration.ofSeconds(10)).until(retiring::isBackgroundWorkStopped);
      release.complete(null);

      assertThat(opening).succeedsWithin(Duration.ofSeconds(10));
      assertThat(removal).succeedsWithin(Duration.ofSeconds(10));
      var reopened = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow();
      assertThat(reopened.getServerContext().getWorkspaceUri()).isEqualTo(ServerContextProvider.DEFAULT_WORKSPACE_URI);
      assertThat(reopened.getContent()).isEqualTo(item.getText());
      assertThat(reopened.getVersion()).isEqualTo(item.getVersion());
      assertThat(retiring.getDocuments()).isEmpty();
    } finally {
      release.complete(null);
      applicationContext.removeApplicationListener(listener);
    }
  }

  @Test
  void didOpenRetriesInFallbackWhenWorkspaceStopsDuringLockWait() throws IOException {
    var item = getTextDocumentItem();
    var uri = Absolute.uri(item.getUri());
    var retiring = serverContextProvider.getServerContext(uri).orElseThrow();
    var folder = new WorkspaceFolder(retiring.getWorkspaceUri().toString(), "test-workspace");
    var lock = (ReentrantReadWriteLock) retiring.getDocumentLock(uri);

    CompletableFuture<Void> opening;
    CompletableFuture<Void> removal;
    lock.writeLock().lock();
    try {
      opening = CompletableFuture.runAsync(() -> textDocumentService.didOpen(new DidOpenTextDocumentParams(item)));
      await().atMost(Duration.ofSeconds(10)).until(lock::hasQueuedThreads);

      removal = CompletableFuture.runAsync(() -> serverContextProvider.removeWorkspaceKeepingFallback(folder));
      await().atMost(Duration.ofSeconds(10)).until(retiring::isBackgroundWorkStopped);
    } finally {
      lock.writeLock().unlock();
    }

    assertThat(opening).succeedsWithin(Duration.ofSeconds(10));
    assertThat(removal).succeedsWithin(Duration.ofSeconds(10));
    var opened = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow();
    assertThat(opened.getServerContext().getWorkspaceUri()).isEqualTo(ServerContextProvider.DEFAULT_WORKSPACE_URI);
    assertThat(opened.getVersion()).isEqualTo(item.getVersion());
    assertThat(retiring.getDocuments()).isEmpty();
  }

  @Test
  void aQueuedEditorRequestIsCancelledAfterWorkspaceRemoval() throws IOException {
    var item = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
    var context = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow().getServerContext();
    var folder = new WorkspaceFolder(context.getWorkspaceUri().toString(), "test-workspace");

    var queued = new CompletableFuture<Runnable>();
    doAnswer(invocation -> {
      queued.complete(invocation.getArgument(0, Runnable.class));
      return null;
    }).when(textRequestExecutor).execute(any(Runnable.class));
    var hover = textDocumentService.hover(new HoverParams(getTextDocumentIdentifier(), new Position(0, 0)));
    assertThat(queued).succeedsWithin(Duration.ofSeconds(10));
    assertThat(hover).isNotDone();

    serverContextProvider.removeWorkspace(folder);
    queued.join().run();

    assertThatThrownBy(() -> hover.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(CancellationException.class);
  }

  /**
   * Воспроизводит ScopeNotActiveException из Sentry:
   * didOpen вызывает openDocument → rebuildDocument синхронно на LSP-треде без workspace-контекста,
   * из-за чего workspace-scoped proxy beans не резолвятся в @EventListener при DocumentContextContentChangedEvent.
   */
  @Test
  void didOpen_setsWorkspaceContextForEventListeners() throws IOException {
    var capturedWorkspaceUri = new AtomicReference<URI>();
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
        capturedWorkspaceUri.compareAndSet(null, WorkspaceContextHolder.get());
      }
    };
    applicationContext.addApplicationListener(listener);

    try {
      textDocumentService.didOpen(new DidOpenTextDocumentParams(getTextDocumentItem()));

      var expectedWorkspaceUri = expectedWorkspaceUri();
      assertThat(capturedWorkspaceUri.get())
        .as("Workspace context must be set when DocumentContextContentChangedEvent fires during didOpen "
          + "(otherwise workspace-scoped beans like AnnotationRepository cannot be resolved)")
        .isNotNull()
        .isEqualTo(expectedWorkspaceUri);
    } finally {
      applicationContext.removeApplicationListener(listener);
    }
  }

  @Test
  void didOpen() throws IOException {
    doOpen();
  }

  @Test
  void didChange() throws IOException {

    final File testFile = getTestFile();

    DidChangeTextDocumentParams params = new DidChangeTextDocumentParams();

    params.setTextDocument(new VersionedTextDocumentIdentifier(testFile.toURI().toString(), 1));

    String fileContent = FileUtils.readFileToString(testFile, StandardCharsets.UTF_8);
    TextDocumentContentChangeEvent changeEvent = new TextDocumentContentChangeEvent(fileContent);

    List<TextDocumentContentChangeEvent> contentChanges = new ArrayList<>();
    contentChanges.add(changeEvent);
    params.setContentChanges(contentChanges);

    textDocumentService.didChange(params);
  }

  @Test
  void didChangeIncremental() throws IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    var maybeDocument = serverContextProvider.getDocumentUnsafe(textDocumentItem.getUri());
    assertThat(maybeDocument).isPresent();
    var documentContext = maybeDocument.get();

    // when - incremental change: insert text at position
    var params = new DidChangeTextDocumentParams();
    var uriString = textDocumentItem.getUri();
    params.setTextDocument(new VersionedTextDocumentIdentifier(uriString, 2));

    var range = Ranges.create(0, 0, 0, 0);
    var changeEvent = new TextDocumentContentChangeEvent(range, "// Комментарий\n");
    List<TextDocumentContentChangeEvent> contentChanges = new ArrayList<>();
    contentChanges.add(changeEvent);
    params.setContentChanges(contentChanges);

    // then - should not throw exception
    textDocumentService.didChange(params);

    await().atMost(Duration.ofSeconds(2))
      .untilAsserted(() -> assertThat(documentContext.getContent()).startsWith("// Комментарий"));
  }

  @Test
  void didChangeIncrementalMultipleChanges() throws IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    var maybeDocument = serverContextProvider.getDocumentUnsafe(textDocumentItem.getUri());
    assertThat(maybeDocument).isPresent();
    var documentContext = maybeDocument.get();

    // when - multiple incremental changes
    var params = new DidChangeTextDocumentParams();
    var uriString = textDocumentItem.getUri();
    params.setTextDocument(new VersionedTextDocumentIdentifier(uriString, 2));

    List<TextDocumentContentChangeEvent> contentChanges = new ArrayList<>();
    
    // First change: insert at beginning
    var range1 = Ranges.create(0, 0, 0, 0);
    contentChanges.add(new TextDocumentContentChangeEvent(range1, "// Comment 1\n"));
    
    // Second change: replace some text
    var range2 = Ranges.create(1, 0, 1, 10);
    contentChanges.add(new TextDocumentContentChangeEvent(range2, "Replaced"));

    params.setContentChanges(contentChanges);

    // then - should not throw exception
    textDocumentService.didChange(params);

    await().atMost(Duration.ofSeconds(2))
      .untilAsserted(() -> assertThat(documentContext.getContent()).contains("Replaced"));
  }

  @Test
  void didChangeIncrementalDelete() throws IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    var maybeDocument = serverContextProvider.getDocumentUnsafe(textDocumentItem.getUri());
    assertThat(maybeDocument).isPresent();
    var documentContext = maybeDocument.get();

    // when - incremental change: delete text
    var params = new DidChangeTextDocumentParams();
    var uriString = textDocumentItem.getUri();
    params.setTextDocument(new VersionedTextDocumentIdentifier(uriString, 2));

    var range = Ranges.create(0, 0, 0, 5);
    var changeEvent = new TextDocumentContentChangeEvent(range, "");
    List<TextDocumentContentChangeEvent> contentChanges = new ArrayList<>();
    contentChanges.add(changeEvent);
    params.setContentChanges(contentChanges);

    // then - should not throw exception
    textDocumentService.didChange(params);

    await().atMost(Duration.ofSeconds(2))
      .untilAsserted(() -> assertThat(documentContext.getContent()).doesNotStartWith(textDocumentItem.getText().substring(0, 5)));
  }

  @Test
  void didCloseLeavesTheOpenedDocumentForRetirementIfAdmissionIsRejected() throws IOException {
    var item = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
    var document = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow();
    var retiring = document.getServerContext();
    retiring.stopBackgroundWork();

    textDocumentService.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(item.getUri())));

    assertThat(retiring.isDocumentOpened(document)).isTrue();
  }

  @Test
  void workspaceRetirementWaitsForAnAdmittedDidClose() throws IOException {
    var item = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
    var document = serverContextProvider.getDocumentUnsafe(item.getUri()).orElseThrow();
    var retiring = document.getServerContext();
    var folder = new WorkspaceFolder(retiring.getWorkspaceUri().toString(), "test-workspace");
    var entered = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var listener = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return ServerContextDocumentClosedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        if (event.getSource() == retiring) {
          entered.complete(null);
          release.orTimeout(10, TimeUnit.SECONDS).join();
        }
      }
    };
    applicationContext.addApplicationListener(listener);
    try {
      var closing = CompletableFuture.runAsync(() -> textDocumentService.didClose(
        new DidCloseTextDocumentParams(new TextDocumentIdentifier(item.getUri()))));
      assertThat(entered).succeedsWithin(Duration.ofSeconds(10));
      var removal = CompletableFuture.runAsync(() -> serverContextProvider.removeWorkspaceKeepingFallback(folder));
      await().atMost(Duration.ofSeconds(10)).until(retiring::isBackgroundWorkStopped);
      await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !removal.isDone());
      release.complete(null);
      assertThat(closing).succeedsWithin(Duration.ofSeconds(10));
      assertThat(removal).succeedsWithin(Duration.ofSeconds(10));
      assertThat(retiring.getDocuments()).isEmpty();
    } finally {
      release.complete(null);
      applicationContext.removeApplicationListener(listener);
    }
  }

  @Test
  void didClose() {
    DidCloseTextDocumentParams params = new DidCloseTextDocumentParams();
    params.setTextDocument(getTextDocumentIdentifier());
    textDocumentService.didClose(params);
  }

  /**
   * Воспроизводит warning из рантайма: didClose приходит с потока диспетчеризации LSP4J
   * без установленного workspace-контекста, из-за чего workspace-scoped proxy beans
   * (per-URI индексы) не резолвятся в @EventListener при ServerContextDocumentClosedEvent
   * и молча теряют событие закрытия документа.
   */
  @Test
  void didClose_setsWorkspaceContextForEventListeners() throws IOException {
    // given — открытый документ
    textDocumentService.didOpen(new DidOpenTextDocumentParams(getTextDocumentItem()));

    var capturedWorkspaceUri = new AtomicReference<URI>();
    var listener = new SmartApplicationListener() {
      @Override
      public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        return ServerContextDocumentClosedEvent.class.isAssignableFrom(eventType);
      }

      @Override
      public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
      }

      @Override
      public void onApplicationEvent(ApplicationEvent event) {
        capturedWorkspaceUri.compareAndSet(null, WorkspaceContextHolder.get());
      }
    };
    applicationContext.addApplicationListener(listener);

    try {
      var params = new DidCloseTextDocumentParams(getTextDocumentIdentifier());
      textDocumentService.didClose(params);

      var expectedWorkspaceUri = expectedWorkspaceUri();
      assertThat(capturedWorkspaceUri.get())
        .as("Workspace context must be set when ServerContextDocumentClosedEvent fires during didClose "
          + "(otherwise workspace-scoped per-URI indexes cannot be resolved and miss the event)")
        .isNotNull()
        .isEqualTo(expectedWorkspaceUri);
    } finally {
      applicationContext.removeApplicationListener(listener);
    }
  }

  /**
   * Запрос, отправленный до закрытия документа, выполняется уже после него: текста у документа
   * нет. Отвечать нечем — клиент получает «содержимое изменилось», а не NPE.
   */
  @Test
  void requestAfterCloseFailsAsContentModified() throws Exception {
    // given
    textDocumentService.didOpen(new DidOpenTextDocumentParams(getTextDocumentItem()));
    textDocumentService.didClose(new DidCloseTextDocumentParams(getTextDocumentIdentifier()));

    // when
    var result = textDocumentService.foldingRange(new FoldingRangeRequestParams(getTextDocumentIdentifier()));

    // then
    assertThat(result)
      .failsWithin(Duration.ofSeconds(10))
      .withThrowableOfType(ExecutionException.class)
      .havingCause()
      .isInstanceOfSatisfying(ResponseErrorException.class, e ->
        assertThat(e.getResponseError().getCode()).isEqualTo(ResponseErrorCode.ContentModified.getValue()));
  }

  /** Ошибка провайдера, не связанная с текстом, и на закрытом документе доходит до клиента как есть. */
  @Test
  void providerFailureOnClosedDocumentIsNotReportedAsContentModified() throws Exception {
    // given
    textDocumentService.didOpen(new DidOpenTextDocumentParams(getTextDocumentItem()));
    textDocumentService.didClose(new DidCloseTextDocumentParams(getTextDocumentIdentifier()));
    var failure = new IllegalArgumentException("Сбой провайдера");
    doThrow(failure).when(hoverProvider).getHover(any(), any());

    // when
    var result = textDocumentService.hover(new HoverParams(getTextDocumentIdentifier(), new Position(0, 0)));

    // then
    assertThat(result)
      .failsWithin(Duration.ofSeconds(10))
      .withThrowableOfType(ExecutionException.class)
      .havingCause()
      .isSameAs(failure);
  }

  /** Запросу, которому текст не нужен, закрытый документ не мешает, и файл ради него не перечитывается. */
  @Test
  void callHierarchyOfClosedDocumentIsServedWithoutContent(@TempDir Path tempDir) throws Exception {
    // given
    serverContextProvider.addWorkspace(new WorkspaceFolder(tempDir.toUri().toString(), "temp-workspace"))
      .awaitPreparation();
    var file = Files.writeString(tempDir.resolve("Calls.bsl"), """
      Процедура Вызывающая()
          Вызываемая();
      КонецПроцедуры

      Процедура Вызываемая()
      КонецПроцедуры
      """);
    var uri = Absolute.uri(file.toUri());
    var identifier = new TextDocumentIdentifier(uri.toString());
    textDocumentService.didOpen(new DidOpenTextDocumentParams(
      new TextDocumentItem(uri.toString(), "bsl", 1, Files.readString(file))));
    var item = textDocumentService.prepareCallHierarchy(
      new CallHierarchyPrepareParams(identifier, new Position(4, 12))).get().get(0);
    textDocumentService.didClose(new DidCloseTextDocumentParams(identifier));

    // when
    var calls = textDocumentService.callHierarchyIncomingCalls(new CallHierarchyIncomingCallsParams(item)).get();

    // then
    assertThat(calls)
      .extracting(call -> call.getFrom().getName())
      .containsExactly("Вызывающая");
    var serverContext = serverContextProvider.getServerContext(uri).orElseThrow();
    assertThat(serverContext.getDocumentState(serverContext.getDocument(uri))).isEqualTo(DocumentState.WITHOUT_CONTENT);
  }

  /** Закрытие документа посреди запроса к нему ждёт запрос, а не освобождает текст у него из-под ног. */
  @Test
  void didCloseWaitsForRequestInProgress() throws Exception {
    // given: запрос к открытому документу выполняется
    textDocumentService.didOpen(new DidOpenTextDocumentParams(getTextDocumentItem()));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    doAnswer(invocation -> {
      entered.countDown();
      assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
      return invocation.callRealMethod();
    }).when(hoverProvider).getHover(any(), any());
    var hover = textDocumentService.hover(new HoverParams(getTextDocumentIdentifier(), new Position(0, 12)));
    assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

    // when
    var closed = CompletableFuture.runAsync(() ->
      textDocumentService.didClose(new DidCloseTextDocumentParams(getTextDocumentIdentifier())));

    // then: закрытие стоит, пока запрос не доработает, а запрос дорабатывает по тексту документа
    await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !closed.isDone());
    release.countDown();
    assertThat(hover).succeedsWithin(Duration.ofSeconds(10));
    assertThat(closed).succeedsWithin(Duration.ofSeconds(10));
  }

  @Test
  void didCloseWithPendingChanges() throws IOException {
    // given - open a document and make changes
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    var maybeDocument = serverContextProvider.getDocumentUnsafe(textDocumentItem.getUri());
    assertThat(maybeDocument).isPresent();
    var documentContext = maybeDocument.get();
    var maybeContext = serverContextProvider.getServerContextUnsafe(Absolute.uri(textDocumentItem.getUri()));
    assertThat(maybeContext).isPresent();
    assertThat(maybeContext.get().isDocumentOpened(documentContext)).isTrue();

    // when - submit multiple changes rapidly and then close immediately
    var params = new DidChangeTextDocumentParams();
    var uri = textDocumentItem.getUri();
    
    for (int i = 0; i < 5; i++) {
      params.setTextDocument(new VersionedTextDocumentIdentifier(uri, 2 + i));
      var range = Ranges.create(0, 0, 0, 0);
      var changeEvent = new TextDocumentContentChangeEvent(range, "// Change " + i + "\n");
      List<TextDocumentContentChangeEvent> contentChanges = new ArrayList<>();
      contentChanges.add(changeEvent);
      params.setContentChanges(contentChanges);
      textDocumentService.didChange(params);
    }

    // then - close should wait for pending changes to complete
    var closeParams = new DidCloseTextDocumentParams();
    closeParams.setTextDocument(new TextDocumentIdentifier(uri));
    textDocumentService.didClose(closeParams);

    // verify the document is closed
    var maybeContext2 = serverContextProvider.getServerContextUnsafe(Absolute.uri(uri));
    assertThat(maybeContext2).isPresent();
    assertThat(maybeContext2.get().isDocumentOpened(documentContext)).isFalse();
  }

  @Test
  void didCloseDuringActiveChange() throws IOException {
    // given - open a document
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    var maybeDocument = serverContextProvider.getDocumentUnsafe(textDocumentItem.getUri());
    assertThat(maybeDocument).isPresent();
    var documentContext = maybeDocument.get();
    var maybeContext = serverContextProvider.getServerContextUnsafe(Absolute.uri(textDocumentItem.getUri()));
    assertThat(maybeContext).isPresent();
    assertThat(maybeContext.get().isDocumentOpened(documentContext)).isTrue();

    // when - submit a change
    var params = new DidChangeTextDocumentParams();
    var uri = textDocumentItem.getUri();
    params.setTextDocument(new VersionedTextDocumentIdentifier(uri, 2));
    var range = Ranges.create(0, 0, 0, 0);
    var changeEvent = new TextDocumentContentChangeEvent(range, "// New content\n");
    List<TextDocumentContentChangeEvent> contentChanges = new ArrayList<>();
    contentChanges.add(changeEvent);
    params.setContentChanges(contentChanges);
    textDocumentService.didChange(params);

    // then - close immediately while change may still be processing
    var closeParams = new DidCloseTextDocumentParams();
    closeParams.setTextDocument(new TextDocumentIdentifier(uri));
    textDocumentService.didClose(closeParams);

    // verify the document is closed
    var maybeContext2 = serverContextProvider.getServerContextUnsafe(Absolute.uri(uri));
    assertThat(maybeContext2).isPresent();
    assertThat(maybeContext2.get().isDocumentOpened(documentContext)).isFalse();
  }

  @Test
  void didCloseAwaitTerminationCompletes() throws IOException {
    // given - open a document
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    var uri = textDocumentItem.getUri();
    var maybeDocument = serverContextProvider.getDocumentUnsafe(uri);
    assertThat(maybeDocument).isPresent();
    var documentContext = maybeDocument.get();
    var maybeContext = serverContextProvider.getServerContextUnsafe(Absolute.uri(uri));
    assertThat(maybeContext).isPresent();
    assertThat(maybeContext.get().isDocumentOpened(documentContext)).isTrue();

    // when - close the document (which should wait for executor to terminate)
    var closeParams = new DidCloseTextDocumentParams();
    closeParams.setTextDocument(new TextDocumentIdentifier(uri));
    textDocumentService.didClose(closeParams);

    // then - verify the document is properly closed
    // The close should complete successfully even if executor needs time to terminate
    var maybeContext2 = serverContextProvider.getServerContextUnsafe(Absolute.uri(uri));
    assertThat(maybeContext2).isPresent();
    assertThat(maybeContext2.get().isDocumentOpened(documentContext)).isFalse();
  }

  @Test
  void didClosePublishesEmptyDiagnosticsWhenClientDoesNotSupportPullDiagnostics() throws IOException {
    // given - open a document
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    // Simulate client without pull diagnostics support
    var capabilities = new ClientCapabilities();
    // No TextDocumentClientCapabilities.diagnostic set
    when(clientCapabilitiesHolder.getCapabilities()).thenReturn(Optional.of(capabilities));
    textDocumentService.handleInitializeEvent(null);

    // Clear any invocations from didOpen
    clearInvocations(diagnosticProvider);

    // when
    var closeParams = new DidCloseTextDocumentParams();
    closeParams.setTextDocument(new TextDocumentIdentifier(textDocumentItem.getUri()));
    textDocumentService.didClose(closeParams);

    // then - publishEmptyDiagnosticList should be called
    verify(diagnosticProvider).publishEmptyDiagnosticList(any());
  }

  @Test
  void didCloseDoesNotPublishEmptyDiagnosticsWhenClientSupportsPullDiagnostics() throws IOException {
    // given - open a document
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    // Simulate client with pull diagnostics support
    var capabilities = new ClientCapabilities();
    var textDocumentCapabilities = new TextDocumentClientCapabilities();
    textDocumentCapabilities.setDiagnostic(new DiagnosticCapabilities());
    capabilities.setTextDocument(textDocumentCapabilities);
    when(clientCapabilitiesHolder.getCapabilities()).thenReturn(Optional.of(capabilities));
    textDocumentService.handleInitializeEvent(null);

    // Clear any invocations from didOpen
    clearInvocations(diagnosticProvider);

    // when
    var closeParams = new DidCloseTextDocumentParams();
    closeParams.setTextDocument(new TextDocumentIdentifier(textDocumentItem.getUri()));
    textDocumentService.didClose(closeParams);

    // then - publishEmptyDiagnosticList should NOT be called
    verify(diagnosticProvider, never()).publishEmptyDiagnosticList(any());
  }

  @Test
  void didSave() {
    DidSaveTextDocumentParams params = new DidSaveTextDocumentParams();
    params.setTextDocument(getTextDocumentIdentifier());
    textDocumentService.didSave(params);
  }

  /**
   * Воспроизводит ScopeNotActiveException из Sentry:
   * didSave обращается к workspace-scoped LanguageServerConfiguration без workspace-контекста,
   * из-за чего proxy beans (LanguageServerConfiguration, DiagnosticComputer) не резолвятся.
   */
  @Test
  void didSave_setsWorkspaceContextWhenValidating() throws IOException {
    doOpen();

    var capturedWorkspaceUri = new AtomicReference<URI>();
    doAnswer(invocation -> {
      capturedWorkspaceUri.compareAndSet(null, WorkspaceContextHolder.get());
      return null;
    }).when(diagnosticProvider).computeAndPublishDiagnostics(any());

    var params = new DidSaveTextDocumentParams();
    params.setTextDocument(getTextDocumentIdentifier());
    textDocumentService.didSave(params);

    var expectedWorkspaceUri = expectedWorkspaceUri();
    await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
      assertThat(capturedWorkspaceUri.get())
        .as("Workspace context must be set when DiagnosticProvider.computeAndPublishDiagnostics is called during "
          + "didSave (otherwise workspace-scoped LanguageServerConfiguration cannot be resolved)")
        .isNotNull()
        .isEqualTo(expectedWorkspaceUri)
    );
  }

  /**
   * Воспроизводит валидацию устаревшего содержимого:
   * клиент шлёт didChange и сразу didSave; пока {@code DocumentChangeExecutor} не применил изменения
   * (применение детерминированно заблокировано write lock документа), didSave обязан дождаться
   * свежего содержимого, а не валидировать старый текст.
   */
  @Test
  void didSave_validatesFreshContentAfterPendingDidChange() throws IOException {
    // given - opened document and a client without pull diagnostics support
    var textDocumentItem = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(textDocumentItem));

    when(clientCapabilitiesHolder.getCapabilities()).thenReturn(Optional.of(new ClientCapabilities()));
    textDocumentService.handleInitializeEvent(null);
    clearInvocations(diagnosticProvider);

    var validatedContent = new AtomicReference<String>();
    doAnswer(invocation -> {
      DocumentContext validatedDocument = invocation.getArgument(0);
      validatedContent.compareAndSet(null, validatedDocument.getContent());
      return null;
    }).when(diagnosticProvider).computeAndPublishDiagnostics(any());

    var uri = Absolute.uri(textDocumentItem.getUri());
    var maybeContext = serverContextProvider.getServerContextUnsafe(uri);
    assertThat(maybeContext).isPresent();
    var documentLock = maybeContext.get().getDocumentLock(uri);

    // when - didChange is still pending (blocked by the write lock) and didSave arrives immediately
    documentLock.writeLock().lock();
    try {
      var changeParams = new DidChangeTextDocumentParams();
      changeParams.setTextDocument(new VersionedTextDocumentIdentifier(textDocumentItem.getUri(), 2));
      changeParams.setContentChanges(List.of(
        new TextDocumentContentChangeEvent(Ranges.create(0, 0, 0, 0), "// fresh change marker\n")
      ));
      textDocumentService.didChange(changeParams);

      var saveParams = new DidSaveTextDocumentParams();
      saveParams.setTextDocument(new TextDocumentIdentifier(textDocumentItem.getUri()));
      textDocumentService.didSave(saveParams);
    } finally {
      documentLock.writeLock().unlock();
    }

    // then - validation must see the content with the pending change applied
    await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
      assertThat(validatedContent.get())
        .as("didSave must validate document content with all pending didChange applied")
        .isNotNull()
        .startsWith("// fresh change marker")
    );
  }

  @Test
  void requestSeesAppliedChangeWhenOnTypeDiagnosticsFail() throws IOException {
    var item = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
    when(clientCapabilitiesHolder.getCapabilities()).thenReturn(Optional.of(new ClientCapabilities()));
    textDocumentService.handleInitializeEvent(null);

    var uri = Absolute.uri(item.getUri());
    var document = serverContextProvider.getDocument(uri).orElseThrow();
    var serverContext = document.getServerContext();
    WorkspaceContextHolder.run(serverContext.getWorkspaceUri(), () ->
      serverContext.getLanguageServerConfiguration().getDiagnosticsOptions().setComputeTrigger(ComputeTrigger.ONTYPE));

    var updatedContent = "// changed\n";
    var changed = new CompletableFuture<String>();
    doAnswer(invocation -> {
      changed.complete(document.getContent());
      throw new IllegalStateException("diagnostic refresh failed");
    }).when(diagnosticProvider).computeAndPublishDiagnostics(document);

    var change = new DidChangeTextDocumentParams();
    change.setTextDocument(new VersionedTextDocumentIdentifier(item.getUri(), 2));
    change.setContentChanges(List.of(new TextDocumentContentChangeEvent(updatedContent)));
    textDocumentService.didChange(change);

    assertThat(changed).succeedsWithin(Duration.ofSeconds(10)).isEqualTo(updatedContent);
    var request = textDocumentService.foldingRange(new FoldingRangeRequestParams(
      new TextDocumentIdentifier(item.getUri())));
    assertThat(request).succeedsWithin(Duration.ofSeconds(5));
    assertThat(document.getVersion()).isEqualTo(2);
  }

  @Test
  void testDiagnosticsUnknownFile() throws ExecutionException, InterruptedException {
    // when
    var params = new DiagnosticParams(getTextDocumentIdentifier());
    var diagnostics = textDocumentService.diagnostics(params).get();

    // then
    assertThat(diagnostics.getDiagnostics()).isEmpty();
  }

  @Test
  void testDiagnosticsKnownFile() throws ExecutionException, InterruptedException, IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    // when
    var params = new DiagnosticParams(getTextDocumentIdentifier());
    var diagnostics = textDocumentService.diagnostics(params).get();

    // then
    assertThat(diagnostics.getDiagnostics()).isNotEmpty();
  }

  @Test
  void testDiagnosticsKnownFileFilteredRange() throws ExecutionException, InterruptedException, IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    // when
    var params = new DiagnosticParams(getTextDocumentIdentifier());
    params.setRange(Ranges.create(1, 0, 2, 0));
    var diagnostics = textDocumentService.diagnostics(params).get();

    // then
    assertThat(diagnostics.getDiagnostics()).hasSize(2);
  }

  @Test
  void testStandardDiagnosticUnknownFile() throws ExecutionException, InterruptedException {
    // when
    var params = new DocumentDiagnosticParams(getTextDocumentIdentifier());
    var diagnosticReport = textDocumentService.diagnostic(params).get();

    // then
    assertThat(diagnosticReport).isNotNull();
    assertThat(diagnosticReport.getLeft()).isNotNull();
    assertThat(diagnosticReport.getLeft().getItems()).isEmpty();
  }

  @Test
  void testStandardDiagnosticKnownFile() throws ExecutionException, InterruptedException, IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    // when
    var params = new DocumentDiagnosticParams(getTextDocumentIdentifier());
    var diagnosticReport = textDocumentService.diagnostic(params).get();

    // then
    assertThat(diagnosticReport).isNotNull();
    assertThat(diagnosticReport.getLeft()).isNotNull();
    assertThat(diagnosticReport.getLeft().getItems()).isNotEmpty();
  }

  @Test
  void testRename() {
    var params = new RenameParams();
    params.setTextDocument(getTextDocumentIdentifier());
    params.setPosition(new Position(0, 16));

    var result = textDocumentService.rename(params);

    assertThat(result).isNotNull();
  }

  @Test
  void testRenamePrepareForOpenedFileDelegatesToProvider() throws Exception {
    // given - открытый документ; курсор стоит на имени процедуры "ИмяПроцедуры",
    // которое можно переименовать текстовой правкой
    doOpen();
    var params = new PrepareRenameParams();
    params.setTextDocument(getTextDocumentIdentifier());
    params.setPosition(new Position(0, 16));

    // when - сервис делегирует подготовку провайдеру и возвращает его результат
    var result = textDocumentService.prepareRename(params).get();

    // then - получаем PrepareRenameResult с диапазоном имени и placeholder'ом
    assertThat(result).isNotNull();
    assertThat(result.isSecond()).isTrue();
    var prepareRenameResult = result.getSecond();
    assertThat(prepareRenameResult.getRange()).isEqualTo(Ranges.create(0, 10, 22));
    assertThat(prepareRenameResult.getPlaceholder()).isEqualTo("ИмяПроцедуры");
  }

  @Test
  void testRenamePrepareUnknownFileReturnsNull() throws Exception {
    // given - документ не открыт, поэтому в индексе его нет
    var params = new PrepareRenameParams();
    params.setTextDocument(getTextDocumentIdentifier());
    params.setPosition(new Position(0, 16));

    // when
    var result = textDocumentService.prepareRename(params).get();

    // then - для неизвестного документа сервис возвращает null
    assertThat(result).isNull();
  }

  @Test
  void testCancellationSupport() throws IOException {
    // given
    var textDocumentItem = getTextDocumentItem();
    var didOpenParams = new DidOpenTextDocumentParams(textDocumentItem);
    textDocumentService.didOpen(didOpenParams);

    // when - create a future that supports cancellation
    var params = new DocumentDiagnosticParams(getTextDocumentIdentifier());
    var future = textDocumentService.diagnostic(params);

    // then - verify that the future supports cancellation (can be cancelled)
    // The CompletableFutures.computeAsync returns a future that can be cancelled
    var wasCancelled = future.cancel(true);

    // If the future completed before cancel was called, it returns false
    // If cancelled successfully, it returns true
    // Either way, we verify the future is in a terminal state
    assertThat(future.isDone()).isTrue();

    // If cancellation was successful, verify the cancelled state
    if (wasCancelled) {
      assertThat(future.isCancelled()).isTrue();
    }
  }
  
  @Test
  void testImplementation() throws ExecutionException, InterruptedException {
    var params = new ImplementationParams();
    params.setTextDocument(getTextDocumentIdentifier());
    params.setPosition(new Position(0, 0));

    var result = textDocumentService.implementation(params).get();

    assertThat(result).isNotNull();
    assertThat(result.isLeft()).isTrue();
    assertThat(result.getLeft()).isEmpty();
  }

  /**
   * Регрессионный тест: {@code withFreshDocumentContextInternal} должен устанавливать
   * workspace context на рабочем потоке {@code text-document-service-X},
   * чтобы workspace-scoped бины были доступны из supplier'а LSP-методов.
   * <p>
   * Проверяется сценарий без {@code DocumentChangeExecutor} (документ закрыт):
   * в этом случае {@code thenCompose} выполняется на LSP4J-потоке, у которого
   * нет workspace context — без фикса контекст не устанавливается.
   */
  @Test
  void hover_setsWorkspaceContextOnWorkerThread() throws Exception {
    // open then close — removes DocumentChangeExecutor from map
    // so thenCompose runs on the calling (LSP4J) thread with no workspace context
    doOpen();
    var closeParams = new DidCloseTextDocumentParams();
    closeParams.setTextDocument(getTextDocumentIdentifier());
    textDocumentService.didClose(closeParams);

    // Simulate LSP4J handler thread: no workspace context on calling thread
    var savedContext = WorkspaceContextHolder.get();
    WorkspaceContextHolder.clear();
    try {
      var capturedUri = new AtomicReference<URI>();
      doAnswer(invocation -> {
        capturedUri.set(WorkspaceContextHolder.get());
        // Не зовём реальный метод — он на закрытом документе обращается к
        // tokenizer'у через TypeService и упирается в null; тест-кейс не про
        // это, а про установку WorkspaceContextHolder на воркере.
        return Optional.empty();
      }).when(hoverProvider).getHover(any(), any());

      var params = new HoverParams(getTextDocumentIdentifier(), new Position(0, 0));
      textDocumentService.hover(params).get();

      assertThat(capturedUri.get())
        .as("WorkspaceContextHolder must be set on text-document-service worker thread")
        .isNotNull();
    } finally {
      if (savedContext != null) {
        WorkspaceContextHolder.set(savedContext);
      }
    }
  }

  /**
   * Регрессионный тест ScopeNotActiveException из Sentry: {@code completionItem/resolve}
   * приходит без позиции и текстового документа, а {@code resolveCompletionItem} обращается
   * к workspace-scoped {@code typeService}/{@code globalScopeProvider}. Без установки
   * workspace-контекста по {@code data.uri} резолв падал с
   * {@code ScopeNotActiveException: Scope 'workspace' is not active for the current thread}.
   */
  @Test
  void resolveCompletionItem_setsWorkspaceContextForWorkspaceScopedBeans() throws Exception {
    // given — открытый документ и ленивый completion item с data-ключом, указывающим на него
    doOpen();
    var item = new CompletionItem("Сообщить");
    item.setData(CompletionData.forFunction(
      Absolute.uri(getTestFile()), "Сообщить", FileType.BSL, Language.RU));

    var capturedUri = new AtomicReference<URI>();
    doAnswer(invocation -> {
      capturedUri.set(WorkspaceContextHolder.get());
      return invocation.getArgument(0);
    }).when(completionProvider).resolveCompletionItem(any(), any());

    // simulate LSP4J handler thread: no workspace context on calling thread
    var savedContext = WorkspaceContextHolder.get();
    WorkspaceContextHolder.clear();
    try {
      // when
      textDocumentService.resolveCompletionItem(item).get();

      // then — workspace-контекст установлен на воркере перед обращением к scoped-бинам
      var expectedWorkspaceUri = expectedWorkspaceUri();
      assertThat(capturedUri.get())
        .as("WorkspaceContextHolder must be set before resolveCompletionItem touches workspace-scoped beans")
        .isNotNull()
        .isEqualTo(expectedWorkspaceUri);
    } finally {
      if (savedContext != null) {
        WorkspaceContextHolder.set(savedContext);
      }
    }
  }

  @Test
  void resolveCompletionItem_returnsItemAsIsWhenNoData() throws Exception {
    // given — item без data (резолвить нечем)
    var item = new CompletionItem("Сообщить");

    // when
    var result = textDocumentService.resolveCompletionItem(item).get();

    // then — item возвращается как есть, провайдер не вызывается
    assertThat(result).isSameAs(item);
    verify(completionProvider, never()).resolveCompletionItem(any(), any());
  }

  @Test
  void resolveCompletionItem_returnsItemAsIsForUnknownDocument() throws Exception {
    // given — data ссылается на документ, которого нет в индексе
    var unknownUri = Absolute.uri(new File(WORKSPACE_PATH + "/__no_such_document__.bsl"));
    var item = new CompletionItem("Сообщить");
    item.setData(CompletionData.forFunction(unknownUri, "Сообщить", FileType.BSL, Language.RU));

    // when
    var result = textDocumentService.resolveCompletionItem(item).get();

    // then — без документа резолвить негде, item возвращается как есть
    assertThat(result).isSameAs(item);
    verify(completionProvider, never()).resolveCompletionItem(any(), any());
  }

  // Tests for unknown file handling (dryRun - no didOpen before call)

  @Test
  void hoverUnknownFile() throws Exception {
    var params = new HoverParams(getTextDocumentIdentifier(), new Position(0, 0));
    var result = textDocumentService.hover(params).get();
    assertThat(result).isNull();
  }

  @Test
  void documentHighlightUnknownFile() throws Exception {
    var params = new DocumentHighlightParams(getTextDocumentIdentifier(), new Position(0, 0));
    var result = textDocumentService.documentHighlight(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void definitionUnknownFile() throws Exception {
    var params = new DefinitionParams(getTextDocumentIdentifier(), new Position(0, 0));
    var result = textDocumentService.definition(params).get();
    assertThat(result.isRight()).isTrue();
    assertThat(result.getRight()).isEmpty();
  }

  @Test
  void definitionDelegatesToProvider() throws Exception {
    // given - открытый документ; провайдер сам решает формат ответа (linkSupport),
    // сервис лишь делегирует ему запрос.
    var textDocumentItem = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(textDocumentItem));

    var locationLink = new LocationLink(
      textDocumentItem.getUri(),
      Ranges.create(0, 0, 0, 10),
      Ranges.create(0, 10, 0, 20),
      Ranges.create(1, 4, 1, 8)
    );
    doReturn(Either.forRight(List.of(locationLink))).when(definitionProvider).getDefinition(any(), any());

    // when
    var params = new DefinitionParams(getTextDocumentIdentifier(), new Position(1, 4));
    var result = textDocumentService.definition(params).get();

    // then - сервис прозрачно возвращает результат провайдера
    assertThat(result.isRight()).isTrue();
    assertThat(result.getRight()).hasSize(1);
    assertThat(result.getRight().get(0)).isEqualTo(locationLink);
  }

  @Test
  void linkedEditingRangeUnknownFile() throws Exception {
    // given - документ не открыт через didOpen, поэтому он неизвестен сервису
    var params = new LinkedEditingRangeParams(getTextDocumentIdentifier(), new Position(0, 0));

    // when
    var result = textDocumentService.linkedEditingRange(params).get();

    // then - для неизвестного документа сервис возвращает null, не дергая провайдер
    assertThat(result).isNull();
    verify(linkedEditingRangeProvider, never()).getLinkedEditingRanges(any(), any());
  }

  @Test
  void linkedEditingRangeDelegatesToProvider() throws Exception {
    // given - открытый документ; сервис лишь делегирует запрос провайдеру
    var textDocumentItem = getTextDocumentItem();
    textDocumentService.didOpen(new DidOpenTextDocumentParams(textDocumentItem));

    var expected = new LinkedEditingRanges(List.of(
      Ranges.create(0, 0, 0, 10),
      Ranges.create(1, 4, 1, 14)
    ));
    doReturn(expected).when(linkedEditingRangeProvider).getLinkedEditingRanges(any(), any());

    // when
    var params = new LinkedEditingRangeParams(getTextDocumentIdentifier(), new Position(0, 0));
    var result = textDocumentService.linkedEditingRange(params).get();

    // then - сервис прозрачно возвращает результат провайдера
    assertThat(result).isSameAs(expected);
    verify(linkedEditingRangeProvider).getLinkedEditingRanges(any(), any());
  }

  @Test
  void referencesUnknownFile() throws Exception {
    var params = new ReferenceParams(getTextDocumentIdentifier(), new Position(0, 0), new ReferenceContext(false));
    var result = textDocumentService.references(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void documentSymbolUnknownFile() throws Exception {
    var params = new DocumentSymbolParams(getTextDocumentIdentifier());
    var result = textDocumentService.documentSymbol(params).get();
    assertThat(result).isNull();
  }

  @Test
  void codeActionUnknownFile() throws Exception {
    var params = new CodeActionParams(getTextDocumentIdentifier(), Ranges.create(0, 0, 0, 0), new CodeActionContext(List.of()));
    var result = textDocumentService.codeAction(params).get();
    assertThat(result).isNull();
  }

  @Test
  void codeLensUnknownFile() throws Exception {
    var params = new CodeLensParams(getTextDocumentIdentifier());
    var result = textDocumentService.codeLens(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void formattingUnknownFile() throws Exception {
    var params = new DocumentFormattingParams(getTextDocumentIdentifier(), new FormattingOptions());
    var result = textDocumentService.formatting(params).get();
    assertThat(result).isNull();
  }

  @Test
  void rangeFormattingUnknownFile() throws Exception {
    var params = new DocumentRangeFormattingParams(getTextDocumentIdentifier(), new FormattingOptions(), Ranges.create(0, 0, 0, 0));
    var result = textDocumentService.rangeFormatting(params).get();
    assertThat(result).isNull();
  }

  @Test
  void foldingRangeUnknownFile() throws Exception {
    var params = new FoldingRangeRequestParams(getTextDocumentIdentifier());
    var result = textDocumentService.foldingRange(params).get();
    assertThat(result).isNull();
  }

  @Test
  void prepareCallHierarchyUnknownFile() throws Exception {
    var params = new CallHierarchyPrepareParams(getTextDocumentIdentifier(), new Position(0, 0));
    var result = textDocumentService.prepareCallHierarchy(params).get();
    assertThat(result).isNull();
  }

  @Test
  void callHierarchyIncomingCallsUnknownFile() throws Exception {
    var item = new CallHierarchyItem();
    item.setUri(getTextDocumentIdentifier().getUri());
    var params = new CallHierarchyIncomingCallsParams(item);
    var result = textDocumentService.callHierarchyIncomingCalls(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void callHierarchyOutgoingCallsUnknownFile() throws Exception {
    var item = new CallHierarchyItem();
    item.setUri(getTextDocumentIdentifier().getUri());
    var params = new CallHierarchyOutgoingCallsParams(item);
    var result = textDocumentService.callHierarchyOutgoingCalls(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void prepareTypeHierarchyUnknownFile() throws Exception {
    var params = new TypeHierarchyPrepareParams(getTextDocumentIdentifier(), new Position(0, 0));
    var result = textDocumentService.prepareTypeHierarchy(params).get();
    assertThat(result).isNull();
  }

  @Test
  void typeHierarchySupertypesUnknownFile() throws Exception {
    var params = new TypeHierarchySupertypesParams(unknownTypeHierarchyItem());
    var result = textDocumentService.typeHierarchySupertypes(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void typeHierarchySubtypesUnknownFile() throws Exception {
    var params = new TypeHierarchySubtypesParams(unknownTypeHierarchyItem());
    var result = textDocumentService.typeHierarchySubtypes(params).get();
    assertThat(result).isEmpty();
  }

  private TypeHierarchyItem unknownTypeHierarchyItem() {
    var zeroRange = new Range(new Position(0, 0), new Position(0, 0));
    return new TypeHierarchyItem(
      "Unknown",
      SymbolKind.Class,
      getTextDocumentIdentifier().getUri(),
      zeroRange,
      zeroRange
    );
  }

  @Test
  void semanticTokensFullUnknownFile() throws Exception {
    var params = new SemanticTokensParams(getTextDocumentIdentifier());
    var result = textDocumentService.semanticTokensFull(params).get();
    assertThat(result).isNull();
  }

  @Test
  void semanticTokensFullDeltaUnknownFile() throws Exception {
    var params = new SemanticTokensDeltaParams(getTextDocumentIdentifier(), "");
    var result = textDocumentService.semanticTokensFullDelta(params).get();
    assertThat(result).isNull();
  }

  @Test
  void semanticTokensRangeUnknownFile() throws Exception {
    var params = new SemanticTokensRangeParams(getTextDocumentIdentifier(), Ranges.create(0, 0, 0, 0));
    var result = textDocumentService.semanticTokensRange(params).get();
    assertThat(result).isNull();
  }

  @Test
  void selectionRangeUnknownFile() throws Exception {
    var params = new SelectionRangeParams(getTextDocumentIdentifier(), List.of(new Position(0, 0)));
    var result = textDocumentService.selectionRange(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void documentColorUnknownFile() throws Exception {
    var params = new DocumentColorParams(getTextDocumentIdentifier());
    var result = textDocumentService.documentColor(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void colorPresentationUnknownFile() throws Exception {
    var params = new ColorPresentationParams(getTextDocumentIdentifier(), new org.eclipse.lsp4j.Color(0, 0, 0, 0), Ranges.create(0, 0, 0, 0));
    var result = textDocumentService.colorPresentation(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void inlayHintUnknownFile() throws Exception {
    var params = new InlayHintParams(getTextDocumentIdentifier(), Ranges.create(0, 0, 0, 0));
    var result = textDocumentService.inlayHint(params).get();
    assertThat(result).isEmpty();
  }

  @Test
  void documentLinkUnknownFile() throws Exception {
    var params = new DocumentLinkParams(getTextDocumentIdentifier());
    var result = textDocumentService.documentLink(params).get();
    assertThat(result).isNull();
  }

  @Test
  void completionUnknownFile() throws Exception {
    // given
    var params = new CompletionParams(getTextDocumentIdentifier(), new Position(0, 0));

    // when
    var result = textDocumentService.completion(params).get();

    // then — CompletionList пустой, когда документа в индексе нет.
    assertThat(result).isNotNull();
    assertThat(result.isRight()).isTrue();
    assertThat(result.getRight().getItems()).isEmpty();
  }

  @Test
  void signatureHelpUnknownFile() throws Exception {
    // given
    var params = new SignatureHelpParams(getTextDocumentIdentifier(), new Position(0, 0));

    // when
    var result = textDocumentService.signatureHelp(params).get();

    // then
    assertThat(result).isNotNull();
    assertThat(result.getSignatures()).isEmpty();
  }

  @Test
  void completionForOpenedFileDelegatesToProvider() throws Exception {
    // given
    doOpen();
    var params = new CompletionParams(getTextDocumentIdentifier(), new Position(0, 0));

    // when
    var result = textDocumentService.completion(params).get();

    // then — провайдер вернул CompletionList (нерасширяемый), supplier не упал.
    assertThat(result).isNotNull();
    assertThat(result.isRight()).isTrue();
    assertThat(result.getRight()).isNotNull();
  }

  @Test
  void signatureHelpForOpenedFileDelegatesToProvider() throws Exception {
    // given
    doOpen();
    var params = new SignatureHelpParams(getTextDocumentIdentifier(), new Position(0, 0));

    // when
    var result = textDocumentService.signatureHelp(params).get();

    // then — без активного вызова на позиции (0,0) сигнатур не будет.
    assertThat(result).isNotNull();
    assertThat(result.getSignatures()).isEmpty();
  }

  private File getTestFile() {
    return new File(WORKSPACE_PATH + "/BSLTextDocumentServiceTest.bsl");
  }

  private TextDocumentItem getTextDocumentItem() throws IOException {
    File file = getTestFile();
    String uri = Absolute.uri(file).toString();

    String fileContent = FileUtils.readFileToString(file, StandardCharsets.UTF_8);

    return new TextDocumentItem(uri, "bsl", 1, fileContent);
  }

  private TextDocumentIdentifier getTextDocumentIdentifier() {
    // TODO: Переделать на TestUtils.getTextDocumentIdentifier();
    File file = getTestFile();
    String uri = Absolute.uri(file).toString();

    return new TextDocumentIdentifier(uri);
  }

  private void doOpen() throws IOException {
    DidOpenTextDocumentParams params = new DidOpenTextDocumentParams();
    params.setTextDocument(getTextDocumentItem());
    textDocumentService.didOpen(params);
  }

  // Tests for getOffset method

  @Test
  void getOffset_emptyContent() {
    // Empty content should return 0 for any position
    assertThat(BSLTextDocumentService.getOffset("", 0, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset("", 0, 5)).isZero();
    assertThat(BSLTextDocumentService.getOffset("", 1, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset("", 5, 10)).isZero();
  }

  @Test
  void getOffset_singleLineContent() {
    var content = "Hello, World!";
    // Line 0 with various character positions
    assertThat(BSLTextDocumentService.getOffset(content, 0, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset(content, 0, 5)).isEqualTo(5);
    assertThat(BSLTextDocumentService.getOffset(content, 0, 13)).isEqualTo(13);
    // Character position beyond line length should be capped
    assertThat(BSLTextDocumentService.getOffset(content, 0, 100)).isEqualTo(13);
    // Line beyond content should return end of content
    assertThat(BSLTextDocumentService.getOffset(content, 1, 0)).isEqualTo(13);
  }

  @Test
  void getOffset_multiLineWithLF() {
    var content = "Line1\nLine2\nLine3";
    // Line 0
    assertThat(BSLTextDocumentService.getOffset(content, 0, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset(content, 0, 3)).isEqualTo(3);
    // Line 1 starts at position 6 (after "Line1\n")
    assertThat(BSLTextDocumentService.getOffset(content, 1, 0)).isEqualTo(6);
    assertThat(BSLTextDocumentService.getOffset(content, 1, 3)).isEqualTo(9);
    // Line 2 starts at position 12 (after "Line1\nLine2\n")
    assertThat(BSLTextDocumentService.getOffset(content, 2, 0)).isEqualTo(12);
    assertThat(BSLTextDocumentService.getOffset(content, 2, 5)).isEqualTo(17);
    // Line beyond content
    assertThat(BSLTextDocumentService.getOffset(content, 3, 0)).isEqualTo(17);
  }

  @Test
  void getOffset_multiLineWithCRLF() {
    var content = "Line1\r\nLine2\r\nLine3";
    // Line 0
    assertThat(BSLTextDocumentService.getOffset(content, 0, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset(content, 0, 3)).isEqualTo(3);
    // Line 1 starts at position 7 (after "Line1\r\n")
    assertThat(BSLTextDocumentService.getOffset(content, 1, 0)).isEqualTo(7);
    assertThat(BSLTextDocumentService.getOffset(content, 1, 3)).isEqualTo(10);
    // Line 2 starts at position 14 (after "Line1\r\nLine2\r\n")
    assertThat(BSLTextDocumentService.getOffset(content, 2, 0)).isEqualTo(14);
    assertThat(BSLTextDocumentService.getOffset(content, 2, 5)).isEqualTo(19);
  }

  @Test
  void getOffset_multiLineWithCR() {
    var content = "Line1\rLine2\rLine3";
    // Line 0
    assertThat(BSLTextDocumentService.getOffset(content, 0, 0)).isZero();
    // Line 1 starts at position 6 (after "Line1\r")
    assertThat(BSLTextDocumentService.getOffset(content, 1, 0)).isEqualTo(6);
    // Line 2 starts at position 12 (after "Line1\rLine2\r")
    assertThat(BSLTextDocumentService.getOffset(content, 2, 0)).isEqualTo(12);
  }

  @Test
  void getOffset_onlyLineBreaks() {
    // Content with only LF line breaks
    var lfOnly = "\n\n\n";
    assertThat(BSLTextDocumentService.getOffset(lfOnly, 0, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset(lfOnly, 1, 0)).isEqualTo(1);
    assertThat(BSLTextDocumentService.getOffset(lfOnly, 2, 0)).isEqualTo(2);
    assertThat(BSLTextDocumentService.getOffset(lfOnly, 3, 0)).isEqualTo(3);
    assertThat(BSLTextDocumentService.getOffset(lfOnly, 4, 0)).isEqualTo(3);

    // Content with only CRLF line breaks
    var crlfOnly = "\r\n\r\n";
    assertThat(BSLTextDocumentService.getOffset(crlfOnly, 0, 0)).isZero();
    assertThat(BSLTextDocumentService.getOffset(crlfOnly, 1, 0)).isEqualTo(2);
    assertThat(BSLTextDocumentService.getOffset(crlfOnly, 2, 0)).isEqualTo(4);
    assertThat(BSLTextDocumentService.getOffset(crlfOnly, 3, 0)).isEqualTo(4);
  }

  @Test
  void getOffset_characterBeyondLineLength() {
    var content = "AB\nCD\nEF";
    // Line 0 has length 2, character 10 should be capped to content length
    assertThat(BSLTextDocumentService.getOffset(content, 0, 10)).isEqualTo(8);
    // Line 1 starts at 3, character 10 would be 13, capped to 8
    assertThat(BSLTextDocumentService.getOffset(content, 1, 10)).isEqualTo(8);
    // Line 2 starts at 6, character 10 would be 16, capped to 8
    assertThat(BSLTextDocumentService.getOffset(content, 2, 10)).isEqualTo(8);
  }

  @Test
  void getOffset_lineBeyondDocumentLength() {
    var content = "Only one line";
    // Line 0 exists
    assertThat(BSLTextDocumentService.getOffset(content, 0, 0)).isZero();
    // Lines 1, 5, 100 don't exist, should return end of content
    assertThat(BSLTextDocumentService.getOffset(content, 1, 0)).isEqualTo(13);
    assertThat(BSLTextDocumentService.getOffset(content, 5, 0)).isEqualTo(13);
    assertThat(BSLTextDocumentService.getOffset(content, 100, 0)).isEqualTo(13);
  }

  @Test
  void getOffset_mixedLineEndings() {
    // Mixed: LF, then CRLF, then CR
    var content = "A\nB\r\nC\rD";
    // Line 0: starts at 0
    assertThat(BSLTextDocumentService.getOffset(content, 0, 0)).isZero();
    // Line 1: starts at 2 (after "A\n")
    assertThat(BSLTextDocumentService.getOffset(content, 1, 0)).isEqualTo(2);
    // Line 2: starts at 5 (after "A\nB\r\n")
    assertThat(BSLTextDocumentService.getOffset(content, 2, 0)).isEqualTo(5);
    // Line 3: starts at 7 (after "A\nB\r\nC\r")
    assertThat(BSLTextDocumentService.getOffset(content, 3, 0)).isEqualTo(7);
  }

  /**
   * Маршрутизация LSP-запросов на .os-документы: иерархия типов и переход к реализациям.
   * <p>
   * Единственная группа тестов класса, которой нужны реальные OneScript-библиотеки в индексе.
   * Workspace'ы регистрируются точечно — только каталоги нужных библиотек, а не весь
   * {@code src/test/resources} (см. {@link BSLTextDocumentServiceTest#WORKSPACE_PATH}).
   */
  @Nested
  class OScriptRouting {

    private static final String TYPE_HIERARCHY_PATH = "./src/test/resources/type-hierarchy";
    private static final String INTERFACE_LIB_PATH = "./src/test/resources/oscript-libraries/interface-lib";

    @BeforeEach
    void setUpLibraryWorkspaces() {
      addWorkspace(TYPE_HIERARCHY_PATH, "type-hierarchy");
      addWorkspace(INTERFACE_LIB_PATH, "interface-lib");
    }

    private void addWorkspace(String path, String name) {
      var dir = new File(path).getAbsoluteFile();
      serverContextProvider.addWorkspace(new WorkspaceFolder(dir.toURI().toString(), name)).awaitPreparation();
    }

    @Test
    void prepareTypeHierarchyRoutesForOsClass() throws Exception {
      // Открываем всю цепочку, чтобы super/subtypes резолвились в непустой результат.
      openOsDocument("./src/test/resources/type-hierarchy/Животное.os");
      openOsDocument("./src/test/resources/type-hierarchy/Кошка.os");
      openOsDocument("./src/test/resources/type-hierarchy/Собака.os");
      var item = openOsDocument("./src/test/resources/type-hierarchy/Млекопитающее.os");
      var docId = new TextDocumentIdentifier(item.getUri());

      var prepared = textDocumentService
        .prepareTypeHierarchy(new TypeHierarchyPrepareParams(docId, new Position(0, 0))).get();

      assertThat(prepared).isNotNull().isNotEmpty();

      var hierarchyItem = prepared.get(0);
      var supertypes = textDocumentService
        .typeHierarchySupertypes(new TypeHierarchySupertypesParams(hierarchyItem)).get();
      var subtypes = textDocumentService
        .typeHierarchySubtypes(new TypeHierarchySubtypesParams(hierarchyItem)).get();

      assertThat(supertypes).isNotNull().isNotEmpty();
      assertThat(subtypes).isNotNull().isNotEmpty();
    }

    @Test
    void prepareTypeHierarchyReturnsNullForNonHierarchyOsFile() throws Exception {
      // Плоский .os-класс без наследования/реализаций — иерархии нет, ожидаем null.
      var item = openOsDocument("./src/test/resources/standalone-class.os");
      var docId = new TextDocumentIdentifier(item.getUri());

      // null сервис отдаёт и на неизвестный документ, поэтому сначала убеждаемся, что
      // документ проиндексирован: иначе тест зелёный, но ветку «иерархии нет» не проверяет.
      assertThat(serverContextProvider.getDocumentUnsafe(item.getUri()))
        .as("документ должен быть известен серверу")
        .isPresent();

      var prepared = textDocumentService
        .prepareTypeHierarchy(new TypeHierarchyPrepareParams(docId, new Position(0, 0))).get();

      assertThat(prepared).isNull();
    }

    @Test
    void implementationRoutesForOsInterface() throws Exception {
      var item = openOsDocument("./src/test/resources/oscript-libraries/interface-lib/src/МойИнтерфейс.os");
      var docId = new TextDocumentIdentifier(item.getUri());

      var result = textDocumentService
        .implementation(new ImplementationParams(docId, new Position(0, 0))).get();

      assertThat(result).isNotNull();
      assertThat(result.isLeft()).isTrue();
      // Реализации (Реализация1/Реализация2) проиндексированы как library-классы interface-lib.
      assertThat(result.getLeft()).isNotEmpty();
    }

    private TextDocumentItem openOsDocument(String path) throws IOException {
      File file = new File(path);
      String uri = Absolute.uri(file).toString();
      String content = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
      var item = new TextDocumentItem(uri, "bsl", 1, content);
      textDocumentService.didOpen(new DidOpenTextDocumentParams(item));
      return item;
    }
  }
}
