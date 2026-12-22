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
package com.github._1c_syntax.bsl.languageserver.types.registry;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextSymbolTreeRebuiltEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentRemovedEvent;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.mdo.Form;
import com.github._1c_syntax.bsl.mdo.MD;
import com.github._1c_syntax.bsl.types.ModuleType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

/**
 * Расширяет платформенные типы менеджеров/объектов/наборов записей
 * (например, {@code СправочникМенеджер.Контрагенты},
 * {@code СправочникОбъект.Контрагенты}) методами, экспортированными из
 * соответствующих модулей конфигурации (ManagerModule.bsl, ObjectModule.bsl,
 * RecordSetModule.bsl).
 * <p>
 * Реестр сам не знает, что эти методы существуют — их даёт только AST модуля.
 * Поэтому источник членов прибит к {@link DocumentContext}: запрос членов
 * будет каждый раз идти в актуальный SymbolTree, что даёт hot-reload без
 * ручной инвалидации.
 */
@Component
@WorkspaceScope
@RequiredArgsConstructor
@Slf4j
public class ConfigurationModuleMembersProvider {

  /** ModuleType → префикс qualifiedName платформенного типа-обёртки. */
  private static final Map<ModuleType, String> MODULE_TYPE_TO_WRAPPER_RU = Map.of(
    ModuleType.ManagerModule, "Менеджер",
    ModuleType.ObjectModule, "Объект",
    ModuleType.RecordSetModule, "НаборЗаписей",
    ModuleType.ValueManagerModule, "МенеджерЗначения"
  );

  private static final Map<ModuleType, String> MODULE_TYPE_TO_WRAPPER_EN = Map.of(
    ModuleType.ManagerModule, "Manager",
    ModuleType.ObjectModule, "Object",
    ModuleType.RecordSetModule, "RecordSet",
    ModuleType.ValueManagerModule, "ValueManager"
  );

  private final TypeRegistry typeRegistry;
  private final GlobalScopeProvider globalScopeProvider;
  private final ModuleSymbolMemberExtractor moduleSymbolMemberExtractor;

  @Qualifier("asyncEventListenerExecutor")
  private final AsyncTaskExecutor coSourceRefreshExecutor;

  /** Активная привязка документа (по URI) к конкретному экземпляру и типу, члены которого он даёт. */
  private final Map<URI, SourceRegistration> registeredByUri = new ConcurrentHashMap<>();

  /** Активные документы-источники членов по типу: обратный индекс к {@link #registeredByUri}. */
  private final Map<TypeRef, Set<URI>> sourcesByType = new ConcurrentHashMap<>();

  /** Пары (тип, URI), для которых источник членов уже подключён в {@link TypeRegistry}. */
  private final Map<TypeRef, Set<URI>> wiredSourcesByType = new ConcurrentHashMap<>();

  /** Типы общих модулей, для которых уже подключён источник платформенных членов. */
  private final Set<TypeRef> wiredCommonModulePlatformTypes = ConcurrentHashMap.newKeySet();

  /**
   * Состояние фоновой перепроверки со-источников по целевому URI: {@code TRUE} — требуется проход,
   * {@code FALSE} — проход выполняется без новых запросов. Ограничивает конкуренцию одной задачей на URI.
   */
  private final Map<URI, Boolean> pendingRefreshes = new ConcurrentHashMap<>();

  private record SourceRegistration(DocumentContext documentContext, TypeRef ref) {
  }

  // Раньше ReferenceIndexFiller (@Order 200): register() наполняет moduleTypeRefByUri,
  // от которого зависит self-member проход индексатора. Без явного порядка filler мог
  // отработать раньше и пропустить self-члены (см. ReferenceIndexFiller).
  @Order(100)
  @EventListener
  public void handleEvent(DocumentContextContentChangedEvent event) {
    var documentContext = event.getSource();
    if (!event.isContentChanged() && refreshCommonModule(documentContext)) {
      return;
    }
    register(documentContext, event.isContentChanged());
  }

