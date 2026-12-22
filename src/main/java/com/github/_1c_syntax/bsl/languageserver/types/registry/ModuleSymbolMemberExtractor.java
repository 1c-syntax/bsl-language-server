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

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.types.CommentTypeResolver;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.ParameterDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.SignatureDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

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

  private final CommentTypeResolver commentTypeResolver;
  private final DescribedTypeResolver describedTypeResolver;

  /**
   * Извлекает дескрипторы экспортных методов и переменных из текущего дерева символов документа.
   *
   * @param documentContext документ модуля.
   * @return список дескрипторов членов типа.
   */
  List<MemberDescriptor> extract(DocumentContext documentContext) {
    var symbolTree = documentContext.getSymbolTreeNoLock();
    var methodMembers = symbolTree.getMethods().stream()
      .filter(MethodSymbol::isExport)
      .map(this::toMethodMember);
    var variableMembers = symbolTree.getVariables().stream()
      .filter(VariableSymbol::isExport)
      .map(this::toVariableMember);
    return Stream.concat(methodMembers, variableMembers).toList();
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
