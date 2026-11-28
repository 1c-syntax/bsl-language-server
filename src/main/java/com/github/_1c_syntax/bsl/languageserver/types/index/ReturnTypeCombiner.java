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

import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;

/** Правила объединения объявленного и выведенного типов возврата. */
final class ReturnTypeCombiner {
  private ReturnTypeCombiner() {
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
  static TypeSet combine(TypeSet declared, TypeSet inferred) {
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
}
