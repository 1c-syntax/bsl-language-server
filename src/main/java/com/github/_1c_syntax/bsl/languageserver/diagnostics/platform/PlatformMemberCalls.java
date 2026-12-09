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
package com.github._1c_syntax.bsl.languageserver.diagnostics.platform;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceContextHolder;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.TypeService.TypedMember;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.PlatformMetadata;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.support.CompatibilityMode;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Predicate;

/**
 * Резолв обращений к платформенному API в модуле — общая база для диагностик
 * устаревания ({@code DeprecatedMethodCall}) и недоступности-по-версии
 * ({@code UnavailableMemberCall}). Собирает два вида мест в коде: обращения к
 * членам (вызов метода, обращение к свойству, вызов глобальной функции) и
 * конструирование типов ({@code Новый Тип(…)}). Версионная применимость
 * (устаревание/недоступность) вынесена в
 * {@link com.github._1c_syntax.bsl.languageserver.types.PlatformMemberVersions}.
 * <p>
 * Форма {@code Новый("ИмяТипа", …)} не разбирается: имя типа там — значение
 * выражения, вычисляемое в рантайме.
 */
public final class PlatformMemberCalls {

  /**
   * 1С-конвенция пометки устаревших реквизитов / значений перечислений /
   * объектов конфигурации — префиксы {@code "Удалить"} (ru-mode) и
   * {@code "Delete"} (en-mode).
   */
  private static final String[] DELETED_PREFIXES = {"Удалить", "Delete"};
  private static final int MINIMUM_PARALLEL_SITES = 8192;
  private static final int MINIMUM_MULTI_RANGE_SITES = 16_384;
  private static final int MAXIMUM_RANGES = 16;
  private static final int MAX_HELPERS = 3;

  private PlatformMemberCalls() {
  }

  /**
   * Места обращения к платформенному API в одном модуле.
   *
   * @param members          резолвленные члены (метод, свойство, глобальная функция).
   *                         Для union-типа ресивера возвращаются все кандидаты-владельцы
   *                         (по одному {@link TypedMember} на тип) с одинаковым диапазоном.
   * @param constructedTypes типы, конструируемые через {@code Новый Тип(…)}.
   */
  public record CallSites(List<TypedMember> members, List<ConstructedType> constructedTypes) {
  }

  /**
   * Конструируемый тип в одном выражении {@code Новый Тип(…)}.
   *
   * @param typeRef  резолвленный тип.
   * @param typeName имя типа, как написано в коде (для сообщения диагностики).
   * @param metadata «страничные» метаданные типа: версии появления/устаревания,
   *                 рекомендуемые замены и т.д.
   * @param node     узел имени типа — диапазон подсветки.
   */
  public record ConstructedType(
    TypeRef typeRef,
    String typeName,
    PlatformMetadata metadata,
    ParserRuleContext node
  ) {
  }

  public static CallSites collectDeprecated(DocumentContext documentContext, TypeService typeService,
                                             CompatibilityMode target) {
    var kindAware = typeService.hasKindAwareVersionIndex();
    Predicate<String> methodNames = kindAware
      ? name -> typeService.mayBeDeprecatedMemberName(name, MemberKind.METHOD, target)
      : name -> typeService.mayBeDeprecatedMemberName(name, target);
    Predicate<String> propertyNames = kindAware
      ? name -> typeService.mayBeDeprecatedMemberName(name, MemberKind.PROPERTY, target)
      : methodNames;
    return collect(documentContext, typeService, methodNames, propertyNames, true);
  }

