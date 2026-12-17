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
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.annotations.CompilerDirectiveKind;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticScope;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticSeverity;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticTag;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticType;
import com.github._1c_syntax.bsl.languageserver.types.DereferenceLocator;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver;
import com.github._1c_syntax.bsl.languageserver.types.model.Availability;
import com.github._1c_syntax.bsl.languageserver.types.registry.FormTypesProvider;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.TerminalSymbolNode;
import com.github._1c_syntax.bsl.mdo.Form;
import com.github._1c_syntax.bsl.mdo.storage.form.FormElementType;
import com.github._1c_syntax.bsl.mdo.storage.form.FormEventHandler;
import com.github._1c_syntax.bsl.mdo.storage.form.FormEventHandlerOwner;
import com.github._1c_syntax.bsl.mdo.support.FormType;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.utils.CaseInsensitivePattern;
import lombok.RequiredArgsConstructor;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.eclipse.lsp4j.Diagnostic;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Проверяет прямые вызовы контекстных серверных методов формы из событий,
 * для которых Синтакс-помощник запрещает такие вызовы.
 *
 * @see <a href="https://its.1c.ru/db/pubv8devui/content/282/hdoc">Проверка серверных вызовов в обработчиках событий</a>
 */
@DiagnosticMetadata(
  type = DiagnosticType.ERROR,
  severity = DiagnosticSeverity.CRITICAL,
  scope = DiagnosticScope.BSL,
  modules = {
    ModuleType.FormModule
  },
  minutesToFix = 15,
  tags = {
    DiagnosticTag.DESIGN
  }
)
@RequiredArgsConstructor
public class ServerCallsInFormEventsDiagnostic extends AbstractListenerDiagnostic {

  private static final Pattern LEGACY_EVENT_SUFFIX = CaseInsensitivePattern.compile(
    ".*(ПриАктивизацииСтроки|OnActivateRow|НачалоВыбора|OnStartChoice)$"
  );

  // Канонические имена из метаданных. Запрет подтверждён в Синтакс-помощнике 8.3.27 и 8.5.1.
  private static final Set<String> FORM_EVENTS = Set.of(
    "BeforeWrite", "AfterWrite", "ActivationProcessing", "BeforeStart", "BeforeExecute"
  );
  private static final Map<FormElementType, Set<String>> ELEMENT_EVENTS = Map.of(
    FormElementType.TABLE, Set.of(
      "BeforeAddRow", "BeforeRowChange", "BeforeEditEnd", "BeforeExpand", "BeforeCollapse", "BeforeDeleteRow",
      "OnActivateField", "OnActivateRow", "OnActivateCell", "OnStartEdit", "OnEditEnd", "OnCurrentParentChange",
      "OnHover"
    ),
    FormElementType.INPUT_FIELD, Set.of(
      "AutoComplete", "EditTextChange", "StartChoice", "StartListChoice", "ChoiceProcessing", "TextEditEnd"
    ),
    FormElementType.CALENDAR_FIELD, Set.of("OnActivateDate", "OnPeriodOutput"),
    FormElementType.SPREAD_SHEET_DOCUMENT_FIELD, Set.of("OnActivate"),
    FormElementType.GRAPHICAL_SCHEMA_FIELD, Set.of("OnActivate")
  );
  private static final Set<Availability> FORM_CLIENTS = Set.of(
    Availability.THIN_CLIENT, Availability.WEB_CLIENT, Availability.THICK_CLIENT,
    Availability.MOBILE_CLIENT, Availability.MOBILE_APPLICATION_CLIENT
  );
  private static final Set<Availability> DESKTOP_CLIENTS = Set.of(
    Availability.THIN_CLIENT, Availability.WEB_CLIENT, Availability.THICK_CLIENT);
  private static final Set<Availability> CALENDAR_CLIENTS = Set.of(Availability.THIN_CLIENT, Availability.THICK_CLIENT);
  private static final Set<String> DESKTOP_EVENTS = Set.of("BeforeStart", "BeforeExecute", "OnHover");
  private static final RestrictedEvent UNRESTRICTED = new RestrictedEvent("", Set.of());

  private record RestrictedEvent(String name, Set<Availability> clients) {
  }

  private final CompilationContextResolver compilationContextResolver;
  private final TypeService typeService;
  private Map<String, RestrictedEvent> eventsByHandler = Map.of();
  private boolean legacyEvent;
  private @Nullable RestrictedEvent boundEvent;

  @Override
  public List<Diagnostic> getDiagnostics(DocumentContext documentContext) {
    eventsByHandler = documentContext.getMdObject()
      .filter(Form.class::isInstance).map(Form.class::cast)
      .filter(form -> form.getFormType() == FormType.MANAGED)
      .map(ServerCallsInFormEventsDiagnostic::restrictedEventsByHandler)
      .orElseGet(Map::of);
    return super.getDiagnostics(documentContext);
  }

  @Override
  public void enterSub(BSLParser.SubContext ctx) {
    documentContext.getSymbolTree().getMethodSymbol(ctx).ifPresent(method -> {
      var name = method.getName();
      legacyEvent = LEGACY_EVENT_SUFFIX.matcher(name).matches();
      var event = eventsByHandler.get(name);
      if (event != null && hasUniqueDeclaration(name)) {
        boundEvent = event;
      }
    });
  }