  // Дерево символов построено заново по прежнему тексту. Если сменилась привязка к метаданным,
  // сменился и тип, членами которого становятся методы модуля. Порядок тот же, что у правки:
  // индексатор ссылок и индекс типов идут следом.
  @Order(100)
  @EventListener
  public void handleEvent(DocumentContextSymbolTreeRebuiltEvent event) {
    register(event.getSource(), true);
  }

  /**
   * Снимает удалённый документ с учёта источников членов его типа, сбрасывает кэш членов
   * типа и запускает перепроверку оставшихся модулей того же типа.
   * <p>
   * Если по тому же URI к моменту обработки уже создан и зарегистрирован новый экземпляр
   * документа, его регистрация сохраняется; если же новый экземпляр только заведён без
   * разбора, устаревшая регистрация удалённого экземпляра очищается.
   *
   * @param event событие удаления документа из контекста сервера.
   */
  @EventListener
  public void handleEvent(ServerContextDocumentRemovedEvent event) {
    var serverContext = event.getSource();
    var uri = event.getUri();
    var removedType = new @Nullable TypeRef[1];
    registeredByUri.computeIfPresent(uri, (URI key, SourceRegistration existing) -> {
      if (ModuleSymbolMemberExtractor.sameDocument(serverContext.getDocumentNoLock(key), existing.documentContext())) {
        return existing;
      }
      removeSourceFromType(key, existing.ref());
      globalScopeProvider.removeModuleType(key);
      removedType[0] = existing.ref();
      return null;
    });
    var removedRef = removedType[0];
    if (removedRef == null) {
      return;
    }
    restoreRemainingSourceIfNeeded(serverContext, removedRef);
    typeRegistry.invalidateMembers(removedRef);
    if (wiredCommonModulePlatformTypes.contains(removedRef)) {
      typeRegistry.invalidateMembers(TypeRegistry.GLOBAL_CONTEXT);
    }
    refreshOtherSources(serverContext, uri, removedRef);
  }

  /**
   * Освежает общий модуль, перечитанный с тем же текстом: имя и члены у него прежние, а символы
   * из нового дерева. Члены самого модуля пересобираются по новому дереву, а член глобального
   * контекста только получает новый символ-источник — пересобирать ради него все члены
   * глобального контекста и индекс глобальных имён незачем.
   *
   * @param documentContext документ.
   * @return {@code true}, если это уже зарегистрированный общий модуль и он освежён.
   */
  private boolean refreshCommonModule(DocumentContext documentContext) {
    if (documentContext.getModuleType() != ModuleType.CommonModule) {
      return false;
    }
    var registration = registeredByUri.get(documentContext.getUri());
    if (registration == null
      || !ModuleSymbolMemberExtractor.sameDocument(registration.documentContext(), documentContext)) {
      return false;
    }
    var ref = registration.ref();
    typeRegistry.refreshGlobalPropertyDeclaration(ref, documentContext.getSymbolTree().getModule());
    typeRegistry.invalidateMembers(ref);
    return true;
  }

  /**
   * Объявляет тип общего модуля, не дожидаясь разбора его файла.
   * <p>
   * Имя общего модуля известно из метаданных, а разбор нужен только его членам. Без этого
   * объявления имя модуля до разбора его файла не разрешается ни во что: обращение
   * {@code ОбщийМодуль.Метод()} из чужого документа не находит даже получателя, тип
   * результата выходит пустым — и сообщить о пропуске некому, потому что и метода-то не
   * нашлось. Документы разбираются параллельно, поэтому кому не повезло, решает порядок,
   * разный от запуска к запуску.
   * <p>
   * Члены остаются за разбором: здесь объявляется только сам тип и его видимость как
   * глобального имени. Символ-источник для навигации доложит {@link #register}, когда
   * дойдёт очередь до файла модуля.
   *
   * @param mdObject объект метаданных общего модуля.
   */
  public void declareCommonModuleType(MD mdObject) {
    var name = mdObject.getName();
    if (name.isBlank()) {
      return;
    }
    typeRegistry.registerGlobalPropertyType(typeRegistry.registerConfigurationType(name), FileType.BSL);
  }

