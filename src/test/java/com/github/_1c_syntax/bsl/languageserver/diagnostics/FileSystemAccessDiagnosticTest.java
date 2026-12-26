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
import com.github._1c_syntax.bsl.languageserver.types.model.BilingualString;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberDescriptor;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.registry.PlatformTypesProvider;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypePackProvider.TypeDecl;
import com.github._1c_syntax.bsl.languageserver.types.registry.TypeRegistry;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.types.ModuleType;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Range;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

@Import(FileSystemAccessDiagnosticTest.PlatformFixture.class)
class FileSystemAccessDiagnosticTest extends AbstractDiagnosticTest<FileSystemAccessDiagnostic> {
  @Autowired
  private TypeRegistry typeRegistry;

  FileSystemAccessDiagnosticTest() {
    super(FileSystemAccessDiagnostic.class);
  }

  @Test
  void test() {

    List<Diagnostic> diagnostics = getDiagnostics();

    assertThat(diagnostics, true)
      .hasRange(1, 15, 35)
      .hasRange(2, 15, 41)
      .hasRange(3, 15, 31)
      .hasRange(4, 15, 31)
      .hasRange(5, 15, 38)
      .hasRange(6, 15, 38)
      .hasRange(7, 15, 33)
      .hasRange(8, 15, 44)
      .hasRange(9, 15, 44)
      .hasRange(10, 15, 41)
      .hasRange(11, 15, 41)
      .hasRange(12, 15, 45)
      .hasRange(13, 15, 41)
      .hasRange(14, 15, 56)
      .hasRange(19, 15, 41)
      .hasRange(24, 15, 26)

      .hasRange(29, 4, 17)
      .hasRange(30, 4, 18)
      .hasRange(34, 4, 19)
      .hasRange(36, 4, 19)
      .hasRange(37, 4, 17)
      .hasRange(38, 4, 18)
      .hasRange(39, 4, 16)
      .hasSize(23)
    ;
  }

  @Test
  void testConfigure() {

    Map<String, Object> configuration = diagnosticInstance.info.getDefaultConfiguration();
    configuration.put("globalMethods", "ЗначениеВФайл");
    configuration.put("newExpression", "File");
    diagnosticInstance.configure(configuration);

    List<Diagnostic> diagnostics = getDiagnostics();

    assertThat(diagnostics, true)
      .hasRange(1, 15, 35)
      .hasRange(29, 4, 17)
      .hasSize(2);
  }

  @Test
  void resolvesBilingualTypesAtEachCall() {
    var diagnostics = analyze("""
      Процедура Проверка(ЗаписьHTML, Путь)
        ЗаписьHTML.ОткрытьФайл(Путь);
        Значение = Новый ЗаписьHTML;
        Значение.ОткрытьФайл(Путь);
        Значение.УстановитьСтроку();
        Значение = Новый Структура;
        Значение.ОткрытьФайл(Путь);
        Значение = New HTMLReader;
        Значение.oPeNfIlE(Путь);
        ЧтениеHTML.ОткрытьФайл(Путь);
      КонецПроцедуры
      """);

    assertRanges(diagnostics,
      Ranges.create(2, 13, 29),
      Ranges.create(3, 11, 22),
      Ranges.create(7, 13, 27),
      Ranges.create(8, 11, 19));
    assertThat(diagnostics.get(1).getMessage().getLeft()).contains("ЗаписьHTML.ОткрытьФайл");
    assertThat(diagnostics.get(3).getMessage().getLeft()).contains("ЧтениеHTML.oPeNfIlE");
  }

  @Test
  void skipsMixedAndUnknownReceivers() {
    var diagnostics = analyze("""
      Процедура Проверка(Условие, НеизвестныйТип, Путь)
        Если Условие Тогда
          Приемник = Новый HTMLWriter;
        Иначе
          Приемник = Новый Структура;
        КонецЕсли;
        Приемник.ОткрытьФайл(Путь);
        Если Условие Тогда
          Приемник = Новый HTMLWriter;
        Иначе
          Приемник = НеизвестныйТип;
        КонецЕсли;
        Приемник.ОткрытьФайл(Путь);
        Если Условие Тогда
          ЧастичныйТип = Новый HTMLWriter;
        КонецЕсли;
        ЧастичныйТип.ОткрытьФайл(Путь);
        Приемник = ?(Условие, Новый HTMLWriter, НеизвестныйТип);
        Приемник.ОткрытьФайл(Путь);
        Контейнер = ?(Условие, Новый Структура("Поле", Новый HTMLWriter), НеизвестныйТип);
        Контейнер.Поле.ОткрытьФайл(Путь);
        Если ТипЗнч(Приемник) = Тип("ЗаписьHTML") Тогда
          Приемник.ОткрытьФайл(Путь);
        КонецЕсли;
      КонецПроцедуры
      """);

    assertRanges(diagnostics,
      Ranges.create(2, 15, 31),
      Ranges.create(8, 15, 31),
      Ranges.create(14, 19, 35),
      Ranges.create(17, 24, 40),
      Ranges.create(19, 49, 65),
      Ranges.create(22, 13, 24));
  }