  @Override
  public void exitSub(BSLParser.SubContext ctx) {
    legacyEvent = false;
    boundEvent = null;
  }

  @Override
  public void enterGlobalMethodCall(BSLParser.GlobalMethodCallContext ctx) {
    var event = boundEvent;
    if ((!legacyEvent && event == null) || ctx.methodName() == null) {
      return;
    }
    var methodName = ctx.methodName().getText();
    documentContext.getSymbolTree().getMethodSymbol(methodName)
      .filter(method -> method.getCompilerDirectiveKind().orElse(null) == CompilerDirectiveKind.AT_SERVER)
      .ifPresent(method -> {
        if (legacyEvent) {
          diagnosticStorage.addDiagnostic(ctx, info.getMessage(methodName));
        } else if (event != null && hasUniqueDeclaration(methodName) && isServerTransition(ctx, method, event)) {
          var message = info.getResourceString("contextServerCallMessage", event.name(), methodName);
          diagnosticStorage.addDiagnostic(ctx, message);
        }
      });
  }

  @Override
  public void enterMethodCall(BSLParser.MethodCallContext ctx) {
    var event = boundEvent;
    var name = ctx.methodName() == null ? null : ctx.methodName().IDENTIFIER();
    if (event == null || name == null || !hasUniqueDeclaration(name.getText())) {
      return;
    }
    var dereference = DereferenceLocator.locate(name);
    if (dereference == null || !(dereference.getLeft() instanceof TerminalSymbolNode left)
      || !(left.getRepresentingAst() instanceof TerminalNode receiver)) {
      return;
    }
    var receivers = typeService.accessTargetsAt(documentContext, receiver, null);
    if (receivers.size() != 1 || !FormTypesProvider.isCurrentFormProperty(receivers.getFirst().descriptor())) {
      return;
    }
    var owner = receivers.getFirst().owner();
    var targets = typeService.accessTargetsAt(documentContext, name, null);
    if (owner == null || targets.size() != 1 || !owner.equals(targets.getFirst().owner())) {
      return;
    }
    if (targets.getFirst().descriptor().getSourceSymbol().orElse(null) instanceof MethodSymbol method
      && method.getOwner().getUri().equals(documentContext.getUri())
      && method.getCompilerDirectiveKind().orElse(null) == CompilerDirectiveKind.AT_SERVER
      && isServerTransition(ctx, method, event)) {
      var qualifiedName = receiver.getText() + "." + name.getText();
      var message = info.getResourceString("qualifiedContextServerCallMessage", event.name(), qualifiedName);
      diagnosticStorage.addDiagnostic(Ranges.create(receiver.getSymbol(), ctx.getStop()), message);
    }
  }

  private boolean hasUniqueDeclaration(String methodName) {
    return compilationContextResolver.declarations(documentContext).getOrDefault(methodName, List.of()).size() == 1;
  }

  private boolean isServerTransition(ParserRuleContext call, MethodSymbol method, RestrictedEvent event) {
    var caller = compilationContextResolver.contextAt(documentContext, Ranges.create(call).getStart());
    var declaration = compilationContextResolver.declarationContexts(method);
    if (caller.isEmpty() || declaration.isEmpty()) {
      return false;
    }
    var transitions = compilationContextResolver.serverCallContexts(method, declaration.orElseThrow());
    var clients = compilationContextResolver.platformContexts(event.clients());
    return caller.orElseThrow().contexts().stream()
      .anyMatch(context -> clients.contains(context) && transitions.contains(context));
  }

  private static Map<String, RestrictedEvent> restrictedEventsByHandler(Form form) {
    var data = form.getData();
    var result = new TreeMap<String, RestrictedEvent>(String.CASE_INSENSITIVE_ORDER);
    collectBindings(data.getEventHandlers(), FORM_EVENTS, null, result);
    for (var element : data.getPlainElements()) {
      if (element instanceof FormEventHandlerOwner owner) {
        var type = element.getType();
        collectBindings(owner.getEventHandlers(), ELEMENT_EVENTS.getOrDefault(type, Set.of()), type, result);
      }
    }
    data.getCommands().forEach(command -> result.put(command.getAction(), UNRESTRICTED));
    result.values().removeIf(event -> event == UNRESTRICTED);
    return result;
  }

  private static void collectBindings(List<FormEventHandler> bindings, Set<String> restricted,
                                      @Nullable FormElementType type, Map<String, RestrictedEvent> result) {
    for (var binding : bindings) {
      var name = binding.event();
      var uniqueEvent = restricted.contains(name)
        && bindings.stream().filter(other -> name.equals(other.event())).count() == 1;
      var event = uniqueEvent ? new RestrictedEvent(name, clientContexts(name, type)) : UNRESTRICTED;
      // Один обработчик может обслуживать несколько владельцев с одинаковым запретом.
      result.merge(binding.handler(), event, (first, second) -> first.equals(second) ? first : UNRESTRICTED);
    }
  }

  private static Set<Availability> clientContexts(String event, @Nullable FormElementType type) {
    if (type == FormElementType.CALENDAR_FIELD) {
      return CALENDAR_CLIENTS;
    }
    if (type == FormElementType.GRAPHICAL_SCHEMA_FIELD || DESKTOP_EVENTS.contains(event)) {
      return DESKTOP_CLIENTS;
    }
    return FORM_CLIENTS;
  }
}