  /**
   * RU-qualifiedName self-типа модуля по его метаданным — та же специализация, что
   * регистрирует {@link #register} ({@code СправочникОбъект.Контрагенты},
   * {@code ДокументНаборЗаписей.…}; для общего модуля — имя модуля). Чистая функция
   * без побочных эффектов и без опоры на {@code moduleTypeRefByUri}.
   * <p>
   * Нужна, чтобы резолвить self-тип <b>из метаданных напрямую</b> на первой сборке
   * дерева символов — до того как {@link #register} (слушатель
   * {@code DocumentContextContentChangedEvent}) наполнит {@code moduleTypeRefByUri}:
   * дерево строится внутри {@code DocumentContext.rebuild}, а событие публикуется
   * AOP уже после возврата из него, поэтому кэш на момент классификации self-членов
   * ещё пуст (см. {@code TypeService#findSelfMember}, аналогично
   * {@code EventHandlerResolver#resolveOwnerType}).
   *
   * @param moduleType вид модуля документа.
   * @param mdObject   MD-объект документа.
   * @return RU-qualifiedName self-типа; empty, если модуль не несёт self-тип или
   *   части имени не заполнены.
   */
  public static Optional<String> selfTypeQualifiedName(ModuleType moduleType, MD mdObject) {
    if (moduleType == ModuleType.CommonModule) {
      var name = mdObject.getName();
      return name.isBlank() ? Optional.empty() : Optional.of(name);
    }
    if (moduleType == ModuleType.FormModule) {
      // Форма — не обёртка над MD-объектом, а самостоятельный тип с реквизитами и
      // элементами; его имя строит FormTypesProvider (см. его javadoc).
      return mdObject instanceof Form form
        ? Optional.of(FormTypesProvider.moduleTypeQualifiedName(form))
        : Optional.empty();
    }
    var wrapperSuffix = MODULE_TYPE_TO_WRAPPER_RU.get(moduleType);
    if (wrapperSuffix == null) {
      return Optional.empty();
    }
    var groupNameRu = mdObject.getMdoType().fullName().getRu();
    var name = mdObject.getName();
    if (groupNameRu.isBlank() || name.isBlank()) {
      return Optional.empty();
    }
    return Optional.of(groupNameRu + wrapperSuffix + "." + name);
  }

  /**
   * Регистрирует документ источником членов его типа.
   *
   * @param documentContext документ.
   * @param membersMayHaveChanged могли ли измениться члены, которые даёт документ: при
   *                              перечитывании того же текста с прежним деревом они те же.
   */
  private void register(DocumentContext documentContext, boolean membersMayHaveChanged) {
    var moduleType = documentContext.getModuleType();
    if (moduleType == ModuleType.CommonModule) {
      registerCommonModule(documentContext);
      return;
    }
    if (moduleType == ModuleType.FormModule) {
      registerFormModule(documentContext, membersMayHaveChanged);
      return;
    }
    if (!MODULE_TYPE_TO_WRAPPER_RU.containsKey(moduleType)) {
      return;
    }
    documentContext.getMdObject()
      .flatMap(mdObject -> registerWrapperType(moduleType, mdObject))
      .ifPresent(ref -> bindModuleAsMemberSource(documentContext, ref, membersMayHaveChanged));
  }

  /**
   * Регистрирует тип-обёртку объекта метаданных для модуля его вида
   * ({@code СправочникОбъект.Контрагенты}) вместе с английским псевдонимом.
   *
   * @param moduleType вид модуля, у которого есть тип-обёртка.
   * @param mdObject   объект метаданных модуля.
   * @return тип-обёртка; {@link Optional#empty()}, если части имени не заполнены.
   */
  private Optional<TypeRef> registerWrapperType(ModuleType moduleType, MD mdObject) {
    var groupNameRu = mdObject.getMdoType().fullName().getRu(); // "Справочник", "Документ", ...
    var name = mdObject.getName();
    if (groupNameRu.isBlank() || name.isBlank()) {
      return Optional.empty();
    }
    var wrapperRu = groupNameRu + MODULE_TYPE_TO_WRAPPER_RU.get(moduleType);
    var ref = typeRegistry.registerConfigurationType(wrapperRu + "." + name);
    var groupNameEn = mdObject.getMdoType().fullName().getEn(); // "Catalog", "Document", ...
    if (!groupNameEn.isBlank()) {
      var wrapperEn = groupNameEn + MODULE_TYPE_TO_WRAPPER_EN.get(moduleType);
      if (!wrapperEn.equals(wrapperRu)) {
        typeRegistry.registerConfigurationTypeAlias(wrapperEn + "." + name, ref);
      }
    }
    return Optional.of(ref);
  }

