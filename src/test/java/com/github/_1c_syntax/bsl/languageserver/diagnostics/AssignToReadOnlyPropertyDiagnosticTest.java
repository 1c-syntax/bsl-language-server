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

import com.github._1c_syntax.bsl.languageserver.context.FileType;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMessage;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.model.AccessMode;
import com.github._1c_syntax.bsl.languageserver.types.model.BilingualString;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.PlatformMetadata;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterClass;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import static com.github._1c_syntax.bsl.languageserver.util.TestUtils.PATH_TO_METADATA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Тесты диагностики «присваивание read-only-свойству».
 * <p>
 * Read-only-разметка {@code accessMode: "READ"} для свойства {@code Ссылка} на
 * {@code СправочникСсылка.<Имя справочника>}, {@code СправочникОбъект.<Имя справочника>},
 * {@code ДокументСсылка.<Имя документа>}, {@code ДокументОбъект.<Имя документа>}
 * добавлена в {@code builtin-platform-types.json}, чтобы тест работал без
 * установленной платформы 1С.
 * <p>
 * Тонкости type-aware подбора через {@link TypeRegistry} (read-only-индексы,
 * специализация generic'ов) покрыты {@code TypeRegistrySpecializationTest}.
 */
@CleanupContextBeforeClassAndAfterClass
class AssignToReadOnlyPropertyDiagnosticTest extends AbstractDiagnosticTest<AssignToReadOnlyPropertyDiagnostic> {

  /**
   * Тестовый контент регистрируется под этим URI в workspace тестовой
   * конфигурации — чтобы reference-finder'ы и TypeService находили правильный
   * workspace через {@link com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider#getDocumentNoLock}.
   * Без этого global properties ({@code Документы}, {@code Справочники}) не
   * резолвятся, и инференсер не вытягивает тип из цепочки вида
   * {@code Документы.Документ1.НайтиПоНомеру(...).Ссылка}.
   */
  private static final String PATH_TO_MODULE_FILE =
    PATH_TO_METADATA + "/CommonModules/ОбщегоНазначения/Ext/Module.bsl";

  @Autowired
  private TypeRegistry typeRegistry;

  @Autowired
  private TypeService typeService;

  @Autowired
  @Qualifier("memberAccessHelperExecutor")
  private ExecutorService helperExecutor;

  AssignToReadOnlyPropertyDiagnosticTest() {
    super(AssignToReadOnlyPropertyDiagnostic.class);
  }

  @Test
  void detectsAssignmentToReadOnlyPropertyOnDocumentRef() {
    var diagnostics = getDiagnosticsAsCommonModule();

    // У ДокументСсылка все свойства read-only — мутабельны только у Объекта.
    // Фикстура содержит присваивания и русскими (Ссылка, Дата), и английскими
    // (Ref, Date) именами — read-only должно находиться независимо от языка.
    assertThat(diagnostics)
      .as("все присваивания свойствам ДокументСсылка должны подсвечиваться "
        + "независимо от языка имени свойства")
      .hasSize(4);
    var messages = diagnostics.stream()
      .map(d -> DiagnosticMessage.getStringValue(d.getMessage()))
      .toList();
    assertThat(messages)
      .anyMatch(m -> m.contains("Ссылка"))
      .anyMatch(m -> m.contains("Дата"))
      .anyMatch(m -> m.contains("Ref"))
      .anyMatch(m -> m.contains("Date"));
  }

  @Test
  void noFalsePositivesWithoutWorkspace() {
    var diagnostics = getDiagnostics();
    assertThat(diagnostics)
      .as("без MD-контекста типы локальной переменной не резолвятся, "
        + "false positives недопустимы")
      .isEmpty();
  }

  /**
   * Ссылка у <b>объекта</b> справочника тоже read-only, и метка должна доходить до
   * специализации {@code СправочникОбъект.<Имя>}, а не только до generic'а: диагностика
   * решает по {@code accessMode} резолвленного члена конкретного типа-владельца.
   */
  @Test
  void catalogObjectReferenceAttributeIsReadOnlyOnSpecialization() {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();

    var objectType = typeRegistry.resolve("СправочникОбъект.Справочник1").orElseThrow();

    assertThat(typeRegistry.getMembers(objectType, FileType.BSL))
      .filteredOn(member -> member.matches("Ссылка"))
      .as("read-only-метка должна наследоваться специализацией объектного типа")
      .isNotEmpty()
      .allMatch(member -> member.metadata().accessMode() == AccessMode.READ);
  }

  @Test
  void detectsBareAssignmentToReadOnlySelfMemberInObjectModule() {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    var uri = Path.of(
      "./src/test/resources/metadata/designer/Catalogs/Справочник1/Ext/ObjectModule.bsl").toUri();
    // Голое присваивание стандартному реквизиту Ссылка — обращение к read-only
    // self-члену СправочникОбъект.Справочник1, а не к отдельной переменной.
    var content = """
      Процедура Тест()
      	Ссылка = 3;
      КонецПроцедуры
      """;
    var documentContext = TestUtils.getDocumentContext(uri, content, context);
    try {
      var diagnostics = getDiagnostics(documentContext);
      assertThat(diagnostics)
        .as("голое присваивание read-only реквизиту Ссылка объекта должно подсвечиваться")
        .hasSize(1);
      assertThat(DiagnosticMessage.getStringValue(diagnostics.get(0).getMessage()))
        .contains("Ссылка");
    } finally {
      context.removeDocument(documentContext.getUri());
    }
  }

  @Test
  void noAssignmentWhenReadOnlyNameShadowedByLocalVariable() {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    var uri = Path.of(
      "./src/test/resources/metadata/designer/Catalogs/Справочник1/Ext/ObjectModule.bsl").toUri();
    // Локальная переменная Ссылка затеняет self-реквизит — присваивание идёт
    // переменной, read-only-проверка неприменима, false positive недопустим.
    var content = """
      Процедура Тест()
      	Перем Ссылка;
      	Ссылка = 3;
      КонецПроцедуры
      """;
    var documentContext = TestUtils.getDocumentContext(uri, content, context);
    try {
      assertThat(getDiagnostics(documentContext))
        .as("затенённое локальной переменной имя не должно давать read-only-замечание")
        .isEmpty();
    } finally {
      context.removeDocument(documentContext.getUri());
    }
  }

  @Test
  void readOnlyIndexBuiltFromJsonFallback() {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();
    assertThat(typeRegistry.hasAnyReadOnlyMember())
      .as("accessMode=READ маркеры в JSON-fallback должны населить индекс")
      .isTrue();
    assertThat(typeRegistry.isReadOnlyMemberName("Ссылка")).isTrue();
  }

  @Test
  void detectsExpandedReadOnlyMemberBeforeSpecializationMaterialization() {
    initServerContext(PATH_TO_METADATA);
    context.getConfiguration();

    var genericRef = typeRegistry.intern(TypeKind.PLATFORM, "ТестМенеджер.<Имя>");
    var specializedRef = typeRegistry.intern(TypeKind.CONFIGURATION, "ТестМенеджер.Объект1");
    var readOnlyMeta = new PlatformMetadata(
      "", "", List.of(), Set.of(), AccessMode.READ, "", "", List.of(), List.of()
    );
    var template = MemberDescriptor.genericProperty("<Имя значения>", specializedRef, "")
      .withBilingualName(BilingualString.of("<Имя значения>", "<Value name>"))
      .withMetadata(readOnlyMeta);
    typeRegistry.registerMemberSource(genericRef, () -> List.of(template), FileType.BSL);
    typeRegistry.registerMemberExpansion(
      specializedRef,
      genericRef,
      Map.of("Имя", "Объект1"),
      Map.of("Имя значения", List.of("УникальноеЗначениеТолькоЧтение")),
      FileType.BSL
    );

    assertThat(typeRegistry.isReadOnlyMemberName("УникальноеЗначениеТолькоЧтение"))
      .as("имя развёрнутого read-only члена должно индексироваться до вызова getMembers")
      .isTrue();

    var snapshot = typeRegistry.expandedMembers(
      genericRef,
      Map.of("Имя", "Объект1"),
      Map.of("Имя значения", List.of("УникальныйСнимокТолькоЧтение")),
      FileType.BSL
    );
    assertThat(snapshot).hasSize(1);
    assertThat(typeRegistry.isReadOnlyMemberName("УникальныйСнимокТолькоЧтение"))
      .as("имя из expandedMembers должно сразу попадать в read-only индекс")
      .isTrue();
  }

  @Test
  void parallelAssignmentsPreserveOrderedDiagnostics() {
    initServerContext(PATH_TO_METADATA);
    var uri = Path.of(PATH_TO_MODULE_FILE).toAbsolutePath().toUri();
    var fixture = getText();
    var text = fixture + "\n" + "SplitFixtureArray[0] = 0;\n".repeat(8_200) + fixture;
    var document = TestUtils.getDocumentContext(uri, text, context);

    try {
      var busyHelper = mock(ExecutorService.class);
      when(busyHelper.submit(ArgumentMatchers.<Callable<?>>any())).thenThrow(new RejectedExecutionException());
      var serial = new AssignToReadOnlyPropertyDiagnostic(typeService, serverContextProvider, busyHelper);
      serial.setInfo(diagnosticInstance.getInfo());

      var observedHelper = mock(ExecutorService.class, delegatesTo(helperExecutor));
      var parallel = new AssignToReadOnlyPropertyDiagnostic(typeService, serverContextProvider, observedHelper);
      parallel.setInfo(diagnosticInstance.getInfo());

      var expected = serial.getDiagnostics(document);
      var actual = parallel.getDiagnostics(document);

      assertThat(expected).hasSize(8);
      assertThat(actual).containsExactlyElementsOf(expected);
      verify(busyHelper).submit(ArgumentMatchers.<Callable<?>>any());
      verify(observedHelper, atLeastOnce()).submit(ArgumentMatchers.<Callable<?>>any());
    } finally {
      context.removeDocument(document.getUri());
    }
  }

  private List<Diagnostic> getDiagnosticsAsCommonModule() {
    Path moduleFile = Path.of(PATH_TO_MODULE_FILE).toAbsolutePath();
    initServerContext(PATH_TO_METADATA);
    // Регистрируем тестовый контент под РЕАЛЬНЫМ URI Module.bsl в workspace
    // и токенизируем — cross-document резолв (PlatformMemberReferenceFinder →
    // typeService.memberAt) находит этот же DocumentContext с валидным AST,
    // никакого спая с подменой только getUri() (которая ломала инвариант
    // «URI и AST принадлежат одному файлу») не нужно.
    var fileContent = getText(diagnosticInstance.getClass().getSimpleName());
    var documentContext = TestUtils.getDocumentContext(moduleFile.toUri(), fileContent, context);
    return getDiagnostics(documentContext);
  }
}
