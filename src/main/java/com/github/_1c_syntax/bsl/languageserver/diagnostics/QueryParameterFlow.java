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

import com.github._1c_syntax.bsl.languageserver.cfg.BasicBlockVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgBuildOptions;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgEdge;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgEdgeType;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ConditionalVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraph;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraphIndex;
import com.github._1c_syntax.bsl.languageserver.cfg.ForLoopVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.PreprocessorConditionVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.PreprocessorFlow;
import com.github._1c_syntax.bsl.languageserver.cfg.TryExceptVertex;
import com.github._1c_syntax.bsl.languageserver.cfg.WhileLoopVertex;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.variable.VariableKind;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Check;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Query;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Ref;
import com.github._1c_syntax.bsl.languageserver.diagnostics.QueryParameterState.Value;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.compilation.CompilationContextResolver;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.parser.SDBLParser;
import com.github._1c_syntax.bsl.types.ModuleType;
import org.antlr.v4.runtime.ParserRuleContext;
import org.eclipse.lsp4j.Range;
import org.jgrapht.alg.connectivity.KosarajuStrongConnectivityInspector;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Анализ достижимых альтернатив одного документа, включая однозначные вызовы в том же модуле. */
final class QueryParameterFlow {
  static final int ALTERNATIVES = 16;
  // Число переходов к локальным помощникам, без начального метода.
  private static final int CALL_DEPTH = 5;
  private static final int MAX_SUMMARIES = 1024;

  record Body(BSLParser.CodeBlockContext block, List<? extends BSLParser.ParamContext> params, boolean method) { }
  record Cause(BSLParser.NewExpressionContext allocation, ParserRuleContext version, String name, QueryText.Source source) { }
  record Finding(Cause cause, String messageKey, List<Range> executions) { }
  private record Step(CfgVertex vertex, QueryParameterState state, boolean iteration) { }
  private record Invocation(Body body, ParserRuleContext caller, Set<ExecutionContext> contexts,
                            QueryParameterState arguments, Set<BSLParser.CodeBlockContext> stack) { }

  private final DocumentContext document;
  private final ControlFlowGraphIndex graphs;
  private final CompilationContextResolver contexts;
  private final TypeService types;
  private final Map<String, Boolean> platformTypes = new HashMap<>();
  final String[] lines;
  private final Map<String, List<Body>> methods = new HashMap<>();
  private final Map<String, List<QueryText.Parameter>> parameters = new HashMap<>();
  private Map<String, SDBLParser.QueryPackageContext> documentQueries;
  final Map<BSLParser.StringContext, QueryText> literals = new HashMap<>();
  private final Map<Cause, Set<Range>> omissions = new LinkedHashMap<>();
  private final Map<Range, Set<Cause>> definite = new HashMap<>();
  private final Set<BSLParser.CodeBlockContext> active = new HashSet<>();
  private final Set<Body> candidates = new LinkedHashSet<>();
  private final Map<Body, Set<Check>> repeatedGuards = new HashMap<>();
  private final Map<Body, Set<ExecutionContext>> bodyContexts = new HashMap<>();
  private final LinkedHashSet<Body> deferred = new LinkedHashSet<>();
  private final Set<Body> visitedBodies = new HashSet<>();
  private final LinkedHashMap<Invocation, List<QueryParameterState>> summaries = new LinkedHashMap<>(16, 0.75f, true);
  private final Map<Body, Set<String>> moduleNames = new HashMap<>();
  private final Map<Body, Set<String>> outputNames = new HashMap<>();

  QueryParameterFlow(DocumentContext document, ControlFlowGraphIndex graphs, CompilationContextResolver contexts,
                     TypeService types) {
    this.document = document;
    this.graphs = graphs;
    this.contexts = contexts;
    this.types = types;
    lines = document.getContentList();
  }

