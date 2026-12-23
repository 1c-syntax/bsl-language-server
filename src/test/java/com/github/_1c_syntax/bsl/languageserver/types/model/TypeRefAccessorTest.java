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
package com.github._1c_syntax.bsl.languageserver.types.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Тесты на простые аксессоры {@link TypeRef}: canonicalKey, simpleName,
 * placeholders. Специализация generic-плейсхолдеров — в TypeRefSpecializeTest.
 */
class TypeRefAccessorTest {

  @Test
  void canonicalKeyLowercasesName() {
    // given
    var ref = new TypeRef(TypeKind.PLATFORM, "СправочникСсылка");

    // when
    var key = ref.canonicalKey();

    // then
    assertThat(key).isEqualTo("справочникссылка");
  }

  @Test
  void simpleNameStripsQualifier() {
    // given
    var qualified = new TypeRef(TypeKind.CONFIGURATION, "Справочники.Контрагенты");
    var plain = new TypeRef(TypeKind.PRIMITIVE, "Число");

    // when / then
    assertThat(qualified.simpleName()).isEqualTo("Контрагенты");
    assertThat(plain.simpleName()).isEqualTo("Число");
  }

  @Test
  void unknownAndAnyConstants() {
    // given / when / then
    assertThat(TypeRef.UNKNOWN.kind()).isEqualTo(TypeKind.UNKNOWN);
    assertThat(TypeRef.UNKNOWN.qualifiedName()).isEqualTo("Unknown");
    assertThat(TypeRef.ANY.kind()).isEqualTo(TypeKind.ANY);
    assertThat(TypeRef.ANY.qualifiedName()).isEqualTo("Any");
    assertThat(TypeRef.ANY_REF.kind()).isEqualTo(TypeKind.PRIMITIVE);
    assertThat(TypeRef.ANY_REF.qualifiedName()).isEqualTo("ЛюбаяСсылка");
  }

  @Test
  void canonicalizesAnyRefAndReportsOpenTypes() {
    // given / when / then
    assertThat(new TypeRef(TypeKind.PLATFORM, "ЛюбаяСсылка")).isEqualTo(TypeRef.ANY_REF);
    assertThat(new TypeRef(TypeKind.PLATFORM, "AnyRef")).isEqualTo(TypeRef.ANY_REF);
    assertThat(new TypeRef(TypeKind.PRIMITIVE, "anyref")).isEqualTo(TypeRef.ANY_REF);

    assertThat(TypeRef.UNKNOWN.isOpenType()).isTrue();
    assertThat(TypeRef.ANY.isOpenType()).isTrue();
    assertThat(TypeRef.ANY_REF.isOpenType()).isTrue();
    assertThat(new TypeRef(TypeKind.PRIMITIVE, "Число").isOpenType()).isFalse();
    assertThat(new TypeRef(TypeKind.PLATFORM, "Массив").isOpenType()).isFalse();
    assertThat(new TypeRef(TypeKind.CONFIGURATION, "СправочникСсылка.Контрагенты").isOpenType()).isFalse();

    var userAnyRef = new TypeRef(TypeKind.USER, "AnyRef");
    var userAnyRefRu = new TypeRef(TypeKind.USER, "ЛюбаяСсылка");
    var userArbitrary = new TypeRef(TypeKind.USER, "Arbitrary");
    assertThat(userAnyRef.kind()).isEqualTo(TypeKind.USER);
    assertThat(userAnyRef.qualifiedName()).isEqualTo("AnyRef");
    assertThat(userAnyRef.isOpenType()).isFalse();
    assertThat(userAnyRefRu.kind()).isEqualTo(TypeKind.USER);
    assertThat(userAnyRefRu.qualifiedName()).isEqualTo("ЛюбаяСсылка");
    assertThat(userAnyRefRu.isOpenType()).isFalse();
    assertThat(userArbitrary.kind()).isEqualTo(TypeKind.USER);
    assertThat(userArbitrary.qualifiedName()).isEqualTo("Arbitrary");
    assertThat(userArbitrary.isOpenType()).isFalse();
  }

  @Test
  void placeholdersEmptyForPlainName() {
    // given
    var ref = new TypeRef(TypeKind.PRIMITIVE, "Число");

    // when
    var placeholders = ref.placeholders();

    // then
    assertThat(placeholders).isEmpty();
  }

  @Test
  void placeholdersDetectGenericSlot() {
    // given
    var ref = new TypeRef(TypeKind.PLATFORM, "СправочникСсылка.<Имя справочника>");

    // when
    var placeholders = ref.placeholders();

    // then
    assertThat(placeholders).isNotEmpty();
  }

  @Test
  void compareToOrdersByNameThenKind() {

    // given — три TypeRef'а: одинаковое имя/разный kind, разные имена.
    var arrayPlatform = new TypeRef(TypeKind.PLATFORM, "Массив");
    var arrayUser = new TypeRef(TypeKind.USER, "Массив");
    var book = new TypeRef(TypeKind.PLATFORM, "Книга");

    // when / then — одинаковое имя сравнивается по kind (PLATFORM < USER
    // в enum-порядке), разные имена — по алфавиту, равные TypeRef'ы — 0.
    assertThat(arrayPlatform).isLessThan(arrayUser);
    assertThat(arrayUser).isGreaterThan(arrayPlatform);
    assertThat(book).isLessThan(arrayPlatform);   // К < М в Unicode-порядке
    assertThat(arrayPlatform).isEqualByComparingTo(new TypeRef(TypeKind.PLATFORM, "Массив"));
  }
}
