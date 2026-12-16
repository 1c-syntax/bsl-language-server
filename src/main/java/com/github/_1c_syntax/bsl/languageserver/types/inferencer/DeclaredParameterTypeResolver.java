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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.ParameterDefinition;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.variable.VariableKind;
import com.github._1c_syntax.bsl.languageserver.types.index.EventContractsIndex;
import com.github._1c_syntax.bsl.languageserver.types.index.SymbolTypeIndex;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.parser.description.MethodDescription;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Тип параметра метода, объявленный вне его тела.
 * <p>
 * Источники в порядке убывания приоритета:
 * <ol>
 *   <li>документирующий комментарий самого метода — секция {@code // Параметры:},
 *   включая ссылки {@code // См. …}, в том числе вложенные в описания коллекций;</li>
 *   <li>контракт платформенного события — для параметров обработчиков;</li>
 *   <li>одноимённый параметр метода, на который метод ссылается через {@code // См. …}.</li>
 * </ol>
 * Про код тела ничего не знает: здесь только то, что автор объявил о параметре сам либо
 * что за него объявляет платформа.
 */
@Component
@RequiredArgsConstructor
public class DeclaredParameterTypeResolver implements VariableTypeSource {

  private final SymbolTypeIndex symbolTypeIndex;
  private final EventContractsIndex eventContractsIndex;

  /**
   * Объявленный тип переменной, если она — параметр метода.
   *
   * @param variable переменная.
   * @return объявленные типы; пустой набор, если переменная не параметр либо тип не объявлен.
   */
  @Override
  public TypeSet typesOf(VariableSymbol variable) {
    if (variable.getKind() != VariableKind.PARAMETER
      || !(variable.getScope() instanceof MethodSymbol method)) {
      return TypeSet.EMPTY;
    }
    var name = variable.getName();
    var parameters = method.getParameters();
    for (var i = 0; i < parameters.size(); i++) {
      var parameter = parameters.get(i);
      if (parameter.getName().equalsIgnoreCase(name)) {
        return of(method, parameter, name, i);
      }
    }
    return TypeSet.EMPTY;
  }

  /**
   * Ведёт ли объявление параметра в модуль, до разбора которого очередь ещё не дошла: ссылкой
   * {@code См.} в описании самого параметра либо, если типа он не объявляет, ссылкой метода
   * на метод-интерфейс — в том числе через описание одноимённого параметра этого
   * метода-интерфейса.
   *
   * @param variable переменная.
   * @return {@code true}, если объявленный тип параметра сейчас может быть неполным.
   */
  @Override
  public boolean isIncomplete(VariableSymbol variable) {
    if (variable.getKind() != VariableKind.PARAMETER
      || !(variable.getScope() instanceof MethodSymbol method)) {
      return false;
    }
    var name = variable.getName();
    return method.getParameters().stream()
      .filter(parameter -> parameter.getName().equalsIgnoreCase(name))
      .findFirst()
      .map(parameter -> symbolTypeIndex.awaitsUnparsedModule(parameter, method.getOwner())
        || (!declaresTypes(parameter) && referencedMethodAwaitsUnparsedModule(method, name)))
      .orElse(false);
  }

  @Override
  public boolean hasExternalTypeLinks(VariableSymbol variable) {
    if (variable.getKind() != VariableKind.PARAMETER || !(variable.getScope() instanceof MethodSymbol method)) {
      return false;
    }
    var name = variable.getName();
    return method.getParameters().stream()
      .filter(parameter -> parameter.getName().equalsIgnoreCase(name))
      .findFirst()
      .map(parameter -> symbolTypeIndex.parameterMayReadAnotherDocument(parameter, method.getOwner())
        || referencedParameterMayReadAnotherDocument(method, name))
      .orElse(false);
  }

  private boolean referencedParameterMayReadAnotherDocument(MethodSymbol method, String name) {
    var links = method.getDescription().map(MethodDescription::getLinks).orElse(List.of());
    var owner = method.getOwner();
    for (var link : links) {
      if (link.link().contains(".")) {
        return true;
      }
      var target = localMethod(owner, link.link());
      if (target != null && target.getParameters().stream()
        .filter(parameter -> parameter.getName().equalsIgnoreCase(name))
        .anyMatch(parameter -> symbolTypeIndex.parameterMayReadAnotherDocument(parameter, owner))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Объявлены ли у параметра типы в его собственном описании.
   *
   * @param parameter описание параметра.
   * @return {@code true}, если в описании параметра есть хоть один тип.
   */
  private static boolean declaresTypes(ParameterDefinition parameter) {
    return parameter.getDescription()
      .map(description -> !description.types().isEmpty())
      .orElse(false);
  }

  /**
   * Может ли тип, взятый у одноимённого параметра метода по ссылке {@code // См. …}, ещё
   * пополниться: сама ссылка ведёт в ещё не разобранный модуль либо в такой модуль ведёт
   * описание параметра метода-цели. Шагов столько же, сколько у {@link #fromReferencedMethod}.
   *
   * @param method    метод со ссылками.
   * @param paramName имя параметра.
   * @return {@code true}, если тип по ссылке сейчас может быть неполным.
   */
  private boolean referencedMethodAwaitsUnparsedModule(MethodSymbol method, String paramName) {
    var links = method.getDescription().map(MethodDescription::getLinks).orElse(null);
    if (links == null) {
      return false;
    }
    var owner = method.getOwner();
    for (var link : links) {
      if (symbolTypeIndex.awaitsUnparsedModule(link.link(), owner.getFileType())) {
        return true;
      }
      var target = referencedMethod(owner, link.link());
      if (target != null && parameterAwaitsUnparsedModule(target, paramName)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Ведёт ли описание одноимённого параметра метода в ещё не разобранный модуль.
   *
   * @param target    метод-цель ссылки.
   * @param paramName имя параметра.
   * @return {@code true}, если описание параметра ссылается на модуль, членов которого пока нет.
   */
  private boolean parameterAwaitsUnparsedModule(MethodSymbol target, String paramName) {
    for (var targetParam : target.getParameters()) {
      if (targetParam.getName().equalsIgnoreCase(paramName)) {
        return symbolTypeIndex.awaitsUnparsedModule(targetParam, target.getOwner());
      }
    }
    return false;
  }

  /**
   * Объявленный тип параметра по всем источникам, в порядке убывания приоритета.
   *
   * @param method     метод, которому принадлежит параметр.
   * @param parameter  описание параметра.
   * @param name       имя параметра.
   * @param paramIndex позиция параметра в объявлении метода.
   * @return объявленные типы; пустой набор, если ни один источник не сработал.
   */
  private TypeSet of(MethodSymbol method, ParameterDefinition parameter, String name, int paramIndex) {
    // getDeclaredParameterTypes разворачивает и См.-ссылки в описании параметра,
    // включая вложенные, — отдельный проход по ним не нужен.
    var declared = symbolTypeIndex.getDeclaredParameterTypes(parameter, method.getOwner());
    if (!declared.isEmpty()) {
      return declared;
    }
    var fromContract = fromEventContract(method, paramIndex);
    return fromContract.isEmpty() ? fromReferencedMethod(method, name) : fromContract;
  }

  /**
   * Тип параметра обработчика платформенного события из контракта.
   * <p>
   * Сопоставление строго <b>по позиции</b>: имена параметров обработчика задаёт автор, и
   * совпадать с именами в контракте они не обязаны. Если последний параметр контракта
   * помечен как принимающий переменное число аргументов, все параметры метода за ним
   * получают его тип — так устроен, например, конструктор класса OneScript
   * {@code ПриСозданииОбъекта(а, б, в, …)}.
   *
   * @param method     метод-обработчик.
   * @param paramIndex позиция параметра.
   * @return типы из контракта; пустой набор, если контракта нет или позиция вне его.
   */
  private TypeSet fromEventContract(MethodSymbol method, int paramIndex) {
    var contract = eventContractsIndex.getContract(method.getOwner(), method.getName()).orElse(null);
    if (contract == null || contract.signatures().isEmpty()) {
      return TypeSet.EMPTY;
    }
    var params = contract.signatures().getFirst().parameters();
    if (params.isEmpty()) {
      return TypeSet.EMPTY;
    }
    var index = Math.min(paramIndex, params.size() - 1);
    var param = params.get(index);
    if (paramIndex >= params.size() && !param.variadic()) {
      return TypeSet.EMPTY;
    }
    return param.types();
  }

  /**
   * Тип одноимённого параметра метода, на который ссылается документирующий комментарий
   * ({@code // См. Метод} либо {@code // См. Модуль.Метод}).
   *
   * @param method    метод со ссылкой.
   * @param paramName имя параметра.
   * @return типы одноимённого параметра; пустой набор, если ссылки нет либо она никуда
   *     не ведёт.
   */
  private TypeSet fromReferencedMethod(MethodSymbol method, String paramName) {
    var description = method.getDescription().orElse(null);
    if (description == null) {
      return TypeSet.EMPTY;
    }
    var links = description.getLinks();
    if (links == null || links.isEmpty()) {
      return TypeSet.EMPTY;
    }
    var owner = method.getOwner();
    for (var link : links) {
      var target = referencedMethod(owner, link.link());
      if (target == null) {
        continue;
      }
      var types = parameterTypes(target, paramName);
      if (!types.isEmpty()) {
        return types;
      }
    }
    return TypeSet.EMPTY;
  }

  /**
   * Метод-цель ссылки: своего модуля по короткому имени либо чужого — по
   * квалифицированному.
   *
   * @param owner документ со ссылкой.
   * @param link  текст ссылки.
   * @return метод-цель либо {@code null}, если ссылка никуда не ведёт.
   */
  @Nullable
  private MethodSymbol referencedMethod(DocumentContext owner, @Nullable String link) {
    if (link == null) {
      return null;
    }
    if (!link.contains(".")) {
      return localMethod(owner, link);
    }
    return symbolTypeIndex.resolveReferenceSymbol(link, owner.getFileType())
      .filter(MethodSymbol.class::isInstance)
      .map(MethodSymbol.class::cast)
      .orElse(null);
  }

  /**
   * Типы одноимённого параметра метода-цели.
   *
   * @param target    метод-цель.
   * @param paramName имя параметра.
   * @return объявленные типы параметра; пустой набор, если такого параметра нет либо
   *     тип у него не объявлен.
   */
  private TypeSet parameterTypes(MethodSymbol target, String paramName) {
    for (var targetParam : target.getParameters()) {
      if (targetParam.getName().equalsIgnoreCase(paramName)) {
        return symbolTypeIndex.getDeclaredParameterTypes(targetParam, target.getOwner());
      }
    }
    return TypeSet.EMPTY;
  }

  /**
   * Метод модуля по имени.
   *
   * @param documentContext модуль.
   * @param methodName      имя метода; квалифицированное имя другого модуля не
   *                        поддерживается.
   * @return метод либо {@code null}, если такого в модуле нет.
   */
  @Nullable
  private static MethodSymbol localMethod(DocumentContext documentContext, @Nullable String methodName) {
    if (methodName == null || methodName.contains(".")) {
      return null;
    }
    return documentContext.getSymbolTree().getMethods().stream()
      .filter(method -> method.getName().equalsIgnoreCase(methodName))
      .findFirst()
      .orElse(null);
  }
}
