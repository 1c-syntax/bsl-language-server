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
package com.github._1c_syntax.bsl.languageserver.aop;

import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.configuration.events.LanguageServerConfigurationChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentAddedEvent;
import com.github._1c_syntax.bsl.languageserver.events.WorkspaceRemovedEvent;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceBeanScope;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import org.aspectj.lang.JoinPoint;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEvent;

import java.net.URI;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Маршрутизация событий между несколькими Spring-контекстами: событие уходит только в контекст,
 * чей {@link ServerContextProvider} владеет источником события (а если ни один не владеет —
 * в контекст, чья {@link WorkspaceBeanScope} держит бины текущей рабочей области), а
 * закрывающийся контекст пропускается.
 */
class EventPublisherAspectRoutingTest {

  private static final URI OWN_WORKSPACE = URI.create("file:///own/");
  private static final URI FOREIGN_WORKSPACE = URI.create("file:///foreign/");

  private final ServerContext ownServerContext = mock(ServerContext.class);
  private final ServerContext foreignServerContext = mock(ServerContext.class);

  @BeforeEach
  void registerWorkspace() {
    WorkspaceContextHolder.registerWorkspace(OWN_WORKSPACE, "own");
  }

  @AfterEach
  void unregisterWorkspace() {
    WorkspaceContextHolder.unregisterWorkspace(OWN_WORKSPACE);
  }

  @Test
  void eventOfServerContextGoesOnlyToItsOwningContext() {
    // given
    var foreign = contextWith(Map.of(FOREIGN_WORKSPACE, foreignServerContext));
    var own = contextWith(Map.of(OWN_WORKSPACE, ownServerContext));
    var aspect = aspectWith(foreign, own);

    // when
    aspect.serverContextAddDocument(joinPointOn(ownServerContext), OWN_WORKSPACE.resolve("Module.bsl"));

    // then
    verify(own).publishEvent(any(ServerContextDocumentAddedEvent.class));
    verify(foreign, never()).publishEvent(any(ApplicationEvent.class));
  }

  @Test
  void eventWithoutServerContextGoesToOwnerOfCurrentWorkspace() {
    // given
    var foreign = contextWith(Map.of(FOREIGN_WORKSPACE, foreignServerContext));
    var own = contextWith(Map.of(OWN_WORKSPACE, ownServerContext));
    var aspect = aspectWith(foreign, own);
    var configuration = mock(LanguageServerConfiguration.class);

    // when
    WorkspaceContextHolder.run(OWN_WORKSPACE,
      () -> aspect.languageServerConfigurationUpdated(joinPointOn(configuration)));

    // then
    verify(own).publishEvent(any(LanguageServerConfigurationChangedEvent.class));
    verify(foreign, never()).publishEvent(any(ApplicationEvent.class));
  }

  @Test
  void eventOfWorkspaceOutsideProvidersGoesOnlyToContextHoldingItsBeans() {
    // given: рабочая область уже снята с провайдеров (или не регистрировалась в них),
    // но её workspace-scoped бины ещё живут в области одного из контекстов.
    var foreign = contextWith(Map.of(), new WorkspaceBeanScope());
    var holdingScope = new WorkspaceBeanScope();
    WorkspaceContextHolder.run(OWN_WORKSPACE, () -> holdingScope.get("bean", Object::new));
    var holding = contextWith(Map.of(), holdingScope);
    var aspect = aspectWith(foreign, holding);

    // when
    WorkspaceContextHolder.run(OWN_WORKSPACE,
      () -> aspect.languageServerConfigurationUpdated(joinPointOn(mock(LanguageServerConfiguration.class))));

    // then: чужой контекст не получает событие и не заводит бины под чужую рабочую область
    verify(holding).publishEvent(any(LanguageServerConfigurationChangedEvent.class));
    verify(foreign, never()).publishEvent(any(ApplicationEvent.class));
  }

