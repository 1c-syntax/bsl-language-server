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
package com.github._1c_syntax.bsl.languageserver.cli;

import lombok.experimental.UtilityClass;
import me.tongfei.progressbar.ProgressBar;
import me.tongfei.progressbar.ProgressBarBuilder;
import me.tongfei.progressbar.ProgressBarStyle;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * Параллельная обработка файлов командой CLI.
 */
@UtilityClass
class ParallelFiles {

  /**
   * Обработать файлы параллельным потоком внутри задачи исполнителя и дождаться её завершения.
   * Без тихого режима ход обработки показывает ASCII-индикатор прогресса, шаг — перед каждым файлом.
   *
   * @param executor исполнитель, в задаче которого идёт параллельный поток
   * @param files    файлы
   * @param silent   тихий режим — без индикатора прогресса
   * @param taskName подпись индикатора прогресса
   * @param action   обработка одного файла
   * @throws ExecutionException   обработка завершилась исключением
   * @throws InterruptedException ожидание прервано
   */
  void forEach(
    ExecutorService executor,
    List<File> files,
    boolean silent,
    String taskName,
    Consumer<File> action
  ) throws ExecutionException, InterruptedException {
    if (silent) {
      executor.submit(() -> files.parallelStream().forEach(action)).get();
      return;
    }

    try (ProgressBar progressBar = new ProgressBarBuilder()
      .setTaskName(taskName)
      .setInitialMax(files.size())
      .setStyle(ProgressBarStyle.ASCII)
      .build()) {
      executor.submit(() ->
        files.parallelStream().forEach((File file) -> {
          progressBar.step();
          action.accept(file);
        })
      ).get();
    }
  }
}
