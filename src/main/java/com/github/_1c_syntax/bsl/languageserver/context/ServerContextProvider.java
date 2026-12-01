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
package com.github._1c_syntax.bsl.languageserver.context;

import com.github._1c_syntax.bsl.languageserver.client.WorkDoneProgressHelper;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.context.events.ConfigurationTypesRegisteredEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentAddedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentRemovedEvent;
import com.github._1c_syntax.bsl.languageserver.events.WorkspaceAddedEvent;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceBeanScope;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.utils.Absolute;
import com.google.common.base.Equivalence;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Провайдер контекстов сервера для мульти-workspace окружения.
 * <p>
 * Управляет коллекцией экземпляров {@link ServerContext} (по одному на каждую workspace folder)
 * и обеспечивает маршрутизацию от URI документа к контексту сервера.
 */
@Slf4j
@Component
public class ServerContextProvider {

  /**
   * Синтетический URI дефолтного («безворкспейсного») контекста. Создаётся, когда клиент
   * при инициализации не прислал ни одной workspace folder, ни {@code rootUri}/{@code rootPath}
   * (режим открытия одиночного файла или untitled-буфера). Схема не {@code file} — этот URI
   * не должен попадать в код, приводящий URI к файловому пути ({@code Absolute.path},
   * {@code Path.of}).
   */
  public static final URI DEFAULT_WORKSPACE_URI = URI.create("bsl-language-server:/default-workspace");
  private static final String DEFAULT_WORKSPACE_NAME = "default";

  private final ObjectProvider<ServerContext> serverContextObjectProvider;
  private final LanguageServerConfiguration languageServerConfiguration;
  private final WorkspaceBeanScope workspaceScope;

  private final Map<URI, ServerContext> contexts = new ConcurrentHashMap<>();
  private final Map<URI, Path> workspaceRoots = new ConcurrentHashMap<>();
  private final Map<URI, ServerContext> documentIndex = new ConcurrentHashMap<>();

  /**
   * URI «главного» workspace, в который маршрутизируются документы вне всех корней
   * (untitled-буферы, файлы вне папок проекта, одиночный файл). Предпочтение — первому
   * реальному workspace: синтетический дефолт становится главным лишь при отсутствии реальных
   * папок и вытесняется, как только реальная папка добавляется (в т.ч. в рантайме через
   * {@code didChangeWorkspaceFolders}). Хранит {@code null}, пока не зарегистрирован ни один контекст.
   */
  private final AtomicReference<@Nullable URI> primaryWorkspaceUri = new AtomicReference<>();

  public ServerContextProvider(
    ObjectProvider<ServerContext> serverContextObjectProvider,
    LanguageServerConfiguration languageServerConfiguration,
    WorkspaceBeanScope workspaceScope
  ) {
    this.serverContextObjectProvider = serverContextObjectProvider;
    this.languageServerConfiguration = languageServerConfiguration;
    this.workspaceScope = workspaceScope;
  }

  /**
   * Добавить workspace folder и создать для нее контекст сервера.
   *
   * @param workspaceFolder информация о workspace folder
   * @return созданный контекст сервера
   */
  public ServerContext addWorkspace(WorkspaceFolder workspaceFolder) {
    var uri = Absolute.uri(workspaceFolder.getUri());
    return addWorkspace(uri, workspaceFolder.getName());
  }

  /**
   * Добавить workspace по URI и создать для нее контекст сервера.
   *
   * @param workspaceUri нормализованный через {@link Absolute#uri(URI)} URI
   *                     корня workspace
   * @return созданный контекст сервера
   */
  public ServerContext addWorkspace(URI workspaceUri) {
    return addWorkspace(workspaceUri, null);
  }

