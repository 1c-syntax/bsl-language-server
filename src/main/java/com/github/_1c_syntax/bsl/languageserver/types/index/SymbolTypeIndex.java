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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextConfigurationBindingChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.ServerContextPopulatedEvent;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.ParameterDefinition;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SourceDefinedSymbol;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.OpenDataObjectInference;
import com.github._1c_syntax.bsl.languageserver.types.model.LazyTypeSet;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.types.registry.FormByNameResolver;
import com.github._1c_syntax.bsl.languageserver.types.registry.TemplateByNameResolver;
import com.github._1c_syntax.bsl.languageserver.types.registry.GlobalScopeProvider;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.utils.DescriptionTypes;
import com.github._1c_syntax.bsl.parser.description.CollectionTypeDescription;
import com.github._1c_syntax.bsl.parser.description.MethodDescription;
import com.github._1c_syntax.bsl.parser.description.ParameterDescription;
import com.github._1c_syntax.bsl.parser.description.TypeDescription;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Индекс декларативных типов символов.
 * <p>
 * Для {@link MethodSymbol} eagerly кэширует return-types из
 * {@code MethodDescription.returnedValue}. Для {@link ParameterDefinition} типы
 * читаются on-demand из {@code ParameterDescription.types()} —
 * это дёшево и не требует отдельного хранения.
 * <p>
 * Типы переменных в этом индексе не хранятся: они вычисляются
 * {@code ExpressionTypeInferencer}'ом по выражению инициализации.
 */
@Component
@WorkspaceScope
@RequiredArgsConstructor
public class SymbolTypeIndex {

  /** Минимальное число сегментов квалифицированной ссылки ({@code Модуль.Метод}). */
  private static final int MIN_QUALIFIED_SEGMENTS = 2;

  /** Коллекция строк — у дерева значений строки лежат в ней, а не в самом дереве. */
  private static final String ROWS = "Строки";

  /** Свойство таблицы формы с типом её строки. */
  private static final String CURRENT_DATA = "ТекущиеДанные";

  /** Наименьшая ссылка на метаданные: вид объекта, его имя и имя подчинённого. */
  private static final int MIN_METADATA_SEGMENTS = 3;

  /** Номер части ссылки на метаданные: вид объекта. */
  private static final int KIND_PART = 0;

  /** Номер части ссылки на метаданные: имя объекта. */
  private static final int NAME_PART = 1;

  /** Номер части ссылки на метаданные: имя подчинённого — табличной части либо реквизита. */
  private static final int CHILD_PART = 2;

  /** Номер части ссылки на метаданные: имя реквизита табличной части. */
  private static final int ATTRIBUTE_PART = 3;

  private static final String OBJECT = "Объект.";
  private static final String TABULAR_SECTION = "ТабличнаяЧасть.";
  private static final String TABULAR_SECTION_ROW = "ТабличнаяЧастьСтрока.";

  private final TypeRegistry typeRegistry;
  private final FormByNameResolver formByNameResolver;
  private final TemplateByNameResolver templateByNameResolver;
  private final GlobalScopeProvider globalScopeProvider;

  private final Map<MethodSymbol, TypeSet> declaredReturnTypes = new ConcurrentHashMap<>();
  private final Map<URI, List<MethodSymbol>> indexedByUri = new ConcurrentHashMap<>();

  /**
   * Документы, объявленные типы которых пересобраны идущей сейчас пересборкой после наполнения;
   * {@code null}, когда пересборки нет. У остальных запомненное значение ещё с наполнения.
   */
  private final AtomicReference<@Nullable Set<URI>> rebuiltAfterPopulation = new AtomicReference<>();

  /**
   * Типы возвращаемого значения, выведенные по телу метода. Пишет их
   * {@code MethodReturnTypeIndexer}; сюда они складываются, чтобы ответ на вопрос
   * «что возвращает метод» был один и тот же у всех потребителей.
   */
  private final Map<MethodSymbol, TypeSet> inferredReturnTypes = new ConcurrentHashMap<>();

  /**
   * Методы документа, у которых есть выведенное значение, — по ним запись стирается вместе
   * с документом. Набор, а не список: значение метода пересчитывается многократно (разбор,
   * доразрешение, разнос по потребителям), и список копил бы один и тот же метод при каждом
   * пересчёте.
   */
  private final Map<URI, Set<MethodSymbol>> inferredByUri = new ConcurrentHashMap<>();

  /**
   * Значение метода, соединённое из описания и вывода по телу, вместе с источниками, из
   * которых оно посчитано.
   * <p>
   * Соединение спрашивают на каждом разрешении вызова, а стоит оно копии карты полей — у
   * метода с сотней ключей это заметно даже при одном обращении. Поэтому запоминается;
   * годность проверяется сравнением источников по ссылке, поэтому отдельного сброса при
   * записи не нужно и гонки между записью и чтением тоже нет.
   */
  private final Map<MethodSymbol, CombinedReturnTypes> combinedReturnTypes = new ConcurrentHashMap<>();

  // Раньше MethodReturnTypeIndexer (@Order 300): он кладёт сюда выведенные по телу типы,
  // а здесь записи документа сначала стираются. Без явного порядка слушатель без
  // аннотации идёт последним и стёр бы только что записанное.
  @Order(200)
  @EventListener
  public void handleEvent(DocumentContextContentChangedEvent event) {
    if (!event.isContentChanged()) {
      // Тот же самый текст перечитан заново: записи по нему остаются верными. Символы из
      // построенного заново дерева равны прежним (имя, документ, позиция имени), поэтому
      // находятся по старым записям. Снести и собрать их заново означало бы оставить окно,
      // в котором чужой поток не находит типов уже посчитанного метода.
      return;
    }
    var documentContext = event.getSource();
    clear(documentContext.getUri());
    reindexDeclared(documentContext);
  }

  // Символы документа построены заново, а методы нового дерева не равны прежним, если сменился
  // их вид, — по старым записям их уже не найти. Порядок тот же, что у правки.
  @Order(200)
  @EventListener
  public void handleEvent(DocumentContextConfigurationBindingChangedEvent event) {
    var documentContext = event.getSource();
    clear(documentContext.getUri());
    reindexDeclared(documentContext);
  }

  /**
   * Пересобирает объявленные типы возвращаемых значений по всей рабочей области.
   * <p>
   * Имя типа в описании метода разрешается в момент разбора его документа, а до части
   * модулей области очередь тогда ещё не дошла: такое имя никуда не ведёт, и объявленный
   * тип выходит беднее написанного. Кому не повезло — решает порядок обхода файлов, то
   * есть без пересборки результат от него и зависит. Теперь область наполнена, и все имена
   * разрешаются одинаково.
   * <p>
   * Разбор документов для этого не нужен: объявленные типы читаются по дереву символов,
   * которое переживает освобождение вторичных данных.
   * <p>
   * Ссылка {@code см.} на функцию разворачивается через запомненное значение цели, а у
   * документа, до которого пересборка ещё не дошла, оно с наполнения — и могло посчитаться,
   * пока не был разобран модуль, на который ссылается уже сама цель. Взять такое значение —
   * снова поставить итог в зависимость от порядка, теперь от порядка обхода. Поэтому, пока
   * идёт пересборка, запомненным пользуются только у пересобранных документов, а цель в
   * остальных разворачивается из описания заново.
   * <p>
   * Пересборки идут по одной: отметка пересобранных у индекса одна, и пересборка, закончившая
   * раньше, сняла бы её посреди чужой — та дальше брала бы значения, оставшиеся с наполнения.
   *
   * @param event событие наполнения рабочей области.
   */
  // Раньше MethodReturnTypeIndexer: расчёт типов по телу читает объявленные типы вызванных
  // методов, поэтому пересобрать их надо до него.
  @Order(100)
  @EventListener
  public synchronized void handleServerContextPopulated(ServerContextPopulatedEvent event) {
    Set<URI> rebuilt = ConcurrentHashMap.newKeySet();
    rebuiltAfterPopulation.set(rebuilt);
    try {
      event.getSource().getDocuments().values().forEach((DocumentContext documentContext) -> {
        // Отметка до пересборки: она первым делом стирает прежние записи документа, и всё,
        // что потом окажется в запомненном у его методов, уже свежее.
        rebuilt.add(documentContext.getUri());
        reindexDeclared(documentContext);
      });
    } finally {
      rebuiltAfterPopulation.set(null);
    }
  }

