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
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.TypeService.TypedMember;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Path;
import java.util.HashMap;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "app.platform-context.enabled=true")
@EnabledIfEnvironmentVariable(named = "BSL_LANGUAGE_SERVER_RUN_HBK_TESTS", matches = "true",
  disabledReason = "Requires the installed 1C syntax helper")
class MemberAccessUnavailableMetadataHbkTest extends AbstractDiagnosticTest<MemberAccessUnavailableDiagnostic> {
  private static final Path ROOT = Path.of("src/test/resources/metadata/designer");

  @Autowired
  private TypeService types;
  @Autowired
  private TypeRegistry registry;

  MemberAccessUnavailableMetadataHbkTest() {
    super(MemberAccessUnavailableDiagnostic.class);
  }

  @ParameterizedTest
  @CsvSource({"ГруппаФормы, ПодчиненныеЭлементы, Количество", "FormGroup, ChildItems, Count"})
  void managedChildCollectionsAreAvailableInThinClient(String type, String children, String count) {
    initServerContext(ROOT);
    var line = "  Результат = Значение." + children + "." + count + "();";
    var document = TestUtils.getDocumentContext(
      ROOT.resolve("Documents/Документ1/Forms/ФормаДокумента/Ext/Form/Module.bsl").toUri(),
      "// Параметры:\n//  Значение - " + type
        + "\n&НаКлиенте\nПроцедура Проверка(Значение)\n" + line + "\nКонецПроцедуры\n", context);
    enableThinClient();
    var targets = types.membersAt(document, new Position(4, line.lastIndexOf(count)));
    assertThat(targets).isNotEmpty();
    var owners = targets.stream().map(target -> target.owner() + ": "
      + target.descriptor().metadata().availabilities()).toList();

    var managed = registry.resolve("FormItems").orElseThrow();
    assertThat(managed).isNotEqualTo(registry.resolve("Controls").orElseThrow());
    assertThat(targets).extracting(TypedMember::owner).containsExactly(managed);
    assertThat(getDiagnostics(document)).as("targets=%s", owners).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"ЭлементыФормы, false", "FormItems, false", "Controls, true"})
  void availabilityOfDocumentedFormFieldUsesItsOwner(String type, boolean unavailable) {
    initServerContext(ROOT);
    var access = "  Результат = Значение.Список;";
    var document = TestUtils.getDocumentContext(
      ROOT.resolve("Documents/Документ1/Forms/ФормаДокумента/Ext/Form/Module.bsl").toUri(),
      """
        // Параметры:
        //   Значение - %s - где:
        //     * Список - ТаблицаФормы - .
        &НаКлиенте
        Процедура Проверка(Значение)
        %s
        КонецПроцедуры
        """.formatted(type, access), context);
    enableThinClient();

    var member = "Список";
    var start = access.indexOf(member);
    var targets = types.membersAt(document, new Position(5, start));
    var expectedOwners = type.equals("ЭлементыФормы")
      ? new String[]{"Controls", "FormItems"}
      : new String[]{type};
    assertThat(targets).allMatch(TypedMember::localField)
      .extracting(target -> target.owner().qualifiedName()).containsExactlyInAnyOrder(expectedOwners);
    if (unavailable) {
      assertThat(getDiagnostics(document)).singleElement().satisfies(problem -> {
        assertThat(problem.getRange()).isEqualTo(new Range(new Position(5, start),
          new Position(5, start + member.length())));
        assertThat(problem.getMessage().getLeft()).contains("\"" + member + "\"");
      });
    } else {
      assertThat(getDiagnostics(document)).isEmpty();
    }
  }

  @ParameterizedTest
  @CsvSource({"ЭлементыФормы, Количество", "Controls, Count"})
  void ordinaryFormControlsRemainAvailableInThickClient(String items, String count) {
    var root = Path.of("src/test/resources/metadata/ordinaryForms");
    initServerContext(root);
    var form = registry.resolve("Форма.Справочник.Справочник1.Форма.ФормаЭлемента (модуль)").orElseThrow();
    var collection = registry.getMembers(form, FileType.BSL).stream().filter(member -> member.matches(items))
      .findFirst().orElseThrow().returnTypes().refs().iterator().next();
    var method = registry.getMembers(collection, FileType.BSL).stream().filter(member -> member.matches(count))
      .findFirst().orElseThrow();
    assertThat(method.metadata().availabilities())
      .contains(com.github._1c_syntax.bsl.languageserver.types.model.Availability.THICK_CLIENT)
      .doesNotContain(com.github._1c_syntax.bsl.languageserver.types.model.Availability.THIN_CLIENT);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Ссылка", "Номер", "Дата"})
  void managedDocumentPropertiesAreAvailableInThinClient(String member) {
    initServerContext(ROOT);
    var document = TestUtils.getDocumentContext(
      ROOT.resolve("Documents/Документ1/Forms/ФормаДокумента/Ext/Form/Module.bsl").toUri(),
      "&НаКлиенте\nПроцедура Проверка()\n  Результат = Объект." + member + ";\nКонецПроцедуры\n", context);
    enableThinClient();
    assertThat(getDiagnostics(document)).isEmpty();
  }

  @Test
  void managedRegisterRowsAreAvailableInThinClient() {
    initServerContext(ROOT);
    var document = TestUtils.getDocumentContext(
      ROOT.resolve("InformationRegisters/РегистрСведений1/Forms/ФормаНабораЗаписей/Ext/Form/Module.bsl").toUri(),
      "&НаКлиенте\nПроцедура Проверка()\n  Результат = НаборЗаписей[0].Справочник1;\nКонецПроцедуры\n", context);
    enableThinClient();
    assertThat(getDiagnostics(document)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"ДокументОбъект.Документ1, Ссылка, ''", "РегистрСведенийНаборЗаписей.РегистрСведений1, Добавить, ()",
    "Controls, Count, ()", "Controls, Количество, ()"})
  void rawDomainValuesRemainUnavailableInThinClient(String type, String member, String suffix) {
    initServerContext(ROOT);
    var document = TestUtils.getDocumentContext(
      ROOT.resolve("Documents/Документ1/Forms/ФормаДокумента/Ext/Form/Module.bsl").toUri(),
      "// Параметры:\n//  Значение - " + type
        + "\n&НаКлиенте\nПроцедура Проверка(Значение)\n  Результат = Значение."
        + member + suffix + ";\nКонецПроцедуры\n", context);
    enableThinClient();
    assertThat(getDiagnostics(document)).singleElement()
      .satisfies(problem -> assertThat(problem.getMessage().getLeft()).contains("\"" + member + "\""));
  }

  private void enableThinClient() {
    var options = new HashMap<>(diagnosticInstance.getInfo().getDefaultConfiguration());
    options.replaceAll((name, value) -> "off");
    options.put("checkThinClient", "on");
    diagnosticInstance.configure(options);
  }

  @ParameterizedTest
  @CsvSource({"Метаданные, НайтиПоТипу, ПолноеИмя, true", "Metadata, FindByType, FullName, true",
    "Метаданные, НайтиПоТипу, Имя, false", "Metadata, FindByType, Name, false",
    "Метаданные, НайтиПоТипу, ПредставлениеОбъекта, false", "Metadata, FindByType, ObjectPresentation, false"})
  void metadataFoundByTypeMembersAreAvailableOnServer(String metadata, String find, String name, boolean method) {
    initServerContext(ROOT);
    var line = "  Name = %s.%s(ValueType).%s%s;".formatted(metadata, find, name, method ? "()" : "");
    var document = TestUtils.getDocumentContext(
      ROOT.resolve("Catalogs/Справочник1/Forms/ФормаСписка/Ext/Form/Module.bsl").toUri(),
      "&AtServer\nProcedure Caller(ValueType)\n" + line + "\nEndProcedure\n", context);
    var options = new HashMap<>(diagnosticInstance.getInfo().getDefaultConfiguration());
    options.replaceAll((option, value) -> "off");
    options.put("checkServer", "on");
    diagnosticInstance.configure(options);

    var targets = types.membersAt(document, new Position(2, line.lastIndexOf(name)));
    assertThat(targets).isNotEmpty();
    var details = targets.stream().map(target -> target.owner() + ": member="
      + target.descriptor().metadata().availabilities() + ", type="
      + (target.owner() == null ? "unknown" : registry.getTypeMetadata(target.owner(), FileType.BSL).availabilities()))
      .toList();

    assertThat(getDiagnostics(document)).as("targets=%s", details).isEmpty();
  }
}