  /**
   * Собрать устаревшие вызовы и обращения с использованием вспомогательного исполнителя на больших модулях.
   *
   * @param documentContext документ с AST.
   * @param typeService сервис резолва членов.
   * @param target режим совместимости.
   * @param executor общий вспомогательный исполнитель с переносом контекста workspace.
   * @param contextProvider провайдер действующих workspace.
   * @return найденные обращения и конструирования в порядке исходного обхода.
   */
  public static CallSites collectDeprecated(DocumentContext documentContext, TypeService typeService,
                                             CompatibilityMode target, ExecutorService executor,
                                             ServerContextProvider contextProvider) {
    var kindAware = typeService.hasKindAwareVersionIndex();
    Predicate<String> methodNames = kindAware
      ? name -> typeService.mayBeDeprecatedMemberName(name, MemberKind.METHOD, target)
      : name -> typeService.mayBeDeprecatedMemberName(name, target);
    Predicate<String> propertyNames = kindAware
      ? name -> typeService.mayBeDeprecatedMemberName(name, MemberKind.PROPERTY, target)
      : methodNames;
    return collectParallel(documentContext, typeService, methodNames, propertyNames, true, executor, contextProvider);
  }

  public static CallSites collectUnavailable(DocumentContext documentContext, TypeService typeService,
                                              CompatibilityMode target) {
    var kindAware = typeService.hasKindAwareVersionIndex();
    Predicate<String> methodNames = kindAware
      ? name -> typeService.mayBeUnavailableMemberName(name, MemberKind.METHOD, target)
      : name -> typeService.mayBeUnavailableMemberName(name, target);
    Predicate<String> propertyNames = kindAware
      ? name -> typeService.mayBeUnavailableMemberName(name, MemberKind.PROPERTY, target)
      : methodNames;
    return collect(documentContext, typeService, methodNames, propertyNames, false);
  }

  /**
   * Собрать вызовы, недоступные в заданном режиме совместимости.
   *
   * @param documentContext документ с AST.
   * @param typeService сервис резолва членов.
   * @param target режим совместимости.
   * @param executor общий вспомогательный исполнитель с переносом контекста workspace.
   * @param contextProvider провайдер действующих workspace.
   * @return найденные обращения и конструирования в порядке исходного обхода.
   */
  public static CallSites collectUnavailable(DocumentContext documentContext, TypeService typeService,
                                              CompatibilityMode target, ExecutorService executor,
                                              ServerContextProvider contextProvider) {
    var kindAware = typeService.hasKindAwareVersionIndex();
    Predicate<String> methodNames = kindAware
      ? name -> typeService.mayBeUnavailableMemberName(name, MemberKind.METHOD, target)
      : name -> typeService.mayBeUnavailableMemberName(name, target);
    Predicate<String> propertyNames = kindAware
      ? name -> typeService.mayBeUnavailableMemberName(name, MemberKind.PROPERTY, target)
      : methodNames;
    return collectParallel(documentContext, typeService, methodNames, propertyNames, false, executor, contextProvider);
  }

  private static CallSites collectParallel(DocumentContext documentContext, TypeService typeService,
                                           Predicate<String> methodNames, Predicate<String> propertyNames,
                                           boolean deletedProperties, ExecutorService executor,
                                           ServerContextProvider contextProvider) {
    var nodes = sites(documentContext);
    var workspace = WorkspaceContextHolder.get();
    if (workspace == null || !WorkspaceContextHolder.isRegistered(workspace)
      || nodes.size() < MINIMUM_PARALLEL_SITES) {
      return collectSites(nodes, documentContext, typeService, methodNames, propertyNames, deletedProperties, null);
    }

    var ordered = new ArrayList<>(nodes);
    int cut = statementBoundary(ordered);
    if (cut == 0) {
      return collectSites(nodes, documentContext, typeService, methodNames, propertyNames, deletedProperties, null);
    }

    var owner = new ParallelCheckOwner(contextProvider.getAllContexts(), workspace, documentContext.getServerContext(),
      documentContext.getUri(), documentContext);
    if (ordered.size() >= MINIMUM_MULTI_RANGE_SITES) {
      var ranges = statementRanges(ordered, MAXIMUM_RANGES);
      if (ranges.size() > 2) {
        return collectRanges(ranges, documentContext, typeService, methodNames, propertyNames,
          deletedProperties, owner, executor);
      }
    }

    Future<CallSites> tail;
    try {
      tail = executor.submit(() -> collectSites(ordered.subList(cut, ordered.size()), documentContext, typeService,
        methodNames, propertyNames, deletedProperties, owner));
    } catch (RejectedExecutionException busy) {
      return collectSites(nodes, documentContext, typeService, methodNames, propertyNames, deletedProperties, null);
    }

    try {
      var prefix = collectSites(ordered.subList(0, cut), documentContext, typeService, methodNames, propertyNames,
        deletedProperties, owner);
      var suffix = tail.get();
      owner.requireCurrent();
      prefix.members().addAll(suffix.members());
      prefix.constructedTypes().addAll(suffix.constructedTypes());
      return prefix;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while collecting platform member calls", interrupted);
    } catch (ExecutionException failed) {
      var cause = failed.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Error collecting platform member calls", cause);
    } finally {
      if (!tail.isDone()) {
        tail.cancel(true);
      }
    }
  }