  List<Finding> analyze() {
    var ast = document.getAst();
    var bodies = new ArrayList<Body>();
    var exported = new HashSet<Body>();
    if (ast.subs() != null) {
      for (var sub : ast.subs().sub()) {
        var proc = sub.procedure();
        var func = sub.function();
        if (proc == null && func == null) {
          continue;
        }
        var subBlock = proc == null ? func.subCodeBlock() : proc.subCodeBlock();
        if (subBlock == null || subBlock.codeBlock() == null) {
          continue;
        }
        var name = proc == null ? func.funcDeclaration().subName() : proc.procDeclaration().subName();
        if (name == null || name.IDENTIFIER() == null) {
          continue;
        }
        var params = proc == null ? func.funcDeclaration().paramList() : proc.procDeclaration().paramList();
        var body = new Body(subBlock.codeBlock(), params == null ? List.of() : params.param(), true);
        methods.computeIfAbsent(key(name.getText()), ignored -> new ArrayList<>()).add(body);
        bodies.add(body);
        if ((proc == null ? func.funcDeclaration().EXPORT_KEYWORD() : proc.procDeclaration().EXPORT_KEYWORD()) != null) {
          exported.add(body);
        }
      }
    }
    if (ast.fileCodeBlock() != null && ast.fileCodeBlock().codeBlock() != null) {
      bodies.add(new Body(ast.fileCodeBlock().codeBlock(), List.of(), false));
    }
    if (ast.fileCodeBlockBeforeSub() != null && ast.fileCodeBlockBeforeSub().codeBlock() != null) {
      bodies.add(new Body(ast.fileCodeBlockBeforeSub().codeBlock(), List.of(), false));
    }

    var callers = new HashMap<Body, Set<Body>>();
    for (var body : bodies) {
      for (var node : Trees.findAllRuleNodes(body.block, BSLParser.RULE_newExpression, BSLParser.RULE_globalMethodCall)) {
        if (node instanceof BSLParser.NewExpressionContext creation && queryConstructor(creation)) {
          candidates.add(body);
        } else if (node instanceof BSLParser.GlobalMethodCallContext call) {
          var target = method(call.methodName().getText());
          if (target != null) {
            callers.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(body);
          }
        }
      }
    }
    var queue = new ArrayDeque<>(candidates);
    while (!queue.isEmpty()) {
      for (var caller : callers.getOrDefault(queue.removeFirst(), Set.of())) {
        if (candidates.add(caller)) {
          queue.add(caller);
        }
      }
    }
    if (!candidates.isEmpty() && PreprocessorDeadCode.collect(document, contexts, ast).wellFormed()) {
      indexModuleNames(bodies, callers);
      for (var body : entryPoints(callers, exported)) {
        run(body, new QueryParameterState(), null, null);
      }
      while (!deferred.isEmpty()) {
        var body = deferred.removeFirst();
        if (!visitedBodies.contains(body)) {
          run(body, new QueryParameterState(), null, null);
        }
      }
    }
    return findings();
  }

  // У локального помощника нет произвольного входа, даже если все вызовы отсечены условием.
  // В изолированной группе взаимной рекурсии достаточно начать с одного метода.
  private Set<Body> entryPoints(Map<Body, Set<Body>> callers, Set<Body> exported) {
    var graph = new DefaultDirectedGraph<Body, DefaultEdge>(DefaultEdge.class);
    candidates.forEach(graph::addVertex);
    for (var body : candidates) {
      for (var caller : callers.getOrDefault(body, Set.of())) {
        graph.addEdge(caller, body);
      }
    }
    var roots = new LinkedHashSet<>(candidates);
    roots.retainAll(exported);
    for (var component : new KosarajuStrongConnectivityInspector<>(graph).stronglyConnectedSets()) {
      if (component.stream().noneMatch(body -> exported.contains(body)
        || !component.containsAll(callers.getOrDefault(body, Set.of())))) {
        roots.add(component.iterator().next());
      }
    }
    return roots;
  }

