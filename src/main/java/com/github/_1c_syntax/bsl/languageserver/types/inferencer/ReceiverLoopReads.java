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
package com.github._1c_syntax.bsl.languageserver.types.inferencer;

import com.github._1c_syntax.bsl.languageserver.cfg.CfgVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ForeachLoopVertex;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.ReceiverReadFlow.LocalReadFacts;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.ReturnedLocalFlow.Key;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.VariableFlowAnalyzer.Facts;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.parser.BSLParser;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Кеш входа параметра на первом запрошенном заголовке обхода. */
final class ReceiverLoopReads {
  private record LoopSlice(LocalReadFacts read, Optional<Set<ExecutionContext>> contexts) {
  }

  private static final class LoopRead {
    private final ForeachLoopVertex loop;
    private final AtomicReference<@Nullable LoopSlice> facts = new AtomicReference<>();

    private LoopRead(ForeachLoopVertex loop) {
      this.loop = loop;
    }
  }

  private final ReturnedLocalFlow projections;
  // Ключ относится к конкретным узлу AST и символу параметра.
  @SuppressWarnings("java:S6411")
  private final Map<URI, Map<Key, LoopRead>> loopReadsByUri = new ConcurrentHashMap<>();

  ReceiverLoopReads(ReturnedLocalFlow projections) {
    this.projections = projections;
  }

  void clear(URI uri) {
    loopReadsByUri.remove(uri);
  }

  void clear() {
    loopReadsByUri.clear();
  }

  static @Nullable ForeachLoopVertex loopOf(@Nullable CfgVertex vertex) {
    return vertex instanceof ForeachLoopVertex loop ? loop : null;
  }

  @Nullable Facts read(DocumentContext document, BSLParser.CodeBlockContext body,
    FlowLayout layout, FlowInputs inputs, BooleanSupplier complete, VariableSymbol variable, ForeachLoopVertex loop) {
    if (!ReceiverReadFlow.isBslParameter(document, variable) || inputs.externalDeclaration().test(variable)
      || inputs.sawMissing().getAsBoolean()) {
      return null;
    }
    var key = new Key(body, variable, inputs.executionContext());
    var byParameter = loopReadsByUri.computeIfAbsent(document.getUri(), ignored -> new ConcurrentHashMap<>());
    var slot = byParameter.computeIfAbsent(key, ignored -> new LoopRead(loop));
    // Не пересчитываем префикс для каждого соседнего цикла: их обслуживает обычный кеш тела.
    if (slot.loop != loop) {
      return null;
    }
    var declared = inputs.declaredFact().apply(variable);
    if (inputs.sawMissing().getAsBoolean() || ReceiverReadFlow.hasDeferredTypes(declared)) {
      return null;
    }
    var contexts = inputs.compilationContexts().apply(body).map(Set::copyOf);
    return readOrComputeLoop(document, layout, key, slot, inputs, contexts, declared, complete);
  }

  private @Nullable Facts readOrComputeLoop(DocumentContext document, FlowLayout layout, Key key, LoopRead slot,
    FlowInputs inputs, Optional<Set<ExecutionContext>> contexts, TypeSet declared, BooleanSupplier complete) {
    var cached = slot.facts.get();
    if (cached != null && cached.contexts().equals(contexts) && cached.read().matches(declared)
      && complete.getAsBoolean() && !inputs.sawMissing().getAsBoolean()) {
      return cached.read().facts();
    }

    var result = projections.readParameterBeforeLoop(document, layout, key, slot.loop, inputs,
      contexts.orElse(null), declared);
    if (result != null && complete.getAsBoolean() && !inputs.sawMissing().getAsBoolean()) {
      slot.facts.set(new LoopSlice(new LocalReadFacts(declared, result), contexts));
    }
    return result;
  }
}