  /**
   * Связывает документ модуля с типом, членами которого становятся его экспортные методы
   * и переменные.
   *
   * @param documentContext       документ модуля.
   * @param ref                   тип-владелец членов.
   * @param membersMayHaveChanged могли ли измениться члены, которые даёт документ.
   */
  private void bindModuleAsMemberSource(DocumentContext documentContext, TypeRef ref, boolean membersMayHaveChanged) {
    var serverContext = documentContext.getServerContext();
    if (!rememberSource(serverContext, documentContext, ref, false)) {
      return;
    }
    var uri = documentContext.getUri();
    if (wiredSourcesByType.computeIfAbsent(ref, key -> ConcurrentHashMap.newKeySet()).add(uri)) {
      typeRegistry.registerOwnMemberSource(
        ref,
        () -> moduleSymbolMemberExtractor.extract(resolveRegisteredSource(serverContext, uri, ref)),
        FileType.BSL
      );
      LOGGER.debug("Registered module-as-member-source for {} -> {}", uri, ref.qualifiedName());
    } else {
      // Источник для пары (тип, URI) уже подключён в реестре — точечно сбрасываем memo членов
      // только этого типа; кэши прочих типов остаются валидными (без сдвига глобальной эпохи).
      typeRegistry.invalidateMembers(ref);
    }
    if (membersMayHaveChanged) {
      refreshOtherSources(serverContext, uri, ref);
    }
    if (hasOtherSources(uri, ref) && documentContext.isSymbolTreeStale()) {
      scheduleRefresh(serverContext, uri);
    }
  }

  /**
   * Модуль формы: связывает URI документа с типом формы (его состав —
   * реквизиты/элементы/события — регистрирует {@link FormTypesProvider} из метаданных)
   * и добавляет к нему экспортные методы и переменные самого модуля. Именно эта связь
   * даёт в модуле формы разыменование {@code ЭтотОбъект.} и резолв неквалифицированных
   * имён реквизитов и элементов.
   */
  private void registerFormModule(DocumentContext documentContext, boolean membersMayHaveChanged) {
    var mdObjectOpt = documentContext.getMdObject();
    if (mdObjectOpt.isEmpty() || !(mdObjectOpt.get() instanceof Form form)) {
      return;
    }
    var ref = typeRegistry.registerConfigurationType(FormTypesProvider.moduleTypeQualifiedName(form));
    bindModuleAsMemberSource(documentContext, ref, membersMayHaveChanged);
  }

  /**
   * Запоминает действующий экземпляр документа источником членов типа; при смене типа снимает
   * прежнюю привязку, сбрасывает кэш членов прежнего типа и перепроверяет его оставшиеся модули.
   * Если документ уже снят с рабочей области или заменён другим по тому же URI, запись не меняется.
   *
   * @return {@code true}, если документ остаётся действующим для своего URI и зарегистрирован.
   */
  private boolean rememberSource(
    ServerContext serverContext,
    DocumentContext documentContext,
    TypeRef ref,
    boolean commonModule
  ) {
    var uri = documentContext.getUri();
    var supersededType = new @Nullable TypeRef[1];
    var accepted = new boolean[1];
    registeredByUri.compute(uri, (URI key, @Nullable SourceRegistration existing) -> {
      if (!ModuleSymbolMemberExtractor.sameDocument(serverContext.getDocumentNoLock(key), documentContext)) {
        return existing;
      }
      accepted[0] = true;
      if (existing != null && !existing.ref().equals(ref)) {
        removeSourceFromType(key, existing.ref());
        supersededType[0] = existing.ref();
      }
      sourcesByType.compute(ref, (TypeRef typeKey, @Nullable Set<URI> set) -> {
        var target = set != null ? set : ConcurrentHashMap.<URI>newKeySet();
        target.add(key);
        return target;
      });
      globalScopeProvider.indexModuleType(key, ref);
      if (commonModule) {
        // Общий модуль — глобальное свойство (value-type = тип модуля, sourceSymbol = ModuleSymbol
        // для навигации/раскраски): публикуется внутри критической секции регистрации, чтобы
        // запоздавшая регистрация снятого экземпляра не перетёрла декларацию замены.
        moduleSymbolMemberExtractor.registerGlobalProperty(typeRegistry, ref, documentContext);
      }
      return new SourceRegistration(documentContext, ref);
    });
    var previousRef = supersededType[0];
    if (previousRef != null) {
      restoreRemainingSourceIfNeeded(serverContext, previousRef);
      typeRegistry.invalidateMembers(previousRef);
      if (wiredCommonModulePlatformTypes.contains(previousRef)) {
        typeRegistry.invalidateMembers(TypeRegistry.GLOBAL_CONTEXT);
      }
      refreshOtherSources(serverContext, uri, previousRef);
    }
    return accepted[0];
  }

