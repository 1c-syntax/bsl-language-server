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
package com.github._1c_syntax.bsl.languageserver.types.registry;

import com.github._1c_syntax.bsl.context.api.ContextNames;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.types.CommentTypeResolver;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.ParameterDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.SignatureDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.google.common.base.Equivalence;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Преобразует экспортные символы дерева модуля (методы и переменные) в дескрипторы членов типа.
 * <p>
 * Дерево модуля читается без ожидания его перестроения ({@link DocumentContext#getSymbolTreeNoLock()}),
 * чтобы чтение членов типа во время параллельного построения другого модуля того же типа не замыкалось
 * на встречное ожидание.
 */
@Component
@RequiredArgsConstructor
class ModuleSymbolMemberExtractor {

  /**
   * Платформенный тип общего модуля синтакс-помощника — единственный,
   * неспециализируемый по имени (в отличие от {@code СправочникОбъект.<Имя>}
   * и т.п.): все общие модули структурно одинаковы, различаются только
   * значением.
   */
  private static final String COMMON_MODULE_PLATFORM_TYPE_NAME = "ОбщийМодуль";

  private final CommentTypeResolver commentTypeResolver;
  private final DescribedTypeResolver describedTypeResolver;

  /**
   * Сравнивает два контекста документа по ссылочной идентичности экземпляров.
   * <p>
   * {@link DocumentContext#equals(Object)} сравнивает только URI, поэтому при различении
   * прежнего и пересозданного по тому же URI экземпляра требуется именно идентичность ссылок.
   *
   * @param first  первый документ.
   * @param second второй документ.
   * @return {@code true}, если передана одна и та же ссылка (или оба аргумента {@code null}).
   */
  static boolean sameDocument(@Nullable DocumentContext first, @Nullable DocumentContext second) {
    return Equivalence.identity().equivalent(first, second);
  }

  /**
   * Регистрирует тип общего модуля глобальным свойством с символом модуля из текущего дерева
   * документа без ожидания его перестроения ({@link DocumentContext#getSymbolTreeNoLock()}).
   *
   * @param typeRegistry    реестр типов рабочей области.
   * @param ref             тип общего модуля.
   * @param documentContext документ общего модуля.
   */
  void registerGlobalProperty(TypeRegistry typeRegistry, TypeRef ref, DocumentContext documentContext) {
    typeRegistry.registerGlobalPropertyType(ref, FileType.BSL, documentContext.getSymbolTreeNoLock().getModule());
  }

  /**
   * Извлекает дескрипторы экспортных методов и переменных из текущего дерева символов документа.
   *
   * @param documentContext документ модуля; при {@code null} возвращается пустой список.
   * @return список дескрипторов членов типа.
   */
  List<MemberDescriptor> extract(@Nullable DocumentContext documentContext) {
    if (documentContext == null) {
      return List.of();
    }
    var symbolTree = documentContext.getSymbolTreeNoLock();
    var methodMembers = symbolTree.getMethods().stream()
      .filter(MethodSymbol::isExport)
      .map(this::toMethodMember);
    var variableMembers = symbolTree.getVariables().stream()
      .filter(VariableSymbol::isExport)
      .map(this::toVariableMember);
    return Stream.concat(methodMembers, variableMembers).toList();
  }

  /**
   * Платформенные члены общего модуля (сейчас — только {@code ЭтотОбъект}) из
   * реального типа {@value #COMMON_MODULE_PLATFORM_TYPE_NAME} синтакс-помощника
   * (HBK либо JSON-фолбек — обычный {@link TypeRegistry#getMembers}). Если тип
   * не зарегистрирован ни там, ни там — возвращает пусто.
   * <p>
   * {@code ЭтотОбъект} специализируется на {@code selfRef} (тип конкретного
   * общего модуля), а не остаётся с обобщённым возвращаемым типом
   * {@code ОбщийМодуль}: иначе dot-completion после {@code ЭтотОбъект.} не
   * показывал бы собственные экспортные методы этого модуля.
   * <p>
   * Generic-плейсхолдер {@code <Имя процедуры или функции>} отфильтровывается
   * по тексту имени, а не по флагу {@code generic} — bsl-context его методам
   * не проставляет (в отличие от свойств).
   *
   * @param typeRegistry реестр типов рабочей области.
   * @param selfRef      тип конкретного общего модуля.
   * @return специализированные платформенные члены общего модуля.
   */
  List<MemberDescriptor> extractCommonModulePlatformMembers(TypeRegistry typeRegistry, TypeRef selfRef) {
    var genericRefOpt = typeRegistry.resolve(COMMON_MODULE_PLATFORM_TYPE_NAME, FileType.BSL);
    if (genericRefOpt.isEmpty()) {
      return List.of();
    }
    var genericRef = genericRefOpt.get();
    // Общий модуль, буквально названный "ОбщийМодуль", резолвится в сам платформенный
    // generic-тип: selfRef == genericRef. Специализировать тип на самом себе нельзя, а
    // getMembers(genericRef) здесь ушёл бы обратно в этот же источник → бесконечная
    // рекурсия (StackOverflowError). Платформенные члены у него и так уже есть — выходим.
    if (genericRef.equals(selfRef)) {
      return List.of();
    }
    var members = typeRegistry.getMembers(genericRef, FileType.BSL);
    var result = new ArrayList<MemberDescriptor>(members.size());
    for (var member : members) {
      if (!ContextNames.placeholders(member.name()).isEmpty()) {
        continue;
      }
      if (member.returnTypes().refs().contains(genericRef)) {
        member = member.withReturnTypes(TypeSet.of(selfRef));
      }
      result.add(member);
    }
    return result;
  }

  private MemberDescriptor toVariableMember(VariableSymbol variable) {
    var types = commentTypeResolver.resolve(variable, FileType.BSL);
    var description = variable.getDescription()
      .map(d -> d.getDescription() == null ? "" : d.getDescription().trim())
      .orElse("");
    return MemberDescriptor.property(variable.getName(), types, description)
      .withSourceSymbol(variable);
  }

  private MemberDescriptor toMethodMember(MethodSymbol method) {
    var params = method.getParameters().stream()
      .map(p -> new ParameterDescriptor(
        p.getName(),
        describedTypeResolver.parameterTypes(p),
        p.isOptional(),
        ""
      ))
      .toList();
    var description = method.getDescription()
      .map(d -> d.getDescription() == null ? "" : d.getDescription().trim())
      .orElse("");
    var returnType = method.getDescription()
      .map(d -> describedTypeResolver.returnType(d.getReturnedValue()))
      .orElse(TypeRef.UNKNOWN);
    var signature = new SignatureDescriptor(params, returnType, description);
    return MemberDescriptor
      .method(method.getName(), description, List.of(signature))
      .withSourceSymbol(method);
  }
}
