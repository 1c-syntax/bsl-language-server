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
package com.github._1c_syntax.bsl.languageserver.diagnostics;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticScope;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticSeverity;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticTag;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticType;
import com.github._1c_syntax.bsl.languageserver.references.ReferenceIndex;
import com.github._1c_syntax.bsl.languageserver.references.model.LocationRepository;
import com.github._1c_syntax.bsl.languageserver.references.model.SymbolOccurrence;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CallAvailability;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver.Declaration;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver.MethodContext;
import com.github._1c_syntax.bsl.languageserver.utils.Positions;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.mdo.Form;
import com.github._1c_syntax.bsl.mdo.support.FormType;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.types.ModuleType;
import lombok.RequiredArgsConstructor;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.eclipse.lsp4j.SymbolKind;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@DiagnosticMetadata(
  type = DiagnosticType.CODE_SMELL,
  severity = DiagnosticSeverity.MAJOR,
  scope = DiagnosticScope.BSL,
  modules = {ModuleType.FormModule},
  minutesToFix = 15,
  activatedByDefault = false,
  tags = {DiagnosticTag.PERFORMANCE, DiagnosticTag.STANDARD}
)
@RequiredArgsConstructor
public class ServerCallsOnFormOpeningDiagnostic extends AbstractDiagnostic {

  private static final List<String> OPENING_EVENTS = List.of("OnOpen", "OnReopen");

  private final LocationRepository locationRepository;
  private final CompilationContextResolver contextResolver;

  @Override
  protected void check() {
    if (!(documentContext.getMdObject().orElse(null) instanceof Form form) || form.getFormType() != FormType.MANAGED) {
      return;
    }

    var eventsByHandler = openingEventsByHandler(form);
    if (eventsByHandler.isEmpty()) {
      return;
    }
    var subs = documentContext.getAst().subs();
    if (subs == null) {
      return;
    }
    var symbols = documentContext.getSymbolTree();
    for (var sub : subs.sub()) {
      var procedure = sub.procedure();
      if (procedure == null || procedure.subCodeBlock() == null) {
        continue;
      }
      var events = symbols.getMethodSymbol(sub).map(MethodSymbol::getName).map(eventsByHandler::get).orElse(null);
      if (events != null) {
        checkCalls(procedure.subCodeBlock(), String.join(" / ", events));
      }
    }
  }

  private Map<String, List<String>> openingEventsByHandler(Form form) {
    var eventsByHandler = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
    var bindings = form.getData().getEventHandlers();
    for (var event : OPENING_EVENTS) {
      var matches = bindings.stream().filter(binding -> event.equalsIgnoreCase(binding.event())).toList();
      if (matches.size() == 1) {
        eventsByHandler.computeIfAbsent(matches.getFirst().handler(), name -> new ArrayList<>())
          .add(info.getResourceString(event));
      }
    }
    return eventsByHandler;
  }

  private void checkCalls(BSLParser.SubCodeBlockContext body, String events) {
    for (var call : Trees.findAllRuleNodes(body, BSLParser.RULE_globalMethodCall, BSLParser.RULE_methodCall)) {
      var name = switch (call) {
        case BSLParser.GlobalMethodCallContext global -> global.methodName();
        case BSLParser.MethodCallContext qualified -> qualified.methodName();
        default -> null;
      };
      if (name != null && name.IDENTIFIER() != null && invokesServer(name.IDENTIFIER())) {
        diagnosticStorage.addDiagnostic(Ranges.create(name.IDENTIFIER()), info.getMessage(events));
      }
    }
  }

  private boolean invokesServer(TerminalNode name) {
    var position = Positions.create(name);
    // Экспорт и доступность зависят от ветки препроцессора. Проверяем их для каждого объявления.
    var symbol = locationRepository.findByPosition(documentContext.getUri(), position)
      .map(SymbolOccurrence::symbol)
      .orElse(null);
    if (symbol == null || symbol.symbolKind() != SymbolKind.Method
      || ReferenceIndex.SELF_MEMBER_SCOPE.equals(symbol.scopeName())) {
      return false;
    }
    var owner = documentContext.getServerContext().getDocument(symbol.mdoRef(), symbol.moduleType()).orElse(null);
    if (owner == null) {
      return false;
    }
    boolean sameModule = owner.getUri().equals(documentContext.getUri());
    if (!sameModule && owner.getModuleType() != ModuleType.CommonModule) {
      return false;
    }

    var caller = contextResolver.contextAt(documentContext, position);
    if (caller.isEmpty()) {
      return false;
    }
    var callerProfile = caller.orElseThrow();
    var definitions = contextResolver.declarations(owner).getOrDefault(symbol.symbolName(), List.of());
    return callerProfile.contexts().stream()
      .filter(ExecutionContext.MANAGED_CLIENTS::contains)
      .anyMatch(context -> invokesServerIn(context, callerProfile, owner, definitions, sameModule));
  }

  private boolean invokesServerIn(ExecutionContext context, MethodContext caller, DocumentContext owner,
                                  List<Declaration> definitions, boolean sameModule) {
    ExecutionContext target = null;
    for (var definition : definitions) {
      if (!sameModule && !definition.exported()) {
        continue;
      }
      var profile = contextResolver.methodContext(owner, definition.directive());
      var availability = contextResolver.availability(documentContext, caller, owner, definition, profile, context);
      if (availability == CallAvailability.UNKNOWN) {
        return false;
      }
      if (availability == CallAvailability.AVAILABLE) {
        if (target != null) {
          return false;
        }
        target = contextResolver.targetContext(documentContext, owner, profile.orElseThrow(), context);
      }
    }
    return target != null && CompilationContextResolver.isServerTransition(context, target);
  }
}
