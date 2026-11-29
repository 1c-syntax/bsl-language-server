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
package com.github._1c_syntax.bsl.languageserver.architecture;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Сторож канонических реализаций: рецепт, у которого есть единственный владелец, не должен
 * появляться в исходниках заново. Каждый случай — образец кода, который был сведён к
 * каноническому помощнику, и файлы, где этот образец и есть реализация.
 * <p>
 * Проверка текстовая и намеренно узкая: образец описывает именно ту запись, что была
 * скопирована, а не всё семантически похожее, — ложные срабатывания ценнее не делать, чем
 * ловить всё. Новый канонический помощник с риском повторной копии — новый случай здесь.
 */
class CanonicalImplementationsTest {

  private static final Path SOURCES = Path.of("src/main/java/com/github/_1c_syntax/bsl/languageserver");
  private static final Path TEST_SOURCES = Path.of("src/test/java/com/github/_1c_syntax/bsl/languageserver");

  /**
   * Образец и его владельцы.
   *
   * @param canonical каноническая реализация — что использовать вместо копии.
   * @param pattern   запись копии.
   * @param owners    файлы (относительно корня пакета), где запись — сама реализация.
   */
  record Case(String canonical, Pattern pattern, Set<String> owners) {
    @Override
    public String toString() {
      return canonical;
    }
  }