  private void removeSourceFromType(URI uri, TypeRef ref) {
    sourcesByType.computeIfPresent(ref, (TypeRef key, Set<URI> set) -> {
      set.remove(uri);
      return set.isEmpty() ? null : set;
    });
  }

  private void restoreRemainingSourceIfNeeded(ServerContext serverContext, TypeRef ref) {
    var remaining = sourcesByType.get(ref);
    if (remaining == null) {
      return;
    }
    var needModuleTypeUri = globalScopeProvider.uriByModuleTypeRef(ref).isEmpty();
    var isCommonModule = wiredCommonModulePlatformTypes.contains(ref);
    if (!needModuleTypeUri && !isCommonModule) {
      return;
    }
    for (var candidate : remaining) {
      if (tryRestoreFromCandidate(serverContext, candidate, ref, isCommonModule)) {
        return;
      }
    }
  }

  private boolean tryRestoreFromCandidate(
    ServerContext serverContext,
    URI candidate,
    TypeRef ref,
    boolean isCommonModule
  ) {
    var restored = new boolean[1];
    registeredByUri.computeIfPresent(candidate, (URI candidateUri, SourceRegistration registration) -> {
      if (!ref.equals(registration.ref())
        || !ModuleSymbolMemberExtractor.sameDocument(
          serverContext.getDocumentNoLock(candidateUri), registration.documentContext())) {
        return registration;
      }
      if (globalScopeProvider.uriByModuleTypeRef(ref).isEmpty()) {
        globalScopeProvider.indexModuleType(candidateUri, ref);
      }
      if (isCommonModule) {
        moduleSymbolMemberExtractor.registerGlobalProperty(typeRegistry, ref, registration.documentContext());
      }
      restored[0] = true;
      return registration;
    });
    return restored[0];
  }

  /**
   * Перепроверяет деревья символов других документов — источников членов того же типа.
   * <p>
   * У типа бывает несколько модулей: модуль заимствованного объекта есть и в основной
   * конфигурации, и в расширении. Дерево каждого зависит от членов типа, а значит, и от
   * экспортных переменных другого модуля: голое присваивание такой переменной — обращение к
   * реквизиту, а не новая переменная. Дерево, построенное раньше, чем другой модуль объявил
   * переменную, само не исправится: текст документа не менялся, и перечитывать его некому.
   * <p>
   * Перепроверка идёт отдельной задачей: ей нужны блокировки чужих документов, а поток события
   * может держать блокировку своего — ожидание замкнулось бы на встречное. Цепочка
   * перепроверок конечна: перестроенное дерево даёт те же экспортные члены, и перепроверка
   * документа, начатая им, ничего не меняет.
   *
   * @param serverContext контекст сервера, в котором живут документы типа.
   * @param changedUri    URI изменившегося или удалённого документа.
   * @param ref           тип, члены которого могли измениться.
   */
  private void refreshOtherSources(ServerContext serverContext, URI changedUri, TypeRef ref) {
    var sources = sourcesByType.get(ref);
    if (sources == null) {
      return;
    }
    for (var source : sources) {
      if (!source.equals(changedUri)) {
        scheduleRefresh(serverContext, source);
      }
    }
  }

