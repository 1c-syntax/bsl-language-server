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
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DocumentedCollectionTypesTest {
  private final TypeRegistry registry = mock(TypeRegistry.class);

  @Test
  void treeFieldsBelongToItsRowCollection() {
    var tree = platform("ДеревоЗначений");
    var rows = platform("СтрокиДереваЗначений");
    var row = platform("СтрокаДереваЗначений");
    when(registry.getDefaultElementTypes(tree)).thenReturn(TypeSet.EMPTY);
    when(registry.getDefaultElementTypes(rows)).thenReturn(TypeSet.of(row));
    when(registry.findMember(tree, MemberKind.PROPERTY, "Строки", FileType.BSL))
      .thenReturn(Optional.of(MemberDescriptor.property("Строки", rows)));

    assertThat(DocumentedCollectionTypes.fieldElement(registry, tree, FileType.BSL)).isEqualTo(row);
  }

  @Test
  void anExplicitCollectionElementOwnsItsFields() {
    var table = platform("ТаблицаЗначений");
    var row = platform("СтрокаТаблицыЗначений");
    when(registry.getDefaultElementTypes(table)).thenReturn(TypeSet.of(row));

    assertThat(DocumentedCollectionTypes.fieldElement(registry, table, FileType.BSL)).isEqualTo(row);
    assertThat(DocumentedCollectionTypes.fieldElement(registry, platform("Структура"), FileType.BSL)).isNull();
  }

  @Test
  void elementsUseTheDescriptionThenTheRegistryThenTheCurrentRow() {
    var array = platform("Массив");
    var table = platform("ТаблицаЗначений");
    var formTable = platform("ТаблицаФормы");
    var declared = platform("Структура");
    var row = platform("СтрокаТаблицыЗначений");
    var currentRow = platform("ДанныеФормыЭлементКоллекции");
    var collections = TypeSet.of(array, table, formTable).withElement(array, TypeSet.of(declared));
    when(registry.getDefaultElementTypes(table)).thenReturn(TypeSet.of(row));
    when(registry.getDefaultElementTypes(formTable)).thenReturn(TypeSet.EMPTY);
    when(registry.findMember(formTable, MemberKind.PROPERTY, "ТекущиеДанные", FileType.BSL))
      .thenReturn(Optional.of(MemberDescriptor.property("ТекущиеДанные", currentRow)));

    assertThat(DocumentedCollectionTypes.elementsOf(registry, collections, FileType.BSL).refs())
      .containsExactlyInAnyOrder(declared, row, currentRow);
  }

  private static TypeRef platform(String name) {
    return new TypeRef(TypeKind.PLATFORM, name);
  }
}
