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
package com.github._1c_syntax.bsl.languageserver.utils;

import com.github._1c_syntax.utils.Absolute;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class UrisTest {

  @Test
  void plainFileUriMatchesAbsolute(@TempDir Path tempDir) {
    var fileUri = tempDir.resolve("Module.bsl").toUri();
    var expected = Absolute.uri(fileUri);

    assertThat(Uris.normalize(fileUri.toString())).isEqualTo(expected);
    assertThat(Uris.normalize(fileUri)).isEqualTo(expected);
    assertThat(Uris.hasQueryOrFragment(expected)).isFalse();
    assertThat(Uris.isPlainFileUri(expected)).isTrue();
  }

  @Test
  void fileUriWithFragmentPreservesFragmentAndCanonicalizesBase(@TempDir Path tempDir) {
    var basePath = tempDir.resolve("NOTES.md");
    var expectedBase = Absolute.uri(basePath.toUri());
    var rawWithFragment = basePath.toUri() + "#1";

    var normalizedFromString = Uris.normalize(rawWithFragment);
    var normalizedFromUri = Uris.normalize(URI.create(rawWithFragment));

    assertThat(normalizedFromString).isEqualTo(URI.create(expectedBase + "#1"));
    assertThat(normalizedFromUri).isEqualTo(normalizedFromString);
    assertThat(normalizedFromString.getRawFragment()).isEqualTo("1");
    assertThat(normalizedFromString.getRawQuery()).isNull();
    assertThat(Uris.hasQueryOrFragment(normalizedFromString)).isTrue();
    assertThat(Uris.isPlainFileUri(normalizedFromString)).isFalse();

    // Идемпотентность
    assertThat(Uris.normalize(normalizedFromString)).isEqualTo(normalizedFromString);
    assertThat(Uris.normalize(normalizedFromString.toString())).isEqualTo(normalizedFromString);
  }

  @Test
  void fileUriWithQueryAndFragmentPreservesBoth(@TempDir Path tempDir) {
    var basePath = tempDir.resolve("Module.bsl");
    var expectedBase = Absolute.uri(basePath.toUri());
    var rawWithQueryOnly = basePath.toUri() + "?ref=HEAD";
    var rawWithBoth = basePath.toUri() + "?ref=HEAD&a=1%262#L10-L20";

    var queryOnly = Uris.normalize(rawWithQueryOnly);
    assertThat(queryOnly).isEqualTo(URI.create(expectedBase + "?ref=HEAD"));
    assertThat(queryOnly.getRawQuery()).isEqualTo("ref=HEAD");
    assertThat(queryOnly.getRawFragment()).isNull();
    assertThat(Uris.hasQueryOrFragment(queryOnly)).isTrue();
    assertThat(Uris.isPlainFileUri(queryOnly)).isFalse();

    var both = Uris.normalize(rawWithBoth);
    assertThat(both).isEqualTo(URI.create(expectedBase + "?ref=HEAD&a=1%262#L10-L20"));
    assertThat(both.getRawQuery()).isEqualTo("ref=HEAD&a=1%262");
    assertThat(both.getRawFragment()).isEqualTo("L10-L20");
    assertThat(Uris.normalize(both)).isEqualTo(both);
  }

  @Test
  void percentEncodedHashInPathRemainsPlainFileUri(@TempDir Path tempDir) {
    var hashDirFile = tempDir.resolve("#dir").resolve("Module.bsl");
    var baseExpected = Absolute.uri(hashDirFile.toUri());

    var plain = Uris.normalize(hashDirFile.toUri().toString());
    assertThat(plain).isEqualTo(baseExpected);
    assertThat(Uris.hasQueryOrFragment(plain)).isFalse();
    assertThat(Uris.isPlainFileUri(plain)).isTrue();

    var withFragment = Uris.normalize(hashDirFile.toUri() + "#cell-1");
    assertThat(withFragment).isEqualTo(URI.create(baseExpected + "#cell-1"));
    assertThat(withFragment.getRawPath()).contains("%23dir");
    assertThat(withFragment.getRawFragment()).isEqualTo("cell-1");
    assertThat(Uris.hasQueryOrFragment(withFragment)).isTrue();
    assertThat(Uris.isPlainFileUri(withFragment)).isFalse();
  }

  @Test
  void nonFileUrisKeepDistinctFragments() {
    var cell1 = Uris.normalize("vscode-notebook-cell:/work/nb.ipynb#ch0000001");
    var cell2 = Uris.normalize("vscode-notebook-cell:/work/nb.ipynb#ch0000002");

    assertThat(cell1).isNotEqualTo(cell2);
    assertThat(cell1.getRawFragment()).isEqualTo("ch0000001");
    assertThat(cell2.getRawFragment()).isEqualTo("ch0000002");
    assertThat(Uris.normalize(cell1)).isEqualTo(cell1);
    assertThat(Uris.isPlainFileUri(cell1)).isFalse();

    var untitled = Uris.normalize("untitled:Untitled-1#1");
    assertThat(untitled.isOpaque()).isTrue();
    assertThat(untitled.getRawFragment()).isEqualTo("1");
    assertThat(Uris.normalize(untitled)).isEqualTo(untitled);
    assertThat(Uris.isPlainFileUri(untitled)).isFalse();
  }

  @Test
  void invalidCharactersInQueryAndFragmentAreEncodedSafely(@TempDir Path tempDir) {
    var basePath = tempDir.resolve("Doc.bsl");
    var expectedBase = Absolute.uri(basePath.toUri());

    var raw = basePath.toUri() + "?x=[1]&p=100%25&bad=%#Тест #2 [a]";
    var normalized = Uris.normalize(raw);

    assertThat(normalized.toString()).startsWith(expectedBase.toString() + "?");
    assertThat(normalized.getRawQuery()).isEqualTo("x=%5B1%5D&p=100%25&bad=%25");
    assertThat(normalized.getRawFragment()).isEqualTo("%D0%A2%D0%B5%D1%81%D1%82%20%232%20%5Ba%5D");
    assertThat(Uris.normalize(normalized)).isEqualTo(normalized);
    assertThat(Uris.normalize(normalized.toString())).isEqualTo(normalized);
  }

  @Test
  void questionMarkAfterHashBelongsToFragment(@TempDir Path tempDir) {
    var basePath = tempDir.resolve("Module.bsl");
    var expectedBase = Absolute.uri(basePath.toUri());

    var normalized = Uris.normalize(basePath.toUri() + "#section?foo=1");

    assertThat(normalized).isEqualTo(URI.create(expectedBase + "#section?foo=1"));
    assertThat(normalized.getRawQuery()).isNull();
    assertThat(normalized.getRawFragment()).isEqualTo("section?foo=1");
  }

  @Test
  void opaqueUrisWithQueryAndRelativeFileUrisAreHandledConsistently() {
    var rawQuery = "untitled:Untitled-1?foo=bar";
    var fromString = Uris.normalize(rawQuery);
    var fromUri = Uris.normalize(URI.create(rawQuery));

    assertThat(fromString).isEqualTo(URI.create(rawQuery));
    assertThat(fromUri).isEqualTo(fromString);
    assertThat(Uris.hasQueryOrFragment(fromUri)).isTrue();
    assertThat(Uris.normalize(fromString)).isEqualTo(fromString);

    var rawQueryAndFragment = "untitled:Untitled-1?foo=bar#2";
    var bothFromString = Uris.normalize(rawQueryAndFragment);
    var bothFromUri = Uris.normalize(URI.create(rawQueryAndFragment));
    assertThat(bothFromString).isEqualTo(URI.create(rawQueryAndFragment));
    assertThat(bothFromUri).isEqualTo(bothFromString);
    assertThat(Uris.normalize(bothFromString)).isEqualTo(bothFromString);

    assertThat(Uris.isPlainFileUri(URI.create("file:relative.bsl"))).isFalse();
  }
}