  @Test
  void eventOfServerContextBeingRemovedGoesOnlyToContextsHoldingItsBeans() {
    // given: при удалении рабочей области провайдер уже забыл её ServerContext, а очистка
    // документов публикует события от его имени, пока бины ещё живут в области.
    var foreign = contextWith(Map.of(FOREIGN_WORKSPACE, foreignServerContext));
    var holdingScope = new WorkspaceBeanScope();
    WorkspaceContextHolder.run(OWN_WORKSPACE, () -> holdingScope.get("bean", Object::new));
    var holding = contextWith(Map.of(), holdingScope);
    var aspect = aspectWith(foreign, holding);

    // when
    WorkspaceContextHolder.run(OWN_WORKSPACE,
      () -> aspect.serverContextAddDocument(joinPointOn(ownServerContext), OWN_WORKSPACE.resolve("Module.bsl")));

    // then
    verify(holding).publishEvent(any(ServerContextDocumentAddedEvent.class));
    verify(foreign, never()).publishEvent(any(ApplicationEvent.class));
  }

  @Test
  void workspaceLifecycleEventGoesToContextOfItsProvider() {
    // given: событие жизненного цикла публикует сам провайдер; текущая рабочая область потока
    // к нему не относится, и её бины держит чужой контекст.
    var holdingScope = new WorkspaceBeanScope();
    WorkspaceContextHolder.run(OWN_WORKSPACE, () -> holdingScope.get("bean", Object::new));
    var foreign = contextWith(Map.of(), holdingScope);
    var own = contextWith(Map.of());
    var aspect = aspectWith(foreign, own);
    var removed = new WorkspaceFolder(FOREIGN_WORKSPACE.toString(), "removed");

    // when
    WorkspaceContextHolder.run(OWN_WORKSPACE,
      () -> aspect.workspaceRemoved(joinPointOn(own.getBean(ServerContextProvider.class)), removed));

    // then
    verify(own).publishEvent(any(WorkspaceRemovedEvent.class));
    verify(foreign, never()).publishEvent(any(ApplicationEvent.class));
  }

  @Test
  void eventOfWorkspaceUnknownToEveryContextGoesToAllContexts() {
    // given
    var first = contextWith(Map.of(), new WorkspaceBeanScope());
    var second = contextWith(Map.of(), new WorkspaceBeanScope());
    var aspect = aspectWith(first, second);

    // when
    WorkspaceContextHolder.run(OWN_WORKSPACE,
      () -> aspect.languageServerConfigurationUpdated(joinPointOn(mock(LanguageServerConfiguration.class))));

    // then
    verify(first).publishEvent(any(LanguageServerConfigurationChangedEvent.class));
    verify(second).publishEvent(any(LanguageServerConfigurationChangedEvent.class));
  }

  @Test
  void closingContextIsSkippedWhenLookingForOwner() {
    // given
    var closing = mock(ApplicationContext.class);
    when(closing.getBean(ServerContextProvider.class)).thenThrow(new IllegalStateException("closed"));
    var own = contextWith(Map.of(OWN_WORKSPACE, ownServerContext));
    var aspect = aspectWith(closing, own);

    // when
    aspect.serverContextAddDocument(joinPointOn(ownServerContext), OWN_WORKSPACE.resolve("Module.bsl"));
    WorkspaceContextHolder.run(OWN_WORKSPACE,
      () -> aspect.languageServerConfigurationUpdated(joinPointOn(mock(LanguageServerConfiguration.class))));

    // then
    verify(own).publishEvent(any(ServerContextDocumentAddedEvent.class));
    verify(own).publishEvent(any(LanguageServerConfigurationChangedEvent.class));
    verify(closing, never()).publishEvent(any(ApplicationEvent.class));
  }

  private static EventPublisherAspect aspectWith(ApplicationContext... contexts) {
    var aspect = new EventPublisherAspect();
    for (var context : contexts) {
      aspect.register(context);
    }
    return aspect;
  }

  private static ApplicationContext contextWith(Map<URI, ServerContext> workspaces) {
    return contextWith(workspaces, new WorkspaceBeanScope());
  }

  private static ApplicationContext contextWith(Map<URI, ServerContext> workspaces, WorkspaceBeanScope scope) {
    var provider = mock(ServerContextProvider.class);
    when(provider.getAllContexts()).thenReturn(workspaces);
    var context = mock(ApplicationContext.class);
    when(context.getBean(ServerContextProvider.class)).thenReturn(provider);
    when(context.getBean(WorkspaceBeanScope.class)).thenReturn(scope);
    return context;
  }

  private static JoinPoint joinPointOn(Object target) {
    var joinPoint = mock(JoinPoint.class);
    when(joinPoint.getThis()).thenReturn(target);
    return joinPoint;
  }
}
