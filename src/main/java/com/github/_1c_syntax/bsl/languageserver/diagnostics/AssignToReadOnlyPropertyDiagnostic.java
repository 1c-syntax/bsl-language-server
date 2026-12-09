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
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticSeverity;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticTag;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticType;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.TypeService.TypedMember;
import com.github._1c_syntax.bsl.languageserver.types.model.AccessMode;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import lombok.RequiredArgsConstructor;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.eclipse.lsp4j.Diagnostic;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;

import java.net.URI;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Подсвечивает присваивание значению в свойство, у которого режим доступа —
 * {@link AccessMode#READ}. Покрывает и дотовый доступ ({@code получатель.Свойство = …}),
 * и голое обращение к self-члену типа модуля ({@code Свойство = …} — например, присваивание
 * стандартному реквизиту {@code Ссылка} в модуле объекта), кроме случая, когда имя затенено
 * одноимённой локальной переменной/параметром.
 * <p>
 * Источник информации о режиме доступа — синтакс-помощник платформы 1С
 * (через {@code bsl-context}) или JSON-fallback. Метаданные пробрасываются
 * платформенным провайдером в {@link com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor#metadata()}
 * и индексируются как пары (тип-владелец, имя свойства), что позволяет
 * быстро отфильтровать безопасные присваивания.
 * <p>
 * Поток:
 * <ol>
 *   <li>{@link TypeService#hasAnyReadOnlyMember()} — глобальный гейт.
 *       Без HBK / без accessMode-данных диагностика моментально no-op.</li>
 *   <li>{@link TypeService#memberAt(com.github._1c_syntax.bsl.languageserver.context.DocumentContext,
 *       TerminalNode)} — точный резолв member'а с учётом инференции типа
 *       ресивера (глобальное свойство, локальная переменная, цепочка
 *       аксессоров). Резолв bilingual: read-only находится независимо от
 *       того, на каком языке (ru/en) записано имя свойства.</li>
 *   <li>Финальная проверка {@code member.metadata().accessMode() == READ}.</li>
 * </ol>
 * <p>
 * Перед выводом типа получателя имя свойства проверяется через
 * {@link TypeService#isReadOnlyMemberName(String)}: имена, которые не являются
 * read-only ни на одном типе, отсекаются за O(1); для остальных выполняется
 * точный резолв владельца (одно имя вроде {@code Ссылка} или {@code Дата} может
 * быть read-only на одном типе и read-write на другом).
 * <p>
 * <b>Lock contention.</b> Раньше шаг 3 (memberAt → ExpressionTypeInferencer
 * → ReferenceResolver → ServerContextProvider.getDocument) брал per-document
 * RWLock и конкурировал с {@code populateContext} (там WRITE). Сейчас
 * reference-finder'ы переведены на {@code getDocumentNoLock} (см.
 * {@link com.github._1c_syntax.bsl.languageserver.references}), поэтому
 * диагностика безопасно работает в фазу populate.
 */
@DiagnosticMetadata(
  type = DiagnosticType.ERROR,
  severity = DiagnosticSeverity.MAJOR,
  minutesToFix = 5,
  tags = {
    DiagnosticTag.SUSPICIOUS
  }
)
@RequiredArgsConstructor
public class AssignToReadOnlyPropertyDiagnostic extends AbstractVisitorDiagnostic {

  private static final int MINIMUM_PARALLEL_ASSIGNMENTS = 8_192;
  private static final int MAXIMUM_RANGES = 8;

  private final TypeService typeService;
  private final ServerContextProvider contextProvider;

  @Qualifier("memberAccessHelperExecutor")
  private final ExecutorService helper;

  private @Nullable AssignmentVisit split;

  @Override
  public List<Diagnostic> getDiagnostics(DocumentContext document) {
    return collectDiagnostics(document);
  }

  private List<Diagnostic> collectDiagnostics(DocumentContext document) {
    var workspace = WorkspaceContextHolder.get();
    if (workspace == null || !WorkspaceContextHolder.isRegistered(workspace)) {
      return super.getDiagnostics(document);
    }
    var owner = new CheckOwner(contextProvider.getAllContexts(), workspace, document.getServerContext(),
      document.getUri(), document);
    if (!owner.isCurrent()) {
      return super.getDiagnostics(document);
    }
    var nodes = Trees.<BSLParser.AssignmentContext>findAllRuleNodes(document.getAst(), BSLParser.RULE_assignment);
    if (nodes.size() < MINIMUM_PARALLEL_ASSIGNMENTS) {
      return super.getDiagnostics(document);
    }
    var ordered = List.copyOf(nodes);
    var ranges = assignmentRanges(ordered, MAXIMUM_RANGES);
    if (ranges.size() > 2) {
      var diagnostics = collectMultiRange(owner, ordered, ranges);
      return diagnostics == null ? super.getDiagnostics(document) : diagnostics;
    }

    int cut = assignmentBoundary(ordered);
    if (cut == 0) {
      return super.getDiagnostics(document);
    }

    Future<Map<BSLParser.AssignmentContext, TerminalNode>> future;
    try {
      future = helper.submit(() -> findInSuffix(owner, ordered.subList(cut, ordered.size())));
    } catch (RejectedExecutionException busy) {
      return super.getDiagnostics(document);
    }

    boolean completed = false;
    try {
      var diagnostics = visitAssignments(document, new AssignmentSplit(owner, ordered, cut, future));
      completed = true;
      return diagnostics;
    } finally {
      if (!completed) {
        future.cancel(true);
        diagnosticStorage.clearDiagnostics();
      }
    }
  }

  private List<Diagnostic> visitAssignments(DocumentContext document, AssignmentVisit plan) {
    split = plan;
    try {
      var diagnostics = super.getDiagnostics(document);
      plan.requireComplete();
      return diagnostics;
    } finally {
      split = null;
    }
  }

  private @Nullable List<Diagnostic> collectMultiRange(CheckOwner owner,
    List<BSLParser.AssignmentContext> ordered, List<AssignmentRange> ranges) {
    var next = new AtomicInteger(1);
    var completedRanges = new AtomicReferenceArray<TerminalNode[]>(ranges.size());
    var helpers = new ArrayList<Future<Void>>(2);
    Callable<Void> drain = () -> {
      for (var index = next.getAndIncrement(); index < ranges.size(); index = next.getAndIncrement()) {
        completeRange(owner, ordered, ranges, completedRanges, index);
      }
      return null;
    };
    boolean completed = false;
    try {
      try {
        helpers.add(helper.submit(drain));
      } catch (RejectedExecutionException busy) {
        return null;
      }

      completeRange(owner, ordered, ranges, completedRanges, 0);
      for (var index = next.getAndIncrement(); index < ranges.size(); index = next.getAndIncrement()) {
        for (var task : helpers) {
          if (task.isDone()) {
            awaitAssignmentWork(task);
          }
        }
        if (helpers.size() == 1 && next.get() < ranges.size() - 1) {
          try {
            helpers.add(helper.submit(drain));
          } catch (RejectedExecutionException busy) {
            // Первый помощник и вызывающий поток продолжат обрабатывать оставшиеся участки.
          }
        }
        completeRange(owner, ordered, ranges, completedRanges, index);
      }
      for (var task : helpers) {
        awaitAssignmentWork(task);
      }

      owner.requireCurrent();
      var plan = new PreparedAssignments(owner, ordered, ranges, completedRanges);
      var diagnostics = visitAssignments(owner.document(), plan);
      completed = true;
      return diagnostics;
    } finally {
      if (!completed) {
        helpers.forEach(task -> task.cancel(true));
        diagnosticStorage.clearDiagnostics();
      }
    }
  }

  private void completeRange(CheckOwner owner, List<BSLParser.AssignmentContext> ordered, List<AssignmentRange> ranges,
                             AtomicReferenceArray<TerminalNode[]> completedRanges, int index) {
    var range = ranges.get(index);
    var properties = new TerminalNode[range.size()];
    for (int offset = 0; offset < properties.length; offset++) {
      owner.requireCurrent();
      properties[offset] = readOnlyProperty(owner.document(), ordered.get(range.start() + offset)).orElse(null);
    }
    owner.requireCurrent();
    if (!completedRanges.compareAndSet(index, null, properties)) {
      throw new IllegalStateException("Assignment range completed more than once");
    }
  }

  record AssignmentRange(int start, int end) {
    int size() {
      return end - start;
    }
  }

  /** Непрерывные участки без разрезов между присваиваниями одного внешнего узла. */
  static List<AssignmentRange> assignmentRanges(List<BSLParser.AssignmentContext> ordered, int desiredRanges) {
    if (ordered.isEmpty()) {
      return List.of();
    }
    var outer = new BSLParser.AssignmentContext[ordered.size()];
    Map<BSLParser.AssignmentContext, Integer> lastByOuter = new IdentityHashMap<>();
    for (int i = 0; i < outer.length; i++) {
      outer[i] = outerAssignment(ordered.get(i));
      lastByOuter.put(outer[i], i);
    }

    var ranges = new ArrayList<AssignmentRange>(desiredRanges);
    var targetSize = Math.ceilDiv(ordered.size(), desiredRanges);
    int start = 0;
    int last = 0;
    for (int i = 0; i < outer.length - 1; i++) {
      last = Math.max(last, lastByOuter.get(outer[i]));
      if (i >= last && i + 1 - start >= targetSize) {
        ranges.add(new AssignmentRange(start, i + 1));
        start = i + 1;
      }
    }
    ranges.add(new AssignmentRange(start, ordered.size()));
    return List.copyOf(ranges);
  }

  /** Оставляет вложенные присваивания и всё дерево их операндов на одном участке. */
  private static int assignmentBoundary(List<BSLParser.AssignmentContext> nodes) {
    int middle = nodes.size() / 2;
    var enclosing = outerAssignment(nodes.get(middle));
    while (middle > 0 && outerAssignment(nodes.get(middle - 1)) == enclosing) {
      middle--;
    }
    return middle;
  }

  private static BSLParser.AssignmentContext outerAssignment(BSLParser.AssignmentContext node) {
    var outer = node;
    for (var parent = node.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof BSLParser.AssignmentContext assignment) {
        outer = assignment;
      }
    }
    return outer;
  }

  private Map<BSLParser.AssignmentContext, TerminalNode> findInSuffix(CheckOwner owner,
                                                                      List<BSLParser.AssignmentContext> nodes) {
    Map<BSLParser.AssignmentContext, TerminalNode> results = new IdentityHashMap<>();
    for (var node : nodes) {
      owner.requireCurrent();
      readOnlyProperty(owner.document(), node).ifPresent(property -> results.put(node, property));
    }
    return results;
  }

  private record CheckOwner(Map<URI, ServerContext> registry, URI workspace, ServerContext server,
                            URI uri, DocumentContext document) {
    boolean isCurrent() {
      return workspace.equals(WorkspaceContextHolder.get()) && registry.get(workspace) == server
        && server.getDocumentNoLock(uri) == document;
    }

    void requireCurrent() {
      if (!isCurrent() || Thread.currentThread().isInterrupted()) {
        throw new CancellationException("Workspace or document unavailable during parallel assignment checking");
      }
    }
  }

  /** План читается только исходным визитором, запись замечаний остаётся в visitAssignment. */
  private interface AssignmentVisit {
    Optional<TerminalNode> propertyAt(BSLParser.AssignmentContext node);

    void requireComplete();
  }

  private static final class PreparedAssignments implements AssignmentVisit {
    private final CheckOwner owner;
    private final List<BSLParser.AssignmentContext> ordered;
    private final List<AssignmentRange> ranges;
    private final AtomicReferenceArray<TerminalNode[]> properties;
    private int visited;
    private int rangeIndex;

    private PreparedAssignments(CheckOwner owner, List<BSLParser.AssignmentContext> ordered,
                                List<AssignmentRange> ranges, AtomicReferenceArray<TerminalNode[]> properties) {
      this.owner = owner;
      this.ordered = ordered;
      this.ranges = ranges;
      this.properties = properties;
      int end = 0;
      for (int i = 0; i < ranges.size(); i++) {
        var range = ranges.get(i);
        var part = properties.get(i);
        if (range.start() != end || range.size() <= 0 || part == null || part.length != range.size()) {
          throw new IllegalStateException("Incomplete assignment range");
        }
        end = range.end();
      }
      if (end != ordered.size()) {
        throw new IllegalStateException("Assignment ranges do not cover the visitor");
      }
    }

    @Override
    public Optional<TerminalNode> propertyAt(BSLParser.AssignmentContext node) {
      requireOrderedAssignment(owner, ordered, visited, node);
      var range = ranges.get(rangeIndex);
      var property = properties.get(rangeIndex)[visited++ - range.start()];
      if (visited == range.end()) {
        rangeIndex++;
      }
      return Optional.ofNullable(property);
    }

    @Override
    public void requireComplete() {
      owner.requireCurrent();
      if (visited != ordered.size() || rangeIndex != ranges.size()) {
        throw new IllegalStateException("Assignment visitor finished before its ordered work was consumed");
      }
    }
  }

  private final class AssignmentSplit implements AssignmentVisit {
    private final CheckOwner owner;
    private final List<BSLParser.AssignmentContext> ordered;
    private final int cut;
    private final Future<Map<BSLParser.AssignmentContext, TerminalNode>> future;
    private @Nullable Map<BSLParser.AssignmentContext, TerminalNode> suffix;
    private int visited;

    private AssignmentSplit(CheckOwner owner, List<BSLParser.AssignmentContext> ordered, int cut,
                            Future<Map<BSLParser.AssignmentContext, TerminalNode>> future) {
      this.owner = owner;
      this.ordered = ordered;
      this.cut = cut;
      this.future = future;
    }

    @Override
    public Optional<TerminalNode> propertyAt(BSLParser.AssignmentContext node) {
      requireOrderedAssignment(owner, ordered, visited, node);
      if (visited++ < cut) {
        return readOnlyProperty(owner.document(), node);
      }
      var results = suffix;
      if (results == null) {
        results = awaitAssignmentWork(future);
        owner.requireCurrent();
        suffix = results;
      }
      return Optional.ofNullable(results.get(node));
    }

    @Override
    public void requireComplete() {
      owner.requireCurrent();
      if (visited != ordered.size() || suffix == null) {
        throw new IllegalStateException("Assignment visitor finished before its ordered work was consumed");
      }
    }
  }

  private static void requireOrderedAssignment(CheckOwner owner, List<BSLParser.AssignmentContext> ordered,
                                               int index, BSLParser.AssignmentContext node) {
    owner.requireCurrent();
    if (index >= ordered.size() || ordered.get(index) != node) {
      throw new IllegalStateException("Assignment visitor order or AST changed");
    }
  }

  private static <T> T awaitAssignmentWork(Future<T> future) {
    try {
      return future.get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while collecting read-only assignments", interrupted);
    } catch (ExecutionException failed) {
      var cause = failed.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Error collecting read-only assignments", cause);
    }
  }

  @Override
  public @Nullable ParseTree visitAssignment(BSLParser.AssignmentContext ctx) {
    var plan = split;
    var property = plan == null ? readOnlyProperty(documentContext, ctx) : plan.propertyAt(ctx);
    property.ifPresent(propertyId ->
      diagnosticStorage.addDiagnostic(Ranges.create(propertyId), info.getMessage(propertyId.getText())));
    return super.visitAssignment(ctx);
  }

  /**
   * Идентификатор присваиваемого свойства, если оно резолвится в read-only член
   * конкретного типа-владельца (независимо от языка имени). Иначе — empty.
   */
  private Optional<TerminalNode> readOnlyProperty(DocumentContext document, BSLParser.AssignmentContext ctx) {
    if (!typeService.hasAnyReadOnlyMember()) {
      return Optional.empty();
    }

    var lValue = ctx.lValue();
    if (lValue == null) {
      return Optional.empty();
    }

    var acceptor = lValue.acceptor();
    TerminalNode propertyId;
    if (acceptor != null) {
      var accessProperty = acceptor.accessProperty();
      propertyId = accessProperty == null ? null : accessProperty.IDENTIFIER();
    } else {
      propertyId = lValue.IDENTIFIER();
    }

    if (propertyId == null || !typeService.isReadOnlyMemberName(propertyId.getText())) {
      return Optional.empty();
    }

    var member = (acceptor != null
      ? typeService.accessTargetsAt(document, propertyId, null).stream().findFirst()
      : typeService.bareMemberAt(document, propertyId))
      .map(TypedMember::descriptor)
      .orElse(null);

    if (member == null || member.kind() != MemberKind.PROPERTY
      || member.metadata().accessMode() != AccessMode.READ) {
      return Optional.empty();
    }

    return Optional.of(propertyId);
  }
}
