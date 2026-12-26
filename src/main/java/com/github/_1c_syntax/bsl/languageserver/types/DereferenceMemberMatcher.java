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
package com.github._1c_syntax.bsl.languageserver.types;

import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.compilation.ExecutionContext;
import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.infrastructure.WorkspaceScope;
import com.github._1c_syntax.bsl.languageserver.types.TypeService.TypedMember;
import com.github._1c_syntax.bsl.languageserver.types.inferencer.ExpressionTypeInferencer;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeRef;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.types.registry.MemberLookupSession;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.BslExpression;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.MethodCallNode;
import com.github._1c_syntax.bsl.languageserver.utils.expressiontree.SkippedCallArgumentNode;
import lombok.RequiredArgsConstructor;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.eclipse.lsp4j.Range;
import org.springframework.stereotype.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Резолв члена через dereference ({@code ресивер.член}): инференс типов ресивера
 * и подбор членов по union-кандидатам владельца. Сам узел dereference'а находит
 * {@link DereferenceLocator}. Выделено из {@link TypeService}, чтобы фасад типов
 * оставался в рамках одного класса.
 */
@Component
@WorkspaceScope
@RequiredArgsConstructor
public class DereferenceMemberMatcher {

  private final TypeRegistry typeRegistry;
  private final ExpressionTypeInferencer inferencer;

  /**
   * Подобрать членов по всем выведенным типам получателя в выбранном режиме.
   * <p>
   * Тот же режим применяется к типам аргументов вызова. Подбор идёт по имени и виду члена;
   * доступность метода при компиляции проверяет потребитель результата.
   *
   * @param terminal терминал имени члена в квалифицированном обращении.
   * @param documentContext документ с AST, которому принадлежит терминал.
   * @param context режим компиляции или {@code null} для объединения веток.
   * @return члены с типами владельцев и аргументов; пустой список, если обращение
   *     или известные типы получателя не найдены.
   */
  public List<TypedMember> matchAt(TerminalNode terminal, DocumentContext documentContext,
                                  @Nullable ExecutionContext context) {
    var dereference = DereferenceLocator.locate(terminal);
    if (dereference == null) {
      return List.of();
    }
    var leftTypes = inferencer.infer(dereference.getLeft(), documentContext, context);
    if (leftTypes.isEmpty()) {
      return List.of();
    }
    return matchMembers(terminal, documentContext, dereference.getRight(), leftTypes, context, true);
  }

  /**
   * Резолв члена + типы ресивера за ОДИН инференс — для потребителей, которым
   * нужно и то, и другое (диагностика неизвестного члена). Раздельный вызов
   * {@link #matchAt} + {@link #receiverTypesAt} инферит {@code left} дважды;
   * здесь ресивер выводится один раз.
   *
   * @param terminal терминал-член ({@code ресивер.член}).
   * @param documentContext контекст документа.
   * @param context режим вывода типов либо {@code null} для объединения веток.
   * @return члены-кандидаты и типы ресивера; {@link MemberMatch#EMPTY}, если
   *     выражение/тип ресивера не резолвятся.
   */
  public MemberMatch matchWithReceiverAt(TerminalNode terminal, DocumentContext documentContext,
                                        @Nullable ExecutionContext context) {
    var dereference = DereferenceLocator.locate(terminal);
    if (dereference == null) {
      return MemberMatch.EMPTY;
    }
    var leftTypes = inferencer.infer(dereference.getLeft(), documentContext, context);
    if (leftTypes.isEmpty()) {
      return MemberMatch.EMPTY;
    }
    var members = matchMembers(terminal, documentContext, dereference.getRight(), leftTypes, context, false);
    return new MemberMatch(members, leftTypes);
  }

  /**
   * Найти члены у получателя, тип которого получен через индекс ссылок.
   *
   * @param terminal имя члена в квалифицированном обращении.
   * @param documentContext документ обращения.
   * @param receiverTypes уже выведенные типы получателя с локальными полями.
   * @return совпадения и типы получателя без вывода типов аргументов;
   *     пустой результат, если обращение не распознано.
   */
  public MemberMatch matchReceiverAt(TerminalNode terminal, DocumentContext documentContext,
                                    TypeSet receiverTypes) {
    var dereference = DereferenceLocator.locate(terminal);
    if (dereference == null) {
      return MemberMatch.EMPTY;
    }
    return new MemberMatch(matchMembers(terminal, documentContext, dereference.getRight(), receiverTypes, null, false),
      receiverTypes);
  }

  /** Результат {@link #matchWithReceiverAt}: члены-кандидаты и типы ресивера. */
  public record MemberMatch(List<TypedMember> members, TypeSet receiverTypes) {
    static final MemberMatch EMPTY = new MemberMatch(List.of(), TypeSet.EMPTY);
  }

