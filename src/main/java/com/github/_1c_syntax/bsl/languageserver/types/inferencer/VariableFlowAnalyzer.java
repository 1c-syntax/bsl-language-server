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

import com.github._1c_syntax.bsl.languageserver.configuration.events.LanguageServerConfigurationChangedEvent;
import com.github._1c_syntax.bsl.languageserver.cfg.CfgBuildOptions;
import com.github._1c_syntax.bsl.languageserver.cfg.PreprocessorFlow;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraph;
import com.github._1c_syntax.bsl.languageserver.cfg.ControlFlowGraphIndex;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SourceDefinedSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.variable.VariableKind;
import com.github._1c_syntax.bsl.languageserver.index.AbstractDocumentLifecycleClearableIndex;
import com.github._1c_syntax.bsl.languageserver.index.SourceBoundRecords;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.BslExpression;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.ExpressionTreeBuildingVisitor;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.parser.BSLParser.CodeBlockContext;
import lombok.RequiredArgsConstructor;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.eclipse.lsp4j.Position;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.net.URI;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Тип переменной в конкретной точке кода — расчёт по графу потока управления тела.
 * <p>
 * Отвечает на вопрос «какой тип у переменной здесь», в отличие от объединения по всем
 * присваиваниям во всей области видимости. Присваивание перекрывает прежний тип,
 * оператор-мутатор ({@code Х.Вставить(…)}) дополняет накопленный, а в точках слияния
 * путей типы объединяются, поэтому
 * <pre>
 *   X = 10;
 *   ...        // здесь Число
 *   X = Истина;
 *   ...        // здесь Булево
 * </pre>
 * даёт разные ответы в разных местах.
 * <p>
 * Единица расчёта — <b>тело целиком</b>: один поиск неподвижной точки считает
 * {@link FlowEnvironment окружение} — тип каждой переменной тела в каждой его точке. Поэтому
 * запрос про любую переменную тела — чтение готового ответа, а не отдельный расчёт.
 * <p>
 * Про присваиваемые типы, изменения мутаторов и сужение по условиям анализатор не знает
 * ничего — их отдают колбэки {@link FlowInputs}, а места изменений передаются готовыми
 * списками позиций. Поэтому здесь нет ни вывода типов выражений, ни индекса ссылок.
 * <p>
 * Кэшируется двоякое, и оба кэша сбрасываются по жизненному циклу документа: разложенное
 * по позициям тело и рассчитанные по нему окружения. Без второго неподвижная точка
 * считалась бы заново на каждый запрос типа, а диагностики спрашивают тип на каждое
 * обращение к члену.
 * <p>
 * Окружения и ячейки для конкретных контекстов создаются по запросу и хранятся отдельно
 * от результата без ограничения режима. Иначе запрос для {@code #Если Сервер}
 * мог бы заменить тип, нужный другому клиенту API. Разложение тела общее: контекст
 * исключает недостижимые вершины и рёбра без изменения исходного графа.
 * Все варианты очищаются через {@link #clear(URI)} по жизненному циклу документа.
 */
@Component
@WorkspaceScope
@RequiredArgsConstructor
public class VariableFlowAnalyzer extends AbstractDocumentLifecycleClearableIndex {
  /**
   * Предел проходов по графу. Тип, приходящий по обратному ребру цикла, доезжает до
   * ранее посещённых вершин за считанные проходы; предел — страховка от незавершающегося
   * расчёта на неожиданной форме графа.
   */
  static final int MAX_PASSES = 16;

  private final RootFlowComputations rootComputations = new RootFlowComputations();
  private final ControlFlowGraphIndex controlFlowGraphIndex;

  private final Map<URI, Map<BSLParser.CodeBlockContext, FlowLayout>> layoutsByUri = new ConcurrentHashMap<>();
  /** Переменные и места их изменений не зависят от режима или текущих приближений типов. */
  private final SourceBoundRecords<SymbolTree, Map<BSLParser.CodeBlockContext, FlowVariables>> variablesByUri =
    new SourceBoundRecords<>();
  /** Граф зависимостей видимых переменных тела для отбора входов писателей ячеек. */
  private final SourceBoundRecords<SymbolTree, Map<BSLParser.CodeBlockContext, BodyVariableGraph>>
    writerGraphsByUri = new SourceBoundRecords<>();
  private final Map<URI, Map<BSLParser.CodeBlockContext, Facts>> factsByUri = new ConcurrentHashMap<>();
  /** Только завершённые внешние расчёты без зависимости от выбранного режима. */
  private final Map<URI, Map<BSLParser.CodeBlockContext, ModeIndependentFacts>> modeIndependentFactsByUri =
    new ConcurrentHashMap<>();
  private final AtomicLong modeFactsGeneration = new AtomicLong();

  private record ModeIndependentFacts(Facts facts, long generation) {
  }

  record SettledCellDependencies(
    Set<MethodSymbol> consulted,
    Set<URI> uris,
    Set<MethodSymbol> missingMethods,
    BooleanSupplier valid
  ) {
    boolean isValid() {
      return valid.getAsBoolean();
    }
  }

  record SettledCell(
    TypeSet types,
    boolean independentlyPrepared,
    boolean incomplete,
    @Nullable SettledCellDependencies dependencies
  ) {
    SettledCell(TypeSet types, boolean independentlyPrepared) {
      this(types, independentlyPrepared, false, null);
    }

    SettledCell(TypeSet types, boolean independentlyPrepared, boolean incomplete) {
      this(types, independentlyPrepared, incomplete, null);
    }

    boolean isCurrent() {
      return dependencies == null || dependencies.isValid();
    }
  }

  /**
   * Окружения по документу, режиму и телу. Создаются только для запрошенных режимов,
   * удаляются при очистке документа; результаты без ограничения режима хранятся в {@code factsByUri}.
   */
  private final Map<URI, Map<ExecutionContext, Map<BSLParser.CodeBlockContext, Facts>>> contextualFactsByUri =
    new ConcurrentHashMap<>();
  /**
   * Ячейки переменных модуля по режимам и версии дерева символов. Смена дерева
   * обесценивает запись целиком, даже если символ переменной сравнивается равным прежнему.
   */
  private final SourceBoundRecords<SymbolTree, Map<ExecutionContext, Map<VariableSymbol, SettledCell>>>
    contextualCellsByUri = new SourceBoundRecords<>();
  /**
   * Ячейки переменных, видимых другим телам.
   * <p>
   * Ключ — символ переменной, а он у нового текста равен прежнему, пока объявление не
   * сдвинулось. Поэтому ячейки привязаны к дереву символов документа, по которому
   * посчитаны: после правки документа прежние не отдаются.
   */
  private final SourceBoundRecords<SymbolTree, Map<VariableSymbol, SettledCell>> cellsByUri = new SourceBoundRecords<>();
  /** Временные корневые ячейки вложенных запросов при доразрешении возвратов (не попадают в {@code cellsOf}). */
  private final SourceBoundRecords<SymbolTree, Map<ExecutionContext, Map<VariableSymbol, SettledCell>>>
    transientContextualCellsByUri = new SourceBoundRecords<>();
  private final SourceBoundRecords<SymbolTree, Map<VariableSymbol, SettledCell>> transientCellsByUri =
    new SourceBoundRecords<>();

  /**
   * Места изменения переменной, уже спрошенные у вызывающего.
   * <p>
   * За ними стоит обход индекса ссылок, а спрашивают их на каждое тело, где переменная
   * видна: у переменной модуля это все тела документа. Без этой памяти обход индекса
   * повторялся бы столько раз, сколько в модуле методов. Привязаны к дереву символов, как
   * и ячейки: позиции прежнего текста после правки не отдаются.
   */
  private final SourceBoundRecords<SymbolTree, Map<VariableSymbol, Changes>> changesByUri =
    new SourceBoundRecords<>();
  private final SourceBoundRecords<SymbolTree, Map<BSLParser.ExpressionContext, Optional<BslExpression>>>
    expressionsByUri = new SourceBoundRecords<>();

  @Nullable BslExpression expressionTree(DocumentContext owner, BSLParser.@Nullable ExpressionContext expression) {
    if (expression == null) {
      return null;
    }
    if (DiagnosticDeclarationSession.current() != null) {
      return DiagnosticDeclarationSession.expressionTree(expression);
    }
    return expressionsByUri
      .get(owner.getUri(), owner.getSymbolTreeNoLock(), tree -> new ConcurrentHashMap<>())
      .computeIfAbsent(expression, key -> Optional.ofNullable(ExpressionTreeBuildingVisitor.buildExpressionTree(key)))
      .orElse(null);
  }

  /** Включить отслеживание только для колбэков инференсера, знающих о зависимости от режима. */
  void startContextTracking(FlowSession session) {
    if (!session.contextTracking) {
      session.contextTracking = true;
      session.contextGeneration = modeFactsGeneration.get();
    }
  }

  /**
   * Расчёты по телам, идущие прямо сейчас в рамках одного вывода типов.
   * <p>
   * Вывод типа присваивания просит типы переменных из правой части, и если они из того же
   * тела, запрос приходит посреди его же расчёта. Без этого списка он не нашёл бы готового
   * ответа в кэше и запустил бы расчёт тела заново — тем глубже, чем длиннее цепочка
   * зависимостей между переменными. Вместо этого он читает строящееся окружение.
   * <p>
   * Заводится вызывающим на один вывод типов и передаётся в {@link FlowInputs}. Владелец
   * явный, время жизни — вызов вывода; общего изменяемого состояния между потоками нет.
   */
  public static final class FlowSession {
    boolean contextTracking;
    boolean contextFreeDeclarations;
    boolean contextSensitive;
    long contextGeneration;

    private final Map<BSLParser.CodeBlockContext, VariableFlowPass> active = new IdentityHashMap<>(0);

    /**
     * Ячейки переменных, видимых другим телам: пока идут круги — приближения, после —
     * посчитанные значения. Запрос, пришедший в середину кругов, читает отсюда, иначе
     * круги запускались бы заново из самих себя.
     */
    private final Map<VariableSymbol, TypeSet> cells = new IdentityHashMap<>(0);

    /** Переменные, ячейки которых в этом выводе типов уже посчитаны. */
    private @Nullable Set<VariableSymbol> cellsDone;

    /** Ячейки с неполными входами, оставленные предыдущими проходами этой сессии. */
    private @Nullable Set<VariableSymbol> incompleteCellInputs;

    /** Ячейки текущего расчёта, включая обнаруженные во вложенных телах зависимости. */
    private final List<VariableSymbol> growingCells = new ArrayList<>(0);

    /** Идут ли круги прямо сейчас: изнутри них ячейки заново не считаются. */
    private boolean cellsComputing;
    private boolean cellsIncomplete;

    private final Runnable cellsChanged;
    private final Runnable cellRead;
    private final Runnable cachedFlowRead;
    private final CellCounters counters = new CellCounters();
    /** Проекция локального результата живёт только в запросе и не заменяет общие facts тела. */
    private @Nullable Map<ReturnedLocalFlow.Key, @Nullable Facts> independentReturnFacts;
    /** Сессионная мемоизация целевых facts для некэшируемых обращений при неизменных ячейках. */
    private @Nullable Map<BSLParser.CodeBlockContext, Map<VariableSymbol, LocalTargetEntry>> localTargetFacts;
    private long localTargetFactsVersion = -1L;
    /** Неопубликованные ячейки, посчитанные под конкретным стеком рекурсии, изолированы от соседних вызовов. */
    private @Nullable Map<Object, Map<VariableSymbol, ScopedUnpublishedCell>> scopedCells;

    private static final class CellCounters {
      private long cellVersion;
      private long cellReads;
      private long activeEstimateReads;
      private long incompleteCellReads;
      private @Nullable Set<VariableSymbol> recordedDirectCellReads;
      private long recordedDirectCellCalls;

      private CellCounters() {
        // Нулевые счётчики создаются вместе с FlowSession.
      }
    }

    private record ScopedUnpublishedCell(TypeSet types, boolean incompleteInputs) {
    }

    private record LocalTargetEntry(
      Object visitedKey,
      Facts facts,
      boolean readCell,
      boolean contextSensitive,
      boolean incompleteCell
    ) {
    }

    /** Создать сессию без внешних результатов, зависящих от её приближений. */
    public FlowSession() {
      this(() -> {
        // У автономной сессии нет внешнего кеша результатов.
      });
    }

    /**
     * Создать сессию с уведомлением об изменении входа переменных модуля.
     *
     * @param cellsChanged сброс результатов, вычисленных по прежним приближениям.
     */
    public FlowSession(Runnable cellsChanged) {
      this(cellsChanged, () -> {});
    }

    FlowSession(Runnable cellsChanged, Runnable cellRead) {
      this(cellsChanged, cellRead, () -> {});
    }

    FlowSession(Runnable cellsChanged, Runnable cellRead, Runnable cachedFlowRead) {
      this.cellRead = cellRead;
      this.cachedFlowRead = cachedFlowRead;
      this.cellsChanged = () -> {
        counters.cellVersion++;
        if (independentReturnFacts != null) {
          independentReturnFacts.clear();
        }
        if (localTargetFacts != null) {
          localTargetFacts.clear();
        }
        cellsChanged.run();
      };
    }

    /** Вход мог быть прочитан через готовое окружение без вызова cellOf в текущем вычислении. */
    void noteCellInput() {
      counters.cellReads++;
      cellRead.run();
    }

    /** Использовано готовое кешированное окружение или ячейка без пересчёта зависимостей. */
    void noteCachedFlowRead() {
      cachedFlowRead.run();
    }

    long cellReads() {
      return counters.cellReads;
    }

    Set<VariableSymbol> completedCells() {
      return cellsDone == null ? Collections.emptySet() : cellsDone;
    }

    private boolean markCellDone(VariableSymbol variable) {
      if (cellsDone == null) {
        cellsDone = Collections.newSetFromMap(new IdentityHashMap<>(0));
      }
      if (cellsDone.add(variable)) {
        counters.cellVersion++;
        return true;
      }
      return false;
    }

    private boolean hasIncompleteCellInputs(VariableSymbol variable) {
      return incompleteCellInputs != null && incompleteCellInputs.contains(variable);
    }

    private void markIncompleteCellInputs(Collection<VariableSymbol> variables) {
      if (incompleteCellInputs == null) {
        incompleteCellInputs = Collections.newSetFromMap(new IdentityHashMap<>(0));
      }
      incompleteCellInputs.addAll(variables);
    }

    void markCellsIncomplete() {
      cellsIncomplete = true;
      counters.cellVersion++;
    }

    void copyActiveCellsTo(FlowSession target) {
      if (!cellsComputing) {
        return;
      }
      target.cells.putAll(cells);
      if (cellsDone != null) {
        target.cellsDone = Collections.newSetFromMap(new IdentityHashMap<>(cellsDone.size()));
        target.cellsDone.addAll(cellsDone);
      }
      if (incompleteCellInputs != null) {
        target.incompleteCellInputs = Collections.newSetFromMap(new IdentityHashMap<>(incompleteCellInputs.size()));
        target.incompleteCellInputs.addAll(incompleteCellInputs);
      }
      target.cellsIncomplete = true;
      target.cellsComputing = true;
    }

    @Nullable
    LocalTargetEntry findLocalTargetFacts(
      BSLParser.CodeBlockContext body,
      VariableSymbol variable,
      Object visitedKey
    ) {
      if (localTargetFacts == null || localTargetFactsVersion != counters.cellVersion) {
        return null;
      }
      var byVariable = localTargetFacts.get(body);
      if (byVariable == null) {
        return null;
      }
      var entry = byVariable.get(variable);
      return entry != null && entry.visitedKey().equals(visitedKey) ? entry : null;
    }

    void storeLocalTargetFacts(
      BSLParser.CodeBlockContext body,
      VariableSymbol variable,
      LocalTargetEntry entry
    ) {
      if (localTargetFacts == null || localTargetFactsVersion != counters.cellVersion) {
        localTargetFacts = new IdentityHashMap<>();
        localTargetFactsVersion = counters.cellVersion;
      }
      localTargetFacts.computeIfAbsent(body, key -> new IdentityHashMap<>()).put(variable, entry);
    }

    private void replayLocalTargetHit(LocalTargetEntry hit, FlowInputs inputs) {
      if (hit.readCell()) {
        noteCellInput();
      }
      if (hit.contextSensitive() && contextTracking) {
        contextSensitive = true;
      }
      if (hit.incompleteCell()) {
        counters.incompleteCellReads++;
        inputs.noteIncompleteCellInput().run();
      }
    }

    private void publishCells(Map<VariableSymbol, SettledCell> targetCells, FlowInputs inputs,
                              @Nullable BooleanSupplier complete) {
      var incomplete = cellsIncomplete || inputs.sawMissing().getAsBoolean()
        || (complete != null && !complete.getAsBoolean());
      if (incomplete) {
        markIncompleteCellInputs(growingCells);
        if (inputs.cacheable() && inputs.allowIncompleteRootCache() && inputs.canCacheIncompleteRoot().getAsBoolean()) {
          writeSettledCells(targetCells, inputs, false, true);
        }
        return;
      }
      if (inputs.cacheable()) {
        writeSettledCells(targetCells, inputs, inputs.preparingCells(), false);
      }
    }

    private void writeSettledCells(
      Map<VariableSymbol, SettledCell> targetCells,
      FlowInputs inputs,
      boolean independentlyPrepared,
      boolean incomplete
    ) {
      var dependencies = inputs.settledCellDependencies() == null ? null : inputs.settledCellDependencies().get();
      growingCells.forEach(variable ->
        targetCells.compute(variable, (key, previous) -> previous != null && previous.isCurrent()
          ? previous : new SettledCell(cells.get(variable), independentlyPrepared, incomplete, dependencies)));
    }

    private boolean preparePendingCells(DocumentContext documentContext, FlowInputs inputs,
                                        List<VariableSymbol> pending, VariableFlowAnalyzer analyzer) {
      var prepare = inputs.prepareCells();
      if (prepare == null || inputs.cacheable() || computing()) {
        return false;
      }
      prepare.accept(pending);
      return removeSettledPending(documentContext, inputs, pending, analyzer);
    }

    private boolean removeSettledPending(DocumentContext documentContext, FlowInputs inputs,
                                         List<VariableSymbol> pending, VariableFlowAnalyzer analyzer) {
      var done = cellsDone;
      if (done != null && pending.removeIf(variable -> analyzer.findSettledCell(documentContext, inputs, variable) != null
        && done.remove(variable))) {
        cellsChanged.run();
      }
      return pending.isEmpty();
    }

    @Nullable ScopedUnpublishedCell findScopedCell(Object scopeKey, VariableSymbol variable) {
      if (scopedCells == null) {
        return null;
      }
      var byVariable = scopedCells.get(scopeKey);
      return byVariable == null ? null : byVariable.get(variable);
    }

    private void storeScopedCells(
      Object scopeKey,
      FlowInputs inputs,
      boolean converged,
      @Nullable BooleanSupplier complete
    ) {
      var incomplete = !converged
        || cellsIncomplete
        || inputs.sawMissing().getAsBoolean()
        || (complete != null && !complete.getAsBoolean());
      if (incomplete) {
        inputs.noteIncompleteCellInput().run();
      }
      if (scopedCells == null) {
        scopedCells = new HashMap<>();
      }
      var target = scopedCells.computeIfAbsent(scopeKey, key -> new IdentityHashMap<>());
      for (var variable : growingCells) {
        var value = cells.get(variable);
        if (value != null) {
          target.put(variable, new ScopedUnpublishedCell(value, incomplete));
        }
      }
    }

    private void removeTemporaryCells(Collection<VariableSymbol> variables) {
      for (var variable : variables) {
        cells.remove(variable);
        if (cellsDone != null) {
          cellsDone.remove(variable);
        }
      }
    }

    private void finishCellComputation(
      boolean outerComputing,
      boolean outerCellsIncomplete,
      List<VariableSymbol> pending,
      boolean finished,
      @Nullable Object scopeKey,
      FlowInputs inputs
    ) {
      if (scopeKey != null) {
        finishScopedCellComputation(outerComputing, outerCellsIncomplete, pending, finished, inputs);
        return;
      }
      if (!finished) {
        markIncompleteCellInputs(pending);
      }
      cellsComputing = outerComputing;
      if (!outerComputing) {
        if (!finished) {
          markIncompleteCellInputs(growingCells);
        }
        growingCells.clear();
      }
      cellsChanged.run();
    }

    private void finishScopedCellComputation(
      boolean outerComputing,
      boolean outerCellsIncomplete,
      List<VariableSymbol> pending,
      boolean finished,
      FlowInputs inputs
    ) {
      if (!finished) {
        inputs.noteIncompleteCellInput().run();
        removeTemporaryCells(pending);
      }
      cellsComputing = outerComputing;
      if (!outerComputing) {
        cellsIncomplete = outerCellsIncomplete;
        removeTemporaryCells(growingCells);
        growingCells.clear();
      }
      cellsChanged.run();
    }

    private boolean replaceCell(VariableSymbol variable, TypeSet type) {
      var previous = cells.put(variable, type);
      if (type.equals(previous)) {
        return false;
      }
      cellsChanged.run();
      return true;
    }

    boolean hasDeferredCellTypes() {
      Set<TypeSet> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      return growingCells.stream().anyMatch(variable -> hasDeferredType(cells.get(variable), seen));
    }

    private static boolean hasDeferredType(@Nullable TypeSet types, Set<TypeSet> seen) {
      if (types == null) {
        return true;
      }
      if (!seen.add(types)) {
        return false;
      }
      return !types.lazyFields().isEmpty() || !types.lazyElements().isEmpty()
        || types.elementTypes().values().stream().anyMatch(value -> hasDeferredType(value, seen))
        || types.describedTypes().values().stream().anyMatch(value -> hasDeferredType(value, seen))
        || types.localFields().values().stream().flatMap(fields -> fields.values().stream())
          .anyMatch(field -> hasDeferredType(field.types(), seen));
    }

    boolean hasIndependentFacts(ReturnedLocalFlow.Key key) {
      return independentReturnFacts != null && independentReturnFacts.containsKey(key);
    }

    @Nullable Facts independentFacts(ReturnedLocalFlow.Key key) {
      return independentReturnFacts == null ? null : independentReturnFacts.get(key);
    }

    void rememberIndependentFacts(ReturnedLocalFlow.Key key, @Nullable Facts facts, FlowInputs inputs,
                                  BooleanSupplier complete) {
      if (cellsComputing || cellsIncomplete || inputs.sawMissing().getAsBoolean() || !complete.getAsBoolean()) {
        return;
      }
      if (independentReturnFacts == null) {
        independentReturnFacts = new HashMap<>();
      }
      independentReturnFacts.put(key, facts);
    }

    Facts computeBodyFacts(BSLParser.CodeBlockContext body, VariableFlowPass pass) {
      active.put(body, pass);
      try {
        return pass.computeFacts();
      } finally {
        active.remove(body);
      }
    }

    /**
     * Идут ли прямо сейчас круги по ячейкам переменных модуля.
     * <p>
     * Пока они идут, вход таких переменных в любое тело — промежуточное приближение, и всё,
     * что от него посчитано, после кругов устареет.
     *
     * @return {@code true}, если круги начаты и не завершены.
     */
    public boolean cellsComputing() {
      return cellsComputing;
    }

    /** Хотя бы одна ячейка текущего запроса остановлена до достижения неподвижного пункта. */
    public boolean cellsIncomplete() {
      return cellsIncomplete;
    }

    /**
     * Идёт ли прямо сейчас расчёт по какому-нибудь телу.
     * <p>
     * Пока он идёт, окружение считается приближениями: до неподвижной точки тип переменной
     * в точке слияния путей ещё не окончателен. Значит, и <b>тип любого выражения</b>,
     * посчитанный в это время, — приближение, и запоминать его в кэшах, живущих дольше
     * расчёта, нельзя: следующий запрос про то же место получил бы промежуточный ответ
     * вместо посчитанного.
     *
     * @return {@code true}, если хотя бы один расчёт не завершён.
     */
    public boolean computing() {
      return !active.isEmpty() || cellsComputing;
    }

    /**
     * Идёт ли прямо сейчас расчёт по этому телу — неважно, ради чего он начат.
     *
     * @param body тело метода или модуля.
     * @return {@code true}, если расчёт по телу начат и не завершён.
     */
    public boolean computing(BSLParser.CodeBlockContext body) {
      return active.containsKey(body);
    }

    /** Снимок тел, повторный вход в которые сейчас отсекается. */
    public Set<BSLParser.CodeBlockContext> activeBodies() {
      return Set.copyOf(active.keySet());
    }
  }

  /**
   * Изменение типа одной переменной одним оператором.
   *
   * @param variable   переменная.
   * @param index номер переменной в окружениях тела.
   * @param position   позиция присваивания либо оператора-мутатора.
   * @param definition {@code true} — присваивание (задаёт тип заново),
   *                   {@code false} — мутатор (дополняет накопленный).
   */
  record Change(VariableSymbol variable, int index, Position position, boolean definition) {
  }

  /**
   * Рассчитанное по телу, что не зависит от точки запроса.
   *
   * @param indexes           номера переменных, для которых расчёт по потоку применим; про
   *                          остальные отвечает прежний путь с обходом области видимости.
   *                          Номер — место переменной в окружении.
   * @param beforeStatement   окружение перед каждым оператором тела.
   * @param changesByStatement изменения типов по операторам, в которых они стоят.
   */
  record Facts(Map<VariableSymbol, Integer> indexes, Map<ParserRuleContext, FlowEnvironment> beforeStatement,
               Map<ParserRuleContext, List<Change>> changesByStatement, FlowEnvironment leaving,
               boolean incompleteCells) {
    Facts(Map<VariableSymbol, Integer> indexes, Map<ParserRuleContext, FlowEnvironment> beforeStatement,
          Map<ParserRuleContext, List<Change>> changesByStatement, FlowEnvironment leaving) {
      this(indexes, beforeStatement, changesByStatement, leaving, false);
    }

    Facts withIncompleteCells() {
      return incompleteCells ? this : new Facts(indexes, beforeStatement, changesByStatement, leaving, true);
    }

    @Nullable Integer indexOf(VariableSymbol variable) {
      return indexes.get(variable);
    }

    @Nullable Change changeOf(ParserRuleContext statement, VariableSymbol variable) {
      for (var change : changesByStatement.getOrDefault(statement, List.of())) {
        if (change.variable() == variable) {
          return change;
        }
      }
      return null;
    }
  }

  /**
   * Присваиваемые переменной типы в точке присваивания.
   */
  @FunctionalInterface
  public interface AssignedTypes {

    /**
     * Типы, которые переменная получает в этом присваивании.
     *
     * @param variable  переменная, которой присваивают.
     * @param statement оператор графа, в котором стоит присваивание. Передаётся, чтобы
     *                  вызывающему не пришлось искать его спуском по дереву разбора:
     *                  расчёт уже знает этот узел.
     * @param position  позиция присваивания — начало имени переменной в левой части.
     * @return присваиваемые типы; пустой набор, если вывести их не удалось.
     */
    TypeSet at(VariableSymbol variable, ParserRuleContext statement, Position position);
  }

  /**
   * Изменение типа оператором-мутатором: {@code Х.Вставить("Поле", …)},
   * {@code Х.Колонки.Добавить("Имя", …)} и подобными.
   */
  @FunctionalInterface
  public interface Mutations {

    /**
     * Как оператор в этой позиции меняет тип переменной.
     *
     * @param variable переменная-получатель.
     * @param position позиция оператора-мутатора.
     * @param incoming тип переменной перед ним.
     * @return изменённый тип; исходный, если оператор ничего не добавляет.
     */
    TypeSet apply(VariableSymbol variable, Position position, TypeSet incoming);
  }

  /**
   * Сужение типа охраняющим условием на ветке.
   */
  public interface GuardNarrowing {

    /**
     * Как условие сужает тип переменной на своей ветке.
     *
     * @param variable  переменная, тип которой сужается.
     * @param condition выражение условия.
     * @param whenTrue  ветка: {@code true} — истинная, {@code false} — ложная.
     * @param incoming  тип переменной перед условием.
     * @return суженный тип; исходный, если условие про эту переменную ничего не утверждает.
     */
    TypeSet narrow(VariableSymbol variable, BSLParser.ExpressionContext condition, boolean whenTrue, TypeSet incoming);

    /**
     * Переменные, о которых условие вообще что-то утверждает.
     * <p>
     * Без этого пришлось бы спрашивать сужение про каждую переменную тела: условие почти
     * всегда говорит об одной, а рёбер ветвлений и проходов по графу много.
     *
     * @param condition выражение условия.
     * @return переменные из условия; пусто, если условие ни о чём не говорит.
     */
    Set<? extends SourceDefinedSymbol> variablesOf(BSLParser.ExpressionContext condition);

    /**
     * Как условие сужает тип переменной внутри самого себя — по проверкам, вычисляемым
     * до указанной точки.
     * <p>
     * Вычисление цепочки проверок сокращённое: раз до точки дошли, предыдущие проверки
     * в конъюнкции истинны, а в дизъюнкции ложны — и то и другое сужает.
     *
     * @param variable  переменная, тип которой сужается.
     * @param condition выражение условия.
     * @param position  точка внутри условия.
     * @param incoming  тип переменной на входе в условие.
     * @return суженный тип; исходный, если до точки про переменную ничего не утверждается.
     */
    TypeSet narrowBefore(
      VariableSymbol variable,
      BSLParser.ExpressionContext condition,
      Position position,
      TypeSet incoming
    );
  }

  /**
   * Тип переменной в точке использования, когда узел использования уже под рукой —
   * например в разборе выражения. Тело и оператор находятся подъёмом по дереву от узла.
   *
   * @param documentContext контекст документа с использованием.
   * @param use             узел использования переменной.
   * @param variable        переменная, тип которой нужен.
   * @param inputs          исходные данные расчёта.
   * @return тип переменной в этой точке; {@code null}, если расчёт неприменим —
   *     тело не найдено или использование не удалось разместить в графе.
   */
  @Nullable
  public TypeSet typeAt(
    DocumentContext documentContext,
    ParserRuleContext use,
    VariableSymbol variable,
    FlowInputs inputs
  ) {
    return typeAt(documentContext, use, variable, inputs, null);
  }

  /**
   * @param document документ текущего дерева.
   * @param use узел использования в операторе возврата.
   * @param variable символ возвращаемой локальной переменной.
   * @param inputs входы прохода и сессия вывода типов.
   * @param complete проверка полноты результата перед сохранением.
   * @return тип из сокращённого окружения или {@code null}, если нужен полный проход.
   */
  @Nullable TypeSet independentReturnTypeAt(DocumentContext document, ParserRuleContext use,
                                           VariableSymbol variable, FlowInputs inputs, BooleanSupplier complete) {
    return ReturnedLocalFlow.typeAt(this, document, use, variable, inputs, complete);
  }

  /**
   * Внешний запрос выражения: независимые запросы могут дождаться опубликованных фактов.
   * Активные тела, круги по ячейкам и незапоминаемые расчёты используют обычный путь.
   *
   * @param documentContext документ обращения.
   * @param use узел обращения.
   * @param variable переменная.
   * @param inputs данные текущего вывода типов.
   * @param complete завершился ли вывод без отсечения рекурсии или глубины.
   * @return тип в позиции либо {@code null}, если обращение не размещено.
   */
  public @Nullable TypeSet typeAtRoot(DocumentContext documentContext, ParserRuleContext use,
                                     VariableSymbol variable, FlowInputs inputs, BooleanSupplier complete) {
    return typeAt(documentContext, use, variable, inputs, complete);
  }

  private @Nullable TypeSet typeAt(DocumentContext documentContext, ParserRuleContext use,
                                   VariableSymbol variable, FlowInputs inputs, @Nullable BooleanSupplier sharedRoot) {
    var body = FlowLayout.enclosingBody(use);
    if (body == null) {
      return null;
    }
    var layout = layoutOf(documentContext, body);
    var useStatement = layout.enclosingStatement(use);
    if (useStatement == null) {
      return null;
    }
    return typeAtStatement(
      documentContext, body, layout, useStatement, use, Ranges.create(use).getStart(), false, variable, inputs, sharedRoot);
  }

  /**
   * Тип переменной в позиции документа — для вызывающих, у которых узла нет, а есть
   * только позиция (ссылка из индекса, точка курсора). Тело метода ищется перебором
   * объявлений верхнего уровня, оператор — по разложенному телу: спуска по дереву тут нет.
   *
   * @param documentContext контекст документа с использованием.
   * @param position        позиция использования.
   * @param atDefinition    стоит ли позиция на присваивании переменной: тогда тип берётся
   *                        после этого присваивания, а не до него.
   * @param variable        переменная, тип которой нужен.
   * @param inputs          исходные данные расчёта.
   * @return тип переменной в этой точке; {@code null}, если расчёт неприменим.
   */
  @Nullable
  public TypeSet typeAt(
    DocumentContext documentContext,
    Position position,
    boolean atDefinition,
    VariableSymbol variable,
    FlowInputs inputs
  ) {
    var body = bodyAt(documentContext, position);
    if (body == null) {
      return null;
    }
    var layout = layoutOf(documentContext, body);
    var useStatement = layout.statementAt(position);
    if (useStatement == null) {
      return null;
    }
    return typeAtStatement(
      documentContext, body, layout, useStatement, null, position, atDefinition, variable, inputs, null);
  }

  /**
   * Тип переменной по всей её области видимости — ответ там, где точки исполнения нет.
   * <p>
   * Так спрашивают про объявление ({@code Перем Кэш;} оператором не является) и про
   * прочие места вне операторов. Ответ — то, с чем переменная <b>покидает</b> свою
   * область: у переменной модуля это её ячейка, собранная по всем телам, у переменной
   * одного тела — значения на выходе из него и перед его вызовами.
   *
   * @param documentContext контекст документа с переменной.
   * @param declaration     позиция объявления переменной: по ней ищется её тело.
   * @param variable        переменная.
   * @param inputs          исходные данные расчёта.
   * @return тип переменной по области видимости.
   */
  public TypeSet typesAcrossScope(
    DocumentContext documentContext,
    Position declaration,
    VariableSymbol variable,
    FlowInputs inputs
  ) {
    var body = bodyAt(documentContext, declaration);
    if (body != null) {
      var facts = factsOf(documentContext, body, layoutOf(documentContext, body), inputs);
      var index = facts.indexOf(variable);
      if (index != null) {
        return facts.leaving().get(index);
      }
    }
    // Тела у объявления нет либо переменная в нём не живёт — так стоит `Перем` уровня
    // модуля. Значение такой переменной оставляют тела, и оно как раз в её ячейке.
    ensureCellsFor(documentContext, List.of(variable), inputs, null);
    return cellOf(documentContext, variable, inputs, true);
  }

  /**
   * Тип переменной, видимой другим телам, на входе в любое тело.
   * <p>
   * Значение такой переменной задаёт не одно тело: её мог оставить любой метод, который
   * успел отработать. Ответ — объединение того, с чем управление <b>покидает</b> тела,
   * где она меняется: значений на выходе и значений перед каждым вызовом. Тела, которые
   * её только читают, выпускают её такой же, какой получили, и ничего не добавляют.
   *
   * @param documentContext контекст документа с переменной.
   * @param variable        переменная.
   * @param inputs          исходные данные расчёта.
   * @param read            используется ли значение ячейки как вход текущего расчёта.
   * @return тип на входе в тело.
   */
  private static @Nullable SettledCell currentSettledCell(
    Map<VariableSymbol, SettledCell> settled,
    VariableSymbol variable
  ) {
    var cell = settled.get(variable);
    if (cell == null) {
      return null;
    }
    if (cell.isCurrent()) {
      return cell;
    }
    settled.remove(variable, cell);
    return null;
  }

  TypeSet cellOf(DocumentContext documentContext, VariableSymbol variable, FlowInputs inputs, boolean read) {
    var session = inputs.session();
    session.noteCellInput();
    if (session.counters.recordedDirectCellReads != null) {
      session.counters.recordedDirectCellCalls++;
      session.counters.recordedDirectCellReads.add(variable);
    }
    var settled = findSettledCell(documentContext, inputs, variable);
    if (settled != null) {
      return readSettledCell(settled, session, inputs, read);
    }
    var current = session.cells.get(variable);
    if (current != null) {
      if (read && session.hasIncompleteCellInputs(variable)) {
        session.counters.incompleteCellReads++;
        inputs.noteIncompleteCellInput().run();
      }
      return current;
    }
    var scopeKey = inputs.unpublishedCellsScopeKey();
    var scoped = scopeKey == null ? null : session.findScopedCell(scopeKey, variable);
    if (scoped != null) {
      if (read && scoped.incompleteInputs()) {
        session.counters.incompleteCellReads++;
        inputs.noteIncompleteCellInput().run();
      }
      return scoped.types();
    }
    return inputs.declaredFact().apply(variable);
  }

  private static TypeSet readSettledCell(
    SettledCell settled,
    FlowSession session,
    FlowInputs inputs,
    boolean read
  ) {
    if (read && settled.dependencies() != null && inputs.replayCellDependencies() != null) {
      inputs.replayCellDependencies().accept(settled.dependencies());
    }
    // Готовая обычная ячейка не подтверждает независимость от других документов.
    if (read && (settled.incomplete() || (inputs.preparingCells() && !settled.independentlyPrepared()))) {
      session.counters.incompleteCellReads++;
      inputs.noteIncompleteCellInput().run();
    }
    session.noteCachedFlowRead();
    return settled.types();
  }

  private @Nullable SettledCell findSettledCell(
    DocumentContext documentContext,
    FlowInputs inputs,
    VariableSymbol variable
  ) {
    var settled = currentSettledCell(cellsOf(documentContext, inputs.executionContext()), variable);
    if (settled != null || inputs.preparingCells()) {
      return settled;
    }
    return currentSettledCell(transientCellsOf(documentContext, inputs.executionContext()), variable);
  }

  /**
   * Получить хранилище завершённых ячеек для текущей версии дерева и выбранного режима.
   *
   * @param documentContext документ — владелец переменных.
   * @param context режим компиляции или {@code null} для общего хранилища.
   * @return изменяемая потокобезопасная карта, создаваемая при первом обращении.
   */
  private Map<VariableSymbol, SettledCell> cellsOf(DocumentContext documentContext, @Nullable ExecutionContext context) {
    if (context == null) {
      return cellsByUri.get(documentContext.getUri(), documentContext.getSymbolTreeNoLock(),
        tree -> new ConcurrentHashMap<>());
    }
    return contextualCellsByUri
      .get(documentContext.getUri(), documentContext.getSymbolTreeNoLock(), tree -> new ConcurrentHashMap<>())
      .computeIfAbsent(context, ignored -> new ConcurrentHashMap<>());
  }

  private Map<VariableSymbol, SettledCell> transientCellsOf(DocumentContext documentContext,
                                                            @Nullable ExecutionContext context) {
    if (context == null) {
      return transientCellsByUri.get(documentContext.getUri(), documentContext.getSymbolTreeNoLock(),
        tree -> new ConcurrentHashMap<>());
    }
    return transientContextualCellsByUri
      .get(documentContext.getUri(), documentContext.getSymbolTreeNoLock(), tree -> new ConcurrentHashMap<>())
      .computeIfAbsent(context, ignored -> new ConcurrentHashMap<>());
  }

  /**
   * Посчитать ячейки всех переменных документа, видимых другим телам, — если они ещё не
   * посчитаны в этом выводе типов.
   * <p>
   * Зависимость круговая: чтобы посчитать тело, нужен вход переменной, а чтобы узнать
   * вход — посчитать тела. Разрывается приближениями, как и цикл внутри тела: начинаем с
   * объявленного, считаем тела, объединяем полученное со входом и повторяем, пока
   * значения не перестанут расти.
   * <p>
   * Считается <b>до</b> того, как запрошенное тело попадёт в список идущих расчётов:
   * иначе тело, с которого всё началось, само в ячейки не попало бы — а оно ровно то,
   * где переменная чаще всего и меняется.
   *
   * @param documentContext контекст документа.
   * @param body            тело, расчёт которого запрошен: по нему берётся набор переменных.
   * @param inputs          исходные данные расчёта.
   */
  private void ensureCells(DocumentContext documentContext, BSLParser.CodeBlockContext body, FlowInputs inputs) {
    var shared = sharedVariablesOf(documentContext, body, inputs);
    if (inputs.session().cellsComputing) {
      var read = variablesOf(documentContext, body, layoutOf(documentContext, body), inputs).readModuleVariables();
      shared.removeIf(variable -> variable.getKind() == VariableKind.MODULE
        && !inputs.session().completedCells().contains(variable) && !read.contains(variable));
    }
    ensureCellsFor(documentContext, shared, inputs, null);
  }

  /**
   * Посчитать ячейки перечисленных переменных — тех из них, у которых ячейки ещё нет.
   *
   * @param documentContext контекст документа.
   * @param shared          переменные, видимые другим телам.
   * @param inputs          исходные данные расчёта.
   */
  void ensureCellsFor(DocumentContext documentContext, List<VariableSymbol> shared, FlowInputs inputs,
                              @Nullable BooleanSupplier complete) {
    var session = inputs.session();
    // Готовые ячейки — общие на весь документ и переживают отдельный вывод типов. Без
    // этой проверки круги гонялись бы заново на каждый запрос типа: своя память о них
    // заводится на один вывод, а запросов на документ тысячи. Посчитанное кладётся туда
    // же, откуда прочитано, — к дереву символов, по которому шёл расчёт.
    var scopeKey = inputs.unpublishedCellsScopeKey();
    var pending = collectPendingCells(documentContext, shared, inputs, scopeKey);
    if (pending.isEmpty()
      || session.preparePendingCells(documentContext, inputs, pending, this)
      || computeRootPendingCells(documentContext, inputs, pending)) {
      return;
    }
    var targetCells = inputs.transientCellCache()
      ? transientCellsOf(documentContext, inputs.executionContext())
      : cellsOf(documentContext, inputs.executionContext());
    // Признак возвращается к прежнему значению, а не гасится: круги по одной переменной
    // могут запуститься из кругов по другой, и снятие признака открыло бы внешним кругам
    // дорогу запускать себя заново.
    var outerComputing = session.cellsComputing;
    var outerCellsIncomplete = session.cellsIncomplete;
    session.cellsComputing = true;
    session.cellsChanged.run();
    var finished = false;
    try {
      for (var variable : pending) {
        session.replaceCell(variable, inputs.declaredFact().apply(variable));
      }
      session.growingCells.addAll(pending);
      if (!outerComputing) {
        finishOuterCellGrowth(documentContext, pending.size(), targetCells, inputs, complete, scopeKey);
      }
      finished = true;
    } finally {
      session.finishCellComputation(outerComputing, outerCellsIncomplete, pending, finished, scopeKey, inputs);
    }
  }

  private List<VariableSymbol> collectPendingCells(
    DocumentContext documentContext,
    List<VariableSymbol> shared,
    FlowInputs inputs,
    @Nullable Object scopeKey
  ) {
    var session = inputs.session();
    var pending = new ArrayList<VariableSymbol>(shared.size());
    for (var variable : shared) {
      if (findSettledCell(documentContext, inputs, variable) == null
        && (scopeKey == null || session.findScopedCell(scopeKey, variable) == null)
        && session.markCellDone(variable)) {
        pending.add(variable);
      }
    }
    return pending;
  }

  private void finishOuterCellGrowth(
    DocumentContext documentContext,
    int initialPendingSize,
    Map<VariableSymbol, SettledCell> targetCells,
    FlowInputs inputs,
    @Nullable BooleanSupplier complete,
    @Nullable Object scopeKey
  ) {
    var session = inputs.session();
    if (session.growingCells.size() != initialPendingSize) {
      session.growingCells.sort(Comparator.comparing(VariableSymbol::getName, String.CASE_INSENSITIVE_ORDER));
    }
    var converged = grow(documentContext, session.growingCells, inputs, complete);
    if (scopeKey == null) {
      session.cellsIncomplete |= !converged;
      session.publishCells(targetCells, inputs, complete);
    } else {
      session.storeScopedCells(scopeKey, inputs, converged, complete);
    }
  }

  private boolean computeRootPendingCells(
    DocumentContext documentContext,
    FlowInputs inputs,
    List<VariableSymbol> pending
  ) {
    var computeRoot = inputs.computeRootCells();
    if (computeRoot == null || inputs.preparingCells() || inputs.session().cellsComputing
      || inputs.sawMissing().getAsBoolean()) {
      return false;
    }
    var tree = documentContext.getSymbolTreeNoLock();
    var requested = List.copyOf(pending);
    rootComputations.computeCells(documentContext.getUri(), tree, inputs.executionContext(),
      () -> allSettled(documentContext, tree, inputs, requested),
      () -> {
        computeRoot.accept(requested);
        return Boolean.TRUE;
      });
    return inputs.session().removeSettledPending(documentContext, inputs, pending, this);
  }

  private @Nullable Boolean allSettled(
    DocumentContext documentContext,
    SymbolTree tree,
    FlowInputs inputs,
    List<VariableSymbol> requested
  ) {
    if (documentContext.getSymbolTreeNoLock() != tree) {
      return null;
    }
    for (var variable : requested) {
      if (findSettledCell(documentContext, inputs, variable) == null) {
        return null;
      }
    }
    return Boolean.TRUE;
  }

  /** Общие переменные, к которым обращается тело; их перечень берётся из структуры текущего AST. */
  private List<VariableSymbol> sharedVariablesOf(DocumentContext document, BSLParser.CodeBlockContext body,
                                                FlowInputs inputs) {
    var shared = new ArrayList<VariableSymbol>(0);
    var visible = variablesOf(document, body, layoutOf(document, body), inputs).visibleVariables();
    for (var variable : visible) {
      if (inputs.session().contextTracking && ((variable.getKind() == VariableKind.PARAMETER
          && !inputs.session().contextFreeDeclarations)
        || variable.getKind() == VariableKind.MODULE || variable.getKind() == VariableKind.GLOBAL)) {
        inputs.session().contextSensitive = true;
      }
      if (inputs.sharedWithOtherBodies().test(variable)) {
        if (inputs.session().contextTracking) {
          inputs.session().contextSensitive = true;
        }
        shared.add(variable);
      }
    }
    return shared;
  }

  private static final class GrowState {
    private final Map<CodeBlockContext, Optional<CellWriterInputs>> writerInputs = new IdentityHashMap<>();
    private final Map<CodeBlockContext, Set<VariableSymbol>> readsByBody = new IdentityHashMap<>();
    private Set<VariableSymbol> grownLastPass = Collections.emptySet();
    private List<CodeBlockContext> bodies = List.of();
    private int cellCount;
    private int passes;

    private GrowState() {
      // Начальное состояние итеративного обхода писателей.
    }
  }

  /** Круги по телам, меняющим эти переменные, пока хоть одна ячейка растёт. */
  private boolean grow(DocumentContext documentContext, List<VariableSymbol> shared, FlowInputs inputs,
                       @Nullable BooleanSupplier complete) {
    var state = new GrowState();
    state.bodies = expandGrowingCells(documentContext, shared, inputs, state.writerInputs, complete);
    if (preparationAborted(inputs, complete)) {
      return false;
    }
    state.cellCount = shared.size();
    while (state.passes < Math.max(MAX_PASSES, shared.size() + 1) && !state.bodies.isEmpty()) {
      Set<VariableSymbol> grownThisPass = Collections.newSetFromMap(new IdentityHashMap<>());
      if (!runGrowPass(documentContext, shared, inputs, state, grownThisPass, complete)) {
        return false;
      }
      if (shared.size() != state.cellCount) {
        resetGrowState(documentContext, shared, inputs, state, complete);
      } else if (grownThisPass.isEmpty()) {
        return true;
      } else {
        state.grownLastPass = grownThisPass;
        state.passes++;
      }
    }
    return state.bodies.isEmpty();
  }

  private void resetGrowState(
    DocumentContext documentContext,
    List<VariableSymbol> shared,
    FlowInputs inputs,
    GrowState state,
    @Nullable BooleanSupplier complete
  ) {
    shared.sort(Comparator.comparing(VariableSymbol::getName, String.CASE_INSENSITIVE_ORDER));
    state.writerInputs.clear();
    state.readsByBody.clear();
    state.grownLastPass = Collections.emptySet();
    state.bodies = expandGrowingCells(documentContext, shared, inputs, state.writerInputs, complete);
    state.cellCount = shared.size();
    state.passes = 0;
  }

  private boolean runGrowPass(
    DocumentContext documentContext,
    List<VariableSymbol> shared,
    FlowInputs inputs,
    GrowState state,
    Set<VariableSymbol> grownThisPass,
    @Nullable BooleanSupplier complete
  ) {
    var session = inputs.session();
    for (var index = 0; index < state.bodies.size() && shared.size() == state.cellCount; index++) {
      if (preparationAborted(inputs, complete)) {
        return false;
      }
      var body = state.bodies.get(index);
      if (shouldSkipWriterBody(body, state.passes, inputs, state.readsByBody, state.grownLastPass)) {
        continue;
      }
      // Окружения не запоминаются: они посчитаны по промежуточному приближению входа
      // и через круг устареют.
      var facts = computeWriterBody(
        documentContext, body, shared, state.cellCount, inputs, state.writerInputs, state.readsByBody);
      // После открытия нового входа его писатели должны попасть в следующий проход;
      // преждевременный вклад текущего тела не сохраняется.
      if (shared.size() == state.cellCount) {
        growCells(shared, session, facts, grownThisPass);
      }
    }
    return !preparationAborted(inputs, complete);
  }

  private static boolean shouldSkipWriterBody(
    CodeBlockContext body,
    int passes,
    FlowInputs inputs,
    Map<CodeBlockContext, Set<VariableSymbol>> readsByBody,
    Set<VariableSymbol> grownLastPass
  ) {
    if (inputs.compilationContexts().apply(body).map(Set::isEmpty).orElse(false)) {
      return true;
    }
    return passes > 0 && isUnchangedWriter(body, readsByBody, grownLastPass);
  }

  private static boolean preparationAborted(FlowInputs inputs, @Nullable BooleanSupplier complete) {
    return inputs.preparingCells()
      && (inputs.session().cellsIncomplete || inputs.sawMissing().getAsBoolean()
      || (complete != null && !complete.getAsBoolean()));
  }

  private static boolean isUnchangedWriter(
    CodeBlockContext body,
    Map<CodeBlockContext, Set<VariableSymbol>> readsByBody,
    Set<VariableSymbol> grownLastPass
  ) {
    var knownReads = readsByBody.get(body);
    return knownReads != null && Collections.disjoint(knownReads, grownLastPass);
  }

  private Facts computeWriterBody(
    DocumentContext documentContext,
    CodeBlockContext body,
    List<VariableSymbol> shared,
    int cellCount,
    FlowInputs inputs,
    Map<CodeBlockContext, Optional<CellWriterInputs>> writerInputs,
    Map<CodeBlockContext, Set<VariableSymbol>> readsByBody
  ) {
    var session = inputs.session();
    var previousReads = session.counters.recordedDirectCellReads;
    var previousCalls = session.counters.recordedDirectCellCalls;
    Set<VariableSymbol> directReads = Collections.newSetFromMap(new IdentityHashMap<>());
    var totalBefore = inputs.totalCellReads().getAsLong();
    session.counters.recordedDirectCellReads = directReads;
    session.counters.recordedDirectCellCalls = 0L;
    try {
      return CellWriterInputs.compute(this, documentContext, body, shared, inputs, writerInputs);
    } finally {
      var directCalls = session.counters.recordedDirectCellCalls;
      session.counters.recordedDirectCellReads = previousReads;
      session.counters.recordedDirectCellCalls = previousCalls;
      if (shared.size() == cellCount && (inputs.totalCellReads().getAsLong() - totalBefore) == directCalls) {
        readsByBody.put(body, directReads);
      } else {
        readsByBody.remove(body);
      }
    }
  }

  /** Замыкает список растущих ячеек по графу зависимостей писателей до запуска проходов по потоку. */
  private List<BSLParser.CodeBlockContext> expandGrowingCells(
    DocumentContext documentContext,
    List<VariableSymbol> shared,
    FlowInputs inputs,
    Map<CodeBlockContext, Optional<CellWriterInputs>> writerInputs,
    @Nullable BooleanSupplier complete
  ) {
    if (inputs.readModuleVariables() == null) {
      return changedBodiesOf(documentContext, shared, inputs);
    }
    while (true) {
      var bodies = changedBodiesOf(documentContext, shared, inputs);
      var added = false;
      for (var body : bodies) {
        if (preparationAborted(inputs, complete)) {
          return bodies;
        }
        added |= addMissingReadCells(documentContext, body, shared, inputs, writerInputs);
      }
      if (!added) {
        return bodies;
      }
      shared.sort(Comparator.comparing(VariableSymbol::getName, String.CASE_INSENSITIVE_ORDER));
      writerInputs.clear();
    }
  }

  private boolean addMissingReadCells(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    List<VariableSymbol> shared,
    FlowInputs inputs,
    Map<CodeBlockContext, Optional<CellWriterInputs>> writerInputs
  ) {
    if (inputs.compilationContexts().apply(body).map(Set::isEmpty).orElse(false)) {
      return false;
    }
    var session = inputs.session();
    var added = false;
    for (var readCell : CellWriterInputs.readCellsForWriter(this, documentContext, body, shared, inputs, writerInputs)) {
      if (findSettledCell(documentContext, inputs, readCell) == null && session.markCellDone(readCell)) {
        session.replaceCell(readCell, inputs.declaredFact().apply(readCell));
        shared.add(readCell);
        added = true;
      }
    }
    return added;
  }

  /** Добавить выходные типы тела к текущим приближениям общих ячеек. */
  private static void growCells(
    List<VariableSymbol> shared,
    FlowSession session,
    Facts facts,
    Set<VariableSymbol> grownThisPass
  ) {
    for (var i = 0; i < shared.size(); i++) {
      var variable = shared.get(i);
      var index = facts.indexOf(variable);
      if (index == null) {
        continue;
      }
      var united = session.cells.get(variable).union(facts.leaving().get(index));
      var capped = FlowDecorationCap.cap(united);
      if (capped != united) {
        session.markCellsIncomplete();
      }
      if (session.replaceCell(variable, capped)) {
        grownThisPass.add(variable);
      }
    }
  }

  /** Тела, в которых эти переменные меняются, — по одному на тело и без повторов. */
  private List<BSLParser.CodeBlockContext> changedBodiesOf(
    DocumentContext documentContext,
    List<VariableSymbol> shared,
    FlowInputs inputs
  ) {
    // Тела сравниваются по ссылке: узлы дерева разбора равенства по содержимому не имеют, —
    // и идут в порядке, в каком встретились. Порядок кругов на неподвижную точку влиять не
    // должен, но набор с хешами по идентичности менял бы его от запуска к запуску, и любая
    // зависимость от порядка превращалась бы в невоспроизводимый результат.
    Set<BSLParser.CodeBlockContext> bodies = new LinkedHashSet<>();
    for (var variable : shared) {
      var changes = changesOf(documentContext, variable, inputs);
      Stream.concat(changes.definitions().stream(), changes.mutations().stream())
        .map(position -> bodyAt(documentContext, position))
        .filter(Objects::nonNull)
        .forEach(bodies::add);
    }
    return List.copyOf(bodies);
  }

  /**
   * Удалить кэши по URI документа.
   *
   * @param uri URI документа.
   */
  @Override
  public void clear(URI uri) {
    modeFactsGeneration.incrementAndGet();
    modeIndependentFactsByUri.remove(uri);
    layoutsByUri.remove(uri);
    variablesByUri.remove(uri);
    writerGraphsByUri.remove(uri);
    factsByUri.remove(uri);
    contextualFactsByUri.remove(uri);
    cellsByUri.remove(uri);
    contextualCellsByUri.remove(uri);
    transientCellsByUri.remove(uri);
    transientContextualCellsByUri.remove(uri);
    changesByUri.remove(uri);
    expressionsByUri.remove(uri);
  }

  /** Настройки обесценивают окружения и привязки переменных; раскладка неизменённого AST сохраняется. */
  @Order(Ordered.HIGHEST_PRECEDENCE)
  @EventListener
  public void handleConfigurationChanged(LanguageServerConfigurationChangedEvent event) {
    modeFactsGeneration.incrementAndGet();
    modeIndependentFactsByUri.clear();
    variablesByUri.clear();
    writerGraphsByUri.clear();
    factsByUri.clear();
    contextualFactsByUri.clear();
    cellsByUri.clear();
    contextualCellsByUri.clear();
    transientCellsByUri.clear();
    transientContextualCellsByUri.clear();
  }

  /**
   * Разложенное тело — из кэша либо посчитанное на месте.
   * <p>
   * Считается <b>вне</b> {@code computeIfAbsent}: разбор тела не мгновенный, а под замком
   * корзины на нём выстраивались бы все потоки пакетного анализа. Двойная работа при гонке
   * безвредна — раскладка от расчёта не зависит.
   */
  FlowLayout layoutOf(DocumentContext documentContext, BSLParser.CodeBlockContext body) {
    var byBody = layoutsByUri.computeIfAbsent(documentContext.getUri(), uri -> new ConcurrentHashMap<>());
    var cached = byBody.get(body);
    if (cached != null) {
      return cached;
    }
    var graph = controlFlowGraphIndex.graphOf(documentContext, body, CfgBuildOptions.defaults());
    var layout = FlowLayout.of(graph, body);
    var previous = byBody.putIfAbsent(body, layout);
    return previous == null ? layout : previous;
  }

  /** Общая часть обоих входов: проверки применимости и чтение окружения. */
  private @Nullable TypeSet typeAtStatement(DocumentContext documentContext, BSLParser.CodeBlockContext body,
    FlowLayout layout, ParserRuleContext useStatement, @Nullable ParserRuleContext useNode,
    Position usePosition, boolean atDefinition, VariableSymbol variable, FlowInputs inputs,
    @Nullable BooleanSupplier sharedRoot) {
    if (layout.vertexOf(useStatement) == null) {
      return null;
    }
    // Запрос пришёл посреди расчёта этого же тела — из вывода типа чьего-то присваивания.
    // Отвечаем тем, что насчитано к этому моменту: перезапуск расчёта дал бы тот же ответ,
    // только пройдя тело ещё раз.
    inputs.activeBodyRead().accept(body);
    var active = inputs.session().active.get(body);
    if (active != null) {
      inputs.session().counters.activeEstimateReads++;
      return active.estimateAt(useStatement, variable);
    }
    var facts = resolveStatementFacts(documentContext, body, layout, variable, inputs, sharedRoot);
    var index = facts.indexOf(variable);
    if (index == null) {
      return null;
    }
    var change = facts.changeOf(useStatement, variable);
    var before = facts.beforeStatement().getOrDefault(useStatement, FlowEnvironment.EMPTY).get(index);
    var inclusive = useNode == null
      ? atDefinition
      : change != null && change.definition() && Ranges.containsPosition(useNode, change.position());
    if (!inclusive || change == null) {
      return narrowedInsideCondition(layout, useStatement, usePosition, variable, before, inputs);
    }
    // Использование стоит на самом изменении — нужен тип после него.
    return change.definition()
      ? inputs.assigned().at(variable, useStatement, change.position())
      : inputs.mutations().apply(variable, change.position(), before);
  }

  private Facts resolveStatementFacts(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    FlowLayout layout,
    VariableSymbol variable,
    FlowInputs inputs,
    @Nullable BooleanSupplier sharedRoot
  ) {
    if (inputs.cacheable() && !inputs.session().cellsComputing) {
      return factsOf(documentContext, body, layout, inputs, sharedRoot);
    }
    var cached = cachedFacts(documentContext.getUri(), body, inputs);
    if (cached != null) {
      inputs.session().noteCellInput();
      if (cached.incompleteCells()) {
        inputs.session().counters.incompleteCellReads++;
        inputs.noteIncompleteCellInput().run();
      }
      return cached;
    }
    return computeOrReuseLocalTarget(documentContext, body, layout, variable, inputs);
  }

  private Facts computeOrReuseLocalTarget(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    FlowLayout layout,
    VariableSymbol variable,
    FlowInputs inputs
  ) {
    var session = inputs.session();
    var memoKeySupplier = inputs.localTargetMemoKey();
    var visitedKey = memoKeySupplier == null ? null : memoKeySupplier.get();
    var hit = visitedKey == null ? null : session.findLocalTargetFacts(body, variable, visitedKey);
    if (hit != null) {
      session.replayLocalTargetHit(hit, inputs);
      return hit.facts();
    }
    var cellVersionBefore = session.counters.cellVersion;
    var cellReadsBefore = session.counters.cellReads;
    var activeEstimateReadsBefore = session.counters.activeEstimateReads;
    var incompleteBefore = session.counters.incompleteCellReads;
    var abortStampBefore = inputs.localTargetAbortStamp().getAsInt();
    var contextSensitiveBefore = session.contextSensitive;
    var computed = CellWriterInputs.computeTarget(this, documentContext, body, layout, variable, inputs);
    if (visitedKey != null
      && session.counters.cellVersion == cellVersionBefore
      && session.counters.activeEstimateReads == activeEstimateReadsBefore
      && abortStampBefore == inputs.localTargetAbortStamp().getAsInt()
      && !computed.incompleteCells()) {
      session.storeLocalTargetFacts(
        body,
        variable,
        new FlowSession.LocalTargetEntry(
          visitedKey,
          computed,
          session.counters.cellReads != cellReadsBefore,
          session.contextSensitive && !contextSensitiveBefore,
          session.counters.incompleteCellReads != incompleteBefore
        )
      );
    }
    return computed;
  }

  /**
   * Тип, суженный проверками внутри самого условия — теми, что вычисляются до точки обращения.
   * <p>
   * Сужение по ветвям применяется к рёбрам, то есть к коду за условием. Но и внутри условия
   * порядок значим: раз до проверки дошли, предыдущие в конъюнкции истинны, а в дизъюнкции ложны.
   *
   * @param layout       раскладка тела.
   * @param useStatement оператор, в котором стоит обращение.
   * @param usePosition  точка обращения.
   * @param variable     переменная.
   * @param before       тип на входе в оператор.
   * @param inputs       исходные данные расчёта.
   * @return суженный тип; исходный, если оператор не условие либо до точки про переменную
   *     ничего не утверждается.
   */
  private static TypeSet narrowedInsideCondition(
    FlowLayout layout,
    ParserRuleContext useStatement,
    Position usePosition,
    VariableSymbol variable,
    TypeSet before,
    FlowInputs inputs
  ) {
    if (!(useStatement instanceof BSLParser.ExpressionContext condition)
      || !layout.isCondition(useStatement)) {
      return before;
    }
    return inputs.narrowing().narrowBefore(variable, condition, usePosition, before);
  }

  /**
   * Рассчитанные по телу окружения — из кеша выбранного режима либо посчитанные на месте.
   * Окружения не зависят от точки запроса, поэтому одного расчёта хватает на все обращения
   * ко всем переменным тела в этом режиме.
   * <p>
   * Запись разрешена только для самостоятельного расчёта с полными исходными данными
   * и завершёнными ячейками переменных модуля. Промежуточный результат возвращается
   * текущему запросу, но не публикуется для следующих запросов.
   */
  private Facts factsOf(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    FlowLayout layout,
    FlowInputs inputs
  ) {
    return factsOf(documentContext, body, layout, inputs, null);
  }

  private Facts factsOf(DocumentContext documentContext, BSLParser.CodeBlockContext body,
    FlowLayout layout, FlowInputs inputs, @Nullable BooleanSupplier sharedRoot) {
    var byBody = writableFactsBucket(documentContext.getUri(), inputs);
    if (byBody != null) {
      var cached = byBody.get(body);
      if (cached != null) {
        inputs.session().noteCellInput();
        inputs.session().noteCachedFlowRead();
        if (cached.incompleteCells()) {
          inputs.session().counters.incompleteCellReads++;
          inputs.noteIncompleteCellInput().run();
        }
        return cached;
      }
    }
    if (byBody != null && canComputeSharedRootFacts(inputs, sharedRoot)) {
      var shared = computeSharedRootFacts(documentContext, body, layout, inputs, byBody, sharedRoot);
      if (shared != null) {
        return shared;
      }
    }
    if (sharedRoot == null && inputs.cacheable() && inputs.allowIncompleteRootCache()
      && !inputs.session().computing() && !inputs.sawMissing().getAsBoolean()) {
      ensureRootCells(documentContext, body, inputs, inputs.canCacheIncompleteRoot());
    }
    return computeAndPublish(documentContext, body, layout, inputs, byBody, sharedRoot);
  }

  private @Nullable Map<BSLParser.CodeBlockContext, Facts> writableFactsBucket(URI uri, FlowInputs inputs) {
    if (!inputs.cacheable()) {
      return null;
    }
    var context = inputs.executionContext();
    return context == null
      ? factsByUri.computeIfAbsent(uri, _ -> new ConcurrentHashMap<>())
      : contextualFactsByUri.computeIfAbsent(uri, _ -> new ConcurrentHashMap<>())
        .computeIfAbsent(context, _ -> new ConcurrentHashMap<>());
  }

  private static boolean canComputeSharedRootFacts(FlowInputs inputs, @Nullable BooleanSupplier sharedRoot) {
    return sharedRoot != null
      && sharedRoot.getAsBoolean()
      && !inputs.session().computing()
      && !inputs.sawMissing().getAsBoolean();
  }

  private @Nullable Facts computeSharedRootFacts(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    FlowLayout layout,
    FlowInputs inputs,
    Map<BSLParser.CodeBlockContext, Facts> target,
    BooleanSupplier sharedRoot
  ) {
    var independent = modeIndependentFacts(documentContext, body, inputs);
    if (independent != null) {
      inputs.session().noteCellInput();
      inputs.session().noteCachedFlowRead();
      return independent;
    }
    ensureRootCells(documentContext, body, inputs, sharedRoot);
    if (!canComputeSharedRootFacts(inputs, sharedRoot)) {
      return null;
    }
    inputs.session().noteCellInput();
    var computedHere = new java.util.concurrent.atomic.AtomicBoolean();
    var facts = rootComputations.compute(documentContext.getUri(), body, inputs.executionContext(),
      () -> target.get(body), () -> {
        computedHere.set(true);
        return computeAndPublish(documentContext, body, layout, inputs, target, sharedRoot);
      });
    if (!computedHere.get()) {
      inputs.session().noteCachedFlowRead();
    }
    if (facts.incompleteCells()) {
      inputs.noteIncompleteCellInput().run();
    }
    return facts;
  }

  @Nullable Facts cachedFacts(URI uri, BSLParser.CodeBlockContext body, FlowInputs inputs) {
    if (!inputs.cacheable()) {
      return null;
    }
    var context = inputs.executionContext();
    var byBody = context == null
      ? factsByUri.getOrDefault(uri, Map.of())
      : contextualFactsByUri.getOrDefault(uri, Map.of()).getOrDefault(context, Map.of());
    return byBody.get(body);
  }

  /** Разные внешние тела одного модуля ждут общие ячейки до захвата собственного расчёта тела. */
  private void ensureRootCells(DocumentContext documentContext, BSLParser.CodeBlockContext body, FlowInputs inputs,
                               BooleanSupplier complete) {
    var shared = sharedVariablesOf(documentContext, body, inputs);
    if (shared.isEmpty()) {
      return;
    }
    var tree = documentContext.getSymbolTreeNoLock();
    Supplier<@Nullable Boolean> cached = () -> allSettled(documentContext, tree, inputs, shared);
    rootComputations.computeCells(documentContext.getUri(), tree, inputs.executionContext(), cached, () -> {
      ensureCellsFor(documentContext, shared, inputs, complete);
      return Boolean.TRUE;
    });
  }

  private Facts computeAndPublish(DocumentContext documentContext, BSLParser.CodeBlockContext body,
    FlowLayout layout, FlowInputs inputs, @Nullable Map<BSLParser.CodeBlockContext, Facts> byBody,
    @Nullable BooleanSupplier sharedRoot) {
    // Расчёт идёт ВНЕ computeIfAbsent: он не мгновенный, и под замком корзины на нём
    // выстраивались бы все потоки пакетного анализа. Вдобавок расчёт тянет вывод типов,
    // который может попросить тип переменной другого тела того же документа, — это
    // рекурсивное обновление той же карты, что запрещено.
    var computed = compute(documentContext, body, layout, inputs);
    // Посреди кругов по ячейкам вход переменных модуля — промежуточное приближение, как и в
    // самих кругах (см. grow). Сюда такой расчёт попадает изнутри них: тело, меняющее
    // переменную, вызывает функцию того же модуля, и за её значением считается её тело.
    // Запомненное, оно пережило бы круги и отвечало бы приближением всем, в том числе
    // запросу, с которого круги и начались. Так же не запоминается окружение, посчитанное
    // на значениях, которых ещё нет: следующий расчёт принял бы его за полное.
    if (byBody == null) {
      return computed;
    }
    if (inputs.session().cellsComputing || inputs.session().cellsIncomplete || inputs.sawMissing().getAsBoolean()
      || (sharedRoot != null && !sharedRoot.getAsBoolean())) {
      if (canPublishIncompleteRootFacts(inputs, sharedRoot)) {
        var previous = byBody.putIfAbsent(body, computed.withIncompleteCells());
        return previous == null ? computed : previous;
      }
      return computed;
    }
    var previous = byBody.putIfAbsent(body, computed);
    publishModeIndependentFacts(documentContext, body, inputs, sharedRoot, computed);
    return previous == null ? computed : previous;
  }

  private void publishModeIndependentFacts(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    FlowInputs inputs,
    @Nullable BooleanSupplier sharedRoot,
    Facts computed
  ) {
    if (sharedRoot != null && sharedRoot.getAsBoolean() && independentInputsCurrent(inputs)
      && inputs.compilationContexts().apply(body)
        .map(contexts -> contexts.contains(inputs.executionContext())).orElse(false)
      && !containsPreprocessor(body)) {
      var value = new ModeIndependentFacts(computed, inputs.session().contextGeneration);
      modeIndependentFactsByUri.computeIfAbsent(documentContext.getUri(), ignored -> new ConcurrentHashMap<>())
        .compute(body, (ignored, current) -> current == null || current.generation() < value.generation()
          ? value : current);
    }
  }

  private static boolean canPublishIncompleteRootFacts(FlowInputs inputs, @Nullable BooleanSupplier sharedRoot) {
    return !inputs.session().cellsComputing
      && sharedRoot != null
      && inputs.allowIncompleteRootCache()
      && inputs.canCacheIncompleteRoot().getAsBoolean()
      && sharedRoot.getAsBoolean();
  }

  private @Nullable Facts modeIndependentFacts(DocumentContext document, BSLParser.CodeBlockContext body,
                                               FlowInputs inputs) {
    if (!independentInputsCurrent(inputs)) {
      return null;
    }
    var byBody = modeIndependentFactsByUri.get(document.getUri());
    var cached = byBody == null ? null : byBody.get(body);
    return cached != null && cached.generation() == inputs.session().contextGeneration
      && inputs.compilationContexts().apply(body).map(contexts -> contexts.contains(inputs.executionContext())).orElse(false)
      ? cached.facts() : null;
  }

  private boolean independentInputsCurrent(FlowInputs inputs) {
    var session = inputs.session();
    return session.contextTracking && !session.contextSensitive && !session.computing()
      && inputs.executionContext() != null && session.contextGeneration == modeFactsGeneration.get();
  }

  /** В том числе директивы внутри выражений, которые могли не стать отдельной вершиной CFG. */
  static boolean containsPreprocessor(BSLParser.CodeBlockContext body) {
    var pending = new ArrayDeque<ParseTree>();
    pending.add(body);
    while (!pending.isEmpty()) {
      var node = pending.removeLast();
      if (node instanceof ParserRuleContext context) {
        var rule = context.getRuleIndex();
        if (rule < 0 || rule >= BSLParser.ruleNames.length || BSLParser.ruleNames[rule].startsWith("preproc")) {
          return true;
        }
      }
      for (var index = 0; index < node.getChildCount(); index++) {
        pending.add(node.getChild(index));
      }
    }
    return false;
  }

  /**
   * Места изменения переменной по всему документу: присваивания и операторы-мутаторы.
   *
   * @param documentContext контекст документа.
   * @param variable        переменная.
   * @param inputs          исходные данные расчёта.
   * @return места изменения; спрашиваются у вызывающего один раз на переменную.
   */
  private Changes changesOf(DocumentContext documentContext, VariableSymbol variable, FlowInputs inputs) {
    return changesByUri
      .get(documentContext.getUri(), documentContext.getSymbolTreeNoLock(), tree -> new ConcurrentHashMap<>())
      .computeIfAbsent(variable, key -> new Changes(
        inputs.definitionPositions().apply(key),
        inputs.mutationPositions().apply(key)));
  }

  /**
   * Места изменения одной переменной.
   *
   * @param definitions позиции присваиваний.
   * @param mutations   позиции операторов, меняющих тип на месте.
   */
  record Changes(Collection<Position> definitions, Collection<Position> mutations) {
  }

  /** Собрать изменения типов по операторам и посчитать по ним окружения тела. */
  Facts compute(
    DocumentContext documentContext,
    BSLParser.CodeBlockContext body,
    FlowLayout layout,
    FlowInputs inputs
  ) {
    // До того, как тело попадёт в список идущих расчётов: круги по ячейкам считают и его
    // тоже, а тело из этого списка отдало бы им пустой вклад.
    ensureCells(documentContext, body, inputs);
    var variables = variablesOf(documentContext, body, layout, inputs);
    if (inputs.session().cellsComputing) {
      variables = variables.forCells(inputs.session().completedCells());
    }
    return computeFacts(documentContext, body, layout, inputs, variables);
  }

  Facts computeFacts(DocumentContext documentContext, CodeBlockContext body, FlowLayout layout,
                     FlowInputs inputs, FlowVariables variables) {
    if (variables.variables().isEmpty()) {
      return new Facts(Map.of(), Map.of(), Map.of(), FlowEnvironment.EMPTY);
    }
    return computeFacts(documentContext, body, layout, inputs, variables, flowGraph(documentContext, body, inputs));
  }

  Facts computeFacts(DocumentContext document, CodeBlockContext body, FlowLayout layout,
                     FlowInputs inputs, FlowVariables variables, FlowGraph flow) {
    var pass = new VariableFlowPass(this, document, layout, inputs, flow.compiled(), variables);
    return inputs.session().computeBodyFacts(body, pass);
  }

  record FlowGraph(ControlFlowGraph graph, @Nullable PreprocessorFlow compiled) { }

  /** Подготовить один и тот же граф для полного прохода и его проекции. */
  FlowGraph flowGraph(DocumentContext document, CodeBlockContext body, FlowInputs inputs) {
    var indexedGraph = controlFlowGraphIndex.indexedGraphOf(document, body, CfgBuildOptions.defaults());
    var compiled = inputs.compilationContexts().apply(body).map(indexedGraph::compiledFlow).orElse(null);

    return new FlowGraph(indexedGraph.graph(), compiled);
  }

  /** Структура переменных тела для текущего дерева символов, общая для всех режимов расчёта. */
  FlowVariables variablesOf(DocumentContext documentContext, BSLParser.CodeBlockContext body,
                            FlowLayout layout, FlowInputs inputs) {
    var byBody = variablesByUri.get(documentContext.getUri(), documentContext.getSymbolTreeNoLock(),
      tree -> new ConcurrentHashMap<>());
    var cached = byBody.get(body);
    if (cached != null) {
      return cached;
    }
    var computed = FlowVariables.collect(body, layout, inputs,
      variable -> changesOf(documentContext, variable, inputs));
    var previous = byBody.putIfAbsent(body, computed);
    return previous == null ? computed : previous;
  }

  BodyVariableGraph writerGraphOf(DocumentContext documentContext, BSLParser.CodeBlockContext body,
                                                   FlowLayout layout, FlowVariables variables, FlowInputs inputs) {
    var symbolTree = documentContext.getSymbolTreeNoLock();
    var byBody = writerGraphsByUri.get(documentContext.getUri(), symbolTree, tree -> new ConcurrentHashMap<>());
    var cached = byBody.get(body);
    if (cached != null) {
      return cached;
    }
    var computed = CellWriterInputs.buildGraph(symbolTree, body, layout, variables, inputs);
    var previous = byBody.putIfAbsent(body, computed);
    return previous == null ? computed : previous;
  }





  /**
   * Тело метода или код модуля, накрывающие позицию. Поиск идёт по упорядоченным
   * узлам верхнего уровня — в операторы разбор не спускается.
   */
  static BSLParser.@Nullable CodeBlockContext bodyAt(DocumentContext documentContext, Position position) {
    return CodeBlockLookup.at(documentContext.getAst(), position);
  }


}