  /**
   * Добавить workspace по URI и создать для нее контекст сервера.
   * <p>
   * {@code workspaceUri} должен быть нормализован через
   * {@link Absolute#uri(URI)} — иначе {@link #clear()} /
   * {@link #removeWorkspace(WorkspaceFolder)} не смогут найти запись по
   * ключу (они ищут через {@code Absolute.uri(...)} ещё раз).
   * <p>
   * Контекст доступен сразу, а метаданные конфигурации читаются и её типы регистрируются в
   * фоне; дождаться этого — {@link ServerContext#awaitPreparation()}.
   *
   * @param workspaceUri  нормализованный URI корня workspace
   * @param workspaceName имя workspace (если null — извлекается из URI)
   * @return созданный контекст сервера
   */
  public synchronized ServerContext addWorkspace(URI workspaceUri, @Nullable String workspaceName) {

    if (contexts.containsKey(workspaceUri)) {
      LOGGER.debug("Workspace {} already exists", workspaceUri);
      return contexts.get(workspaceUri);
    }

    var rootPath = Absolute.path(workspaceUri);

    var name = workspaceName != null ? workspaceName : extractWorkspaceName(workspaceUri);
    WorkspaceContextHolder.registerWorkspace(workspaceUri, name);

    // Set workspace context for scoped bean resolution
    try (var registration = new WorkspaceRegistration(workspaceUri);
         var ctx = WorkspaceContextHolder.forUri(workspaceUri)) {
      // Get new ServerContext instance from Spring (prototype scope)
      var serverContext = serverContextObjectProvider.getObject();

      serverContext.setWorkspaceUri(workspaceUri);

      // Access workspace-scoped LSC (triggers lazy creation with @PostConstruct init())
      // and store on ServerContext for navigation-based access
      serverContext.setLanguageServerConfiguration(languageServerConfiguration);

      var configurationRoot = LanguageServerConfiguration.getCustomConfigurationRoot(
        languageServerConfiguration,
        rootPath
      );
      serverContext.setConfigurationRoot(configurationRoot);

      contexts.put(workspaceUri, serverContext);
      workspaceRoots.put(workspaceUri, rootPath);
      promoteToPrimary(workspaceUri);
      registration.commit();
      return serverContext;
    }
  }

  /**
   * Создать дефолтный («безворкспейсный») контекст сервера.
   * <p>
   * Используется, когда при инициализации не переданы ни workspace folders, ни
   * {@code rootUri}/{@code rootPath} (открыт одиночный файл или untitled-буфер). Контекст
   * создаётся с {@code configurationRoot == null}, поэтому {@link ServerContext#populateContext()}
   * ничего не сканирует. Документы, не попавшие ни в один workspace, маршрутизируются в него
   * (или в первый добавленный workspace) — см. {@link #resolveContextForDocument(URI)}.
   * <p>
   * В отличие от {@link #addWorkspace(URI, String)}, метод намеренно не публикует
   * {@code WorkspaceAddedEvent}: синтетический URI не является файловым, и подписчики,
   * приводящие URI к пути (наблюдатели файлов конфигурации/библиотек), на нём падали бы.
   *
   * @return дефолтный контекст сервера (идемпотентно: повторные вызовы возвращают существующий)
   */
  public synchronized ServerContext registerDefaultWorkspace() {
    var existing = contexts.get(DEFAULT_WORKSPACE_URI);
    if (existing != null) {
      return existing;
    }

    WorkspaceContextHolder.registerWorkspace(DEFAULT_WORKSPACE_URI, DEFAULT_WORKSPACE_NAME);

    try (var registration = new WorkspaceRegistration(DEFAULT_WORKSPACE_URI);
         var ctx = WorkspaceContextHolder.forUri(DEFAULT_WORKSPACE_URI)) {
      var serverContext = serverContextObjectProvider.getObject();

      serverContext.setWorkspaceUri(DEFAULT_WORKSPACE_URI);
      serverContext.setLanguageServerConfiguration(languageServerConfiguration);
      // configurationRoot остаётся null: сканировать нечего, populateContext() выйдет сразу.

      contexts.put(DEFAULT_WORKSPACE_URI, serverContext);
      markPrimaryIfAbsent(DEFAULT_WORKSPACE_URI);
      registration.commit();
      return serverContext;
    }
  }

  /**
   * Удалить workspace folder и очистить ее контекст сервера.
   * <p>
   * Фоновая работа над рабочей областью — наполнение и то, что идёт по его окончании, —
   * сначала останавливается, и удаление дожидается её конца
   * ({@link ServerContext#stopBackgroundWork()}).
   *
   * @param workspaceFolder информация о workspace folder
   */
  public synchronized void removeWorkspace(WorkspaceFolder workspaceFolder) {
    removeWorkspace(workspaceFolder, false);
  }

