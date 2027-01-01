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

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpServerSession;
import io.modelcontextprotocol.spec.McpServerTransport;
import io.modelcontextprotocol.spec.McpServerTransportProviderBase;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * Тесты stdio-конфигурации MCP: сигнал завершения, обёртка входного потока с сигналом по EOF,
 * одновременная отправка сообщений сессии и бины.
 */
class McpStdioConfigurationTest {

  @Test
  void shutdownSignalReleasesAwaitAfterSignal() {
    var signal = new McpShutdownSignal();
    signal.signal();

    assertTimeoutPreemptively(Duration.ofSeconds(2), signal::await);
  }

  @Test
  void eofOnReadSignalsShutdown() throws Exception {
    var signal = spy(new McpShutdownSignal());

    try (var stream = new McpStdioConfiguration.EofSignalingInputStream(
      new ByteArrayInputStream(new byte[]{42}), signal)) {
      assertThat(stream.read()).isEqualTo(42);
      assertThat(stream.read()).isEqualTo(-1);
    }

    verify(signal).signal();
  }

  @Test
  void eofOnBufferReadSignalsShutdown() throws Exception {
    var signal = spy(new McpShutdownSignal());

    try (var stream = new McpStdioConfiguration.EofSignalingInputStream(
      new ByteArrayInputStream(new byte[0]), signal)) {
      assertThat(stream.read(new byte[8], 0, 8)).isEqualTo(-1);
    }

    verify(signal).signal();
  }

  @Test
  void concurrentSendsAllReachOutput() throws Exception {
    // given: сессия stdio-транспорта, которой ответы отдают сразу несколько потоков — как на
    // параллельные вызовы инструментов.
    var output = new ByteArrayOutputStream();
    var stdin = new PipedOutputStream();
    var jsonMapper = JsonMapper.builder().build();
    var provider = new McpStdioConfiguration.ConcurrentSendTransportProvider(
      new JacksonMcpJsonMapper(jsonMapper), new PipedInputStream(stdin), output);
    var sessionTransport = new AtomicReference<McpServerTransport>();
    provider.setSessionFactory(transport -> {
      sessionTransport.set(transport);
      return mock(McpServerSession.class);
    });
    provider.openSession();

    var threads = 8;
    var messagesPerThread = 200;
    var total = threads * messagesPerThread;
    var start = new CountDownLatch(1);
    var failures = new ConcurrentLinkedQueue<Throwable>();

    // when
    try (var executor = Executors.newFixedThreadPool(threads)) {
      for (var thread = 0; thread < threads; thread++) {
        var firstId = thread * messagesPerThread;
        executor.submit(() -> {
          start.await();
          for (var id = firstId; id < firstId + messagesPerThread; id++) {
            try {
              sessionTransport.get().sendMessage(new McpSchema.JSONRPCNotification("test", Map.of("id", id))).block();
            } catch (RuntimeException e) {
              failures.add(e);
            }
          }
          return null;
        });
      }
      start.countDown();
    }

    // then: ни одна отправка не получила отказа, и каждое сообщение записано ровно один раз.
    try (stdin) {
      assertThat(failures).isEmpty();
      await().atMost(Duration.ofSeconds(10))
        .until(() -> output.toString(StandardCharsets.UTF_8).lines().count() >= total);
      var ids = output.toString(StandardCharsets.UTF_8).lines()
        .map(line -> jsonMapper.readTree(line).path("params").path("id").asInt())
        .toList();
      assertThat(ids).containsExactlyInAnyOrderElementsOf(IntStream.range(0, total).boxed().toList());
    }
  }

  @Test
  void sessionIsOpenedOnlyAfterContextIsRefreshed() {
    // given: транспорт и MCP-сервер, который, как и настоящий, отдаёт транспорту фабрику сессий при создании
    // своего бина, — а после него создаётся ещё один бин.
    var provider = new McpStdioConfiguration.ConcurrentSendTransportProvider(
      new JacksonMcpJsonMapper(JsonMapper.builder().build()), new ByteArrayInputStream(new byte[0]),
      new ByteArrayOutputStream());
    var opened = new AtomicInteger();
    var openedWhileBeansWereCreated = new AtomicInteger();

    try (var context = new AnnotationConfigApplicationContext()) {
      context.registerBean("transport", McpServerTransportProviderBase.class, () -> provider);
      context.registerBean("server", Object.class, () -> {
        provider.setSessionFactory(transport -> {
          opened.incrementAndGet();
          return mock(McpServerSession.class);
        });
        return new Object();
      });
      context.registerBean("lateBean", Object.class, () -> {
        openedWhileBeansWereCreated.set(opened.get());
        return new Object();
      });

      // when
      context.refresh();

      // then: пока бины создавались, вход не читали, а открыл сессию сам запуск контекста.
      assertThat(openedWhileBeansWereCreated).hasValue(0);
      assertThat(opened).hasValue(1);

      // Повторное событие вторую сессию не открывает.
      context.publishEvent(new ContextRefreshedEvent(context));
      assertThat(opened).hasValue(1);
    }
  }

  @Test
  void beansAreInstantiated() {
    var configuration = new McpStdioConfiguration();
    var shutdownSignal = configuration.mcpShutdownSignal();

    assertThat(shutdownSignal).isNotNull();
    assertThat(configuration.stdioServerTransport(JsonMapper.builder().build(), shutdownSignal)).isNotNull();
  }
}