  /**
   * Можно ли развернуть ссылку на функцию через её запомненное объявленное значение.
   *
   * @param function функция-цель ссылки.
   * @return {@code false}, если идёт пересборка после наполнения, а документ функции ещё не
   *     пересобран.
   */
  private boolean isDeclaredUpToDate(MethodSymbol function) {
    var rebuilt = rebuiltAfterPopulation.get();
    return rebuilt == null || rebuilt.contains(function.getOwner().getUri());
  }

  /**
   * Пересобирает объявленные типы возвращаемых значений методов документа, стирая прежние.
   * Выведенные по телу значения не трогает.
   * <p>
   * Работает по дереву символов, поэтому разбор документа для этого не нужен.
   *
   * @param documentContext документ.
   */
  public void reindexDeclared(DocumentContext documentContext) {
    var uri = documentContext.getUri();

    var previous = indexedByUri.remove(uri);
    if (previous != null) {
      previous.forEach(declaredReturnTypes::remove);
      previous.forEach(combinedReturnTypes::remove);
    }

    var collected = new ArrayList<MethodSymbol>();
    indexMethodsRecursive(documentContext.getSymbolTree().getModule(), collected);
    indexedByUri.put(uri, collected);
  }

  /**
   * @return объявленные типы возвращаемого значения метода либо пустой {@link TypeSet}.
   */
  public TypeSet getDeclaredReturnTypes(MethodSymbol method) {
    return declaredReturnTypes.getOrDefault(method, TypeSet.EMPTY);
  }

  /**
   * Соединить тип из документирующего комментария с переданным результатом вывода.
   * <p>
   * Применяет те же правила, что {@link #getReturnTypes(MethodSymbol)}: для совпавшего
   * типа сохраняется уточнение из комментария, а известные поля дополняются из вывода.
   * Общий индекс и его кеш объединений не изменяются, поэтому метод подходит для результата,
   * посчитанного только в одном контексте компиляции.
   *
   * @param method метод, чей документирующий комментарий нужно учесть.
   * @param inferred отдельный результат вывода по телу, в том числе пустой.
   * @return объединённый тип; пустой набор, если оба источника пусты.
   */
  public TypeSet getReturnTypes(MethodSymbol method, TypeSet inferred) {
    return combine(getDeclaredReturnTypes(method), inferred);
  }

  /**
   * Типы возвращаемого значения метода: объявленные в документирующем комментарии вместе
   * с рассчитанными по телу.
   * <p>
   * По общим типам верим описанию: у {@code Массив из Число} из комментария состав
   * элементов точнее, чем у того же {@code Массив}, собранного по телу.
   *
   * @param method метод.
   * @return типы возвращаемого значения; {@link TypeSet#EMPTY}, если ни один источник
   *     ничего не дал.
   */
  public TypeSet getReturnTypes(MethodSymbol method) {
    var inferred = inferredReturnTypes.get(method);
    var declared = getDeclaredReturnTypes(method);
    if (inferred == null || inferred.isEmpty()) {
      return declared;
    }
    // Запомненное годится, только если посчитано из тех же самых источников. Сравнение по
    // ссылке, а не по равенству: наборы неизменяемы, запись кладёт новый объект, и этого
    // достаточно. Так запись и чтение могут идти одновременно: запись, случившаяся между
    // взятием источников и укладыванием результата, обесценит его сама — следующее чтение
    // увидит другие источники и посчитает заново.
    var remembered = combinedReturnTypes.get(method);
    if (remembered != null && remembered.declared() == declared && remembered.inferred() == inferred) {
      return remembered.value();
    }
    var value = combine(declared, inferred);
    combinedReturnTypes.put(method, new CombinedReturnTypes(declared, inferred, value));
    return value;
  }

  /**
   * Соединяет объявленное описанием значение с выведенным по телу.
   * <p>
   * За описанием остаётся состав элементов: у {@code Массив из Число} из комментария он
   * точнее собранного по телу, — поэтому названный в описании тип вычитается из
   * выведенного. Но вычитание уносит ссылку со всеми её декорациями, включая поля, а их
   * описание перечисляет редко: у функции с описанием «Структура» состав ключей, собранный
   * из {@code Вставить}, пропадал целиком. Поля возвращаются — и жадные, и ленивые.
   *
   * @param declared объявленное в описании метода.
   * @param inferred выведенное по телу.
   * @return значение метода.
   */
  private static TypeSet combine(TypeSet declared, TypeSet inferred) {
    var extra = inferred;
    for (var ref : declared.refs()) {
      extra = extra.without(ref);
    }
    var result = declared.union(extra);
    for (var ref : declared.refs()) {
      // Карта берётся сырой. getLocalFields склеил бы её с ленивыми полями, а склейка их
      // форсирует: у рекурсивных и `см.`-типов источник ведёт обратно сюда же, и разворот
      // пошёл бы вглубь на ровном месте.
      var eager = inferred.localFields().get(ref);
      if (eager != null && !eager.isEmpty()) {
        result = result.withFields(ref, eager);
      }
    }
    return result;
  }

  /**
   * Запомнить типы возвращаемого значения, выведенные по телу метода.
   *
   * @param method метод.
   * @param types  выведенные типы; пустой набор стирает прежнюю запись.
   */
  public void putReturnTypes(MethodSymbol method, TypeSet types) {
    // Обе карты меняются под одним замком — по ключу документа. Иначе расчёт по запросу,
    // идущий вне событий жизненного цикла, мог бы вклиниться в сброс между снятием набора
    // и обходом, и значение осталось бы в карте типов без ссылки из карты по документам —
    // то есть недостижимым для следующего сброса.
    // Запомненное соединение здесь не снимается: его годность проверяется сравнением
    // источников по ссылке, и запись обесценит его сама. Снятие тут ничего бы не
    // гарантировало — читатель, взявший источники до него, всё равно уложил бы результат
    // после.
    inferredByUri.compute(method.getOwner().getUri(), (uri, methods) -> {
      if (types.isEmpty()) {
        inferredReturnTypes.remove(method);
        if (methods == null) {
          return null;
        }
        methods.remove(method);
        return methods.isEmpty() ? null : methods;
      }
      inferredReturnTypes.put(method, types);
      var target = methods == null ? ConcurrentHashMap.<MethodSymbol>newKeySet() : methods;
      target.add(method);
      return target;
    });
  }

  /**
   * Типы параметра, объявленные в описании метода. Вычисляется on-demand —
   * декларации параметров уже распарсены парсером. {@code См.}-ссылки (в т.ч.
   * вложенные — элементы коллекций и поля структур) разворачиваются через
   * {@code owner}.
   *
   * @param parameter параметр.
   * @param owner     документ-владелец метода — для разворота {@code См.}-ссылок.
   * @return набор типов параметра; {@link TypeSet#EMPTY}, если тип не объявлен.
   */
  public TypeSet getDeclaredParameterTypes(ParameterDefinition parameter, DocumentContext owner) {
    return parameter.getDescription()
      .map(descr -> resolveTypes(descr.types(),
        new ResolutionContext(owner, owner.getFileType(), new HashSet<>())))
      .orElse(TypeSet.EMPTY);
  }

  /**
   * Ведёт ли какая-нибудь ссылка {@code См.} в описании возвращаемого значения метода в модуль,
   * до разбора которого очередь ещё не дошла. Смотрятся и вложенные ссылки (элементы
   * коллекций, поля), и описания функций своего модуля, на которые ссылка ведёт.
   * <p>
   * Объявленные типы возвращаемого значения разворачиваются при разборе документа метода и
   * пересобираются, когда рабочая область наполнена. До этого ссылка в неразобранный модуль
   * не разрешается ни во что, и значение метода неполно, хотя ничем не отличается от честного.
   *
   * @param method метод.
   * @return {@code true}, если описание возвращаемого значения ссылается на ещё не
   *     разобранный модуль.
   */
  public boolean returnAwaitsUnparsedModule(MethodSymbol method) {
    return returnAwaitsUnparsedModule(method, new HashSet<>());
  }

