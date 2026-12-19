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
  void plainFileUriHasNoQueryOrFragment(@TempDir Path tempDir) {
    var fileUri = Absolute.uri(tempDir.resolve("Module.bsl").toUri());

    assertThat(Uris.hasQueryOrFragment(fileUri)).isFalse();
    assertThat(Uris.isPlainFileUri(fileUri)).isTrue();
  }

  @Test
  void fileUriWithQueryOrFragmentIsNotPlainFileUri(@TempDir Path tempDir) {
    var baseUri = Absolute.uri(tempDir.resolve("Module.bsl").toUri());
    var withFragment = URI.create(baseUri + "#1");
    var withQuery = URI.create(baseUri + "?ref=HEAD");
    var withBoth = URI.create(baseUri + "?ref=HEAD&a=1%262#L10-L20");

    assertThat(Uris.hasQueryOrFragment(withFragment)).isTrue();
    assertThat(Uris.isPlainFileUri(withFragment)).isFalse();

    assertThat(Uris.hasQueryOrFragment(withQuery)).isTrue();
    assertThat(Uris.isPlainFileUri(withQuery)).isFalse();

    assertThat(Uris.hasQueryOrFragment(withBoth)).isTrue();
    assertThat(Uris.isPlainFileUri(withBoth)).isFalse();
  }

  @Test
  void percentEncodedHashInPathRemainsPlainFileUri(@TempDir Path tempDir) {
    var hashDirFile = tempDir.resolve("#dir").resolve("Module.bsl");
    var plain = Absolute.uri(hashDirFile.toUri());

    assertThat(Uris.hasQueryOrFragment(plain)).isFalse();
    assertThat(Uris.isPlainFileUri(plain)).isTrue();

    var withFragment = URI.create(plain + "#cell-1");
    assertThat(Uris.hasQueryOrFragment(withFragment)).isTrue();
    assertThat(Uris.isPlainFileUri(withFragment)).isFalse();
  }

  @Test
  void nonFileAndOpaqueUrisAreClassifiedCorrectly() {
    var notebookCell = URI.create("vscode-notebook-cell:/work/nb.ipynb#ch0000001");
    assertThat(Uris.hasQueryOrFragment(notebookCell)).isTrue();
    assertThat(Uris.isPlainFileUri(notebookCell)).isFalse();

    var untitledPlain = URI.create("untitled:Untitled-1");
    assertThat(Uris.hasQueryOrFragment(untitledPlain)).isFalse();
    assertThat(Uris.isPlainFileUri(untitledPlain)).isFalse();

    var untitledWithQuery = URI.create("untitled:Untitled-1?foo=bar");
    assertThat(Uris.hasQueryOrFragment(untitledWithQuery)).isTrue();
    assertThat(Uris.isPlainFileUri(untitledWithQuery)).isFalse();

    var untitledWithFragment = URI.create("untitled:Untitled-1#1");
    assertThat(Uris.hasQueryOrFragment(untitledWithFragment)).isTrue();
    assertThat(Uris.isPlainFileUri(untitledWithFragment)).isFalse();

    var relativeFile = URI.create("file:relative.bsl");
    assertThat(Uris.hasQueryOrFragment(relativeFile)).isFalse();
    assertThat(Uris.isPlainFileUri(relativeFile)).isFalse();
  }
}
