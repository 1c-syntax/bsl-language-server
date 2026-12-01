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

import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.model.AccessMode;
import com.github._1c_syntax.bsl.languageserver.types.model.BilingualString;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.PlatformMetadata;
import com.github._1c_syntax.bsl.languageserver.types.PlatformMemberVersions;
import com.github._1c_syntax.bsl.support.CompatibilityMode;
import com.github._1c_syntax.utils.StringInterner;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Индекс метаданных членов для дешёвых pre-filter'ов диагностик: read-only
 * свойства (тип → имена и плоский набор имён) и версионные члены
 * ({@code sinceVersion} / {@code deprecatedSinceVersion}). Имена хранятся в
 * lowercased виде для регистронезависимого поиска; все lookup'ы — O(1)
 * (вызываются как pre-filter на каждом сайте обращения/присваивания).
 * <p>
 * Заполняется при регистрации {@link TypePackProvider.TypeDecl} провайдерами
 * платформенных типов (bsl-context / JSON-fallback); конфигурационные MD-типы
 * сюда не попадают (у них нет accessMode/версий).
 */
@Component
@WorkspaceScope
public class MemberMetadataIndex {

  private final Map<TypeRef, Set<String>> readOnlyByType = new ConcurrentHashMap<>();
  private final Set<String> readOnlyNames = ConcurrentHashMap.newKeySet();
  private final Set<String> versionedNames = ConcurrentHashMap.newKeySet();
  private final Map<String, Set<String>> deprecatedVersions = new ConcurrentHashMap<>();
  private final Map<String, Set<String>> introducedVersions = new ConcurrentHashMap<>();
  private final Map<TypeRef, Set<PlatformMetadata>> genericRestrictions = new ConcurrentHashMap<>();
  private final StringInterner names = new StringInterner();

  public void index(TypeRef ref, MemberDescriptor member) {
    var metadata = member.metadata();
    if (member.generic() && (metadata.hasVersionInfo() || metadata.accessMode() == AccessMode.READ)) {
      genericRestrictions.computeIfAbsent(ref, ignored -> ConcurrentHashMap.newKeySet()).add(metadata);
    }
    indexName(ref, member.bilingualName(), metadata);
  }

  /**
   * Добавить возможные имена членов до построения дескрипторов специализации.
   * Индекс по типу заполняется только готовыми дескрипторами.
   */
  void indexGeneratedNames(TypeRef genericType, Supplier<Stream<BilingualString>> names) {
    var restrictions = genericRestrictions.get(genericType);
    if (restrictions == null) {
      return;
    }
    try (var generatedNames = names.get()) {
      generatedNames.forEach(name -> restrictions.forEach(metadata -> indexName(null, name, metadata)));
    }
  }

  private void indexName(@Nullable TypeRef ref, BilingualString name, PlatformMetadata metadata) {
    var versioned = metadata.hasVersionInfo();
    var readOnly = metadata.accessMode() == AccessMode.READ;
    if (!versioned && !readOnly) {
      return;
    }
    var readOnlyOfType = readOnly && ref != null
      ? readOnlyByType.computeIfAbsent(ref, ignored -> ConcurrentHashMap.newKeySet())
      : null;
    indexLocale(name.ru(), versioned, readOnly, readOnlyOfType, metadata);
    indexLocale(name.en(), versioned, readOnly, readOnlyOfType, metadata);
  }

  /** Регистрирует одно из двух написаний имени (ru/en) во всех релевантных индексах. */
  private void indexLocale(String name, boolean versioned, boolean readOnly,
                           @Nullable Set<String> readOnlyOfType, PlatformMetadata metadata) {
    if (name.isEmpty()) {
      return;
    }
    // Одни и те же имена (свойства формы и т.п.) попадают в наборы тысяч типов.
    var lc = names.intern(name.toLowerCase(Locale.ROOT));
    if (versioned) {
      versionedNames.add(lc);
      if (!metadata.deprecatedSinceVersion().isEmpty()) {
        deprecatedVersions.computeIfAbsent(lc, ignored -> ConcurrentHashMap.newKeySet())
          .add(metadata.deprecatedSinceVersion());
      }
      if (!metadata.sinceVersion().isEmpty()) {
        introducedVersions.computeIfAbsent(lc, ignored -> ConcurrentHashMap.newKeySet()).add(metadata.sinceVersion());
      }
    }
    if (readOnly) {
      readOnlyNames.add(lc);
      if (readOnlyOfType != null) {
        readOnlyOfType.add(lc);
      }
    }
  }

  public boolean hasAnyReadOnly() {
    return !readOnlyNames.isEmpty();
  }

  public boolean isReadOnlyName(String name) {
    return readOnlyNames.contains(name.toLowerCase(Locale.ROOT));
  }

  public boolean isReadOnly(TypeRef typeRef, String name) {
    var names = readOnlyByType.get(typeRef);
    return names != null && names.contains(name.toLowerCase(Locale.ROOT));
  }

  public boolean isVersionedName(String name) {
    return versionedNames.contains(name.toLowerCase(Locale.ROOT));
  }

  /** Хотя бы один одноимённый член может быть устаревшим в целевой платформе. */
  public boolean mayBeDeprecated(String name, CompatibilityMode target) {
    var versions = deprecatedVersions.get(name.toLowerCase(Locale.ROOT));
    return versions != null && versions.stream().anyMatch(version -> PlatformMemberVersions.firesDeprecated(version, target));
  }

  /** Хотя бы один одноимённый член может ещё отсутствовать в целевой платформе. */
  public boolean mayBeUnavailable(String name, CompatibilityMode target) {
    var versions = introducedVersions.get(name.toLowerCase(Locale.ROOT));
    return versions != null && versions.stream().anyMatch(version -> PlatformMemberVersions.firesUnavailable(version, target));
  }
}