  private boolean returnAwaitsUnparsedModule(MethodSymbol method, Set<MethodSymbol> visited) {
    if (!visited.add(method)) {
      return false;
    }
    var owner = method.getOwner();
    return method.getDescription()
      .map(description -> anyAwaitsUnparsedModule(description.getReturnedValue(), owner, visited))
      .orElse(false);
  }

  /**
   * Ведёт ли какая-нибудь ссылка {@code См.} в описании параметра в модуль, до разбора
   * которого очередь ещё не дошла. Смотрятся и вложенные ссылки, и описания функций своего
   * модуля, на которые ссылка ведёт.
   * <p>
   * Тип модуля объявлен заранее, а члены приносит разбор его документа. Пока рабочая
   * область наполняется, ссылка в такой модуль не разрешается ни во что, и ответ
   * {@link #getDeclaredParameterTypes} неполон, хотя ничем не отличается от честного.
   *
   * @param parameter параметр.
   * @param owner     документ-владелец метода — для поиска функций своего модуля.
   * @return {@code true}, если описание ссылается на ещё не разобранный модуль.
   */
  public boolean awaitsUnparsedModule(ParameterDefinition parameter, DocumentContext owner) {
    return parameter.getDescription()
      .map(description -> anyAwaitsUnparsedModule(description.types(), owner, new HashSet<>()))
      .orElse(false);
  }

  /**
   * Ведёт ли ссылка вида {@code Модуль.Метод} либо {@code Модуль.Метод.Параметр} в модуль,
   * до разбора которого очередь ещё не дошла: голова ссылки — тип модуля без документа, и
   * следующего за ней члена у него нет.
   *
   * @param link     текст ссылки.
   * @param fileType язык, на котором резолвятся имена.
   * @return {@code true}, если ссылка ведёт в ещё не разобранный модуль.
   */
  public boolean awaitsUnparsedModule(@Nullable String link, FileType fileType) {
    if (link == null || !link.contains(".")) {
      return false;
    }
    var parts = link.split("\\.");
    for (int prefixLen = parts.length - 1; prefixLen >= 1; prefixLen--) {
      var head = typeRegistry.resolve(String.join(".", List.of(parts).subList(0, prefixLen)), fileType)
        .orElse(null);
      if (head != null) {
        return isUnparsedModule(head, fileType) && findMember(head, parts[prefixLen], fileType) == null;
      }
    }
    return false;
  }

  /**
   * Тип конфигурации, документ которого ещё не разобран. Разбор связывает тип модуля с его
   * документом ({@link GlobalScopeProvider#uriByModuleTypeRef}) и приносит члены из самого
   * модуля. Пустой модуль разобран и без членов, а платформенные члены (у общего модуля это
   * {@code ЭтотОбъект}) о разборе ничего не говорят — поэтому нужны оба признака сразу.
   */
  private boolean isUnparsedModule(TypeRef ref, FileType fileType) {
    return ref.kind() == TypeKind.CONFIGURATION
      && globalScopeProvider.uriByModuleTypeRef(ref).isEmpty()
      && typeRegistry.getMembers(ref, fileType).stream().allMatch(MemberDescriptor::standardLibrary);
  }

  /**
   * Ведёт ли в ещё не разобранный модуль хоть одна ссылка среди описаний типов — на верхнем
   * уровне, в элементах коллекций, в полях и в описаниях функций своего модуля.
   */
  private boolean anyAwaitsUnparsedModule(@Nullable List<? extends TypeDescription> types, DocumentContext owner,
                                          Set<MethodSymbol> visited) {
    return DescriptionTypes.linksOf(types).anyMatch(link -> linkAwaitsUnparsedModule(link, owner, visited));
  }

  /** Может ли значение по ссылке зависеть от исходников вне документа со ссылкой. */
  public boolean linkMayReadAnotherDocument(String link, DocumentContext owner) {
    return linkMayReadAnotherDocument(link, owner, null);
  }

  /** Может ли значение из документации параметра зависеть от другого документа. */
  public boolean parameterMayReadAnotherDocument(ParameterDefinition parameter, DocumentContext owner) {
    return parameter.getDescription()
      .map(description -> DescriptionTypes.linksOf(description.types())
        .anyMatch(link -> linkMayReadAnotherDocument(link, owner)))
      .orElse(false);
  }

  /** Может ли объявленный тип возврата зависеть от другого документа. */
  public boolean returnMayReadAnotherDocument(MethodSymbol method) {
    return returnMayReadAnotherDocument(method, null);
  }

  private boolean returnMayReadAnotherDocument(MethodSymbol method, @Nullable Set<MethodSymbol> visited) {
    var returnedValue = method.getDescription().map(MethodDescription::getReturnedValue).orElse(List.of());
    if (returnedValue.isEmpty()) {
      return false;
    }
    Set<MethodSymbol> seen = visited == null ? new HashSet<>() : visited;
    return seen.add(method)
      && DescriptionTypes.linksOf(returnedValue).anyMatch(link -> linkMayReadAnotherDocument(link, method.getOwner(), seen));
  }

  private boolean linkMayReadAnotherDocument(String link, DocumentContext owner, @Nullable Set<MethodSymbol> visited) {
    if (link.contains(".")) {
      // Квалифицированная цепочка может читать типы других модулей и форм на любом шаге.
      return true;
    }
    var local = findLocalFunction(owner, link);
    return local != null && returnMayReadAnotherDocument(local, visited);
  }

  /**
   * Ведёт ли ссылка {@code См.} в модуль, до разбора которого очередь ещё не дошла, — сама
   * либо через описание функции, на которую указывает.
   * <p>
   * Пока рабочая область наполняется, такая ссылка не разрешается ни во что, и
   * {@link #resolveSeeReference} отвечает пустотой, ничем не отличимой от честной.
   *
   * @param link  текст ссылки; ссылка без точки ведёт на функцию своего модуля.
   * @param owner документ, в котором стоит ссылка.
   * @return {@code true}, если ссылка ведёт в ещё не разобранный модуль.
   */
  public boolean linkAwaitsUnparsedModule(@Nullable String link, DocumentContext owner) {
    return linkAwaitsUnparsedModule(link, owner, new HashSet<>());
  }

  /**
   * Ссылка с точкой ведёт в другой модуль; без точки — на функцию своего модуля. В обоих
   * случаях смотрится и описание функции, на которую она ведёт: {@link #resolveSeeReference}
   * разворачивает его целиком, с полями и элементами, и ссылка оттуда в неразобранный модуль
   * обедняет итог так же, как ссылка верхнего уровня — даже когда модуль самой цели разобран.
   */
  private boolean linkAwaitsUnparsedModule(@Nullable String link, DocumentContext owner, Set<MethodSymbol> visited) {
    if (link == null || link.isBlank()) {
      return false;
    }
    if (link.contains(".")) {
      return awaitsUnparsedModule(link, owner.getFileType())
        || referencedFunctionAwaitsUnparsedModule(link, owner.getFileType(), visited);
    }
    var localFunction = findLocalFunction(owner, link);
    return localFunction != null && returnAwaitsUnparsedModule(localFunction, visited);
  }

  /**
   * Ведёт ли в ещё не разобранный модуль описание функции, на которую указывает ссылка
   * {@code Модуль.Метод}.
   *
   * @param link     текст ссылки.
   * @param fileType язык, на котором резолвятся имена.
   * @param visited  уже посещённые функции — защита от закольцованных ссылок.
   * @return {@code true}, если описание цели ссылается на ещё не разобранный модуль.
   */
  private boolean referencedFunctionAwaitsUnparsedModule(String link, FileType fileType, Set<MethodSymbol> visited) {
    return resolveReferenceSymbol(link, fileType)
      .filter(MethodSymbol.class::isInstance)
      .map(MethodSymbol.class::cast)
      .map(function -> returnAwaitsUnparsedModule(function, visited))
      .orElse(false);
  }