  static Stream<Case> cases() {
    return Stream.of(
      new Case("TypeRef.UNDEFINED",
        Pattern.compile("new TypeRef\\(TypeKind\\.PRIMITIVE, \"Неопределено\"\\)"),
        Set.of("types/model/TypeRef.java")),
      new Case("MemberDescriptor.returnType()",
        Pattern.compile("\\.returnTypes\\(\\)\\.refs\\(\\)\\.stream\\(\\)\\.findFirst\\(\\)\\.orElse\\(TypeRef\\.UNKNOWN\\)"),
        Set.of()),
      new Case("MethodSymbol.getParameterDefinition(name)",
        Pattern.compile("getParameters\\(\\)\\.stream\\(\\)\\s*\\.filter\\(\\w+ -> \\w+\\.getName\\(\\)\\.equalsIgnoreCase"),
        Set.of("context/symbol/MethodSymbol.java")),
      new Case("TypeRegistry.findSpecialization(generic, argument)",
        Pattern.compile("resolve\\(TypeRef\\.specialize\\("),
        // PlaceholderBinder проверяет существование под произвольным набором подстановок
        Set.of("types/registry/TypeRegistry.java", "types/registry/PlaceholderBinder.java")),
      new Case("TypeRegistry.registerConfigurationType(ru, en)",
        Pattern.compile("registerConfigurationType\\(\\w+\\);\\s*(if \\([^\\n]*\\) \\{\\s*)?\\w+\\.registerConfigurationTypeAlias"),
        Set.of()),
      new Case("DiagnosticInfosFactory.createDiagnosticInfos",
        Pattern.compile("new DiagnosticInfo\\("),
        Set.of("diagnostics/infrastructure/DiagnosticInfosFactory.java")),
      new Case("ReportFile.commit(reportName)",
        Pattern.compile("report saved to"),
        Set.of("reporters/ReportFile.java")),
      new Case("CompletionPriority.Fold",
        Pattern.compile("available \\|= \\w+ != UNAVAILABLE"),
        Set.of("completion/CompletionPriority.java")),
      new Case("ParameterDescriptor.withTypes",
        Pattern.compile("new ParameterDescriptor\\(\\w+\\.bilingualName\\(\\),"),
        Set.of()),
      new Case("SignatureDescriptor.withReturnTypes",
        // Без смежных квантификаторов ([^;]* и \w+ перед точкой): иначе откат сверхлинеен
        Pattern.compile("new SignatureDescriptor\\(\\w+\\.parameters\\(\\),[^;]*\\.bilingualDescription\\(\\), \\w+\\.metadata\\(\\)\\)"),
        Set.of()),
      new Case("FormPlatformTypes.namedProperties",
        Pattern.compile("withBilingualName\\(FormPlatformTypes\\.neutral\\([^)]*\\)\\)\\s*"
          + "\\.withBilingualDescription\\(FormPlatformTypes\\.bilingual\\("),
        Set.of()),
      new Case("CollectionReturnsSpecializer.registerCollection",
        Pattern.compile(
          "registerDefaultElementTypes\\([^;]*;\\s*\\w+\\.inheritCollectionTraits\\([^;]*;[^}]*CollectionReturnsSpecializer\\.register\\("),
        Set.of("types/registry/CollectionReturnsSpecializer.java")),
      new Case("SymbolTree.getEnclosingMethodSymbol(node)",
        Pattern.compile("getAncestor(OrSelf)?ByRuleIndex\\([^;]*RULE_sub\\)"),
        // Сама реализация; вычислитель переменных строит дерево и спросить его ещё не может
        Set.of("context/symbol/SymbolDeclarationRanges.java", "context/computer/VariableSymbolComputer.java")),
      new Case("TypeRegistry.findMember(type, kind, name, fileType)",
        // вид — и параметром, и константой перечисления (MemberKind.METHOD)
        Pattern.compile("\\.kind\\(\\) == [\\w.]+ && \\w+\\.matches\\("),
        Set.of("types/registry/MemberLookupSession.java")),
      new Case("QuickFixProvider.fixEach",
        Pattern.compile("QuickFixProvider\\.createCodeActions\\("),
        // Правки, общие для нескольких замечаний: слияние диапазонов, перенос методов в область
        Set.of("diagnostics/EmptyRegionDiagnostic.java", "diagnostics/EventHandlerOutsideEventRegionDiagnostic.java")),
      new Case("WorkspaceFolderDto.listOf(snapshot)",
        Pattern.compile("fromSnapshot\\(\\w+\\)\\.stream\\(\\)"),
        Set.of("mcp/dto/WorkspaceFolderDto.java")),
      new Case("AutumnComponentInferencer.injectionCandidates",
        Pattern.compile("getConstructor\\(\\)\\.ifPresent\\(\\w+ ->\\s*\\w+\\.getParameters\\(\\)"),
        Set.of("types/oscript/autumn/AutumnComponentInferencer.java")),
      new Case("ParameterDescriptor.of(definition, types)",
        Pattern.compile("\\w+\\.description\\(\\);\\s*if \\(\\w+ == null \\|\\| \\w+\\.isBlank\\(\\)\\)"),
        Set.of("types/model/ParameterDescriptor.java")),
      new Case("TypeSet.label(displayName)",
        Pattern.compile("\\.refs\\(\\)\\.stream\\(\\)[^;]*joining\\(\" \\| \"\\)"),
        Set.of("types/model/TypeSet.java")),
      new Case("Keywords (двуязычные ключевые слова)",
        // ключи ресурсов, переводящие ключевое слово: свёрнутый текст, сигнатуры в hover
        Pattern.compile("\"(procedure|function|region|new)Keyword\"|_KEY = \"(procedure|function|export|val|var)\""),
        Set.of()),
      new Case("AbstractRunTestsCodeLensSupplier.runnerCommand",
        // формат аргумента команды клиента «вставить текст в терминал»
        Pattern.compile("Map\\.of\\(\"text\", "),
        Set.of("codelenses/AbstractRunTestsCodeLensSupplier.java")),
      new Case("Trees.findInnermostEnclosing(tree, position, type)",
        // перебор всех узлов правила с проверкой «содержит позицию» — ручной поиск охватывающего
        Pattern.compile("for \\(var \\w+ : \\w+\\) \\{\\s*if \\(\\w+ instanceof [\\w.]+ \\w+\\s*&& Ranges\\.containsPosition\\("),
        Set.of()),
      new Case("MethodSymbol.hasAnnotation(kind)",
        Pattern.compile("\\.map\\(Annotation::getKind\\)\\s*\\.anyMatch\\(\\w+ -> \\w+ == "),
        Set.of()),
      new Case("cli.ParallelFiles.forEach",
        Pattern.compile("new ProgressBarBuilder\\(\\)"),
        Set.of("cli/ParallelFiles.java")),
      new Case("lsp.FileUris.isGone(uri)",
        // «файла документа больше нет на диске» — одно правило для URI вне файловой системы
        Pattern.compile("Files\\.notExists\\("),
        Set.of("lsp/FileUris.java")),
      new Case("SymbolTree.getMethodSymbolAtPosition / getEnclosingMethodSymbol",
        // перебор всех методов с проверкой «диапазон содержит позицию»
        Pattern.compile("for \\(var \\w+ : [\\w.()]*getMethods\\(\\)\\) \\{\\s*(var \\w+ = [^;]*;\\s*)?"
          + "if \\(Ranges\\.containsPosition\\("),
        Set.of()),
      new Case("@Slf4j (Lombok, поле LOGGER из lombok.config)",
        // журнал заводится аннотацией; ArchUnit ручной логгер не отличит — Lombok порождает тот же вызов
        Pattern.compile("LoggerFactory\\.getLogger\\("),
        Set.of()),
      new Case("DocumentContext.findAst()",
        // «дерево разбора, если у документа есть текст» — перехват исключения вокруг getAst()
        Pattern.compile("try \\{\\s*return \\w+\\.getAst\\(\\);\\s*\\} catch"),
        Set.of()),
      new Case("types.registry.BuiltinResources.open",
        // встроенный ресурс classpath: выбор загрузчика классов — в одном месте
        Pattern.compile("new ClassPathResource\\("),
        Set.of("types/registry/BuiltinResources.java")),
      new Case("configuration.Resources (локализованные строки)",
        // бандл ресурсов: UTF-8 и интернирование строк — в одном месте
        Pattern.compile("ResourceBundle\\.getBundle\\("),
        Set.of("configuration/Resources.java")),
      new Case("diagnostics.info.DiagnosticInfo (метаданные диагностики)",
        // аннотацию метаданных читает только DiagnosticInfo, остальные спрашивают его
        Pattern.compile("getAnnotation\\(DiagnosticMetadata\\.class\\)"),
        Set.of("diagnostics/info/DiagnosticInfo.java")),
      new Case("hover.BslCodeBlock.of (блок кода 1С во всплывающей подсказке)",
        // ограда блока кода с языком bsl: одно написание для всего markdown подсказок
        Pattern.compile("\"[^\"\\n]*```bsl"),
        Set.of("hover/BslCodeBlock.java")),
      new Case("ConfigurationFiles.*_PATH_PLACEHOLDER",
        // свойство пути к файлу конфигурации и его умолчание — одно написание
        Pattern.compile("\\$\\{app\\.(globalC|c)onfiguration\\.path"),
        Set.of("configuration/ConfigurationFiles.java")),
      new Case("SupplierParameters.setting(…, type) (настройка поставщика ожидаемого типа)",
        // значение другого типа отбрасывается в одном месте, а не фильтром у каждого читателя
        Pattern.compile("SupplierParameters\\.setting\\([^;]*\\)\\s*\\.filter\\("),
        Set.of()),
      new Case("CompilationContextResolver.usesFormDirectives (правила директив управляемой формы)",
        // «модуль обычной формы» в диагностиках директив — отрицание канонического предиката
        Pattern.compile("getFormType\\(\\) != FormType\\.MANAGED"),
        Set.of()),
      new Case("MdoPropertyAccessors.name (имя объекта метаданных по ссылке)",
        // последний сегмент mdoRef — одно правило, а не разбор строки у каждого регистратора
        Pattern.compile("[mM]doRef\\w*\\.lastIndexOf\\('\\.'\\)"),
        Set.of("types/registry/MdoPropertyAccessors.java")),
      new Case("SynchronousMethod",
        Pattern.compile("(?iu)НачатьПомещениеФайла"),
        Set.of("diagnostics/SynchronousMethod.java")),
      new Case("ClientCapabilitiesHolder (возможности и сведения о клиенте)",
        // initialize сохраняет их в держатель; остальные читают держатель, а не параметры события
        Pattern.compile("InitializeParams::get(?:Capabilities|ClientInfo)|getParams\\(\\)\\.get(?:Capabilities|ClientInfo)"),
        Set.of("lsp/BSLLanguageServer.java"))
    );
  }