  /**
   * Типы ресивера для выражения {@code ресивер.член} в позиции терминала:
   * инферит {@code left} и возвращает {@code TypeSet}. Empty, если dereference
   * не локализуется.
   *
   * @param documentContext документ обращения.
   * @param terminal терминал имени члена.
   * @param context режим компиляции либо {@code null} для объединения веток.
   * @return типы получателя, возможно пустые; пустой Optional, если обращение не распознано.
   */
  public Optional<TypeSet> receiverTypesAt(DocumentContext documentContext, TerminalNode terminal,
                                          @Nullable ExecutionContext context) {
    var dereference = DereferenceLocator.locate(terminal);
    if (dereference == null) {
      return Optional.empty();
    }
    return Optional.of(inferencer.infer(dereference.getLeft(), documentContext, context));
  }

  /**
   * Собирает члены с именем {@code terminal} по всем кандидатам-владельцам из
   * {@code leftTypes} (union), сопоставляя по виду (метод/свойство).
   * Для проверки существования имени вывод типов аргументов не нужен.
   */
  private List<TypedMember> matchMembers(TerminalNode terminal, DocumentContext documentContext,
                                         BslExpression right, TypeSet leftTypes, @Nullable ExecutionContext context,
                                         boolean inferArguments) {
    var ctx = new MatchContext(
      (right instanceof MethodCallNode) ? MemberKind.METHOD : MemberKind.PROPERTY,
      terminal.getText(),
      Ranges.create(terminal),
      (right instanceof MethodCallNode call) ? countMeaningfulArgs(call) : -1,
      (inferArguments && right instanceof MethodCallNode call) ? inferArgTypes(call, documentContext, context) : List.of(),
      documentContext.getFileType()
    );
    var result = new ArrayList<TypedMember>();
    for (var owner : leftTypes.refs()) {
      collectCanonicalMembers(owner, ctx, result);
      if (ctx.expectedKind() == MemberKind.PROPERTY) {
        collectLocalFieldMembers(owner, leftTypes, ctx, result);
      }
    }
    return result;
  }

  /** Контекст матчинга члена в позиции: общие параметры для per-owner проходов. */
  private record MatchContext(MemberKind expectedKind, String memberName, Range range,
                              int argCount, List<TypeSet> argTypes, FileType fileType) {
  }

  /** Канонические члены типа из {@link TypeRegistry}. */
  private void collectCanonicalMembers(TypeRef owner, MatchContext ctx, List<TypedMember> sink) {
    for (var member : MemberLookupSession.candidates(typeRegistry.getMembers(owner, ctx.fileType()),
      ctx.expectedKind(), ctx.memberName())) {
      if (member.kind() == ctx.expectedKind() && member.matches(ctx.memberName())) {
        sink.add(new TypedMember(owner, member, ctx.range(), ctx.argCount(), ctx.argTypes()));
      }
    }
  }

  /**
   * Динамические поля, прикреплённые инференсом к ресиверу: ключи литеральной
   * {@code Новый Структура("К1,К2")}, колонки ТЗ из JsDoc и т.п. Тот же источник,
   * что у dot-completion ({@code CompletionProvider#dotCompletion}).
   */
  private static void collectLocalFieldMembers(TypeRef owner, TypeSet leftTypes,
                                               MatchContext ctx, List<TypedMember> sink) {
    for (var entry : leftTypes.getLocalFields(owner).entrySet()) {
      if (!entry.getKey().equalsIgnoreCase(ctx.memberName())) {
        continue;
      }
      var field = entry.getValue();
      // Полный тип поля (с вложенными полями/элементами структуры), а не только
      // головной ref — иначе при чейнинге `a.b.` ресивер теряет содержимое b
      // (поля структуры, типизированной через см.-ссылку).
      var fieldTypes = !field.types().isEmpty() ? field.types() : TypeSet.of(TypeRef.UNKNOWN);
      sink.add(new TypedMember(owner,
        MemberDescriptor.property(entry.getKey(), fieldTypes, field.description()),
        ctx.range(), ctx.argCount(), ctx.argTypes(), true));
    }
  }

  private static int countMeaningfulArgs(MethodCallNode call) {
    var args = call.arguments();
    int n = args.size();
    // Trim trailing skipped argument (e.g. `Foo(a, )` — 2 ноды, но «значимый» только 1).
    while (n > 0 && args.get(n - 1) instanceof SkippedCallArgumentNode) {
      n--;
    }
    return n;
  }

  /**
   * Извлекает типы фактических аргументов вызова через
   * {@link ExpressionTypeInferencer#infer}. Используется для type-aware
   * подбора перегруженной сигнатуры. Trailing skipped argument'ы
   * пропускаются (как и в {@link #countMeaningfulArgs}), чтобы число
   * типов соответствовало callArgCount.
   */
  private List<TypeSet> inferArgTypes(MethodCallNode call, DocumentContext documentContext,
                                    @Nullable ExecutionContext context) {
    var args = call.arguments();
    int n = args.size();
    while (n > 0 && args.get(n - 1) instanceof SkippedCallArgumentNode) {
      n--;
    }
    if (n == 0) {
      return List.of();
    }
    var result = new ArrayList<TypeSet>(n);
    for (var i = 0; i < n; i++) {
      var arg = args.get(i);
      if (arg instanceof SkippedCallArgumentNode) {
        result.add(TypeSet.EMPTY);
        continue;
      }
      result.add(inferencer.infer(arg, documentContext, context));
    }
    return result;
  }

}