  /**
   * Удалить рабочую папку по уведомлению LSP, сохранив контекст для одиночных файлов.
   *
   * @param workspaceFolder удаляемая рабочая папка
   */
  public synchronized void removeWorkspaceKeepingFallback(WorkspaceFolder workspaceFolder) {
    removeWorkspace(workspaceFolder, true);
  }

  private void removeWorkspace(WorkspaceFolder workspaceFolder, boolean keepFallback) {
    var uri = Absolute.uri(workspaceFolder.getUri());
    var removed = contexts.get(uri);
    if (removed == null) {
      return;
    }

    if (keepFallback && !DEFAULT_WORKSPACE_URI.equals(uri) && contexts.size() == 1) {
      registerDefaultWorkspace();
    }

    // Контекст для новых открытий уже зарегистрирован. Запрещаем допуск до смены маршрута.
    removed.requestBackgroundWorkStop();
    repointPrimaryBeforeRemoval(uri);
    // Пока рабочая область на месте: фоновая работа может искать её в этой карте.
    removed.stopBackgroundWork();
    removeStoppedWorkspace(workspaceFolder);
  }

  /** Удалить остановленную область, сохраняя её контекст для уведомления об удалении. */
  private void removeStoppedWorkspace(WorkspaceFolder workspaceFolder) {
    var uri = Absolute.uri(workspaceFolder.getUri());
    var preparing = contexts.get(uri);
    if (preparing == null) {
      return;
    }
    // Обработчик подготовки ищет контекст в этой карте, чтобы завершить её.
    // Сохраняем контекст и его бины до конца подготовки, даже если обработчик ещё не запущен.
    preparing.awaitPreparation();
    var serverContext = contexts.remove(uri);
    workspaceRoots.remove(uri);

    // serverContext.clear() публикует ServerContextDocumentRemovedEvent через AOP
    // для каждого удалённого документа; подписчики (workspace-scoped — ReferenceIndexFiller,
    // OScriptLibraryIndex, etc.) должны иметь возможность резолвиться. Поэтому событие должно
    // отлететь ДО уничтожения scope, и в этом thread'е должен быть выставлен workspaceUri.
    // Two-arg forUri используем, чтобы не требовать наличие URI в WORKSPACE_NAMES
    // (для async-propagated workspace'ов запись там может отсутствовать).
    if (serverContext != null) {
      var name = extractWorkspaceName(uri);
      try (var ctx = WorkspaceContextHolder.forUri(uri, name)) {
        serverContext.clear();
      }
    }

    workspaceScope.removeWorkspace(uri);
    WorkspaceContextHolder.unregisterWorkspace(uri);
  }

  /**
   * Получить контекст сервера для URI документа (с нормализацией URI).
   * <p>
   * Используется для внешних вызовов, где URI может быть не нормализован.
   *
   * @param documentUri URI документа (будет нормализован)
   * @return контекст сервера, содержащий документ, или пустой Optional, если не найден
   */
  public Optional<ServerContext> getServerContextUnsafe(URI documentUri) {
    var normalizedUri = Absolute.uri(documentUri);
    return getServerContext(normalizedUri);
  }

  /**
   * Получить контекст сервера для URI документа.
   * <p>
   * Сначала ищет в индексе документов (O(1)), затем по URI workspace (для новых документов).
   * URI должен быть уже нормализован через {@link Absolute#uri(URI)}.
   * Используется {@link Absolute#uri(URI)} для канонизации, что работает со всеми схемами URI.
   *
   * @param documentUri нормализованный URI документа
   * @return контекст сервера, содержащий документ, или пустой Optional, если не найден
   */
  public Optional<ServerContext> getServerContext(URI documentUri) {
    // O(1) lookup in document index
    var indexed = documentIndex.get(documentUri);
    if (indexed != null) {
      return Optional.of(indexed);
    }

    return findWorkspaceForDocument(documentUri, false);
  }

  private Optional<ServerContext> findWorkspaceForDocument(URI documentUri, boolean onlyActive) {
    var documentUriString = documentUri.toString();

    return contexts.entrySet().stream()
      .filter(entry -> documentUriString.startsWith(entry.getKey().toString()))
      .map(Map.Entry::getValue)
      .filter(context -> !onlyActive || !context.isBackgroundWorkStopped())
      .findFirst();
  }