  static String key(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  boolean queryConstructor(BSLParser.NewExpressionContext creation) {
    if (creation.typeName() == null) {
      return false;
    }
    var name = key(creation.typeName().getText());
    return (name.equals("query") || name.equals("запрос")) && platformType(name);
  }

  boolean platformType(String name) {
    return platformTypes.computeIfAbsent(name,
      spelling -> types.resolve(spelling, document.getFileType()).map(type -> type.kind() == TypeKind.PLATFORM)
        .orElse(true));
  }

  Body method(String name) {
    var targets = methods.get(key(name));
    return targets != null && targets.size() == 1 ? targets.getFirst() : null;
  }

  boolean canEnter(Body body) {
    if (active.contains(body.block)) {
      return false;
    }
    if (active.size() > CALL_DEPTH) {
      if (candidates.contains(body) && !visitedBodies.contains(body)) {
        deferred.add(body);
      }
      return false;
    }
    return true;
  }

  List<QueryParameterState> call(Body body, QueryParameterState arguments, ParserRuleContext caller,
                                 Set<ExecutionContext> callerContexts) {
    var invocation = new Invocation(body, caller, callerContexts, arguments, Set.copyOf(active));
    if (summaries.containsKey(invocation)) {
      return summaries.get(invocation);
    }
    var result = run(body, arguments, caller, callerContexts);
    for (var exit : result) {
      exit.scopeStructures(arguments, caller);
    }
    // Повторы сосредоточены в текущем подграфе, в том числе в конце больших модулей.
    if (summaries.size() == MAX_SUMMARIES) {
      summaries.pollFirstEntry();
    }
    summaries.put(invocation, result);
    return result;
  }

  // В ключ вызова входят только переменные модуля, доступные методу и используемые им или его помощниками.
  private void indexModuleNames(List<Body> bodies, Map<Body, Set<Body>> callers) {
    var symbols = document.getSymbolTree();
    var globals = new HashMap<String, VariableSymbol>();
    for (var variable : symbols.getVariablesOfScope(symbols.getModule())) {
      if (variable.getKind() == VariableKind.MODULE) {
        globals.put(key(variable.getName()), variable);
      }
    }
    if (globals.isEmpty()) {
      return;
    }
    var pending = new ArrayDeque<Body>();
    for (var body : bodies) {
      var names = new HashSet<String>();
      for (var id : Trees.findAllTokenNodes(body.block, BSLParser.IDENTIFIER)) {
        var name = key(id.getText());
        if (globals.containsKey(name)) {
          names.add(name);
        }
      }
      moduleNames.put(body, names);
      if (!names.isEmpty()) {
        pending.add(body);
      }
    }
    while (!pending.isEmpty()) {
      var callee = pending.removeFirst();
      for (var caller : callers.getOrDefault(callee, Set.of())) {
        if (moduleNames.get(caller).addAll(moduleNames.get(callee))) {
          pending.add(caller);
        }
      }
    }
    moduleNames.forEach((body, names) -> names.removeIf(name -> {
      var global = globals.get(name);
      return symbols.getVariableSymbolInScope(body.block, global.getName()).filter(global::equals).isEmpty();
    }));
  }

  Set<String> moduleNames(Body body) {
    return moduleNames.getOrDefault(body, Set.of());
  }

  private Set<String> outputNames(Body body) {
    return outputNames.computeIfAbsent(body, method -> {
      var names = new HashSet<>(moduleNames(method));
      for (var param : method.params()) {
        if (param.VAL_KEYWORD() == null) {
          names.add(key(param.IDENTIFIER().getText()));
        }
      }
      return names;
    });
  }

  private Set<ExecutionContext> allowedContexts(Body body) {
    var allowed = ExecutionContext.copyOf(contexts.possibleContexts(document, body.block)
      .orElseGet(() -> contexts.supportedContexts(document)));
    if (body.method && document.getModuleType() == ModuleType.UNKNOWN) {
      // У одиночного файла нет метаданных модуля, но явная директива у метода сохраняется.
      BSLParser.SubContext sub = Trees.getAncestorByRuleIndex(body.block, BSLParser.RULE_sub);
      document.getSymbolTree().getMethodSymbol(sub).flatMap(MethodSymbol::getCompilerDirectiveKind)
        .ifPresent(directive -> {
          switch (directive) {
            case AT_CLIENT -> allowed.retainAll(ExecutionContext.CLIENTS);
            case AT_SERVER, AT_SERVER_NO_CONTEXT -> allowed.retainAll(ExecutionContext.SERVER_CONTEXTS);
            default -> { /* метод доступен с обеих сторон */ }
          }
        });
    }
    return allowed;
  }

  private List<QueryParameterState> run(Body body, QueryParameterState initial, ParserRuleContext caller,
                                        Set<ExecutionContext> callerContexts) {
    active.add(body.block);
    try {
      var graph = graphs.graphOf(document, body.block, CfgBuildOptions.defaults());
      var allowed = ExecutionContext.copyOf(bodyContexts.computeIfAbsent(body, this::allowedContexts));
      if (callerContexts != null) {
        allowed.retainAll(callerContexts);
      }
      if (allowed.isEmpty()) {
        return List.of();
      }
      visitedBodies.add(body);
      var guards = repeatedGuards.computeIfAbsent(body, ignored -> repeatedChecks(graph, moduleNames(body), body));
      var exits = new Exits(outputNames(body));
      if (graph.vertexSet().stream().noneMatch(PreprocessorConditionVertex.class::isInstance)) {
        walk(body, graph, graph.edgeSet(), initial, caller, allowed, guards, exits);
      } else {
        for (var variant : allowed) {
          var edges = PreprocessorFlow.of(graph, Set.of(variant), document.getFileType()).edges();
          walk(body, graph, edges, initial, caller, Set.of(variant), guards, exits);
        }
      }
      return exits.states;
    } finally {
      active.remove(body.block);
    }
  }

  private static Set<Check> repeatedChecks(ControlFlowGraph graph, Set<String> shared, Body body) {
    var once = new HashSet<Check>();
    var repeated = new HashSet<Check>();
    for (var vertex : graph.vertexSet()) {
      var expr = condition(vertex);
      var guard = QueryParameterExpressions.guard(expr);
      if (guard != null) {
        var check = guard.check();
        if (check.test().equals("filled") || !once.add(check) || shared.contains(check.root())
          || vertex instanceof WhileLoopVertex || !check.test().isEmpty() && body.params().stream()
          .anyMatch(param -> key(param.IDENTIFIER().getText()).equals(check.root()))) {
          repeated.add(check);
        }
      } else if (expr != null) {
        // Один и тот же тест может использоваться как часть составного условия.
        for (int i = 0; i + 1 < expr.member().size(); i++) {
          var part = QueryParameterExpressions.comparison(expr, i);
          if (part != null) {
            repeated.add(part.check());
          }
        }
      }
    }
    return repeated;
  }

  private static BSLParser.ExpressionContext condition(CfgVertex vertex) {
    if (vertex instanceof ConditionalVertex branch) {
      return branch.getExpression();
    }
    return vertex instanceof WhileLoopVertex loop ? loop.getExpression() : null;
  }

  /** Версии одного запроса на выходе из помощника нельзя объединять до выполнения в вызывающем коде. */
  private static final class Exits {
    private final Set<String> outputs;
    private final List<QueryParameterState> states = new ArrayList<>();

    Exits(Set<String> outputs) {
      this.outputs = outputs;
    }

    void add(QueryParameterState input) {
      // Локальные переменные и параметры по значению не создают разных выходов для вызывающего кода.
      var state = input.copy();
      state.variables.keySet().retainAll(outputs);
      state.guards.keySet().removeIf(check -> !outputs.contains(check.root()));
      int last = -1;
      for (int i = 0; i < states.size(); i++) {
        var previous = states.get(i);
        if (previous.normal != state.normal) {
          continue;
        }
        last = i;
        // Даже при одинаковом наборе запросов наружу могут вернуться ссылки на разные экземпляры.
        if (previous.queries.equals(state.queries) && previous.returned.equals(state.returned)
          && previous.sameQueryBindings(state)) {
          states.set(i, previous.merge(state));
          return;
        }
      }
      if (states.size() < ALTERNATIVES || last < 0) {
        states.add(state);
      } else {
        states.set(last, states.get(last).merge(state));
      }
    }
  }

  private void walk(Body body, ControlFlowGraph graph, Set<CfgEdge> edges, QueryParameterState initial,
                    ParserRuleContext caller, Set<ExecutionContext> context, Set<Check> guards, Exits exits) {
    var transfer = new QueryParameterExpressions(this, body, caller, context);
    var pending = new ArrayDeque<Step>();
    var visited = new HashMap<CfgVertex, Set<QueryParameterState>>();
    var overflow = new HashMap<CfgVertex, QueryParameterState>();
    var iterations = new HashMap<CfgVertex, Set<QueryParameterState>>();
    pending.add(new Step(graph.getEntryPoint(), initial, false));
    while (!pending.isEmpty()) {
      var step = pending.removeFirst();
      var vertex = step.vertex;
      var input = step.state;
      var seen = (step.iteration ? iterations : visited).computeIfAbsent(vertex, ignored -> new LinkedHashSet<>());
      if (seen.contains(input)) {
        continue;
      }
      if (seen.size() < ALTERNATIVES) {
        seen.add(input);
      } else {
        var previous = overflow.get(vertex);
        input = (previous == null ? seen.iterator().next() : previous).merge(input);
        if (input.equals(previous)) {
          continue;
        }
        overflow.put(vertex, input);
      }
      if (vertex == graph.getExitPoint()) {
        if (caller != null) {
          exits.add(input);
        }
        continue;
      }
      var expr = condition(vertex);
      do {
        var state = input.copy();
        Boolean known = null;
        if (vertex instanceof BasicBlockVertex block) {
          for (var statement : block.statements()) {
            transfer.statement(statement, state);
          }
        } else if (expr != null) {
          known = transfer.condition(expr, state);
        } else if (vertex.getAst().isPresent()) {
          known = transfer.loopHeader(vertex.getAst().get(), state, step.iteration);
        }
        if (!state.normal || raises(vertex)) {
          transfer.failures.add(state);
        } else {
          for (var edge : graph.outgoingEdgesOf(vertex)) {
            if (!edges.contains(edge) || vertex instanceof TryExceptVertex && edge.getType() == CfgEdgeType.FALSE_BRANCH) {
              continue;
            }
            var next = branch(expr, known, edge, state, guards);
            if (next != null) {
              var target = graph.getEdgeTarget(edge);
              boolean iteration = target instanceof ForLoopVertex && (edge.getType() == CfgEdgeType.LOOP_ITERATION
                || vertex instanceof BasicBlockVertex block && !block.statements().isEmpty()
                && block.statements().getLast() instanceof BSLParser.ContinueStatementContext);
              pending.addLast(new Step(target, next, iteration));
            }
          }
        }
        if (!transfer.failures.isEmpty()) {
          var handler = exceptionHandler(vertex, graph, edges);
          for (var failure : transfer.failures) {
            failure.normal = handler != null;
            if (handler != null) {
              pending.addLast(new Step(handler, failure, false));
            } else if (caller != null) {
              exits.add(failure);
            }
          }
          transfer.failures.clear();
        }
      } while (transfer.nextPath());
    }
  }

  private static CfgVertex exceptionHandler(CfgVertex vertex, ControlFlowGraph graph, Set<CfgEdge> edges) {
    for (var node = vertex.getAst().orElse(null); node != null; node = node.getParent()) {
      if (node instanceof BSLParser.TryCodeBlockContext) {
        for (var candidate : graph.vertexSet()) {
          if (candidate instanceof TryExceptVertex branch && branch.getTryStatement() == node.getParent()) {
            return graph.outgoingEdgesOf(branch).stream()
              .filter(edge -> edges.contains(edge) && edge.getType() == CfgEdgeType.FALSE_BRANCH)
              .map(graph::getEdgeTarget).findFirst().orElse(null);
          }
        }
      }
    }
    return null;
  }

  private static boolean raises(CfgVertex vertex) {
    return vertex instanceof BasicBlockVertex block && !block.statements().isEmpty()
      && block.statements().getLast() instanceof BSLParser.RaiseStatementContext;
  }

  private static QueryParameterState branch(BSLParser.ExpressionContext expr, Boolean known, CfgEdge edge,
                                            QueryParameterState state, Set<Check> guards) {
    if (edge.getType() != CfgEdgeType.TRUE_BRANCH && edge.getType() != CfgEdgeType.FALSE_BRANCH) {
      return state;
    }
    boolean truth = edge.getType() == CfgEdgeType.TRUE_BRANCH;
    var guard = QueryParameterExpressions.guard(expr);
    if (known != null && known != truth) {
      return null;
    }
    if (guard != null && guards.contains(guard.check())) {
      var next = state.copy();
      next.guards.put(guard.check(), truth != guard.negated());
      return next;
    }
    return state;
  }

  void execute(Value receiver, QueryParameterState state, BSLParser.MethodNameContext call) {
    var site = QueryText.range(call, lines);
    var missing = new HashSet<Cause>();
    if (receiver instanceof Ref ref) {
      var query = state.queries.get(ref);
      if (query != null && query.text() != null && !query.unknownName()) {
        inspect(ref, query, site, missing);
      }
    }
    if (!missing.isEmpty()) {
      // С достоверно пропущенным параметром выполнение запроса не завершается нормально.
      state.normal = false;
    }
    // Один вызов может получать разные объекты или версии текста, в том числе без параметров.
    definite.merge(site, missing, (previous, current) -> {
      previous.retainAll(current);
      return previous;
    });
  }

  private List<QueryText.Parameter> parameters(QueryText text) {
    if (!text.hasMarker()) {
      return List.of();
    }
    return parameters.computeIfAbsent(text.value(), ignored -> {
      if (documentQueries == null) {
        documentQueries = new HashMap<>();
        for (var query : document.getQueries()) {
          var tree = query.getAst();
          documentQueries.put(tree.getStart().getInputStream().toString(), tree);
        }
      }
      return text.parameters(documentQueries, lines);
    });
  }

  private void inspect(Ref ref, Query query, Range site, Set<Cause> missing) {
    for (var parameter : parameters(query.text())) {
      var name = key(parameter.name());
      if (query.bound().contains(name)) {
        continue;
      }
      var cause = new Cause(ref.allocation(), query.version(), parameter.name(), query.text().source(parameter));
      omissions.computeIfAbsent(cause, ignored -> new LinkedHashSet<>()).add(site);
      if (!query.uncertain().contains(name)) {
        missing.add(cause);
      }
    }
  }

  private List<Finding> findings() {
    var result = new ArrayList<Finding>();
    omissions.forEach((cause, sites) -> {
      boolean certain = sites.stream().anyMatch(site -> definite.get(site).contains(cause));
      result.add(new Finding(cause, certain ? "diagnosticMessage" : "possible", List.copyOf(sites)));
    });
    return result;
  }
}