  private static CallSites collectRanges(List<List<ParserRuleContext>> ranges, DocumentContext document,
                                         TypeService typeService, Predicate<String> methodNames,
                                         Predicate<String> propertyNames, boolean deletedProperties,
                                         ParallelCheckOwner owner, ExecutorService executor) {
    var next = new AtomicInteger(1);
    var results = new AtomicReferenceArray<CallSites>(ranges.size());
    var maxHelpers = Math.min(MAX_HELPERS, ranges.size() - 1);
    var helpers = new ArrayList<Future<Void>>(maxHelpers);
    Callable<Void> drain = () -> {
      for (var index = next.getAndIncrement(); index < ranges.size(); index = next.getAndIncrement()) {
        results.set(index,
          collectSites(ranges.get(index), document, typeService, methodNames, propertyNames, deletedProperties, owner));
      }
      return null;
    };

    try {
      recruitHelpers(helpers, maxHelpers, next, ranges.size(), drain, executor);
      results.set(0,
        collectSites(ranges.getFirst(), document, typeService, methodNames, propertyNames, deletedProperties, owner));
      for (var index = next.getAndIncrement(); index < ranges.size(); index = next.getAndIncrement()) {
        for (var helper : helpers) {
          if (helper.isDone()) {
            helper.get();
          }
        }
        recruitHelpers(helpers, maxHelpers, next, ranges.size(), drain, executor);
        results.set(index,
          collectSites(ranges.get(index), document, typeService, methodNames, propertyNames, deletedProperties, owner));
      }
      for (var helper : helpers) {
        helper.get();
      }

      owner.requireCurrent();
      var prefix = results.get(0);
      for (var index = 1; index < ranges.size(); index++) {
        var part = results.get(index);
        prefix.members().addAll(part.members());
        prefix.constructedTypes().addAll(part.constructedTypes());
      }
      return prefix;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while collecting platform member calls", interrupted);
    } catch (ExecutionException failed) {
      var cause = failed.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Error collecting platform member calls", cause);
    } finally {
      for (var helper : helpers) {
        if (!helper.isDone()) {
          helper.cancel(true);
        }
      }
    }
  }

  private static void recruitHelpers(List<Future<Void>> helpers, int maxHelpers, AtomicInteger next,
                                     int rangeCount, Callable<Void> drain, ExecutorService executor) {
    while (helpers.size() < maxHelpers && next.get() < rangeCount) {
      try {
        helpers.add(executor.submit(drain));
      } catch (RejectedExecutionException busy) {
        break;
      }
    }
  }

  /**
   * Разбивает список на непрерывные участки. Вызовы одного оператора, а также вызовы
   * без определяемого оператора, остаются в одном участке.
   */
  static List<List<ParserRuleContext>> statementRanges(List<ParserRuleContext> nodes, int desiredRanges) {
    var statements = new BSLParser.StatementContext[nodes.size()];
    var lastByStatement = new IdentityHashMap<BSLParser.StatementContext, Integer>();
    for (var index = 0; index < nodes.size(); index++) {
      var owner = enclosingStatement(nodes.get(index));
      statements[index] = owner;
      lastByStatement.put(owner, index);
    }

    var expectedSize = (nodes.size() + desiredRanges - 1) / desiredRanges;
    var ranges = new ArrayList<List<ParserRuleContext>>(desiredRanges);
    var start = 0;
    var ownerEnd = 0;
    for (var index = 0; index < nodes.size(); index++) {
      ownerEnd = Math.max(ownerEnd, lastByStatement.get(statements[index]));
      if (index >= ownerEnd && index + 1 - start >= expectedSize) {
        ranges.add(nodes.subList(start, index + 1));
        start = index + 1;
      }
    }
    if (start < nodes.size()) {
      ranges.add(nodes.subList(start, nodes.size()));
    }
    return ranges;
  }