  /**
   * Развернуть hyperlink-ссылку {@code Модуль.Метод} / {@code Модуль.Метод.Параметр}
   * в тип. Проход по цепочке членов ({@link #resolveChain}) от самого длинного
   * префикса к короткому; берётся тип возврата последнего члена (или типы
   * параметра для записи {@code …Метод.Параметр}).
   *
   * <p>
   * Если член объявлен в модуле конфигурации, тип берётся из его описания целиком — вместе
   * с колонками таблицы, полями структуры и элементами коллекций. Дескриптор члена в реестре
   * несёт только имена типов, и через него описанное терялось бы.
   *
   * @return {@link TypeSet} по ссылке или {@link TypeSet#EMPTY}.
   */
  public TypeSet resolveHyperlink(String link, FileType fileType) {
    return resolveHyperlink(link, fileType, new HashSet<>());
  }

  private TypeSet resolveHyperlink(@Nullable String link, FileType fileType, Set<MethodSymbol> visited) {
    if (link == null || link.isBlank()) {
      return TypeSet.EMPTY;
    }
    var parts = link.split("\\.");
    for (int prefixLen = parts.length - 1; prefixLen >= 1; prefixLen--) {
      var chain = resolveChain(parts, prefixLen, fileType, visited);
      if (chain == null) {
        continue;
      }
      var member = chain.member();
      if (member == null) {
        return chain.parameterTypes();
      }
      var described = describedReturnTypes(member, visited);
      if (!described.isEmpty()) {
        return described;
      }
      var returnType = member.returnType();
      if (returnType.kind() != TypeKind.UNKNOWN) {
        return TypeSet.of(returnType);
      }
    }
    return TypeSet.EMPTY;
  }

  /**
   * Типы возвращаемого значения из описания функции, стоящей за членом.
   *
   * @param member  член из реестра.
   * @param visited уже посещённые функции — защита от закольцованных ссылок.
   * @return типы из описания; {@link TypeSet#EMPTY}, если за членом нет функции из исходников.
   */
  private TypeSet describedReturnTypes(MemberDescriptor member, Set<MethodSymbol> visited) {
    if (!(member.getSourceSymbol().orElse(null) instanceof MethodSymbol function) || !function.isFunction()) {
      return TypeSet.EMPTY;
    }
    var owner = function.getOwner();
    return resolveLocalFunctionTypes(function, owner, owner.getFileType(), visited);
  }

  /**
   * Типы параметра из описания метода, стоящего за членом.
   *
   * @param member        член из реестра.
   * @param parameterName имя параметра.
   * @param visited       уже посещённые методы — защита от закольцованных ссылок.
   * @return типы из описания; {@link TypeSet#EMPTY}, если за членом нет метода из исходников
   *     либо у него нет такого параметра.
   */
  private TypeSet describedParameterTypes(MemberDescriptor member, String parameterName, Set<MethodSymbol> visited) {
    if (!(member.getSourceSymbol().orElse(null) instanceof MethodSymbol method) || !visited.add(method)) {
      return TypeSet.EMPTY;
    }
    try {
      var owner = method.getOwner();
      return method.getParameters().stream()
        .filter(parameter -> parameter.getName().equalsIgnoreCase(parameterName))
        .findFirst()
        .flatMap(ParameterDefinition::getDescription)
        .map(description -> resolveTypes(description.types(),
          new ResolutionContext(owner, owner.getFileType(), visited)))
        .orElse(TypeSet.EMPTY);
    } finally {
      visited.remove(method);
    }
  }

  /**
   * Разрешить квалифицированную {@code см.}-ссылку ({@code Модуль.Метод},
   * {@code Справочники.X.Метод} и т.п.) в символ-определение цели.
   * <p>
   * Это тот же проход по цепочке членов, что и в {@link #resolveHyperlink}
   * ({@link #resolveChain}), но у найденного члена берётся не тип, а
   * символ-источник ({@link MemberDescriptor#getSourceSymbol()}) — единообразно
   * для общих модулей, модулей менеджеров и прочих типов.
   *
   * @return символ-определение цели ссылки, либо {@link Optional#empty()}, если
   *         ссылка не разрешается или у члена нет source-defined источника.
   */
  public Optional<SourceDefinedSymbol> resolveReferenceSymbol(String link, FileType fileType) {
    if (link.isBlank()) {
      return Optional.empty();
    }
    var parts = link.split("\\.");
    if (parts.length < MIN_QUALIFIED_SEGMENTS) {
      return Optional.empty();
    }
    for (int prefixLen = parts.length - 1; prefixLen >= 1; prefixLen--) {
      var chain = resolveChain(parts, prefixLen, fileType, new HashSet<>());
      if (chain != null && chain.member() != null
        && chain.member().getSourceSymbol().orElse(null) instanceof SourceDefinedSymbol target) {
        return Optional.of(target);
      }
    }
    return Optional.empty();
  }

  /**
   * Результат прохода по цепочке членов ссылки: разрешённый последний
   * {@code member}, либо (для записи {@code Модуль.Метод.Параметр}) типы параметра
   * при {@code member == null}.
   */
  private record MemberChain(@Nullable MemberDescriptor member, TypeSet parameterTypes) {
  }

  /**
   * Резолвит голову длиной {@code prefixLen} через {@link TypeRegistry} и проходит
   * по оставшимся сегментам как по членам. Тип возврата члена используется лишь
   * чтобы спуститься к следующему сегменту; тип/символ последнего сегмента
   * извлекает вызывающий.
   *
   * @return цепочка членов, либо {@code null}, если голова или какой-то сегмент
   *         не резолвятся (вызывающий пробует более короткий префикс).
   */
  @Nullable
  private MemberChain resolveChain(String[] parts, int prefixLen, FileType fileType, Set<MethodSymbol> visited) {
    var head = String.join(".", List.of(parts).subList(0, prefixLen));
    var current = typeRegistry.resolve(head, fileType).orElse(null);
    if (current == null) {
      return null;
    }
    var lastIndex = parts.length - 1;
    MemberDescriptor lastMethod = null;
    for (int i = prefixLen; i < parts.length; i++) {
      var member = findMember(current, parts[i], fileType);
      if (member == null) {
        // Модуль.Метод.Параметр: последний сегмент — имя параметра пред. метода.
        return parameterTail(lastMethod, parts, i, visited);
      }
      if (i == lastIndex) {
        return new MemberChain(member, TypeSet.EMPTY);
      }
      var next = member.returnType();
      lastMethod = member.kind() == MemberKind.METHOD ? member : null;
      if (next.kind() == TypeKind.UNKNOWN) {
        // Спускаться в неизвестный тип возврата некуда (у процедур и
        // недокументированных функций он всегда UNKNOWN), но следующий и
        // последний сегмент ещё может быть именем параметра этого метода.
        return parameterTail(lastMethod, parts, i + 1, visited);
      }
      current = next;
    }
    return null;
  }

  /**
   * Цепочка для хвоста ссылки, если сегмент {@code index} — последний: он тогда может быть
   * именем параметра метода {@code method}. Иначе ссылка не разрешается — {@code null}.
   */
  @Nullable
  private MemberChain parameterTail(@Nullable MemberDescriptor method, String[] parts, int index,
                                    Set<MethodSymbol> visited) {
    return index == parts.length - 1 ? parameterChain(method, parts[index], visited) : null;
  }

  /**
   * Цепочка для записи {@code …Метод.Параметр}: типы параметра {@code parameterName}
   * метода {@code method} — из описания метода в исходниках, а если его нет, из дескриптора.
   * {@code null}, если метод не задан (предыдущий сегмент — не метод) или у него нет такого
   * параметра.
   */
  @Nullable
  private MemberChain parameterChain(@Nullable MemberDescriptor method, String parameterName,
                                     Set<MethodSymbol> visited) {
    if (method == null) {
      return null;
    }
    var described = describedParameterTypes(method, parameterName, visited);
    var parameterTypes = described.isEmpty() ? parameterFromMember(method, parameterName) : described;
    return parameterTypes != null && !parameterTypes.isEmpty()
      ? new MemberChain(null, parameterTypes)
      : null;
  }

