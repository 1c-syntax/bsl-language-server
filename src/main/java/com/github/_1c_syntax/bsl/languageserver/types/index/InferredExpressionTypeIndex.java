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
package com.github._1c_syntax.bsl.languageserver.types.index;

import com.github._1c_syntax.bsl.languageserver.configuration.events.LanguageServerConfigurationChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.events.ConfigurationTypesRegisteredEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextDocumentClearedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.index.AbstractDocumentLifecycleClearableIndex;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import org.antlr.v4.runtime.tree.ParseTree;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Кэш выведенных типов выражений, разрезанный по URI документа и ключуемый по
 * AST-узлу выражения.
 * <p>
 * Держит типы
 * <b>не-переменных</b> ресиверов — цепочек {@code А.Б.В}, обращений к менеджерам
 * конфигурации ({@code Справочники.X}, {@code РегистрыСведений.Y}) и общим
 * модулям, результатов вызовов. На большом модуле один и тот же ресивер
 * встречается во множестве член-доступов, а вложенные ресиверы цепочки — под
 * каждым охватывающим доступом; без этого кэша {@code ExpressionTypeInferencer}
 * переинферивает их (и триггерит повторный резолв ссылок) десятки раз за проход.
 * <p>
 * Наполняется <b>лениво</b> из {@code ExpressionTypeInferencer.inferInternal}
 * только для «чистого корня» инференса (вне рекурсии символов), когда результат
 * узла не зависит от контекста обхода. Кэшируются и пустые результаты
 * ({@link TypeSet#EMPTY}) — они экономят тот же дорогой резолв.
 * <p>
 * Ключ — сам {@link ParseTree}-узел (identity equals/hashCode ANTLR-контекста);
 * при перепарсинге документа узлы получают новые идентичности, а старый бакет
 * URI сбрасывается по событию изменения содержимого.
 * Завершённые внешние запросы для конкретного режима хранятся отдельно от общего
 * результата. Расчёт получает бакет до начала вывода: сброс входов отклоняет его
 * позднюю публикацию, даже если зависимости ещё не были зарегистрированы.
 * <p>
 * Инвалидация — per-URI
 * через {@link AbstractDocumentLifecycleClearableIndex} (изменение / очистка
 * вторичных данных / закрытие / удаление документа). Правка чужого модуля сбрасывает
 * зависящие от него результаты. Регистрация конфигурационных типов и изменение
 * настроек рабочей области полностью очищают кеш.
 */
@Component
@WorkspaceScope
public class InferredExpressionTypeIndex extends AbstractDocumentLifecycleClearableIndex {

  private final Map<URI, Map<ParseTree, TypeSet>> typesByUri = new ConcurrentHashMap<>();
  private final Map<URI, Map<ContextualKey, TypeSet>> contextualTypesByUri = new ConcurrentHashMap<>();
  private final Map<URI, Map<ContextualMethodKey, SettledContextualReturn>> contextualMethodsByUri =
    new ConcurrentHashMap<>();
  private volatile long contextualRevision;

  /** Документ → те, чьи записи на нём построены. Правка документа сбрасывает их вместе с ним. */
  private final Map<URI, Set<URI>> dependentsByDependency = new ConcurrentHashMap<>();

  /** Обратная сторона той же связи — нужна, чтобы снимать её при сбросе документа-потребителя. */
  private final Map<URI, Set<URI>> dependenciesByDependent = new ConcurrentHashMap<>();

  public InferredExpressionTypeIndex() {
    contextualRevision = 0;
  }

  /** Версия входов; меняется при сбросе документов, зависимостей и настроек рабочей области. */
  public long inputRevision() {
    return contextualRevision;
  }

  private record ContextualKey(ParseTree node, @Nullable ExecutionContext context) { }

  /** Ключ завершённого контекстного возвращаемого типа метода внутри документа. */
  public record ContextualMethodKey(MethodSymbol method, ExecutionContext context)
    implements Comparable<ContextualMethodKey> {

    @Override
    public int compareTo(ContextualMethodKey other) {
      if (this.equals(other)) {
        return 0;
      }
      var byDeclaration = new MethodDeclarationKey(method).compareTo(new MethodDeclarationKey(other.method));
      if (byDeclaration != 0) {
        return byDeclaration;
      }
      var byContext = context.compareTo(other.context);
      if (byContext != 0) {
        return byContext;
      }
      return Integer.compare(System.identityHashCode(method), System.identityHashCode(other.method));
    }
  }

  /**
   * Идентификатор тела потока по URI документа и индексу стартового токена без удержания узлов AST.
   *
   * @param uri URI документа.
   * @param startTokenIndex индекс первого токена тела в потоке токенов документа.
   */
  public record FlowBodyKey(URI uri, int startTokenIndex) { }

  /**
   * Завершённый контекстный возвращаемый тип метода, свободный от циклов и неполных входов.
   *
   * @param types выведенный тип с учётом документирующего комментария.
   * @param consulted методы, участвовавшие в расчёте (для проверки отсутствия циклов).
   * @param dependencies документы, чьи данные участвовали в расчёте.
   * @param flowBodiesRead ключи тел, чьи окружения проверялись при вычислении.
   * @param maxVerifiedStartDepth максимальная начальная глубина, на которой расчёт не упёрся в предел.
   * @param contextSensitive зависит ли вычисление тела метода от режима компиляции.
   * @param hadCellReads фиксировалось ли чтение ячеек/внешних возвратов при расчёте.
   */
  public record SettledContextualReturn(
    TypeSet types,
    Set<MethodSymbol> consulted,
    Set<URI> dependencies,
    Set<FlowBodyKey> flowBodiesRead,
    int maxVerifiedStartDepth,
    boolean contextSensitive,
    boolean hadCellReads
  ) {
    /**
     * Обновить максимальную подтверждённую глубину входа без пересчёта остальных полей.
     *
     * @param depth подтверждённая глубина входа.
     * @return исходный или обновлённый снимок.
     */
    public SettledContextualReturn withVerifiedDepth(int depth) {
      return depth <= maxVerifiedStartDepth
        ? this
        : new SettledContextualReturn(types, consulted, dependencies, flowBodiesRead,
          depth, contextSensitive, hadCellReads);
    }
  }

  /** Снимок бакета до расчёта контекстного возвращаемого типа метода. */
  public static final class ContextualMethodQuery {
    private final URI uri;
    private final ContextualMethodKey key;
    private final Map<ContextualMethodKey, SettledContextualReturn> bucket;
    private final long revision;

    private ContextualMethodQuery(
      URI uri,
      ContextualMethodKey key,
      Map<ContextualMethodKey, SettledContextualReturn> bucket,
      long revision
    ) {
      this.uri = uri;
      this.key = key;
      this.bucket = bucket;
      this.revision = revision;
    }

    /**
     * Уже завершённый контекстный результат для этого метода и режима.
     *
     * @return снимок результата либо {@code null} при промахе.
     */
    public @Nullable SettledContextualReturn cached() {
      return bucket.get(key);
    }
  }

  /** Снимок бакета до расчёта нейтрального корневого выражения. */
  public static final class NeutralQuery {
    private final URI uri;
    private final ParseTree node;
    private final Map<ParseTree, TypeSet> bucket;
    private final long revision;

    private NeutralQuery(URI uri, ParseTree node, Map<ParseTree, TypeSet> bucket, long revision) {
      this.uri = uri;
      this.node = node;
      this.bucket = bucket;
      this.revision = revision;
    }

    /**
     * Уже завершённый нейтральный результат для этого AST-узла.
     *
     * @return выведенный тип либо {@code null} при промахе.
     */
    public @Nullable TypeSet cached() {
      return bucket.get(node);
    }
  }

  /**
   * Начать запрос контекстного возвращаемого типа метода с привязкой к текущему бакету и ревизии.
   *
   * @param uri URI документа-владельца метода.
   * @param method метод.
   * @param context режим компиляции.
   * @return дескриптор запроса.
   */
  public ContextualMethodQuery contextualMethodQuery(URI uri, MethodSymbol method, ExecutionContext context) {
    var revision = contextualRevision;
    var bucket = contextualMethodsByUri.computeIfAbsent(uri, ignored -> new ConcurrentHashMap<>());
    return new ContextualMethodQuery(uri, new ContextualMethodKey(method, context), bucket, revision);
  }

  /**
   * Опубликовать завершённый контекстный возвращаемый тип метода, если входы и бакет не менялись.
   *
   * @param query дескриптор, полученный до расчёта.
   * @param value завершённый снимок результата.
   */
  public synchronized void put(ContextualMethodQuery query, SettledContextualReturn value) {
    if (query.revision != contextualRevision || contextualMethodsByUri.get(query.uri) != query.bucket) {
      return;
    }
    rememberDependencies(query.uri, value.dependencies());
    query.bucket.merge(query.key, value,
      (existing, incoming) -> existing.withVerifiedDepth(incoming.maxVerifiedStartDepth()));
  }

  /**
   * Начать запрос нейтрального типа выражения с привязкой к текущему бакету и ревизии.
   *
   * @param uri URI документа.
   * @param node AST-узел выражения.
   * @return дескриптор запроса.
   */
  public NeutralQuery neutralQuery(URI uri, ParseTree node) {
    var revision = contextualRevision;
    var bucket = typesByUri.computeIfAbsent(uri, ignored -> new ConcurrentHashMap<>());
    return new NeutralQuery(uri, node, bucket, revision);
  }

  /**
   * Опубликовать нейтральный тип выражения, если бакет документа и ревизия входов не менялись.
   *
   * @param query дескриптор, полученный до расчёта.
   * @param types выведенный тип.
   * @param dependencies документы, участвовавшие в расчёте.
   */
  public synchronized void put(NeutralQuery query, TypeSet types, Set<URI> dependencies) {
    if (query.revision != contextualRevision || typesByUri.get(query.uri) != query.bucket) {
      return;
    }
    query.bucket.put(query.node, types);
    rememberDependencies(query.uri, dependencies);
  }

  /** Снимок бакета до корневого расчёта; сброс не позволяет опубликовать старый результат. */
  public static final class ContextualQuery {
    private final URI uri;
    private final ContextualKey key;
    private final Map<ContextualKey, TypeSet> bucket;
    private final long revision;

    private ContextualQuery(URI uri, ContextualKey key, Map<ContextualKey, TypeSet> bucket, long revision) {
      this.uri = uri;
      this.key = key;
      this.bucket = bucket;
      this.revision = revision;
    }

    /** Уже завершённый результат для этого AST-узла и того же режима. */
    public @Nullable TypeSet cached() {
      return bucket.get(key);
    }
  }

  /** Начать отдельный корневой запрос; результаты разных режимов не объединяются. */
  public ContextualQuery contextualQuery(URI uri, ParseTree node, @Nullable ExecutionContext context) {
    var revision = contextualRevision;
    var bucket = contextualTypesByUri.computeIfAbsent(uri, ignored -> new ConcurrentHashMap<>());
    return new ContextualQuery(uri, new ContextualKey(node, context), bucket, revision);
  }

  /** Публикация полного корневого результата с проверкой, что его входы ещё не сброшены. */
  public synchronized void put(ContextualQuery query, TypeSet types, Set<URI> dependencies) {
    if (query.revision != contextualRevision || contextualTypesByUri.get(query.uri) != query.bucket) {
      return;
    }
    rememberDependencies(query.uri, dependencies);
    query.bucket.put(query.key, types);
  }

  /**
   * Запомнить объединённый внешний ответ, если все отдельные режимы уже опубликованы.
   * Зависимости частей зарегистрированы на том же URI; их сброс удаляет и объединение.
   * Само объединение строится вызывающим кодом вне замка: тип может быть ленивым.
   *
   * @param root нейтральный запрос, начатый до определения его возможных режимов.
   * @param parts запросы для одного узла и документа.
   * @param values использованные полные результаты частей.
   * @param union их объединение.
   * @return удалось ли опубликовать ответ без изменения входов.
   */
  public synchronized boolean putNeutralFromContexts(ContextualQuery root, List<ContextualQuery> parts,
                                                      List<TypeSet> values, TypeSet union) {
    if (parts.isEmpty() || parts.size() != values.size() || root.key.context != null
      || root.revision != contextualRevision || contextualTypesByUri.get(root.uri) != root.bucket) {
      return false;
    }
    for (var i = 0; i < parts.size(); i++) {
      var query = parts.get(i);
      if (!sameRoot(root, query) || !publishedValue(query, values.get(i))) {
        return false;
      }
    }
    root.bucket.put(root.key, union);
    typesByUri.computeIfAbsent(root.uri, ignored -> new ConcurrentHashMap<>()).put(root.key.node, union);
    return true;
  }

  private static boolean sameRoot(ContextualQuery root, ContextualQuery query) {
    if (query.key.context == null || query.revision != root.revision || query.bucket != root.bucket) {
      return false;
    }
    return query.uri.equals(root.uri) && query.key.node == root.key.node;
  }

  private static boolean publishedValue(ContextualQuery query, TypeSet value) {
    return query.cached() != null && query.cached() == value;
  }

  /**
   * Кэшированный тип узла-выражения либо {@code null}, если ещё не вычислялся.
   *
   * @param uri  URI документа, которому принадлежит узел.
   * @param node AST-узел выражения.
   * @return выведенный тип или {@code null} при промахе кэша.
   */
  @Nullable
  public TypeSet get(URI uri, ParseTree node) {
    var byNode = typesByUri.get(uri);
    return byNode == null ? null : byNode.get(node);
  }

  /**
   * Запомнить выведенный тип узла-выражения.
   *
   * @param uri          URI документа, которому принадлежит узел.
   * @param node         AST-узел выражения.
   * @param types        выведенный тип.
   * @param dependencies URI документов, чьё содержимое участвовало в расчёте: их правка
   *                     делает запись недействительной.
   */
  public synchronized void put(URI uri, ParseTree node, TypeSet types, Set<URI> dependencies) {
    typesByUri.computeIfAbsent(uri, k -> new ConcurrentHashMap<>()).put(node, types);
    rememberDependencies(uri, dependencies);
  }

  /**
   * Опубликовать результат, только если входные данные не менялись за время расчёта.
   *
   * @param uri URI документа.
   * @param node узел выражения.
   * @param types рассчитанные типы.
   * @param dependencies документы, участвовавшие в расчёте.
   * @param revision версия входных данных до начала расчёта.
   */
  public synchronized void put(URI uri, ParseTree node, TypeSet types, Set<URI> dependencies, long revision) {
    if (revision == contextualRevision) {
      put(uri, node, types, dependencies);
    }
  }

  /**
   * Сбрасывает бакет документа и бакеты всех, чьи типы на нём построены.
   *
   * @param uri URI документа.
   */
  @Override
  public synchronized void clear(URI uri) {
    contextualRevision++;
    clearRecursive(uri, Collections.newSetFromMap(new HashMap<>()));
  }

  /**
   * Освобождение вторичных данных — не правка: содержимое документа то же самое,
   * поэтому типы, построенные на нём в других документах, остаются в силе. Сбрасывается
   * только бакет самого документа — ключи в нём указывают на узлы выброшенного дерева
   * разбора.
   *
   * @param event событие освобождения вторичных данных документа.
   */
  @Override
  public synchronized void handleDataCleared(ServerContextDocumentClearedEvent event) {
    var uri = event.getDocumentContext().getUri();
    typesByUri.remove(uri);
    contextualTypesByUri.remove(uri);
    contextualMethodsByUri.remove(uri);
  }

  /**
   * Запомнить, на каких документах построены типы этого.
   *
   * @param uri          URI документа-потребителя.
   * @param dependencies URI документов, чьё содержимое участвовало в расчёте.
   */
  private void rememberDependencies(URI uri, Set<URI> dependencies) {
    for (var dependency : dependencies) {
      if (dependency.equals(uri)) {
        continue;
      }
      dependentsByDependency.computeIfAbsent(dependency, k -> ConcurrentHashMap.newKeySet()).add(uri);
      dependenciesByDependent.computeIfAbsent(uri, k -> ConcurrentHashMap.newKeySet()).add(dependency);
    }
  }

  /**
   * Сбрасывает бакет документа и обходит его зависимых.
   *
   * @param uri     URI документа.
   * @param visited уже пройденные документы — обрывает круговые зависимости модулей.
   */
  private void clearRecursive(URI uri, Set<URI> visited) {
    if (!visited.add(uri)) {
      return;
    }
    typesByUri.remove(uri);
    contextualTypesByUri.remove(uri);
    contextualMethodsByUri.remove(uri);
    var dependencies = dependenciesByDependent.remove(uri);
    if (dependencies != null) {
      for (var dependency : dependencies) {
        var dependents = dependentsByDependency.get(dependency);
        if (dependents != null) {
          dependents.remove(uri);
        }
      }
    }
    var dependents = dependentsByDependency.remove(uri);
    if (dependents != null) {
      for (var dependent : dependents) {
        clearRecursive(dependent, visited);
      }
    }
  }

  /**
   * Полный сброс после наполнения рабочей области: расчёт по телам методов идёт через
   * ссылки между документами, а до конца наполнения часть документов ещё не
   * зарегистрирована — типы, посчитанные в это время, неполны.
   *
   * @param event событие наполнения рабочей области.
   */
  @EventListener
  public void handleServerContextPopulated(ServerContextPopulatedEvent event) {
    clearAll();
  }

  /**
   * Полный сброс после регистрации конфигурационных типов: до неё член-доступы
   * на конфигурационных типах инферились в пусто (реестр ещё не заполнен), и эти
   * «пустые» результаты надо пересчитать.
   *
   * @param event событие регистрации конфигурационных типов.
   */
  @EventListener
  public void handleConfigurationTypesRegistered(ConfigurationTypesRegisteredEvent event) {
    clearAll();
  }

  /** Сбросить и типы, и связи между документами. */
  synchronized void clearAll() {
    contextualRevision++;
    typesByUri.clear();
    contextualTypesByUri.clear();
    contextualMethodsByUri.clear();
    dependentsByDependency.clear();
    dependenciesByDependent.clear();
  }

  /** Сбросить позиционные типы до обновления подсказок и диагностик по новой конфигурации. */
  @Order(Ordered.HIGHEST_PRECEDENCE)
  @EventListener
  public void handleConfigurationChanged(LanguageServerConfigurationChangedEvent event) {
    clearAll();
  }
}