  private record ParallelCheckOwner(Map<URI, ServerContext> registry, URI workspace, ServerContext server,
                                    URI documentUri, DocumentContext document) {
    void requireCurrent() {
      if (!workspace.equals(WorkspaceContextHolder.get()) || registry.get(workspace) != server
        || server.getDocumentNoLock(documentUri) != document) {
        throw new CancellationException("Workspace or document replaced during parallel call collection");
      }
    }
  }

  private static int statementBoundary(List<ParserRuleContext> nodes) {
    int middle = nodes.size() / 2;
    var statement = enclosingStatement(nodes.get(middle));
    if (statement == null) {
      return 0;
    }
    while (middle > 0 && enclosingStatement(nodes.get(middle - 1)) == statement) {
      middle--;
    }
    return middle;
  }

  private static BSLParser.@Nullable StatementContext enclosingStatement(ParserRuleContext node) {
    for (var parent = node; parent != null; parent = parent.getParent()) {
      if (parent instanceof BSLParser.StatementContext statement) {
        return statement;
      }
    }
    return null;
  }

  private static Collection<ParserRuleContext> sites(DocumentContext documentContext) {
    return Trees.findAllRuleNodes(documentContext.getAst(),
      BSLParser.RULE_globalMethodCall, BSLParser.RULE_methodCall, BSLParser.RULE_accessProperty,
      BSLParser.RULE_newExpression);
  }

  private static CallSites collect(DocumentContext documentContext, TypeService typeService,
                                    Predicate<String> methodNames, Predicate<String> propertyNames,
                                    boolean deletedProperties) {
    return collectSites(sites(documentContext), documentContext, typeService, methodNames, propertyNames,
      deletedProperties, null);
  }

  private static CallSites collectSites(Collection<ParserRuleContext> sites, DocumentContext documentContext,
                                         TypeService typeService, Predicate<String> methodNames,
                                         Predicate<String> propertyNames, boolean deletedProperties,
                                         @Nullable ParallelCheckOwner owner) {
    var members = new ArrayList<TypedMember>();
    var constructedTypes = new ArrayList<ConstructedType>();
    for (var node : sites) {
      if (owner != null) {
        if (Thread.currentThread().isInterrupted()) {
          throw new CancellationException("Platform member call collection cancelled");
        }
        owner.requireCurrent();
      }
      collectSite(node, documentContext, typeService, members, constructedTypes, methodNames, propertyNames,
        deletedProperties);
    }
    return new CallSites(members, constructedTypes);
  }

  /** Резолв одного места вызова/обращения в зависимости от вида продукции. */
  private static void collectSite(ParserRuleContext node, DocumentContext documentContext,
                                  TypeService typeService, List<TypedMember> memberSink,
                                  List<ConstructedType> constructedSink, Predicate<String> methodNames,
                                  Predicate<String> propertyNames, boolean deletedProperties) {
    switch (node) {
      case BSLParser.GlobalMethodCallContext globalCall ->
        resolveGlobalCall(globalCall, documentContext, typeService, memberSink, methodNames);
      case BSLParser.MethodCallContext methodCall ->
        resolveMethodCall(methodCall, documentContext, typeService, memberSink, methodNames);
      case BSLParser.AccessPropertyContext accessProperty ->
        resolveCandidate(accessProperty.IDENTIFIER(), documentContext, typeService, memberSink, propertyNames,
          deletedProperties);
      case BSLParser.NewExpressionContext newExpression ->
        resolveConstructedType(newExpression, documentContext, typeService, constructedSink);
      default -> {
        // другие продукции в обход не запрашивались
      }
    }
  }