  /**
   * Открыть документ в работающей области и удержать её до завершения открытия.
   *
   * @param documentUri нормализованный URI документа
   * @param open открытие в выбранном контексте, возвращает false для повторного выбора
   */
  public void runDocumentOpen(URI documentUri, Predicate<ServerContext> open) {
    while (true) {
      var primaryUri = primaryWorkspaceUri.get();
      var primary = primaryUri == null ? null : contexts.get(primaryUri);
      var context = Optional.ofNullable(documentIndex.get(documentUri))
        .filter(indexed -> !indexed.isBackgroundWorkStopped())
        .or(() -> findWorkspaceForDocument(documentUri, true))
        .or(() -> findOpenFallback(primary));
      if (context.isEmpty()) {
        var currentPrimaryUri = primaryWorkspaceUri.get();
        var currentPrimary = currentPrimaryUri == null ? null : contexts.get(currentPrimaryUri);
        if (Objects.equals(primaryUri, currentPrimaryUri) && Equivalence.identity().equivalent(primary, currentPrimary)) {
          return;
        }
        continue;
      }

      var target = context.get();
      if (Boolean.TRUE.equals(target.callBackgroundWork(() -> open.test(target), () -> false))) {
        return;
      }
    }
  }

  private Optional<ServerContext> findOpenFallback(@Nullable ServerContext primary) {
    if (primary == null) {
      return Optional.empty();
    }
    if (!primary.isBackgroundWorkStopped()) {
      return Optional.of(primary);
    }

    // Между остановкой прежнего главного и сменой маршрута замена уже зарегистрирована.
    return contexts.entrySet().stream()
      .filter(entry -> !DEFAULT_WORKSPACE_URI.equals(entry.getKey()))
      .map(Map.Entry::getValue)
      .filter(context -> !context.isBackgroundWorkStopped())
      .findFirst()
      .or(() -> Optional.ofNullable(contexts.get(DEFAULT_WORKSPACE_URI))
        .filter(context -> !context.isBackgroundWorkStopped()));
  }

  /**
   * Определить контекст сервера для документа с фолбэком на главный workspace.
   * <p>
   * Сначала ищет владеющий контекст по правилам {@link #getServerContext(URI)} (индекс, затем
   * префикс URI workspace). Если документ не относится ни к одному корню (untitled-буфер, файл
   * вне папок проекта, одиночный файл), маршрутизирует его в главный контекст
   * ({@link #getPrimaryContext()}). URI нормализуется через {@link Absolute#uri(URI)}.
   *
   * @param documentUri URI документа (будет нормализован)
   * @return контекст сервера для документа (никогда не {@code null})
   * @throws IllegalStateException если не зарегистрирован ни один контекст
   *         (провайдер используется до {@code initialize()} или после {@code shutdown()})
   */
  public ServerContext resolveContextForDocument(URI documentUri) {
    var normalizedUri = Absolute.uri(documentUri);
    return getServerContext(normalizedUri).orElseGet(this::getPrimaryContext);
  }

  /**
   * Получить главный контекст — первый зарегистрированный workspace (или дефолтный контекст
   * в режиме одиночного файла). Package-private: используется внутри
   * {@link #resolveContextForDocument(URI)} и в тестах пакета.
   * <p>
   * После {@code initialize()} главный контекст всегда выбран ({@code setConfigurationRoot}
   * регистрирует либо реальные папки, либо дефолт), поэтому его отсутствие — нарушение
   * инварианта, а не штатная ситуация: провайдер используется до {@code initialize()} или
   * после {@code shutdown()}. Такое падаем громко, а не глотаем пустым результатом.
   *
   * @return главный контекст сервера (никогда не {@code null})
   * @throws IllegalStateException если главный контекст не выбран или отсутствует в карте
   */
  ServerContext getPrimaryContext() {
    var uri = primaryWorkspaceUri.get();
    if (uri == null) {
      throw new IllegalStateException(
        "Главный workspace-контекст не выбран: ServerContextProvider используется до initialize() "
          + "или после shutdown()."
      );
    }
    var context = contexts.get(uri);
    if (context == null) {
      throw new IllegalStateException("Главный workspace-контекст отсутствует для URI: " + uri);
    }
    return context;
  }

