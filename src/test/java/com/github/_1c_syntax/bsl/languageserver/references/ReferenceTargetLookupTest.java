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
package com.github._1c_syntax.bsl.languageserver.references;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.context.symbol.ConstructorSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.ModuleSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.references.model.LocationRepository;
import com.github._1c_syntax.bsl.languageserver.references.model.OccurrenceType;
import com.github._1c_syntax.bsl.languageserver.references.model.Reference;
import com.github._1c_syntax.bsl.languageserver.references.model.Symbol;
import com.github._1c_syntax.bsl.languageserver.references.model.SymbolOccurrence;
import com.github._1c_syntax.bsl.languageserver.references.model.SymbolOccurrenceRepository;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.utils.GenericInterner;
import com.github._1c_syntax.utils.StringInterner;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SymbolKind;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReferenceTargetLookupTest {
  private final URI uri = URI.create("file:///target-lookup.bsl");
  private final Position position = new Position(3, 2);
  private final ServerContextProvider provider = mock(ServerContextProvider.class);
  private final ServerContext server = mock(ServerContext.class);
  private final DocumentContext document = mock(DocumentContext.class);
  private final DocumentContext foreign = mock(DocumentContext.class);
  private final SymbolTree tree = mock(SymbolTree.class);
  private final SymbolTree foreignTree = mock(SymbolTree.class);
  private final LocationRepository locations = mock(LocationRepository.class);
  private final SelfMemberResolver self = mock(SelfMemberResolver.class);
  private final ReferenceIndex index = new ReferenceIndex(provider, mock(StringInterner.class), new GenericInterner<>(),
    locations, mock(SymbolOccurrenceRepository.class), self);

  ReferenceTargetLookupTest() {
    when(provider.getServerContext(uri)).thenReturn(Optional.of(server));
    when(server.getDocumentNoLock(uri)).thenReturn(document);
    when(document.getSymbolTree()).thenReturn(tree);
    when(foreign.getSymbolTree()).thenReturn(foreignTree);
    when(foreign.tryGetSymbolTree()).thenReturn(Optional.of(foreignTree));
    var from = mock(ModuleSymbol.class);
    when(from.getOwner()).thenReturn(document);
    when(tree.getSymbolAtPosition(any())).thenReturn(from);
  }

  @Test
  void diagnosticTargetScopeRestoresTheOuterDocumentAfterFailure() {
    when(document.getFileType()).thenReturn(FileType.BSL);
    when(foreign.getFileType()).thenReturn(FileType.OS);
    assertThat(ReferenceIndex.diagnosticTargetLookupsEnabled(document)).isFalse();

    try (var outer = ReferenceIndex.openDiagnosticTargetLookups(document)) {
      assertThat(ReferenceIndex.diagnosticTargetLookupsEnabled(document)).isTrue();
      assertThatThrownBy(this::failInsideNestedDiagnosticScope)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("diagnostic failure");
      assertThat(ReferenceIndex.diagnosticTargetLookupsEnabled(document)).isTrue();
    }

    assertThat(ReferenceIndex.diagnosticTargetLookupsEnabled(document)).isFalse();
  }

  private void failInsideNestedDiagnosticScope() {
    try (var nested = ReferenceIndex.openDiagnosticTargetLookups(foreign)) {
      assertThat(ReferenceIndex.diagnosticTargetLookupsEnabled(document)).isFalse();
      assertThat(ReferenceIndex.diagnosticTargetLookupsEnabled(foreign)).isFalse();
      throw new IllegalStateException("diagnostic failure");
    }
  }

  @Test
  void localTerminalBindingTracksOccurrencesTreeAndMetadataOwner() throws Exception {
    var live = new LocationRepository();
    var lookup = new ReferenceIndex(provider, mock(StringInterner.class), new GenericInterner<>(),
      live, mock(SymbolOccurrenceRepository.class), self);
    when(document.getUri()).thenReturn(uri);
    when(server.getDocument("CommonModule.Test", ModuleType.CommonModule)).thenReturn(Optional.of(document));
    var first = mock(MethodSymbol.class);
    var second = mock(MethodSymbol.class);
    var rebuilt = mock(MethodSymbol.class);
    var external = mock(MethodSymbol.class);
    when(first.getOwner()).thenReturn(document);
    when(second.getOwner()).thenReturn(document);
    when(rebuilt.getOwner()).thenReturn(document);
    when(external.getOwner()).thenReturn(foreign);
    when(external.isExport()).thenReturn(true);
    when(tree.getMethodSymbol("First")).thenReturn(Optional.of(first));
    when(tree.getMethodSymbol("Second")).thenReturn(Optional.of(second));
    when(foreignTree.getMethodSymbol("Second")).thenReturn(Optional.of(external));
    var token = new CommonToken(1, "call");
    token.setLine(4);
    token.setCharPositionInLine(2);
    var terminal = new TerminalNodeImpl(token);

    try (var scope = lookup.openLocalTargets(document)) {
      assertThat(lookup.getTargetSymbol(uri, terminal)).isEmpty();
      live.replaceOccurrences(uri, List.of(methodOccurrence("First")));
      assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(first);
      clearInvocations(document, tree);
      assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(first);
      verify(tree, never()).getMethodSymbol("First");
      verify(document).getSymbolTree();
      verify(document, never()).tryGetSymbolTree();
      assertThat(lookup.openLocalTargets(document)).isNull();

      token.setCharPositionInLine(9);
      assertThat(lookup.getTargetSymbol(uri, terminal)).isEmpty();
      token.setCharPositionInLine(2);
      assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(first);

      var checkingTree = new CountDownLatch(1);
      var published = new CountDownLatch(1);
      when(document.getSymbolTree()).thenAnswer(ignored -> {
        checkingTree.countDown();
        assertThat(published.await(5, SECONDS)).isTrue();
        return tree;
      });

      try (var publisher = Executors.newSingleThreadExecutor()) {
        var replacement = publisher.submit(() -> {
          assertThat(checkingTree.await(5, SECONDS)).isTrue();
          live.replaceOccurrences(uri, List.of(methodOccurrence("Second")));
          published.countDown();
          return null;
        });

        assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(second);
        replacement.get(5, SECONDS);
      }
      var nextTree = mock(SymbolTree.class);
      when(nextTree.getMethodSymbol("Second")).thenReturn(Optional.of(rebuilt));
      when(document.getSymbolTree()).thenReturn(nextTree);
      assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(rebuilt);

      when(server.getDocument("CommonModule.Test", ModuleType.CommonModule)).thenReturn(Optional.of(foreign));
      assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(external);
      when(foreign.tryGetSymbolTree()).thenReturn(Optional.empty());
      assertThatThrownBy(() -> lookup.getTargetSymbol(uri, terminal))
        .isInstanceOf(ReferenceTargetUnavailableException.class);
      var updatedForeignTree = mock(SymbolTree.class);
      var updatedExternal = mock(MethodSymbol.class);
      when(updatedExternal.getOwner()).thenReturn(foreign);
      when(updatedExternal.isExport()).thenReturn(true);
      when(updatedForeignTree.getMethodSymbol("Second")).thenReturn(Optional.of(updatedExternal));
      when(foreign.tryGetSymbolTree()).thenReturn(Optional.of(updatedForeignTree));
      assertThat(lookup.getTargetSymbol(uri, terminal)).containsSame(updatedExternal);
      verify(foreign, never()).getSymbolTree();
      verify(foreign, never()).getSymbolTreeNoLock();
      live.delete(uri);
      assertThat(lookup.getTargetSymbol(uri, terminal)).isEmpty();
    }
  }

  private SymbolOccurrence methodOccurrence(String name) {
    var target = Symbol.builder().mdoRef("CommonModule.Test").moduleType(ModuleType.CommonModule)
      .scopeName("").symbolKind(SymbolKind.Method).symbolName(name).build();
    return SymbolOccurrence.of(OccurrenceType.REFERENCE, target, uri, 3, 2, 3, 8);
  }

  @Test
  void targetLookupSkipsCallerSymbolAndRangeReconstruction() {
    var method = method(false, false);
    assertThat(index.getReference(uri, position)).get().extracting(Reference::symbol).isSameAs(method);
    clearInvocations(tree);
    assertThat(index.getTargetSymbol(uri, position)).containsSame(method);
    verify(tree, never()).getSymbolAtPosition(any());
  }

  @Test
  void unavailableForeignTreeCannotProduceAStaleTarget() {
    var module = mock(ModuleSymbol.class);
    when(module.getOwner()).thenReturn(foreign);
    when(foreignTree.getModule()).thenReturn(module);
    var updatedModule = mock(ModuleSymbol.class);
    when(updatedModule.getOwner()).thenReturn(foreign);
    var updatedTree = mock(SymbolTree.class);
    when(updatedTree.getModule()).thenReturn(updatedModule);

    var dto = Symbol.builder().mdoRef("CommonModule.Test").moduleType(ModuleType.CommonModule)
      .scopeName("").symbolKind(SymbolKind.Module).symbolName("test").build();
    when(locations.findByPosition(uri, position)).thenReturn(Optional.of(SymbolOccurrence.of(
      OccurrenceType.REFERENCE, dto, uri, 3, 2, 3, 8)));
    when(server.getDocument("CommonModule.Test", ModuleType.CommonModule)).thenReturn(Optional.of(foreign));

    assertThat(index.getTargetSymbol(uri, position)).containsSame(module);
    when(foreign.tryGetSymbolTree()).thenReturn(Optional.empty());
    assertThatThrownBy(() -> index.getTargetSymbol(uri, position))
      .isInstanceOf(ReferenceTargetUnavailableException.class);
    when(foreign.tryGetSymbolTree()).thenReturn(Optional.of(updatedTree));
    assertThat(index.getTargetSymbol(uri, position)).containsSame(updatedModule);
    verify(foreign, never()).getSymbolTree();
    verify(foreign, never()).getSymbolTreeNoLock();

    when(foreign.getSymbolTree()).thenReturn(updatedTree);
    assertThat(index.getReference(uri, position)).get().extracting(Reference::symbol).isSameAs(updatedModule);
    verify(foreign).getSymbolTree();
  }

  @Test
  void symbolsAreUnavailableDuringAnotherThreadsRebuild() throws Exception {
    var target = new DocumentContext(uri, server);
    var lock = (ReentrantLock) ReflectionTestUtils.getField(target, "computeLock");
    assertThat(lock).isNotNull();
    lock.lock();
    try {
      var lookup = CompletableFuture.supplyAsync(target::tryGetSymbolTree);
      assertThat(lookup.get(5, TimeUnit.SECONDS)).isEmpty();
    } finally {
      lock.unlock();
    }
    assertThat(target.tryGetSymbolTree()).containsSame(target.getSymbolTree());
  }

  @Test
  void localTargetReadsTheTreeUnderItsLock() {
    var target = method(false, false);

    assertThat(index.getTargetSymbol(uri, position)).containsSame(target);
    verify(document).getSymbolTree();
    verify(document, never()).tryGetSymbolTree();
  }

  @Test
  void privateLocalMethodRemainsVisible() {
    assertEquivalent(method(false, false));
  }

  @Test
  void foreignPrivateMethodRemainsHidden() {
    method(true, false);
    assertEquivalent(null);
  }

  @Test
  void foreignExportedMethodRemainsVisible() {
    assertEquivalent(method(true, true));
  }

  @Test
  void foreignConstructorRemainsVisibleWithoutExport() {
    var constructor = mock(ConstructorSymbol.class);
    when(constructor.getOwner()).thenReturn(foreign);
    registerMethod(constructor, true);
    assertEquivalent(constructor);
  }

  @Test
  void missingTargetIsRetriedAfterDeclarationAppears() {
    var method = method(true, true);
    when(foreignTree.getMethodSymbol("target")).thenReturn(Optional.empty());
    assertEquivalent(null);
    when(foreignTree.getMethodSymbol("target")).thenReturn(Optional.of(method));
    assertEquivalent(method);
  }

  @Test
  void selfTargetUsesTheSameResolverWithoutCallerLookup() {
    var symbol = mock(com.github._1c_syntax.bsl.languageserver.context.symbol.Symbol.class);
    var dto = Symbol.builder().mdoRef("CommonModule.Test").moduleType(ModuleType.CommonModule)
      .scopeName(ReferenceIndex.SELF_MEMBER_SCOPE).symbolKind(SymbolKind.Property).symbolName("target").build();
    when(locations.findByPosition(uri, position)).thenReturn(Optional.of(SymbolOccurrence.of(
      OccurrenceType.REFERENCE, dto, uri, 3, 2, 3, 8)));
    when(self.resolveSelfMember(document, SymbolKind.Property, "target")).thenReturn(Optional.of(symbol));
    assertEquivalent(symbol);
    clearInvocations(tree);
    assertThat(index.getTargetSymbol(uri, position)).containsSame(symbol);
    verify(tree, never()).getSymbolAtPosition(any());
  }

  private MethodSymbol method(boolean otherDocument, boolean exported) {
    var method = mock(MethodSymbol.class);
    when(method.getOwner()).thenReturn(otherDocument ? foreign : document);
    when(method.isExport()).thenReturn(exported);
    registerMethod(method, otherDocument);
    return method;
  }

  private void registerMethod(MethodSymbol method, boolean otherDocument) {
    var dto = Symbol.builder().mdoRef("CommonModule.Test").moduleType(ModuleType.CommonModule)
      .scopeName("").symbolKind(SymbolKind.Method).symbolName("target").build();
    when(locations.findByPosition(uri, position)).thenReturn(Optional.of(SymbolOccurrence.of(
      OccurrenceType.REFERENCE, dto, uri, 3, 2, 3, 8)));
    when(server.getDocument("CommonModule.Test", ModuleType.CommonModule))
      .thenReturn(Optional.of(otherDocument ? foreign : document));
    when((otherDocument ? foreignTree : tree).getMethodSymbol("target")).thenReturn(Optional.of(method));
  }

  private void assertEquivalent(com.github._1c_syntax.bsl.languageserver.context.symbol.Symbol expected) {
    assertThat(index.getTargetSymbol(uri, position)).isEqualTo(index.getReference(uri, position).map(Reference::symbol));
    if (expected == null) {
      assertThat(index.getTargetSymbol(uri, position)).isEmpty();
    } else {
      assertThat(index.getTargetSymbol(uri, position)).containsSame(expected);
    }
  }
}