  @Test
  void skipsAFieldWithAnUnknownValueInAnotherBranch() {
    var diagnostics = analyze("""
      Процедура Проверка(Условие, НеизвестноеЗначение, Путь)
        Первый = Новый Структура("Поле", Новый HTMLWriter);
        Второй = Новый Структура("поле", НеизвестноеЗначение);
        Контейнер = ?(Условие, Первый, Второй);
        Контейнер.Поле.ОткрытьФайл(Путь);
        Первый.Поле.ОткрытьФайл(Путь);
      КонецПроцедуры
      """);

    assertRanges(diagnostics, Ranges.create(1, 35, 51), Ranges.create(5, 14, 25));
  }

  @Test
  void skipsAFieldWithoutRefinementInAnotherStructure() {
    var diagnostics = analyze("""
      // Параметры:
      //   Другой - Структура
      Процедура Проверка(Условие, Другой, Путь)
        Известный = Новый Структура("Поле", Новый HTMLWriter);
        Контейнер = ?(Условие, Известный, Другой);
        Контейнер.Поле.ОткрытьФайл(Путь);
        Известный.Поле.ОткрытьФайл(Путь);
      КонецПроцедуры
      """);

    assertRanges(diagnostics, Ranges.create(3, 38, 54), Ranges.create(6, 17, 28));
  }

  @Test
  void skipsAFieldWithAnUnresolvedLazyRefinementInAnotherBranch() {
    var diagnostics = analyze("""
      Функция НеизвестныйТип(Значение)
        Возврат Значение;
      КонецФункции

      // Параметры:
      //   Другой - Структура:
      //    * Поле - см. НеизвестныйТип
      Процедура Проверка(Условие, Другой, Путь)
        Известный = Новый Структура("Поле", Новый HTMLWriter);
        Контейнер = ?(Условие, Известный, Другой);
        Контейнер.Поле.ОткрытьФайл(Путь);
        Известный.Поле.ОткрытьФайл(Путь);
      КонецПроцедуры
      """);

    assertRanges(diagnostics, Ranges.create(8, 38, 54), Ranges.create(11, 17, 28));
  }

  @Test
  void checksOnlyProvenFieldTypesAfterRootNarrowing() {
    var diagnostics = analyze("""
      Процедура Проверка(Флаг, НеизвестныйТип, Путь)
        Полный = Новый Структура("Поле", Новый HTMLWriter);
        Частичный = ?(Флаг, Полный, НеизвестныйТип);
        Если ТипЗнч(Частичный) = Тип("Структура") Тогда
          Частичный.Поле.ОткрытьФайл(Путь);
        КонецЕсли;
        Если ТипЗнч(Полный) = Тип("Структура") Тогда
          Полный.Поле.ОткрытьФайл(Путь);
        КонецЕсли;
      КонецПроцедуры
      """);

    assertRanges(diagnostics, Ranges.create(1, 35, 51), Ranges.create(7, 16, 27));
  }

  @Test
  void checksOnlyProvenTypesOfFunctionReturns() {
    var diagnostics = analyze("""
      Функция СоздатьЗапись(Флаг, Значение)
        Если Флаг Тогда
          Возврат Новый HTMLWriter;
        Иначе
          Возврат Значение;
        КонецЕсли;
      КонецФункции
      Функция СоздатьИлиПрервать(Флаг)
        Если Флаг Тогда
          Возврат Новый HTMLWriter;
        Иначе
          ВызватьИсключение "Нет писателя";
        КонецЕсли;
      КонецФункции

      Процедура Проверка(Флаг, Значение, Путь)
        СоздатьЗапись(Флаг, Значение).ОткрытьФайл(Путь);
        СоздатьИлиПрервать(Флаг).ОткрытьФайл(Путь);
      КонецПроцедуры
      """);

    assertRanges(diagnostics, Ranges.create(2, 12, 28), Ranges.create(9, 12, 28), Ranges.create(17, 27, 38));
  }

  @Test
  void needsTheMethodInPlatformMetadata() {
    var writer = typeRegistry.resolve("HTMLWriter").orElseThrow();
    typeRegistry.registerMemberSuppression(writer, List.of("ОткрытьФайл", "OpenFile"), FileType.BSL);

    assertRanges(analyze("""
      Объект = Новый HTMLWriter;
      Объект.OpenFile("test.html");
      """), Ranges.create(0, 9, 25));
  }

