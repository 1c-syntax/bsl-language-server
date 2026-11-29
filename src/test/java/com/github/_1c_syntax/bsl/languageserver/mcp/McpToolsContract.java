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
package com.github._1c_syntax.bsl.languageserver.mcp;

import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.StreamSupport;

/**
 * Контракт инструментов MCP для клиентов: имена, схемы входных параметров и аннотации.
 * Описания в контракт не входят — это текст для агента, его правка вызовов не ломает.
 */
final class McpToolsContract {

  /** Снимок контракта. */
  static final Path SNAPSHOT = Path.of("src/test/resources/mcp/tools.json");

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private McpToolsContract() {
  }

  /**
   * Контракт опубликованных инструментов в форме снимка.
   *
   * @param tools инструменты из {@code tools/list}
   * @return массив «имя, схема входа, аннотации», упорядоченный по имени
   */
  static JsonNode describe(List<McpSchema.Tool> tools) {
    var entries = tools.stream()
      .sorted(Comparator.comparing(McpSchema.Tool::name))
      .map(tool -> new Entry(
        tool.name(),
        withoutDescriptions(MAPPER.valueToTree(tool.inputSchema())),
        tool.annotations()))
      .toList();
    return MAPPER.valueToTree(entries);
  }

  /** Запись снимка: порядок компонент задаёт порядок полей в файле. */
  private record Entry(String name, JsonNode inputSchema, McpSchema.ToolAnnotations annotations) {
  }

  /** Схема без описаний параметров: у каждой схемы параметра убирается её {@code description}. */
  private static JsonNode withoutDescriptions(JsonNode schema) {
    if (schema.get("properties") instanceof ObjectNode properties) {
      properties.forEach(property -> {
        if (property instanceof ObjectNode propertySchema) {
          propertySchema.remove("description");
          withoutDescriptions(propertySchema);
        }
      });
    }
    if (schema.get("items") instanceof ObjectNode items) {
      items.remove("description");
      withoutDescriptions(items);
    }
    return schema;
  }

  /**
   * Снимок контракта.
   *
   * @return содержимое {@link #SNAPSHOT}
   */
  static JsonNode snapshot() {
    try {
      return MAPPER.readTree(Files.readString(SNAPSHOT));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Имена инструментов по снимку.
   *
   * @return имена в порядке снимка
   */
  static List<String> names() {
    return StreamSupport.stream(snapshot().spliterator(), false)
      .map(tool -> tool.get("name").asString())
      .toList();
  }
}
