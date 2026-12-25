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
package com.github._1c_syntax.bsl.languageserver.diagnostics;

import com.github._1c_syntax.bsl.languageserver.diagnostics.info.DiagnosticParameterInfo;
import com.github._1c_syntax.utils.CaseInsensitivePattern;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.antlr.v4.runtime.tree.ParseTree;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * Вспомогательный класс для работы с диагностиками.
 * <p>
 * Предоставляет утилитные методы для сравнения узлов AST,
 * конфигурирования диагностик и работы с их параметрами.
 */
@Slf4j
@UtilityClass
public final class DiagnosticHelper {

  private static final Set<Class<?>> SUPPORTED_PARAMETER_TYPES = Set.of(
    Integer.class,
    Boolean.class,
    Float.class,
    String.class
  );

  /**
   * Проверить, является ли узел типом "Структура".
   *
   * @param tnc Узел дерева разбора
   * @return true, если узел представляет тип Структура/Structure
   */
  public static boolean isStructureType(ParseTree tnc) {
    return "Структура".equalsIgnoreCase(tnc.getText()) || "Structure".equalsIgnoreCase(tnc.getText());
  }

  /**
   * Проверить, является ли узел типом "ФиксированнаяСтруктура".
   *
   * @param tnc Узел дерева разбора
   * @return true, если узел представляет тип ФиксированнаяСтруктура/FixedStructure
   */
  public static boolean isFixedStructureType(ParseTree tnc) {
    return "ФиксированнаяСтруктура".equalsIgnoreCase(tnc.getText()) || "FixedStructure".equalsIgnoreCase(tnc.getText());
  }

  /**
   * Проверить, является ли узел типом "Соответствие".
   *
   * @param tnc Узел дерева разбора
   * @return true, если узел представляет тип Соответствие/Map
   */
  public static boolean isCorrespondenceType(ParseTree tnc) {
    return "Соответствие".equalsIgnoreCase(tnc.getText()) || "Map".equalsIgnoreCase(tnc.getText());
  }

  /**
   * Проверить, является ли узел типом "WSОпределения".
   *
   * @param tnc Узел дерева разбора
   * @return true, если узел представляет тип WSОпределения/WSDefinitions
   */
  public static boolean isWSDefinitionsType(ParseTree tnc) {
    return "WSОпределения".equalsIgnoreCase(tnc.getText()) || "WSDefinitions".equalsIgnoreCase(tnc.getText());
  }

  /**
   * Проверить, является ли узел типом "FTPСоединение".
   *
   * @param tnc Узел дерева разбора
   * @return true, если узел представляет тип FTPСоединение/FTPConnection
   */
  public static boolean isFTPConnectionType(ParseTree tnc) {
    return "FTPСоединение".equalsIgnoreCase(tnc.getText()) || "FTPConnection".equalsIgnoreCase(tnc.getText());
  }

  /**
   * Проверить, является ли узел типом "ИнтернетПочтовыйПрофиль".
   *
   * @param tnc Узел дерева разбора
   * @return true, если узел представляет тип ИнтернетПочтовыйПрофиль/InternetMailProfile
   */
  public static boolean isInternetMailProfileType(ParseTree tnc) {
    return "ИнтернетПочтовыйПрофиль".equalsIgnoreCase(tnc.getText())
      || "InternetMailProfile".equalsIgnoreCase(tnc.getText());
  }

  /**
   * Настроить параметры диагностики из конфигурации.
   *
   * @param diagnostic    Диагностика для настройки
   * @param configuration Карта конфигурации с параметрами
   */
  public static void configureDiagnostic(BSLDiagnostic diagnostic, @Nullable Map<String, Object> configuration) {
    if (configuration == null || configuration.isEmpty()) {
      return;
    }

    diagnostic.getInfo().getParameters().stream()
      .filter(parameterInfo -> configuration.containsKey(parameterInfo.getName())
        && SUPPORTED_PARAMETER_TYPES.contains(parameterInfo.getType()))
      .forEach(parameterInfo -> applyParameter(diagnostic, parameterInfo, configuration.get(parameterInfo.getName())));
  }