  /**
   * Получить документ по строковому URI с нормализацией.
   * <p>
   * Ищет документ во всех зарегистрированных контекстах.
   * Используется для внешних вызовов, где URI может быть не нормализован.
   *
   * @param uri строковый URI документа
   * @return Контекст документа, если найден
   */
  public Optional<DocumentContext> getDocumentUnsafe(String uri) {
    var normalizedUri = Absolute.uri(uri);
    return getDocument(normalizedUri);
  }

  /**
   * Получить документ по URI с нормализацией.
   * <p>
   * Ищет документ во всех зарегистрированных контекстах.
   * Используется для внешних вызовов, где URI может быть не нормализован.
   *
   * @param uri URI документа (будет нормализован)
   * @return Контекст документа, если найден
   */
  public Optional<DocumentContext> getDocumentUnsafe(URI uri) {
    var normalizedUri = Absolute.uri(uri);
    return getDocument(normalizedUri);
  }

  /**
   * Получить документ по нормализованному URI.
   * <p>
   * URI должен быть уже нормализован через {@link Absolute#uri(URI)}.
   *
   * @param uri нормализованный URI документа
   * @return Контекст документа, если найден
   */
  public Optional<DocumentContext> getDocument(URI uri) {
    return getServerContext(uri)
      .flatMap(ctx -> Optional.ofNullable(ctx.getDocument(uri)));
  }

  /**
   * Получить документ по URI без захвата per-document RWLock.
   * <p>
   * Используется горячими путями инференции (reference finders, type
   * inferencer), которые массово опрашивают документы во время
   * {@code populateContext}. RWLock с queued writer'ом блокирует новых
   * readers (fair-mode), что приводит к парку всех worker-потоков.
   * <p>
   * Безопасно для read-only-доступа: документы не пересоздаются, они
   * обновляются in-place под write-lock'ом; чтение без лока даёт snapshot
   * текущего AST/symbol-tree, что допустимо для type-инференции (та и без
   * того eventually-consistent относительно правок пользователя).
   */
  public Optional<DocumentContext> getDocumentNoLock(URI uri) {
    return getServerContext(uri)
      .flatMap(ctx -> Optional.ofNullable(ctx.getDocumentNoLock(uri)));
  }

  /**
   * То же, что {@link #getDocumentNoLock(URI)}, но с нормализацией.
   * Аналог {@link #getDocumentUnsafe(URI)} для контекстов, где нельзя
   * брать per-document RWLock (см. документацию к {@link #getDocumentNoLock(URI)}).
   */
  public Optional<DocumentContext> getDocumentUnsafeNoLock(URI uri) {
    var normalizedUri = Absolute.uri(uri);
    return getDocumentNoLock(normalizedUri);
  }

  /**
   * Получить все контексты серверов с их URI.
   *
   * @return неизменяемая карта URI → контекст сервера
   */
  public Map<URI, ServerContext> getAllContexts() {
    return Collections.unmodifiableMap(contexts);
  }

  /**
   * Очистить все workspaces.
   */
  public synchronized void clear() {
    contexts.values().forEach(ServerContext::requestBackgroundWorkStop);
    new ArrayList<>(contexts.keySet()).forEach(uri ->
      removeWorkspace(new WorkspaceFolder(uri.toString(), uri.toString()))
    );
    documentIndex.clear();
    primaryWorkspaceUri.set(null);
    LOGGER.debug("Cleared all workspaces");
  }

  /**
   * Обработчик события добавления документа в контекст.
   * Добавляет документ в индекс для быстрого поиска.
   */
  @EventListener
  public void onDocumentAdded(ServerContextDocumentAddedEvent event) {
    var source = event.getSource();
    documentIndex.compute(event.getUri(), (uri, owner) -> source.isBackgroundWorkStopped() ? owner : source);
  }

  /**
   * Обработчик события удаления документа из контекста.
   * Удаляет документ из индекса.
   */
  @EventListener
  public void onDocumentRemoved(ServerContextDocumentRemovedEvent event) {
    documentIndex.remove(event.getUri(), event.getSource());
  }