  @Nullable
  private MemberDescriptor findMember(TypeRef typeRef, String name, FileType fileType) {
    for (var member : typeRegistry.getMembers(typeRef, fileType)) {
      if (member.matches(name)) {
        return member;
      }
    }
    return null;
  }

  /**
   * Достать типы параметра по имени из сигнатур member-метода.
   * Возвращает {@code null}, если такого параметра нет.
   */
  @Nullable
  private static TypeSet parameterFromMember(MemberDescriptor member, String parameterName) {
    for (var signature : member.signatures()) {
      for (var parameter : signature.parameters()) {
        if (parameter.matches(parameterName)) {
          return parameter.types();
        }
      }
    }
    return null;
  }

  /**
   * Очистить записи, относящиеся к данному URI.
   */
  public void clear(URI uri) {
    // Снятие набора и удаление значений — под тем же замком по ключу документа, что и запись
    // (см. putReturnTypes): иначе параллельная запись осталась бы в карте типов навсегда.
    inferredByUri.compute(uri, (key, methods) -> {
      if (methods != null) {
        methods.forEach(inferredReturnTypes::remove);
        methods.forEach(combinedReturnTypes::remove);
      }
      return null;
    });
    var methods = indexedByUri.remove(uri);
    if (methods == null) {
      return;
    }
    for (var m : methods) {
      declaredReturnTypes.remove(m);
      combinedReturnTypes.remove(m);
    }
  }

  /** Сбросить результаты расчёта по телам при смене режимов, сохранив типы из описаний. */
  public void clearInferredReturnTypes() {
    inferredByUri.keySet().forEach(uri -> inferredByUri.computeIfPresent(uri, (key, methods) -> {
      methods.forEach(inferredReturnTypes::remove);
      return null;
    }));
    combinedReturnTypes.clear();
  }

  private void indexMethodsRecursive(SourceDefinedSymbol parent, List<MethodSymbol> collected) {
    if (parent instanceof MethodSymbol method) {
      method.getDescription().ifPresent(descr -> {
        var returnedValue = descr.getReturnedValue();
        var owner = method.getOwner();
        // visited содержит уже посещённые при развороте См.-цепочек локальные
        // функции (защита от закольцованных ссылок); сам индексируемый метод —
        // тоже в наборе, чтобы оборвать самоссылку.
        var visited = new HashSet<MethodSymbol>();
        visited.add(method);
        var context = new ResolutionContext(owner, owner.getFileType(), visited);
        // Прямые типы и См.-ссылки (// Возвращаемое значение: см. Метод, включая
        // вложенные — элементы коллекций и поля структур) разворачиваются единым
        // проходом: см.-ссылка резолвится через resolveSeeReference при наличии owner.
        var returnTypes = resolveTypes(returnedValue, context);
        if (!returnTypes.isEmpty()) {
          declaredReturnTypes.put(method, returnTypes);
          collected.add(method);
        }
      });
    }
    for (var child : parent.getChildren()) {
      indexMethodsRecursive(child, collected);
    }
  }

  /**
   * Развернуть {@code См.}-ссылку (из описания возвращаемого значения, параметра
   * или висячего комментария переменной) в {@link TypeSet}.
   * <ul>
   *   <li>квалифицированная ссылка {@code Модуль.Метод} / {@code Тип.Член} —
   *       через {@link #resolveHyperlink(String, FileType)};</li>
   *   <li>путь в нотации конфигуратора ({@code Справочник.Товары.ЕдиницыИзмерения}
   *       и его продолжение по членам) — через {@link #resolveMetadataPath};</li>
   *   <li>полное имя формы ({@code Справочник.Товары.Форма.ФормаЭлемента}) — через
   *       {@link FormByNameResolver};</li>
   *   <li>полное имя макета ({@code Справочник.Товары.Макет.ПечатнаяФорма}) — тип его
   *       значения через {@link TemplateByNameResolver};</li>
   *   <li>неквалифицированная ссылка на функцию того же модуля — её возвращаемый
   *       тип: сначала из уже проиндексированных типов
   *       ({@link #getDeclaredReturnTypes(MethodSymbol)}, поэтому разворачиваются
   *       и цепочки {@code см.}), а на этапе самой индексации (когда цель ещё не
   *       проиндексирована) — напрямую из описания (с полями структуры/ТЗ
   *       и элементами коллекций из JsDoc);</li>
   *   <li>иначе ссылка трактуется как имя типа и резолвится через
   *       {@link TypeRegistry}.</li>
   * </ul>
   * <p>
   * Единая точка разворачивания {@code См.}-ссылок: используется и индексацией
   * возвращаемых значений, и выводом типов параметров
   * ({@code ExpressionTypeInferencer}), и резолвером висячих комментариев
   * переменных ({@code CommentTypeResolver}).
   *
   * @param link     имя/ссылка из {@code См.}-ссылки (без текста описания).
   * @param owner    документ-владелец — для поиска локальной функции.
   * @param fileType язык владельца — для резолва имён.
   * @return {@link TypeSet} (возможно с {@code localFields}); {@link TypeSet#EMPTY},
   *         если ссылка не разворачивается.
   */
  public TypeSet resolveSeeReference(String link, DocumentContext owner, FileType fileType) {
    return resolveSeeReference(link, owner, fileType, new HashSet<>());
  }

  /**
   * Вариант {@link #resolveSeeReference(String, DocumentContext, FileType)} с
   * набором уже посещённых локальных функций — для защиты от закольцованных
   * {@code см.}-ссылок при рекурсивном разворачивании вложенных типов
   * (элементов коллекций и полей структур).
   */
  private TypeSet resolveSeeReference(
    String link,
    DocumentContext owner,
    FileType fileType,
    Set<MethodSymbol> visited
  ) {
    // Парсер не отдаёт null: Hyperlink.link()/TypeDescription.name() в крайнем
    // случае возвращают пустую строку, поэтому достаточно проверки на пустоту.
    if (link.isBlank()) {
      return TypeSet.EMPTY;
    }
    if (link.contains(".")) {
      var qualifiedTypes = resolveQualifiedLink(link, owner, fileType, visited);
      if (!qualifiedTypes.isEmpty()) {
        return qualifiedTypes;
      }
      // Не разрешилось как ссылка на член (Модуль.Метод / Тип.Член), путь метаданных
      // или имя формы — пробуем трактовать как полное имя типа (например,
      // квалифицированный платформенный тип) через TypeRegistry ниже.
    }
    var localFunction = findLocalFunction(owner, link);
    if (localFunction != null) {
      return resolveLocalFunctionTypes(localFunction, owner, fileType, visited);
    }
    return typeRegistry.resolve(link, fileType).map(TypeSet::of).orElse(TypeSet.EMPTY);
  }

  /**
   * Тип по ссылке с точкой: сначала как цепочка членов ({@code Модуль.Метод},
   * {@code Тип.Член}), затем как путь в нотации конфигуратора, затем как имя формы
   * с путём внутрь неё, затем как имя макета.
   * <p>
   * Виды перебираются по очереди: какой из них перед нами, из самой строки не видно —
   * все они записываются одинаково, через точку.
   *
   * @param link     ссылка целиком.
   * @param owner    документ-владелец — нужен резолверам форм и макетов.
   * @param fileType язык, на котором резолвятся имена.
   * @param visited  уже посещённые методы — защита от закольцованных ссылок.
   * @return тип по ссылке; {@link TypeSet#EMPTY}, если ни один вид не подошёл.
   */
  private TypeSet resolveQualifiedLink(String link, DocumentContext owner, FileType fileType,
                                       Set<MethodSymbol> visited) {
    var hyperlinkTypes = resolveHyperlink(link, fileType, visited);
    if (!hyperlinkTypes.isEmpty()) {
      return hyperlinkTypes;
    }
    var metadataTypes = resolveMetadataPath(link, fileType);
    if (!metadataTypes.isEmpty()) {
      return metadataTypes;
    }
    var formTypes = resolveFormPath(link, owner, fileType);
    if (!formTypes.isEmpty()) {
      return formTypes;
    }
    return templateByNameResolver.resolve(owner, link).map(TypeSet::of).orElse(TypeSet.EMPTY);
  }

