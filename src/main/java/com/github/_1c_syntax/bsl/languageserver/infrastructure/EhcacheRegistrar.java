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
package com.github._1c_syntax.bsl.languageserver.infrastructure;

/**
 * Декларация кэша EhCache, который модуль регистрирует в общем менеджере {@code ehcacheManager}.
 * <p>
 * Модуль объявляет только имя кэша и типы ключа и значения. Всё остальное принадлежит
 * инфраструктуре: сам менеджер, его персистентность и retry по каталогам, конфигурация кэша поверх
 * пулов ресурсов (heap либо heap+disk — в зависимости от доступности персистентного хранилища).
 * Типов EhCache в декларации нет. Бин-реализация этого интерфейса автоматически подхватывается при
 * сборке менеджера.
 */
public interface EhcacheRegistrar {

  /**
   * @return имя (alias) кэша
   */
  String cacheName();

  /**
   * @return тип ключа кэша
   */
  Class<?> keyType();

  /**
   * @return тип значения кэша
   */
  Class<?> valueType();
}
