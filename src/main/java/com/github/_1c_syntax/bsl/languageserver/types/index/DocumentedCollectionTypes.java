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

import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.OpenDataObjectInference;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import org.jspecify.annotations.Nullable;

/** Типы элементов коллекций, используемые в документирующих комментариях. */
final class DocumentedCollectionTypes {
  private DocumentedCollectionTypes() {
  }

  /** Тип элемента, которому принадлежат объявленные в комментарии поля коллекции. */
  static @Nullable TypeRef fieldElement(TypeRegistry registry, TypeRef ref, FileType fileType) {
    if (!OpenDataObjectInference.isElementBearingCollection(ref.qualifiedName())) {
      return null;
    }
    var direct = firstRef(registry.getDefaultElementTypes(ref));
    if (direct != null) {
      return direct;
    }

    // У дерева значений колонки принадлежат строкам отдельной коллекции «Строки».
    return registry.findMember(ref, MemberKind.PROPERTY, "Строки", fileType)
      .map(MemberDescriptor::returnTypes)
      .map(DocumentedCollectionTypes::firstRef)
      .map(registry::getDefaultElementTypes)
      .map(DocumentedCollectionTypes::firstRef)
      .orElse(null);
  }

  /** Типы элементов из комментария, реестра и свойства строки таблицы формы. */
  static TypeSet elementsOf(TypeRegistry registry, TypeSet types, FileType fileType) {
    var result = TypeSet.EMPTY;
    for (var ref : types.refs()) {
      var attached = types.getElementTypes(ref);
      if (!attached.isEmpty()) {
        result = result.union(attached);
        continue;
      }
      var defaults = registry.getDefaultElementTypes(ref);
      if (defaults.isEmpty()) {
        defaults = registry.findMember(ref, MemberKind.PROPERTY, "ТекущиеДанные", fileType)
          .map(MemberDescriptor::returnTypes)
          .orElse(TypeSet.EMPTY);
      }
      result = result.union(defaults);
    }
    return result;
  }

  private static @Nullable TypeRef firstRef(TypeSet types) {
    return types.refs().stream().findFirst().orElse(null);
  }
}