  /**
   * Тип по ссылке на форму: {@code Справочник.Товары.Форма.ФормаЭлемента} — сама форма,
   * {@code …ФормаЭлемента.Объект} — её реквизит, {@code …ФормаСписка.Элементы.Список} —
   * её элемент.
   * <p>
   * Форму называют полным именем, а её синтетический тип зарегистрирован с приставкой
   * базового типа формы — сопоставляет одно с другим тот же резолвер, что типизирует
   * {@code ПолучитьФорму(<полное имя>)}. Где кончается имя формы и начинается путь внутри
   * неё, из самой строки не видно, поэтому имя примеряется от самого длинного к короткому,
   * а остаток читается как цепочка членов ({@link #walkMembers}).
   *
   * @param link     ссылка целиком.
   * @param owner    документ-владелец — резолвер основных форм смотрит на его метаданные.
   * @param fileType язык, на котором резолвятся имена членов.
   * @return тип по ссылке; {@link TypeSet#EMPTY}, если формы с таким именем нет.
   */
  private TypeSet resolveFormPath(String link, DocumentContext owner, FileType fileType) {
    var parts = link.split("\\.", -1);
    for (var nameLength = parts.length; nameLength >= 1; nameLength--) {
      var formName = String.join(".", List.of(parts).subList(0, nameLength));
      var formType = formByNameResolver.resolve(owner, formName).orElse(null);
      if (formType == null) {
        continue;
      }
      return nameLength == parts.length
        ? TypeSet.of(formType)
        : walkMembers(formType, parts, nameLength, fileType);
    }
    return TypeSet.EMPTY;
  }

  /**
   * Тип по ссылке в нотации конфигуратора: {@code Справочник.Товары.ЕдиницыИзмерения} —
   * табличная часть, {@code Справочник.Товары.ЕдиницыИзмерения.Единица} — её реквизит,
   * {@code Справочник.Товары.Артикул} — реквизит самого объекта.
   * <p>
   * Имена таких типов реестр складывает из того же вида объекта метаданных, что стоит
   * в начале ссылки, поэтому путь собирается прямо из её частей. Части, оставшиеся
   * после объекта метаданных, читаются как цепочка членов ({@link #walkMembers}).
   *
   * @param link     ссылка целиком.
   * @param fileType язык, на котором резолвятся имена.
   * @return тип по ссылке; {@link TypeSet#EMPTY}, если такого пути в метаданных нет.
   */
  private TypeSet resolveMetadataPath(String link, FileType fileType) {
    // Пустые части сохраняются (-1): «Справочник.Товары.ЕдиницыИзмерения.» — не ссылка
    // на саму табличную часть, а ссылка на её реквизит с пустым именем.
    var parts = link.split("\\.", -1);
    if (parts.length < MIN_METADATA_SEGMENTS) {
      return TypeSet.EMPTY;
    }
    var kind = parts[KIND_PART];
    var mdName = parts[NAME_PART];
    var childName = parts[CHILD_PART];

    var section = typeRegistry.resolve(kind + TABULAR_SECTION + mdName + "." + childName, fileType);
    if (section.isPresent()) {
      if (parts.length == MIN_METADATA_SEGMENTS) {
        return TypeSet.of(section.get());
      }
      // Реквизиты есть у строки табличной части, а не у неё самой.
      return typeRegistry.resolve(kind + TABULAR_SECTION_ROW + mdName + "." + childName, fileType)
        .map(rowRef -> walkMembers(rowRef, parts, ATTRIBUTE_PART, fileType))
        .orElse(TypeSet.EMPTY);
    }
    return typeRegistry.resolve(kind + OBJECT + mdName, fileType)
      .map(objectRef -> walkMembers(objectRef, parts, CHILD_PART, fileType))
      .orElse(TypeSet.EMPTY);
  }

  /**
   * Проход по цепочке членов: каждая следующая часть ссылки берётся как член типа,
   * полученного на предыдущей.
   * <p>
   * Цепочка обрывается, если члена с таким именем нет либо предыдущая часть дала
   * больше одного типа — продолжать неоднозначный путь не от чего.
   *
   * @param ref      тип, от которого идёт проход.
   * @param parts    части ссылки.
   * @param from     номер части, с которой начинается проход.
   * @param fileType язык, на котором ищутся члены.
   * @return типы последней части; {@link TypeSet#EMPTY}, если цепочка оборвалась.
   */
  private TypeSet walkMembers(TypeRef ref, String[] parts, int from, FileType fileType) {
    var current = memberTypes(ref, parts[from], fileType);
    for (var i = from + 1; i < parts.length && !current.isEmpty(); i++) {
      var refs = current.refs();
      if (refs.size() != 1) {
        return TypeSet.EMPTY;
      }
      current = memberTypes(refs.iterator().next(), parts[i], fileType);
    }
    return current;
  }

  /**
   * Типы члена по имени.
   *
   * @param ref      тип-владелец.
   * @param name     имя члена.
   * @param fileType язык, на котором ищется член.
   * @return типы члена; {@link TypeSet#EMPTY}, если члена с таким именем нет.
   */
  private TypeSet memberTypes(TypeRef ref, String name, FileType fileType) {
    return typeRegistry.findMember(ref, MemberKind.PROPERTY, name, fileType)
      .map(MemberDescriptor::returnTypes)
      .orElse(TypeSet.EMPTY);
  }

  /**
   * Возвращаемый тип локальной функции, на которую указывает {@code см.}-ссылка.
   * <p>
   * Предпочитаем уже проиндексированный тип (в т.ч. с раскрытыми цепочками см.);
   * если цель ещё не проиндексирована (вызов из самой индексации) либо её значение
   * осталось с наполнения, а пересборка до неё ещё не дошла, — резолвим
   * напрямую из описания. {@code visited} скоупится на текущий путь обхода:
   * после возврата из ветки функция убирается, иначе вторая (нециклическая)
   * ссылка на неё из соседнего поля/элемента ложно считалась бы циклом.
   */
  private TypeSet resolveLocalFunctionTypes(MethodSymbol localFunction, DocumentContext owner,
                                            FileType fileType, Set<MethodSymbol> visited) {
    var cached = isDeclaredUpToDate(localFunction) ? getDeclaredReturnTypes(localFunction) : TypeSet.EMPTY;
    if (!cached.isEmpty()) {
      return cached;
    }
    if (!visited.add(localFunction)) {
      return TypeSet.EMPTY;
    }
    try {
      var returnedValue = localFunction.getDescription()
        .map(MethodDescription::getReturnedValue)
        .orElse(List.of());
      return resolveTypes(returnedValue, new ResolutionContext(owner, fileType, visited));
    } finally {
      visited.remove(localFunction);
    }
  }

  /**
   * Контекст разворачивания {@code см.}-ссылок при рекурсивном резолве типов.
   *
   * @param owner    документ-владелец описания — для поиска локальной функции.
   * @param fileType язык владельца — для резолва имён.
   * @param visited  уже посещённые локальные функции — защита от закольцованных ссылок.
   */
  private record ResolutionContext(
    DocumentContext owner,
    FileType fileType,
    Set<MethodSymbol> visited
  ) {
  }

  /**
   * Разрешить список описаний типов в {@link TypeSet} с навешиванием полей
   * структур/ТЗ и элементов коллекций. {@code См.}-ссылки разворачиваются
   * единообразно на любом уровне (см. {@link #resolveTypeDescription}).
   */
  private TypeSet resolveTypes(List<? extends TypeDescription> descriptions, ResolutionContext context) {
    if (descriptions == null || descriptions.isEmpty()) {
      return TypeSet.EMPTY;
    }
    TypeSet acc = TypeSet.EMPTY;
    for (var td : descriptions) {
      acc = acc.union(resolveTypeDescription(td, context, null));
    }
    return acc;
  }