  /**
   * Обработчик события добавления рабочей области: отмечает в её контексте начало подготовки
   * в фоне ({@link ServerContext#beginPreparation()}) — регистрации типов конфигурации
   * асинхронным обработчиком этого же события, который её и заканчивает.
   * <p>
   * Идёт первым, раньше запуска регистрации: иначе она могла бы закончиться прежде, чем
   * подготовка отмечена начатой, и подготовка не закончилась бы никогда.
   *
   * @param event событие добавления рабочей области.
   */
  @EventListener
  @Order(Ordered.HIGHEST_PRECEDENCE)
  public void onWorkspaceAdded(WorkspaceAddedEvent event) {
    // Контекст ищется по точному URI рабочей области — так же, как его находит обработчик,
    // который подготовку заканчивает: начатую одним, а не найденную другим, ждали бы вечно.
    Optional.ofNullable(contexts.get(event.getWorkspaceUri())).ifPresent(ServerContext::beginPreparation);
  }

  /**
   * Обработчик события регистрации типов конфигурации: пересчитывает привязку к конфигурации
   * у документов, заведённых, пока рабочая область готовилась в фоне.
   * <p>
   * Идёт первым: остальные слушатели обновляют посчитанное по открытым документам, и
   * документы к этому моменту должны быть привязаны к конфигурации.
   */
  @EventListener
  @Order(Ordered.HIGHEST_PRECEDENCE)
  public void onConfigurationTypesRegistered(ConfigurationTypesRegisteredEvent event) {
    event.getSource().refreshDocumentsCreatedWhilePreparing();
  }

  /**
   * Назначить главным дефолтный контекст, только если главный ещё не выбран
   * (реальные папки при инициализации не пришли).
   */
  private void markPrimaryIfAbsent(URI workspaceUri) {
    primaryWorkspaceUri.compareAndSet(null, workspaceUri);
  }

  /**
   * Назначить реальный workspace главным, если главного нет либо им сейчас является
   * синтетический дефолт. Так первая реальная папка (в т.ч. добавленная в рантайме) вытесняет
   * дефолт, а последующие реальные папки главного не меняют.
   */
  private void promoteToPrimary(URI workspaceUri) {
    primaryWorkspaceUri.updateAndGet(current ->
      (current == null || DEFAULT_WORKSPACE_URI.equals(current)) ? workspaceUri : current
    );
  }

  /**
   * Переназначить главный контекст при удалении текущего главного: предпочитаем оставшийся
   * реальный workspace синтетическому дефолту, дефолт — как последний вариант.
   */
  private void repointPrimaryBeforeRemoval(URI removedUri) {
    if (!removedUri.equals(primaryWorkspaceUri.get())) {
      return;
    }
    // Карта ещё содержит удаляемый workspace (вызов идёт до удаления) — исключаем его явно
    // и предпочитаем оставшийся реальный workspace синтетическому дефолту
    var next = contexts.keySet().stream()
      .filter(uri -> !uri.equals(removedUri))
      .filter(uri -> !DEFAULT_WORKSPACE_URI.equals(uri))
      .findFirst()
      .orElseGet(() ->
        !DEFAULT_WORKSPACE_URI.equals(removedUri) && contexts.containsKey(DEFAULT_WORKSPACE_URI)
          ? DEFAULT_WORKSPACE_URI : null
      );
    primaryWorkspaceUri.set(next);
  }

  /** Незавершённая регистрация откатывается при закрытии, подтверждённая сохраняется. */
  private final class WorkspaceRegistration implements AutoCloseable {
    private final URI uri;
    private boolean committed;

    /**
     * Связать операцию с URI регистрации.
     *
     * @param uri URI рабочей области.
     */
    private WorkspaceRegistration(URI uri) {
      this.uri = uri;
    }

    /** Подтвердить регистрацию и отменить её автоматический откат. */
    private void commit() {
      committed = true;
    }

    /** Откатить неподтверждённую регистрацию; ошибку очистки передать вызывающей стороне. */
    @Override
    public void close() {
      if (committed) {
        return;
      }
      repointPrimaryBeforeRemoval(uri);
      contexts.remove(uri);
      workspaceRoots.remove(uri);
      try (var ctx = WorkspaceContextHolder.forUri(uri)) {
        workspaceScope.removeWorkspace(uri);
      } finally {
        WorkspaceContextHolder.unregisterWorkspace(uri);
      }
    }

  }

  private static String extractWorkspaceName(URI workspaceUri) {
    var path = workspaceUri.getPath();
    if (path == null) {
      return workspaceUri.toString();
    }
    while (path.endsWith("/")) {
      path = path.substring(0, path.length() - 1);
    }
    var lastSlash = path.lastIndexOf('/');
    return lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
  }

}