  @Test
  void distinguishesFileAndMemoryOverloads() {
    var diagnostics = analyze("""
      Процедура Проверка(НеизвестныйТип)
        Путь = "test.txt";
        Поток = Новый ПотокВПамяти;
        Текст = Новый ТекстовыйДокумент;
        Текст.Записать(Путь);
        Текст.Write(Поток);
        Текст.Записать(НеизвестныйТип);
        Текст.Read("test.txt");
        Поток.Записать(Буфер, 0, 1);
        Данные = Новый ДвоичныеДанные(Путь);
        Данные.НачатьЗапись(Оповещение, Путь);
        Данные.BeginWrite(Оповещение, Поток);
        Поток = Новый ФайловыйПоток(Путь);
        Поток.Записать(Буфер, 0, 1);
        Данные.Write(Поток);
      КонецПроцедуры
      """);

    assertRanges(diagnostics,
      Ranges.create(4, 8, 16),
      Ranges.create(7, 8, 12),
      Ranges.create(9, 11, 37),
      Ranges.create(10, 9, 21),
      Ranges.create(12, 10, 35),
      Ranges.create(13, 8, 16),
      Ranges.create(14, 9, 14));
  }

  @Test
  void matchesConfiguredNamesInCallsOnly() {
    var options = diagnosticInstance.getInfo().getDefaultConfiguration();
    options.put("globalMethods", "ВыполнитьКомандуОСБезПоказаЧерногоОкна|УправлениеПриложениями\\.(Запустить|Вернуть)");
    diagnosticInstance.configure(options);

    var diagnostics = analyze("""
      Процедура Проверка()
        ВыполнитьКомандуОСБезПоказаЧерногоОкна();
        УправлениеПриложениями.ЗАПУСТИТЬ();
        Результат = управлениеприложениями.Вернуть();
        ДругойМодуль.Запустить();
        Запустить();
        Результат = "УправлениеПриложениями.Запустить()";
        // УправлениеПриложениями.Запустить();
        Значение.УправлениеПриложениями.Запустить();
        Получить().Запустить();
        УправлениеПриложениями.Проверить();
        УдалитьФайлы(Путь);
      КонецПроцедуры
      """);

    assertRanges(diagnostics,
      Ranges.create(1, 2, 40),
      Ranges.create(2, 25, 34),
      Ranges.create(3, 37, 44));
    assertThat(diagnostics.get(2).getMessage().getLeft()).contains("управлениеприложениями.Вернуть");
  }

  @Test
  void checksAFormModuleWithConfigurationMetadata() {
    var root = Path.of("src/test/resources/metadata/designer");
    initServerContext(root);
    var uri = root.resolve("Documents/Документ1/Forms/ФормаДокумента/Ext/Form/Module.bsl").toUri();
    var document = TestUtils.getDocumentContext(uri, """
      &НаКлиенте
      Процедура Проверка()
        Текст = Новый TextDocument;
        Текст.Write("test.txt");
        ОбщегоНазначения.ЗначениеВМассиве(Текст);
      КонецПроцедуры

      &НаСервереБезКонтекста
      Процедура ПроверкаНаСервере()
        ДанныеДокумента = Документы.Документ1.СоздатьДокумент();
        ДанныеДокумента.Записать();
      КонецПроцедуры
      """, context);
    var options = diagnosticInstance.getInfo().getDefaultConfiguration();
    options.put("globalMethods", "ОбщегоНазначения\\.ЗначениеВМассиве");
    diagnosticInstance.configure(options);

    assertThat(document.getModuleType()).isEqualTo(ModuleType.FormModule);
    var diagnostics = getDiagnostics(document);
    assertRanges(diagnostics, Ranges.create(3, 8, 13), Ranges.create(4, 19, 35));
    assertThat(diagnostics.get(0).getMessage().getLeft()).contains("ТекстовыйДокумент.Write");
  }

  private List<Diagnostic> analyze(String text) {
    return getDiagnostics(TestUtils.getDocumentContext(text, context));
  }

  private static void assertRanges(List<Diagnostic> diagnostics, Range... ranges) {
    assertThat(diagnostics).extracting(Diagnostic::getRange).containsExactly(ranges);
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class PlatformFixture {
    @Bean
    PlatformTypesProvider fileAccessPlatformTypes() {
      return new PlatformTypesProvider() {
        @Override
        public FileType getFileType() {
          return FileType.BSL;
        }

        @Override
        public List<TypeDecl> getTypes() {
          var openFile = member("ОткрытьФайл", "OpenFile");
          var write = member("Записать", "Write");
          return List.of(
            type("ЗаписьHTML", "HTMLWriter", openFile, member("УстановитьСтроку", "SetString")),
            type("ЧтениеHTML", "HTMLReader", openFile),
            type("ТекстовыйДокумент", "TextDocument", write, member("Прочитать", "Read")),
            type("ДвоичныеДанные", "BinaryData", write, member("НачатьЗапись", "BeginWrite")),
            type("ПотокВПамяти", "MemoryStream", write),
            type("ФайловыйПоток", "FileStream", write));
        }
      };
    }

    private static MemberDescriptor member(String ru, String en) {
      return MemberDescriptor.method(ru).withBilingualName(BilingualString.of(ru, en));
    }

    private static TypeDecl type(String ru, String en, MemberDescriptor... members) {
      return new TypeDecl(TypeKind.PLATFORM, BilingualString.of(ru, en), List.of(members), "",
        List.of(), List.of(), false, false, "", "", List.of(), false);
    }
  }
}