  private static void applyParameter(
    BSLDiagnostic diagnostic,
    DiagnosticParameterInfo parameterInfo,
    @Nullable Object rawValue
  ) {
    var convertedValue = convertParameterValue(parameterInfo.getType(), rawValue);
    if (convertedValue == null) {
      LOGGER.warn(
        "Ignoring invalid value '{}' for parameter '{}' of diagnostic '{}' (expected {})",
        rawValue,
        parameterInfo.getName(),
        diagnostic.getInfo().getCode().getStringValue(),
        parameterInfo.getType().getSimpleName()
      );
      return;
    }

    var field = findField(diagnostic.getClass(), parameterInfo.getName());
    if (field == null) {
      LOGGER.warn(
        "Can't find field '{}' in diagnostic '{}'",
        parameterInfo.getName(),
        diagnostic.getClass().getSimpleName()
      );
      return;
    }

    if (field.trySetAccessible()) {
      try {
        field.set(diagnostic, convertedValue);
      } catch (IllegalAccessException | IllegalArgumentException e) {
        LOGGER.warn(
          "Can't set parameter '{}' of diagnostic '{}'",
          parameterInfo.getName(),
          diagnostic.getInfo().getCode().getStringValue(),
          e
        );
      }
    }
  }

  private static @Nullable Field findField(Class<?> clazz, String name) {
    for (Class<?> current = clazz; current != null && current != Object.class; current = current.getSuperclass()) {
      try {
        return current.getDeclaredField(name);
      } catch (NoSuchFieldException e) {
        LOGGER.trace("Field '{}' not declared on {}", name, current.getSimpleName(), e);
      }
    }
    return null;
  }

  private static @Nullable Object convertParameterValue(Class<?> expectedType, @Nullable Object rawValue) {
    if (rawValue == null) {
      return null;
    }
    if (expectedType == Integer.class) {
      return toInteger(rawValue);
    }
    if (expectedType == Float.class) {
      return toFloat(rawValue);
    }
    if (expectedType == Boolean.class) {
      return toBoolean(rawValue);
    }
    if (expectedType == String.class) {
      return rawValue instanceof String text ? text : null;
    }
    return null;
  }

  private static @Nullable Integer toInteger(Object rawValue) {
    if (rawValue instanceof Integer value) {
      return value;
    }
    if (rawValue instanceof String text) {
      try {
        return Integer.valueOf(text.trim());
      } catch (NumberFormatException e) {
        LOGGER.trace("Cannot parse integer parameter value '{}'", text, e);
      }
    }
    return null;
  }

  private static @Nullable Float toFloat(Object rawValue) {
    if (rawValue instanceof Float value) {
      return Float.isFinite(value) ? value : null;
    }
    if (rawValue instanceof Number number) {
      var value = number.floatValue();
      return Float.isFinite(value) ? value : null;
    }
    if (rawValue instanceof String text) {
      try {
        var value = Float.parseFloat(text.trim());
        return Float.isFinite(value) ? value : null;
      } catch (NumberFormatException e) {
        LOGGER.trace("Cannot parse float parameter value '{}'", text, e);
      }
    }
    return null;
  }

  private static @Nullable Boolean toBoolean(Object rawValue) {
    if (rawValue instanceof Boolean value) {
      return value;
    }
    if (rawValue instanceof String text) {
      var trimmed = text.trim();
      if ("true".equalsIgnoreCase(trimmed)) {
        return Boolean.TRUE;
      }
      if ("false".equalsIgnoreCase(trimmed)) {
        return Boolean.FALSE;
      }
    }
    return null;
  }

  /**
   * Настроить параметры диагностики с фильтрацией по именам параметров.
   *
   * @param diagnostic    Диагностика для настройки
   * @param configuration Карта конфигурации с параметрами
   * @param filter        Список имён параметров для применения
   */
  public static void configureDiagnostic(BSLDiagnostic diagnostic,
                                         Map<String, Object> configuration,
                                         String... filter) {
    Map<String, Object> newConfiguration = new HashMap<>();
    for (String name : filter) {
      if (configuration.containsKey(name)) {
        newConfiguration.put(name, configuration.get(name));
      }
    }

    configureDiagnostic(diagnostic, newConfiguration);
  }

  /**
   * Создает PATTERN из строки со словами с разделителем ',' (запятая) (используется в параметрах диагностики).
   * При создании паттерна удаляются концевые пробелы слов
   *
   * @param words Строка со словами
   * @return Созданный паттерн
   */
  public static Pattern createPatternFromString(String words) {
    return createPatternFromString(words, ",");
  }

  /**
   * Создает PATTERN из строки со словами с указанным разделителем (используется в параметрах диагностики).
   * При создании паттерна удаляются концевые пробелы слов
   *
   * @param words Строка со словами
   * @return Созданный паттерн
   */
  public static Pattern createPatternFromString(String words, String delimiter) {
    StringJoiner stringJoiner = new StringJoiner("|");
    for (String elem : words.split(delimiter)) {
      stringJoiner.add(Pattern.quote(elem.trim()));
    }

    return CaseInsensitivePattern.compile("(?:^" + stringJoiner + ").*");
  }
}