  /** Глобальный вызов: предварительно фильтруется по версионному индексу имён. */
  private static void resolveGlobalCall(BSLParser.GlobalMethodCallContext globalCall,
                                        DocumentContext documentContext, TypeService typeService,
                                        List<TypedMember> sink, Predicate<String> names) {
    var methodName = globalCall.methodName();
    if (methodName != null) {
      var identifier = methodName.IDENTIFIER();
      if (identifier != null && names.test(identifier.getText())) {
        resolveInto(sink, documentContext, typeService, identifier);
      }
    }
  }

  /** Вызов метода на ресивере: имя проходит pre-filter, затем точный резолв на типе-владельце. */
  private static void resolveMethodCall(BSLParser.MethodCallContext methodCall,
                                        DocumentContext documentContext, TypeService typeService,
                                        List<TypedMember> sink, Predicate<String> names) {
    var methodName = methodCall.methodName();
    if (methodName != null) {
      resolveCandidate(methodName.IDENTIFIER(), documentContext, typeService, sink, names, false);
    }
  }

  /**
   * Резолв конструируемого типа: имя типа из {@code Новый Тип(…)} + его
   * «страничные» метаданные. Форма {@code Новый(«ИмяТипа»)} и неизвестные
   * реестру имена пропускаются.
   */
  private static void resolveConstructedType(BSLParser.NewExpressionContext newExpression,
                                             DocumentContext documentContext,
                                             TypeService typeService,
                                             List<ConstructedType> sink) {
    var typeNameContext = newExpression.typeName();
    if (typeNameContext == null) {
      return;
    }
    var fileType = documentContext.getFileType();
    var typeName = typeNameContext.getText();
    typeService.resolve(typeName, fileType).ifPresent(typeRef -> {
      var metadata = typeService.getTypeMetadata(typeRef, fileType);
      if (metadata != null && metadata.hasVersionInfo()) {
        sink.add(new ConstructedType(typeRef, typeName, metadata, typeNameContext));
      }
    });
  }

  /**
   * Имя следует 1С-конвенции «устарело» — начинается с одного из префиксов
   * {@link #DELETED_PREFIXES} (без учёта регистра, с хотя бы одним символом
   * после префикса). Используется в паре с {@code MemberKind.PROPERTY},
   * чтобы не захватывать одноимённые action-методы вроде {@code УдалитьФайл}.
   */
  public static boolean hasDeletedPrefix(@Nullable String name) {
    if (name == null) {
      return false;
    }
    for (var prefix : DELETED_PREFIXES) {
      if (name.length() > prefix.length()
        && name.regionMatches(true, 0, prefix, 0, prefix.length())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Члены типов (метод/свойство) — с pre-filter'ом по имени. Резолвятся только
   * версионные ({@link TypeService#isVersionedMemberName}) и следующие
   * 1С-конвенции «устарело» (префикс «Удалить»); остальные имена пропускаются,
   * чтобы не тратить инференс на каждый узел.
   */
  private static void resolveCandidate(@Nullable TerminalNode terminal, DocumentContext documentContext,
                                       TypeService typeService,
                                       List<TypedMember> sink, Predicate<String> names, boolean deletedProperty) {
    if (terminal == null) {
      return;
    }
    var text = terminal.getText();
    if (names.test(text) || (deletedProperty && hasDeletedPrefix(text))) {
      resolveInto(sink, documentContext, typeService, terminal);
    }
  }

  private static void resolveInto(List<TypedMember> sink, DocumentContext documentContext,
                                  TypeService typeService, @Nullable TerminalNode terminal) {
    if (terminal == null) {
      return;
    }
    // Терминал уже на руках из обхода — передаём его напрямую, минуя повторный
    // спуск по AST для поиска терминала по позиции (доминирует на больших модулях).
    sink.addAll(typeService.accessTargetsAt(documentContext, terminal, null));
  }
}
