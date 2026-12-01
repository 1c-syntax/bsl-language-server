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

import com.github._1c_syntax.bsl.languageserver.cfg.CfgEdge;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.PreprocessorFlow;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Префикс потока, влияющий на вход выбранного заголовка обхода. */
final class FlowLoopPredecessors {
  private FlowLoopPredecessors() {
  }

  /** Все входящие переходы, по которым значение может попасть в выбранную вершину. */
  static PreprocessorFlow of(FlowLayout layout, CfgVertex vertex, @Nullable PreprocessorFlow compiled) {
    var graph = layout.graph();
    Set<CfgVertex> vertices = Collections.newSetFromMap(new IdentityHashMap<>());
    Set<CfgEdge> edges = Collections.newSetFromMap(new IdentityHashMap<>());
    var pending = new ArrayDeque<CfgVertex>();
    vertices.add(vertex);
    pending.add(vertex);
    while (!pending.isEmpty()) {
      for (var edge : graph.incomingEdgesOf(pending.removeFirst())) {
        if (compiled != null && !compiled.edges().contains(edge)) {
          continue;
        }
        edges.add(edge);
        var source = graph.getEdgeSource(edge);
        if (vertices.add(source)) {
          pending.addLast(source);
        }
      }
    }
    return new PreprocessorFlow(vertices, edges);
  }
}