  /**
   * Прикрепить к типам набора элементы-по-умолчанию из реестра — те, что известны
   * самому типу ({@code КлючИЗначение} у соответствия, строка у табличной части).
   * <p>
   * Делается на выходе разбора объявления, а не у каждого потребителя: объявленный
   * тип уходит и в переменную, и в возврат метода, и в параметр, и обход коллекции
   * должен видеть тип элемента везде одинаково. Уточнение, записанное в самом
   * объявлении ({@code Массив из Строка}), не перетирается — оно точнее.
   *
   * @param types набор объявленных типов.
   * @return тот же набор с элементами-по-умолчанию там, где своих не объявлено.
   */
  private TypeSet attachDefaultElementTypes(TypeSet types) {
    var result = types;
    for (var ref : types.refs()) {
      // Проверяется наличие объявленной записи, а не её значение: у ленивой ссылки
      // значение брать рано — она разрешается в момент чтения, а не индексации.
      if (!types.elementTypes().getOrDefault(ref, TypeSet.EMPTY).isEmpty()
        || types.lazyElements().containsKey(ref)) {
        continue;
      }
      var defaults = typeRegistry.getOwnElementTypes(ref);
      if (!defaults.isEmpty()) {
        result = result.withElement(ref, defaults);
      }
    }
    return result;
  }

  /**
   * Разрешить одно описание типа в {@link TypeSet}.
   * <ul>
   *   <li>{@code HYPERLINK} ({@code См. Метод} / {@code См. Справочник.X})
   *       разворачивается через {@link #resolveSeeReference}. Работает одинаково
   *       на верхнем уровне и во вложенных позициях (элементы коллекций, поля
   *       структур).</li>
   *   <li>{@code COLLECTION} ({@code Массив из X, Y}) — головной тип берётся
   *       из {@link CollectionTypeDescription#collectionName()}, элементы
   *       коллекции — рекурсивно из {@link CollectionTypeDescription#valueTypes()}
   *       и навешиваются через {@link TypeSet#withElement(TypeRef, TypeSet)}.</li>
   *   <li>{@code SIMPLE} — простое имя резолвится через {@link TypeRegistry}.</li>
   * </ul>
   */
  private TypeSet resolveTypeDescription(TypeDescription td, ResolutionContext context,
                                         @Nullable TypeDescription enclosingCollection) {
    return switch (td.variant()) {
      case HYPERLINK -> applyDescription(
        resolveSeeReference(td.name(), context.owner(), context.fileType(), context.visited()),
        td, context, enclosingCollection);
      case SIMPLE -> resolveSimple(td, context, enclosingCollection);
      case COLLECTION -> resolveCollection((CollectionTypeDescription) td, context, enclosingCollection);
    };
  }

  private TypeSet applyDescription(TypeSet type, TypeDescription td, ResolutionContext context,
                                   @Nullable TypeDescription enclosingCollection) {
    var resolved = attachDefaultElementTypes(applyFields(type, td, context));
    return applyEnclosingFields(resolved, context, enclosingCollection);
  }

  private TypeSet applyEnclosingFields(TypeSet type, ResolutionContext context,
                                      @Nullable TypeDescription enclosingCollection) {
    return enclosingCollection == null ? type : applyFields(type, enclosingCollection, context);
  }

  private TypeSet resolveCollection(CollectionTypeDescription td, ResolutionContext context,
                                    @Nullable TypeDescription enclosingCollection) {
    var name = td.collectionName();
    if (name == null || name.isBlank()) {
      return TypeSet.EMPTY;
    }
    var homonyms = context.fileType() == FileType.BSL
      ? typeRegistry.resolveDocumentedHomonyms(name.trim()).orElse(null)
      : null;
    if (homonyms == null) {
      var head = resolveOne(name).orElseThrow();
      return applyEnclosingFields(resolveCollection(head, td, context), context, enclosingCollection);
    }

    var result = TypeSet.EMPTY;
    for (var headRef : homonyms.refs()) {
      var resolved = resolveCollection(headRef, td, context);
      result = result.union(applyEnclosingFields(resolved, context, enclosingCollection));
    }
    return result;
  }

  private TypeSet resolveCollection(TypeRef headRef, CollectionTypeDescription td, ResolutionContext context) {
    var itemValueProperty = OpenDataObjectInference.itemValueProperty(headRef.qualifiedName());
    if (itemValueProperty != null) {
      // `СписокЗначений из T` — то же, что `СписокЗначений:` с полем `* Значение - T`: тип
      // значения ложится полем на элемент, как колонки таблицы значений — на её строку.
      var fields = new ArrayList<ParameterDescription>();
      fields.add(new ParameterDescription(itemValueProperty, td.element(), td.valueTypes()));
      fields.addAll(td.fields());
      var asFields = CollectionTypeDescription.create(
        td.collectionName(), td.element(), td.description(), List.of(), fields);
      return applyFields(TypeSet.of(headRef), asFields, context);
    }
    var result = TypeSet.of(headRef);
    for (var valueType : td.valueTypes()) {
      var localFunction = localFunctionSeeRef(valueType, context);
      if (localFunction != null) {
        // Тип элемента задан см.-ссылкой на локальную функцию — возможно
        // самоссылочную (дерево). Храним ленивую ссылку: реальный тип берётся
        // из её возвращаемого значения на чтении, глубина — по выражению курсора.
        result = result.withLazyElement(headRef, lazyReturnTypes(localFunction));
      } else {
        // Поля коллекции (`* Ключ - Строка`) относятся к элементу (КлючИЗначение,
        // строке ТЗ и т.п.), поэтому навешиваем их на тип элемента, а не на голову.
        var eager = resolveTypeDescription(valueType, context, td);
        if (!eager.isEmpty()) {
          result = result.withElement(headRef, eager);
        }
      }
    }
    return result;
  }

  /**
   * Если у описания типа есть {@link TypeDescription#fields() поля}
   * (декларация структуры/ТЗ ключами через {@code * Поле - Тип}),
   * навесить их на головной {@link TypeRef}. Поле, типизированное см.-ссылкой
   * на локальную функцию, навешивается лениво ({@link TypeSet#withLazyField}) —
   * для поддержки рекурсивных структур.
   */
  private TypeSet applyFields(TypeSet base, TypeDescription td, ResolutionContext context) {
    var fields = td.fields();
    if (fields == null || fields.isEmpty() || base.refs().isEmpty()) {
      return base;
    }
    var headRef = base.refs().iterator().next();
    // У коллекции описанные звёздочками имена — это свойства её элемента, а не её самой:
    // обращений вида «Таблица.Цена» или «Соответствие.Ключ» в 1С нет. Собственные
    // свойства бывают только у структуроподобных типов — им поля и остаются.
    var elementRef = collectionElement(headRef, context.fileType());
    var fieldsRef = elementRef == null ? headRef : elementRef;
    var result = elementRef == null ? base : TypeSet.of(elementRef);
    for (var field : fields) {
      var eager = TypeSet.EMPTY;
      var lazy = false;
      for (var fieldType : field.types()) {
        var localFunction = localFunctionSeeRef(fieldType, context);
        if (localFunction != null) {
          result = result.withLazyField(fieldsRef, field.name(),
            lazyReturnTypes(localFunction), fieldDescription(field));
          lazy = true;
        } else {
          eager = eager.union(resolveTypes(List.of(fieldType), context));
        }
      }
      // Поле объявлено — значит, оно есть, даже если написанный у него тип сейчас никуда
      // не ведёт: ссылка в модуль, до которого очередь ещё не дошла, не разрешается ни во
      // что. Выбросить поле вместе с именем значило бы превратить «тип неизвестен» в
      // «члена не существует», а разрешится ссылка или нет, решает порядок разбора,
      // разный от запуска к запуску.
      if (!eager.isEmpty() || !lazy) {
        result = result.withField(fieldsRef, field.name(), eager, fieldDescription(field));
      }
    }
    return elementRef == null ? result : base.withElement(headRef, result);
  }