  private boolean hasOtherSources(URI uri, TypeRef ref) {
    var sources = sourcesByType.get(ref);
    return sources != null && sources.stream().anyMatch(source -> !source.equals(uri));
  }

  private void scheduleRefresh(ServerContext serverContext, URI targetUri) {
    var startWorker = new boolean[1];
    pendingRefreshes.compute(targetUri, (URI key, @Nullable Boolean current) -> {
      startWorker[0] = current == null;
      return Boolean.TRUE;
    });
    if (!startWorker[0]) {
      return;
    }
    try {
      coSourceRefreshExecutor.execute(() -> drainRefresh(serverContext, targetUri));
    } catch (RejectedExecutionException e) {
      pendingRefreshes.remove(targetUri);
      LOGGER.debug("Skipping co-source symbol tree refresh for {}: executor rejected task", targetUri, e);
    }
  }

  private void drainRefresh(ServerContext serverContext, URI targetUri) {
    while (pendingRefreshes.replace(targetUri, Boolean.TRUE, Boolean.FALSE)) {
      try {
        // Без блокировки чтения: она завела бы блокировку для уже удалённого URI. Тот ли это
        // документ, refreshSymbolTree проверяет сам под блокировкой документа.
        var targetDocument = serverContext.getDocumentNoLock(targetUri);
        if (targetDocument != null) {
          serverContext.refreshSymbolTree(targetDocument);
        }
      } catch (RuntimeException e) {
        LOGGER.error("Failed to refresh symbol tree of co-source {}", targetUri, e);
      }
      if (pendingRefreshes.remove(targetUri, Boolean.FALSE)) {
        return;
      }
    }
  }

  private void registerCommonModule(DocumentContext documentContext) {
    var mdObjectOpt = documentContext.getMdObject();
    if (mdObjectOpt.isEmpty()) {
      return;
    }
    var name = mdObjectOpt.get().getName();
    if (name == null || name.isBlank()) {
      return;
    }

    var ref = typeRegistry.registerConfigurationType(name);
    var serverContext = documentContext.getServerContext();

    if (!rememberSource(serverContext, documentContext, ref, true)) {
      return;
    }

    var uri = documentContext.getUri();
    if (wiredSourcesByType.computeIfAbsent(ref, key -> ConcurrentHashMap.newKeySet()).add(uri)) {
      typeRegistry.registerOwnMemberSource(
        ref,
        () -> moduleSymbolMemberExtractor.extract(resolveRegisteredSource(serverContext, uri, ref)),
        FileType.BSL
      );
      if (wiredCommonModulePlatformTypes.add(ref)) {
        typeRegistry.registerOwnMemberSource(
          ref,
          () -> moduleSymbolMemberExtractor.extractCommonModulePlatformMembers(typeRegistry, ref),
          FileType.BSL
        );
      }
      LOGGER.debug("Registered common module as global property {} -> {}", uri, name);
      return;
    }

    // содержимое изменилось (rebuild) или документ пересоздан по тому же URI: точечно
    // пересобрать memo членов самого модуля и члена GLOBAL_CONTEXT (в него вошёл обновлённый
    // symbol-источник модуля) — без сдвига глобальной эпохи членов. Name-индекс глобальной
    // области отдельно сбрасывать не нужно: он кэширован по набору-источнику и пересоберётся сам.
    typeRegistry.invalidateMembers(ref);
    typeRegistry.invalidateMembers(TypeRegistry.GLOBAL_CONTEXT);
  }

  /**
   * Возвращает актуальный документ модуля по его URI, если он по-прежнему зарегистрирован
   * источником членов {@code expectedRef} и остаётся действующим экземпляром в {@code serverContext}.
   */
  private @Nullable DocumentContext resolveRegisteredSource(
    ServerContext serverContext,
    URI uri,
    TypeRef expectedRef
  ) {
    var registration = registeredByUri.get(uri);
    if (registration == null || !expectedRef.equals(registration.ref())) {
      return null;
    }
    var documentContext = serverContext.getDocumentNoLock(uri);
    if (!ModuleSymbolMemberExtractor.sameDocument(documentContext, registration.documentContext())) {
      return null;
    }
    return documentContext;
  }
}