  /**
   * Случаи для тестового кода: помощники тестов, копии которых уже расходились.
   */
  static Stream<Case> testCases() {
    return Stream.of(
      new Case("TestUtils.positionAt / TestUtils.positionOf",
        // смещение → позиция: номер строки через split (у позиции в начале строки без -1 он на
        // единицу меньше) либо начало строки поиском перевода строки назад — правило перевода одно
        Pattern.compile("split\\(\"\\\\n\"(, -1)?\\)\\.length - 1|lastIndexOf\\('\\\\n'"),
        Set.of("util/TestUtils.java")),
      new Case("SemanticTokensTestHelper (разбор и сверка семантических токенов в тестах)",
        // свой разобранный токен рядом с общим помощником расходится с ним в сравнении
        Pattern.compile("record DecodedToken\\("),
        Set.of("util/SemanticTokensTestHelper.java")),
      new Case("EventHandlerResolverStubs.eventHandlersAreMethodsWithContract (мок резолвера обработчиков)",
        // «обработчик — метод с контрактом» у мока: одно правило, а не копия в каждом тесте
        Pattern.compile("\\.isEventHandler\\([^;]*\\)\\)\\s*\\.thenAnswer\\("),
        Set.of("util/EventHandlerResolverStubs.java")),
      new Case("TestUtils.positionOfLastSegmentOfRhs (каретка на последнем сегменте правой части)",
        // точка внутри строкового литерала не делит цепочку: правило обхода литерала — одно
        Pattern.compile("inLiteral = ![i]nLiteral"),
        Set.of("util/TestUtils.java")),
      new Case("@CleanupContext… (лёгкая очистка рабочих областей вместо пересоздания контекста)",
        // @DirtiesContext уничтожает общий контекст, и следующий класс поднимает его заново.
        // Оправдан, если класс меняет синглтоны (глобальная конфигурация, сведения о клиенте) или
        // поднимает свою конфигурацию контекста. Десять тестов диагностик ждут ишью #5047: без
        // пересоздания контекста остаются рабочие папки с удалённым каталогом.
        Pattern.compile("(?m)^@DirtiesContext"),
        Set.of(
          "aop/measures/MeasuresSubsystemTest.java", "aop/measures/MeasureCollectorTest.java",
          "types/oscript/OScriptLibraryFileSystemWatcherTest.java",
          "configuration/watcher/ConfigurationFileSystemWatcherTest.java", "cli/VersionCommandTest.java",
          "documentlink/DiagnosticDescriptionDocumentLinkSupplierTest.java",
          "providers/CodeLensProviderTest.java", "providers/InlayHintRefreshTest.java",
          "providers/SemanticTokensRefreshTest.java",
          "diagnostics/CachedPublicDiagnosticTest.java",
          "diagnostics/ExecuteExternalCodeInCommonModuleDiagnosticTest.java",
          "diagnostics/MetadataObjectNameLengthDiagnosticTest.java",
          "diagnostics/MissingEventSubscriptionHandlerDiagnosticTest.java",
          "diagnostics/NonStandardRegionDiagnosticTest.java", "diagnostics/OrdinaryAppSupportDiagnosticTest.java",
          "diagnostics/TimeoutsInExternalResourcesDiagnosticTest.java",
          "diagnostics/UsingModalWindowsDiagnosticTest.java", "diagnostics/UsingSynchronousCallsDiagnosticTest.java",
          "diagnostics/WrongDataPathForFormElementsDiagnosticTest.java"))
    );
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void copiedRecipeDoesNotReappearOutsideItsOwner(Case recipe) throws IOException {
    assertNoCopies(SOURCES, recipe);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("testCases")
  void copiedTestRecipeDoesNotReappearOutsideItsOwner(Case recipe) throws IOException {
    assertNoCopies(TEST_SOURCES, recipe);
  }

  private static void assertNoCopies(Path root, Case recipe) throws IOException {
    try (var files = Files.walk(root)) {
      var offenders = files
        .filter(file -> file.toString().endsWith(".java"))
        .filter(file -> !recipe.owners().contains(root.relativize(file).toString().replace('\\', '/')))
        .filter(file -> recipe.pattern().matcher(read(file)).find())
        .map(file -> root.relativize(file).toString())
        .toList();

      assertThat(offenders)
        .as("копии рецепта вместо %s", recipe.canonical())
        .isEmpty();
    }
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