  /**
   * Элемент коллекции — строка таблицы или дерева, элемент табличной части или
   * коллекции формы, пара «ключ и значение» соответствия.
   *
   * @param ref      тип, к которому относится описание полей.
   * @param fileType язык, на котором ищется член-коллекция строк.
   * @return тип элемента; {@code null} у типов, где описанные поля принадлежат самому
   *     типу, и у тех, элемент которых реестру неизвестен.
   */
  private @Nullable TypeRef collectionElement(TypeRef ref, FileType fileType) {
    if (!OpenDataObjectInference.isElementBearingCollection(ref.qualifiedName())) {
      return null;
    }
    var direct = firstRef(typeRegistry.getDefaultElementTypes(ref));
    if (direct != null) {
      return direct;
    }
    // Дерево значений само не обходится: его строки лежат в отдельной коллекции «Строки»,
    // и колонки описания принадлежат строке именно этой коллекции.
    return typeRegistry.findMember(ref, MemberKind.PROPERTY, ROWS, fileType)
      .map(MemberDescriptor::returnTypes)
      .map(SymbolTypeIndex::firstRef)
      .map(typeRegistry::getDefaultElementTypes)
      .map(SymbolTypeIndex::firstRef)
      .orElse(null);
  }

  private static @Nullable TypeRef firstRef(TypeSet types) {
    return types.refs().stream().findFirst().orElse(null);
  }

  /**
   * Если {@code td} — неквалифицированная {@code см.}-ссылка на функцию того же
   * модуля, вернуть её символ; иначе {@code null}. Квалифицированные ссылки
   * ({@code Модуль.Метод}) и имена типов не рекурсивны — резолвятся eager.
   */
  @Nullable
  private static MethodSymbol localFunctionSeeRef(TypeDescription td, ResolutionContext context) {
    if (td.variant() != TypeDescription.Variant.HYPERLINK) {
      return null;
    }
    var name = td.name();
    if (name.isBlank() || name.contains(".")) {
      return null;
    }
    return findLocalFunction(context.owner(), name);
  }

  @Nullable
  private static MethodSymbol findLocalFunction(DocumentContext owner, String name) {
    return owner.getSymbolTree().getMethods().stream()
      .filter(candidate -> candidate.isFunction() && candidate.getName().equalsIgnoreCase(name))
      .findFirst()
      .orElse(null);
  }

  /** Ленивая ссылка на возвращаемый тип функции (из кэша, на момент чтения). */
  private LazyTypeSet lazyReturnTypes(MethodSymbol function) {
    return new LazyTypeSet(function, () -> getDeclaredReturnTypes(function));
  }

  /**
   * Текстовое описание поля из doc-комментария: первое непустое описание среди
   * типов поля ({@code * Поле - Тип - текст}). У самого {@link TypeDescription}
   * поля описания нет — оно лежит на типах поля.
   */
  private static String fieldDescription(ParameterDescription field) {
    return field.types().stream()
      .map(TypeDescription::description)
      .filter(text -> text != null && !text.isBlank())
      .findFirst()
      .map(String::strip)
      .orElse("");
  }

  private Optional<TypeRef> resolveOne(String name) {
    if (name == null || name.isBlank()) {
      return Optional.empty();
    }
    var head = name.trim();
    return typeRegistry.resolve(head)
      .or(() -> Optional.of(typeRegistry.intern(TypeKind.USER, head)));
  }

  /**
   * Простое имя типа из описания. За именем определяемого типа стоит набор, поэтому
   * имя сперва спрашивается у реестра как набор; всё прочее — один тип, а незнакомое
   * имя остаётся пользовательским типом, как и было.
   */
  /**
   * Простой тип, возможно уточнённый ссылкой: {@code СтрокаТабличнойЧасти: См. Справочник.Товары.ЕдиницыИзмерения}.
   * <p>
   * Голова такой записи говорит, чем значение является, а ссылка указывает на коллекцию,
   * элементом которой оно служит: строку табличной части, элемент коллекции формы. Поэтому
   * у коллекции берётся её элемент — вместе с колонками, которые у него уже есть. Ссылка на
   * тип, коллекцией не являющийся, отдаётся как есть.
   *
   * @param td                  описание типа.
   * @param context             контекст разрешения.
   * @param enclosingCollection описание коллекции, поля которой принадлежат этому элементу.
   * @return тип; {@link TypeSet#EMPTY}, если не разрешился ни ссылкой, ни именем.
   */
  private TypeSet resolveSimple(TypeDescription td, ResolutionContext context,
                                @Nullable TypeDescription enclosingCollection) {
    var hyperlink = td.hyperlink();
    if (hyperlink != null) {
      var linked = resolveSeeReference(hyperlink.link(), context.owner(), context.fileType(), context.visited());
      if (!linked.isEmpty()) {
        var element = elementOf(linked, context.fileType());
        return applyDescription(element.isEmpty() ? linked : element, td, context, enclosingCollection);
      }
    }

    var name = td.name();
    var resolved = resolveSimple(name, context.fileType());
    if (context.fileType() == FileType.BSL && name != null && resolved.refs().size() > 1
      && typeRegistry.resolveDocumentedHomonyms(name.trim()).orElse(null) == resolved) {
      var result = TypeSet.EMPTY;
      for (var alternative : resolved.refs()) {
        result = result.union(applyDescription(TypeSet.of(alternative), td, context, enclosingCollection));
      }
      return result;
    }
    return applyDescription(resolved, td, context, enclosingCollection);
  }

  /**
   * Элемент коллекции: уточнённый по месту, иначе элемент из реестра, иначе тип
   * свойства {@code ТекущиеДанные}.
   * <p>
   * Третий источник нужен таблицам формы: элементов у них не заведено, а тип строки
   * объявлен свойством {@code ТекущиеДанные} — на него и опирается запись
   * «строка: {@code См.} таблица формы».
   *
   * @param types    типы коллекции.
   * @param fileType язык, на котором ищется член.
   * @return типы элемента; {@link TypeSet#EMPTY}, если ни одного из источников нет.
   */
  private TypeSet elementOf(TypeSet types, FileType fileType) {
    var result = TypeSet.EMPTY;
    for (var ref : types.refs()) {
      var attached = types.getElementTypes(ref);
      if (!attached.isEmpty()) {
        result = result.union(attached);
        continue;
      }
      var defaults = typeRegistry.getDefaultElementTypes(ref);
      result = result.union(defaults.isEmpty() ? currentDataOf(ref, fileType) : defaults);
    }
    return result;
  }

  /**
   * Типы свойства {@code ТекущиеДанные} у указанного типа — строки, которую отдаёт
   * таблица формы.
   *
   * @param ref      тип-владелец свойства.
   * @param fileType язык, на котором ищется член.
   * @return типы свойства; {@link TypeSet#EMPTY}, если такого свойства у типа нет.
   */
  private TypeSet currentDataOf(TypeRef ref, FileType fileType) {
    return typeRegistry.findMember(ref, MemberKind.PROPERTY, CURRENT_DATA, fileType)
      .map(MemberDescriptor::returnTypes)
      .orElse(TypeSet.EMPTY);
  }

  private TypeSet resolveSimple(@Nullable String name, FileType fileType) {
    if (name == null || name.isBlank()) {
      return TypeSet.EMPTY;
    }
    var trimmed = name.trim();
    var byName = fileType == FileType.BSL ? typeRegistry.resolveDocumentedTypes(trimmed) : typeRegistry.resolveSet(trimmed);
    return byName.isEmpty()
      ? resolveOne(name).map(TypeSet::of).orElse(TypeSet.EMPTY)
      : byName;
  }

  /**
   * Соединённое значение метода вместе с источниками, из которых оно посчитано.
   * <p>
   * Источники хранятся ради проверки годности: наборы неизменяемы, поэтому запись любого
   * из них кладёт другой объект, и сравнения по ссылке достаточно, чтобы отличить
   * посчитанное по нынешнему состоянию от посчитанного по прежнему.
   *
   * @param declared объявленное в описании метода на момент расчёта.
   * @param inferred выведенное по телу на момент расчёта.
   * @param value    соединение того и другого.
   */
  private record CombinedReturnTypes(TypeSet declared, TypeSet inferred, TypeSet value) {
  }
}
