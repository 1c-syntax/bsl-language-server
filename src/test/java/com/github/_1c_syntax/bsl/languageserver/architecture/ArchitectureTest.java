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

import com.github._1c_syntax.bsl.languageserver.codelenses.CodeLensSupplier;
import com.github._1c_syntax.bsl.languageserver.commands.CommandSupplier;
import com.github._1c_syntax.bsl.languageserver.context.DocumentContext;
import com.github._1c_syntax.bsl.languageserver.context.ServerContextProvider;
import com.github._1c_syntax.bsl.languageserver.diagnostics.BSLDiagnostic;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.inlayhints.InlayHintSupplier;
import com.github._1c_syntax.bsl.languageserver.lsp.BSLTextDocumentService;
import com.github._1c_syntax.bsl.languageserver.reporters.DiagnosticReporter;
import com.github._1c_syntax.utils.Absolute;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.dependencies.SliceAssignment;
import com.tngtech.archunit.library.dependencies.SliceIdentifier;
import org.eclipse.lsp4j.CodeActionContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Set;
import java.util.concurrent.Callable;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noCodeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMembers;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Архитектурные тесты на базе <a href="https://www.archunit.org/">ArchUnit</a>.
 * <p>
 * Фиксируют согласованные по коду конвенции (именование, обязательные аннотации, направление
 * зависимостей между слоями), чтобы новые классы не нарушали сложившуюся архитектуру незаметно.
 * Правила специально сформулированы так, чтобы проходить на текущем состоянии репозитория; если
 * для нового кода правило не подходит — обсуждайте смягчение правила, а не «обход» его.
 * <p>
 * Тесты не поднимают Spring-контекст и работают только со скомпилированными классами, поэтому
 * выполняются быстро. Классы тестов и сгенерированные {@code package-info} из анализа исключены.
 */
@AnalyzeClasses(
  packages = ArchitectureTest.ROOT_PACKAGE,
  importOptions = {ImportOption.DoNotIncludeTests.class, ArchitectureTest.DoNotIncludePackageInfo.class}
)
class ArchitectureTest {

  static final String ROOT_PACKAGE = "com.github._1c_syntax.bsl.languageserver";

  // --- Диагностики --------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule concrete_diagnostics_should_be_named_with_diagnostic_suffix = classes()
    .that().areAssignableTo(BSLDiagnostic.class)
    .and().areNotInterfaces()
    .and().doNotHaveModifier(JavaModifier.ABSTRACT)
    .should().haveSimpleNameEndingWith("Diagnostic")
    .because("конкретные диагностики именуются с суффиксом Diagnostic (XxxDiagnostic)");

  @ArchTest
  static final ArchRule concrete_diagnostics_should_be_annotated_with_metadata = classes()
    .that().areAssignableTo(BSLDiagnostic.class)
    .and().areNotInterfaces()
    .and().doNotHaveModifier(JavaModifier.ABSTRACT)
    .should().beAnnotatedWith(DiagnosticMetadata.class)
    .because("каждая конкретная диагностика обязана нести @DiagnosticMetadata "
      + "(её читает инфраструктура регистрации и i18n)");

  @ArchTest
  static final ArchRule abstract_diagnostics_should_be_named_with_abstract_prefix = classes()
    .that().areAssignableTo(BSLDiagnostic.class)
    .and().areNotInterfaces()
    .and().haveModifier(JavaModifier.ABSTRACT)
    .should().haveSimpleNameStartingWith("Abstract")
    .because("базовые (абстрактные) диагностики именуются с префиксом Abstract");

  @ArchTest
  static final ArchRule diagnostic_metadata_should_annotate_only_diagnostics = classes()
    .that().areAnnotatedWith(DiagnosticMetadata.class)
    .should().beAssignableTo(BSLDiagnostic.class)
    .because("@DiagnosticMetadata имеет смысл только на реализациях BSLDiagnostic");

  @ArchTest
  static final ArchRule diagnostics_should_reside_in_diagnostics_package = classes()
    .that().areAssignableTo(BSLDiagnostic.class)
    .should().resideInAPackage("..diagnostics..")
    .because("все реализации BSLDiagnostic живут в пакете diagnostics");

  // --- Стандартные потоки -------------------------------------------------------------------------
  // Никто не пишет в стандартные потоки stdout и stderr. Исключения — лишь места, где стандартный
  // поток нужен по протоколу или природе процесса. Это транспорт LSP в классе
  // LanguageServerLauncherConfiguration, транспорт MCP по stdio в классе McpStdioConfiguration,
  // аварийный fallback в классе ParentProcessWatcher на завершении процесса, когда логгер уже
  // недоступен, и гвард отладочного режима в MainApplication, срабатывающий в main() ещё до
  // конфигурации логирования (в stderr, чтобы не задеть stdout-канал LSP). Новый класс с такой
  // потребностью добавляется в список исключений осознанно, через ревью.

  /**
   * Обращение к {@code System.out}/{@code System.err} или вызов {@code printStackTrace()} — то же,
   * что {@code GeneralCodingRules.ACCESS_STANDARD_STREAMS}, но событие создаётся только на
   * нарушение. Библиотечное условие строит описание каждого обращения к полю и каждого вызова во
   * всём коде, чтобы потом обратить результат, и на полном прогоне в одной JVM исчерпывало кучу.
   */
  static final ArchCondition<JavaClass> STANDARD_STREAMS = new ArchCondition<>("access standard streams") {
    @Override
    public void check(JavaClass javaClass, ConditionEvents events) {
      javaClass.getFieldAccessesFromSelf().stream()
        .filter(access -> access.getTargetOwner().isEquivalentTo(System.class))
        .filter(access -> STANDARD_STREAM_FIELDS.contains(access.getName()))
        .forEach(access -> events.add(SimpleConditionEvent.satisfied(javaClass, access.getDescription())));
      javaClass.getMethodCallsFromSelf().stream()
        .filter(call -> call.getTargetOwner().isAssignableTo(Throwable.class))
        .filter(call -> call.getName().equals("printStackTrace") && call.getTarget().getRawParameterTypes().isEmpty())
        .forEach(call -> events.add(SimpleConditionEvent.satisfied(javaClass, call.getDescription())));
    }
  };

  private static final Set<String> STANDARD_STREAM_FIELDS = Set.of("out", "err");

  @ArchTest
  static final ArchRule no_classes_should_access_standard_streams = noClasses()
    .that().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".cli.lsp.LanguageServerLauncherConfiguration")
    .and().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".mcp.McpStdioConfiguration")
    .and().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".lsp.ParentProcessWatcher")
    .and().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".MainApplication")
    .should(STANDARD_STREAMS)
    .because("вывод в стандартные потоки допустим только в транспортных точках и аварийном "
      + "fallback из списка выше; остальной код пишет через slf4j");

  // --- Провайдеры ---------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule providers_should_be_named_with_provider_suffix = classes()
    .that().resideInAPackage("..providers..")
    .and().areTopLevelClasses()
    .should().haveSimpleNameEndingWith("Provider")
    .because("классы-возможности LSP в пакете providers именуются с суффиксом Provider");

  // --- Поставщики возможностей --------------------------------------------------------------------

  private static final DescribedPredicate<JavaClass> IMPLEMENT_FEATURE_SUPPLIER = DescribedPredicate.describe(
    "implement a project *Supplier interface",
    javaClass -> javaClass.getAllRawInterfaces().stream().anyMatch(type ->
      type.getSimpleName().endsWith("Supplier")
        && type.getPackageName().startsWith(ROOT_PACKAGE)
        && !type.isAnnotatedWith(FunctionalInterface.class)));

  @ArchTest
  static final ArchRule feature_suppliers_should_be_named_with_supplier_suffix = classes()
    .that(IMPLEMENT_FEATURE_SUPPLIER)
    .and().areNotInterfaces()
    .and().areNotAnonymousClasses()
    .should().haveSimpleNameEndingWith("Supplier")
    .because("поставщики возможностей провайдеров (линзы, подсказки, ссылки, действия, токены…) "
      + "именуются с суффиксом Supplier");

  @ArchTest
  static final ArchRule code_lens_suppliers_should_end_with_their_role_suffix =
    roleSuffixRule(CodeLensSupplier.class, CodeLensSupplier.CODE_LENS_SUPPLIER_SUFFIX);

  @ArchTest
  static final ArchRule inlay_hint_suppliers_should_end_with_their_role_suffix =
    roleSuffixRule(InlayHintSupplier.class, InlayHintSupplier.INLAY_HINT_SUPPLIER);

  @ArchTest
  static final ArchRule command_suppliers_should_end_with_their_role_suffix =
    roleSuffixRule(CommandSupplier.class, CommandSupplier.COMMAND_SUPPLIER_SUFFIX);

  /**
   * Идентификатор такого поставщика — имя класса без суффикса роли ({@code SupplierIds.of}); без
   * суффикса им становится полное имя класса, и ключ поставщика в {@code parameters} молча меняется.
   */
  private static ArchRule roleSuffixRule(Class<?> role, String roleSuffix) {
    return classes()
      .that().areAssignableTo(role)
      .and().areNotInterfaces()
      .should().haveSimpleNameEndingWith(roleSuffix)
      .because("идентификатор поставщика в настройке parameters — имя класса без суффикса "
        + roleSuffix + "; без суффикса им молча становится полное имя класса");
  }

  // --- Репортеры ----------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule reporters_should_be_named_with_reporter_suffix = classes()
    .that().areAssignableTo(DiagnosticReporter.class)
    .and().areNotInterfaces()
    .should().haveSimpleNameEndingWith("Reporter")
    .because("реализации DiagnosticReporter именуются с суффиксом Reporter "
      + "(классы данных отчётов — Report/Entry — не реализуют этот интерфейс)");

  // --- CLI-команды --------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule cli_commands_should_be_named_with_command_suffix = classes()
    .that().resideInAPackage("..cli..")
    .and().areAssignableTo(Callable.class)
    .should().haveSimpleNameEndingWith("Command")
    .because("подкоманды picocli в пакете cli именуются с суффиксом Command");

  // --- События ------------------------------------------------------------------------------------
  // Правило двунаправленное: «в пакете events лежат только события» и «события лежат только в events».

  @ArchTest
  static final ArchRule classes_in_events_packages_should_be_application_events = classes()
    .that().resideInAPackage("..events..")
    .and().areTopLevelClasses()
    .should().beAssignableTo(ApplicationEvent.class)
    .andShould().haveSimpleNameEndingWith("Event")
    .because("в пакетах events лежат только Spring ApplicationEvent с суффиксом Event");

  @ArchTest
  static final ArchRule application_events_should_reside_in_events_packages = classes()
    .that().areAssignableTo(ApplicationEvent.class)
    .and().areTopLevelClasses()
    .should().resideInAPackage("..events..")
    .because("каждый Spring ApplicationEvent должен лежать в пакете events");

  @ArchTest
  static final ArchRule classes_named_event_should_reside_in_events_packages = classes()
    .that().haveSimpleNameEndingWith("Event")
    .and().areTopLevelClasses()
    .should().resideInAPackage("..events..")
    .because("класс с суффиксом Event должен лежать в пакете events");

  // --- Конфигурация -------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule configuration_files_are_parsed_only_by_configuration_files = noClasses()
    .that().resideInAPackage(ROOT_PACKAGE + ".configuration")
    .and().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".configuration.ConfigurationFiles")
    .should().dependOnClassesThat().resideInAPackage("tools.jackson.databind..")
    .because("поиск и чтение файла конфигурации (порядок кандидатов, настройки маппера, политика "
      + "ошибок разбора) сосредоточены в ConfigurationFiles");

  // --- Обработка запросов LSP ---------------------------------------------------------------------
  // Обработчик запроса к документу — одно выражение через onDocument: поиск документа, ответ по
  // умолчанию и выполнение над его актуальным состоянием собраны там. Уведомления didChange/didClose
  // со своей блокировкой ищут документ сами.

  @ArchTest
  static final ArchRule text_document_requests_go_through_on_document = noCodeUnits()
    .that().areDeclaredIn(BSLTextDocumentService.class)
    .and().doNotHaveName("onDocument")
    .and().doNotHaveName("didChange")
    .and().doNotHaveName("didClose")
    .should(new ArchCondition<JavaCodeUnit>("искать документ через ServerContextProvider.getDocumentUnsafe") {
      @Override
      public void check(JavaCodeUnit codeUnit, ConditionEvents events) {
        codeUnit.getMethodCallsFromSelf().stream()
          .filter(call -> call.getTargetOwner().isEquivalentTo(ServerContextProvider.class))
          .filter(call -> call.getName().equals("getDocumentUnsafe"))
          .forEach(call -> events.add(SimpleConditionEvent.satisfied(codeUnit, call.getDescription())));
      }
    })
    .because("обработчик запроса к документу строится на BSLTextDocumentService.onDocument");

  // --- MCP ----------------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule mcp_client_paths_are_normalized_by_workspace_folders = noClasses()
    .that().resideInAPackage(ROOT_PACKAGE + ".mcp..")
    .and().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".mcp.McpWorkspaceFolders")
    .should().callMethod(Absolute.class, "uri", String.class)
    .orShould().callMethod(Absolute.class, "path", String.class)
    .because("строку от MCP-клиента (путь или URI, в том числе windows-вида file://D:\\…) разбирает "
      + "только McpWorkspaceFolders — свой разбор разъедется с регистрацией рабочих папок");

  // --- Code actions -------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule code_action_kind_filter_is_read_only_by_canonical_predicate = noClasses()
    .that().doNotHaveFullyQualifiedName(ROOT_PACKAGE + ".codeactions.CodeActionSupplier")
    .should().callMethod(CodeActionContext.class, "getOnly")
    .because("виды code action иерархичны (source включает source.fixAll): фильтр only проверяется "
      + "через CodeActionSupplier.isKindRequested, а не сравнением строк");

  // --- Кэши ---------------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule cacheable_methods_should_not_be_keyed_by_document_context = noMethods()
    .that().areAnnotatedWith(Cacheable.class)
    .should(new ArchCondition<JavaMethod>("принимать DocumentContext") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (method.getRawParameterTypes().stream().anyMatch(type -> type.isEquivalentTo(DocumentContext.class))) {
          events.add(SimpleConditionEvent.satisfied(method, method.getFullName() + " принимает DocumentContext"));
        }
      }
    })
    .because("DocumentContext равен другому по одному URI, поэтому @Cacheable-кэш по нему переживает "
      + "правку документа; кэш по документу строится на AbstractDocumentLifecycleClearableIndex");

  // --- Логирование --------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule no_classes_should_use_java_util_logging = noClasses()
    .should().dependOnClassesThat().resideInAPackage("java.util.logging..")
    .because("логирование ведётся через slf4j (Lombok @Slf4j), а не через java.util.logging");

  @ArchTest
  static final ArchRule no_classes_should_use_jackson_2 = noClasses()
    .should().dependOnClassesThat().resideInAnyPackage(
      "com.fasterxml.jackson.databind..", "com.fasterxml.jackson.core..")
    .because("JSON читается Jackson 3 (tools.jackson); у Jackson 3 под com.fasterxml.jackson "
      + "остались только аннотации — второй парсер JSON с другой политикой исключений не нужен");

  // --- Ядро анализа не знает о транспорте ---------------------------------------------------------
  // Модель и анализ кода (контекст и символы, типы, ссылки, граф потока, диагностики, индексы,
  // утилиты) пользуются словарём данных LSP4J — Position, Range, Diagnostic: это общая система
  // координат всех подсистем. Но о том, КАК результат уходит клиенту, они не знают: ни сервисов и
  // запуска LSP4J, ни веб/servlet-стека, ни MCP. Транспорт — в lsp/, websocket/, mcp/, cli/;
  // поэтому один и тот же анализ обслуживает LSP по stdio и websocket, MCP и пакетный analyze.

  static final String[] ANALYSIS_CORE = {
    ROOT_PACKAGE + ".cfg..", ROOT_PACKAGE + ".context..", ROOT_PACKAGE + ".diagnostics..",
    ROOT_PACKAGE + ".index..", ROOT_PACKAGE + ".references..", ROOT_PACKAGE + ".types..",
    ROOT_PACKAGE + ".utils.."
  };

  @ArchTest
  static final ArchRule analysis_core_is_transport_agnostic = noClasses()
    .that().resideInAnyPackage(ANALYSIS_CORE)
    .should().dependOnClassesThat().resideInAnyPackage(
      "org.eclipse.lsp4j.services..", "org.eclipse.lsp4j.launch..", "org.eclipse.lsp4j.websocket..",
      "org.springframework.web..", "org.springframework.boot.web..", "jakarta.servlet..",
      "io.modelcontextprotocol..", "org.springframework.ai..")
    .because("ядро анализа обслуживает все головы сервера (LSP stdio/websocket, MCP, CLI) и не "
      + "зависит от транспорта, которым результат уходит клиенту");

  @ArchTest
  static final ArchRule ehcache_stays_inside_infrastructure = noClasses()
    .that().resideOutsideOfPackage(ROOT_PACKAGE + ".infrastructure..")
    .should().dependOnClassesThat().resideInAPackage("org.ehcache..")
    .because("модуль объявляет свой кэш через EhcacheRegistrar (имя и типы), а менеджер, "
      + "персистентность и конфигурацию кэшей EhCache держит infrastructure");

  // --- События ------------------------------------------------------------------------------------

  @ArchTest
  static final ArchRule events_are_published_only_by_aspects = noClasses()
    .that().resideOutsideOfPackage(ROOT_PACKAGE + ".aop..")
    .should().callMethodWhere(DescribedPredicate.describe(
      "ApplicationEventPublisher.publishEvent",
      call -> "publishEvent".equals(call.getName())
        && call.getTargetOwner().isAssignableTo(ApplicationEventPublisher.class)))
    .because("событие публикуется аспектом по вызову метода-мутатора (EventPublisherAspect): "
      + "так оно уходит в контекст своей рабочей области и не теряется при новом мутаторе");

  // --- Слои и зависимости -------------------------------------------------------------------------
  // ПОЛНАЯ, БЕЗ ПРОБЕЛОВ карта разрешённых зависимостей между пакетами. Каждый пакет проекта —
  // отдельный слой, и для КАЖДОГО задан положительный whitelist «от чего он вправе зависеть»
  // (mayOnlyAccessLayers), либо «не зависит ни от чего» (mayNotAccessAnyLayer) для листьев. Списки
  // выведены из РОЛИ пакета (на что он по замыслу опирается), а не из текущих import'ов, поэтому
  // правило отлавливает и уже существующий код, нарушивший замысел, а не «проходит по построению».
  //
  // Полнота гарантируется двумя решениями:
  //   1. Рассматриваются только зависимости внутрь самого проекта —
  //      consideringOnlyDependenciesInAnyPackage(ROOT..). Внешние библиотеки (lsp4j, spring, antlr,
  //      JDK) под правило не попадают; ВСЕ внутрипроектные рёбра — попадают.
  //   2. Слоем объявлен каждый top-level пакет (плюс выделенный листовой слой DiagnosticsMetadata).
  //      Поэтому любое ребро A→B между пакетами проекта проверяется outgoing-списком слоя A —
  //      «дыр» вида feature→foundation, не покрытых ни одним списком, не остаётся.
  // Единственный неназначенный пакет — aop (рёбра AspectJ compile-time weaving, не исходные
  // зависимости): в байткоде в него никто не входит (ссылки на него — только в Javadoc @link),
  // поэтому он не нарушает полноту. websocket — лист без внутренних зависимостей.
  //
  // Разрешённых циклов нет: прежний References↔Types разорван (types зависит от references, но
  // не наоборот). Появление циклов среди ацикличных пакетов дополнительно ловит правило ниже
  // (acyclic_domains_stay_free_of_cycles).
  //
  // Замечание про inline-константы: javac встраивает значение public static final константы
  // примитива или строки, и ссылка на чужую константу ребра в байткоде не оставляет — здесь её не
  // видно. Зависимости по import проверяет SourceImportsTest (фичи и ядро не зависят от providers).

  @ArchTest
  static final ArchRule layer_dependencies_are_respected = layeredArchitecture()
    .consideringOnlyDependenciesInAnyPackage(ROOT_PACKAGE + "..")
    // Полнота карты — не соглашение, а проверка: класс вне всех слоёв (новый top-level пакет, не
    // внесённый в карту) валит правило. Исключение — aop (см. ниже).
    .ensureAllClassesAreContainedInArchitectureIgnoring(ROOT_PACKAGE + ".aop..")
    // Рёбра в пакет aop — артефакт AspectJ compile-time weaving (вплетённые вызовы аспектов в
    // байткоде, исходных import'ов нет), а не проектные зависимости. Исключаем их, оставляя aop
    // единственным неназначенным пакетом.
    .ignoreDependency(DescribedPredicate.alwaysTrue(), resideInAPackage(ROOT_PACKAGE + ".aop.."))

    // --- Слои: каждый top-level пакет проекта ---
    // Точка входа и «головы»
    .layer("Application").definedBy(ROOT_PACKAGE)
    .layer("Lsp").definedBy(ROOT_PACKAGE + ".lsp..")
    .layer("Mcp").definedBy(ROOT_PACKAGE + ".mcp..")
    .layer("Cli").definedBy(ROOT_PACKAGE + ".cli..")
    // Фасад LSP-возможностей и публичный фасад встраивания
    .layer("Providers").definedBy(ROOT_PACKAGE + ".providers..")
    .layer("Binding").definedBy(ROOT_PACKAGE + ".binding..")
    .layer("Reporters").definedBy(ROOT_PACKAGE + ".reporters..")
    // Поставщики отдельных фич
    .layer("CodeActions").definedBy(ROOT_PACKAGE + ".codeactions..")
    .layer("CodeLenses").definedBy(ROOT_PACKAGE + ".codelenses..")
    .layer("Commands").definedBy(ROOT_PACKAGE + ".commands..")
    .layer("Completion").definedBy(ROOT_PACKAGE + ".completion..")
    .layer("Color").definedBy(ROOT_PACKAGE + ".color..")
    .layer("DocumentHighlight").definedBy(ROOT_PACKAGE + ".documenthighlight..")
    .layer("DocumentLink").definedBy(ROOT_PACKAGE + ".documentlink..")
    .layer("Folding").definedBy(ROOT_PACKAGE + ".folding..")
    .layer("Hover").definedBy(ROOT_PACKAGE + ".hover..")
    .layer("InlayHints").definedBy(ROOT_PACKAGE + ".inlayhints..")
    .layer("Rename").definedBy(ROOT_PACKAGE + ".rename..")
    .layer("SemanticTokens").definedBy(ROOT_PACKAGE + ".semantictokens..")
    // Домены. Diagnostics — движок (всё diagnostics, КРОМЕ листового словаря metadata);
    // DiagnosticsMetadata — сам словарь, выделен отдельным слоем-листом.
    .layer("Diagnostics").definedBy(
      resideInAPackage(ROOT_PACKAGE + ".diagnostics..")
        .and(resideOutsideOfPackage(ROOT_PACKAGE + ".diagnostics.metadata..")))
    .layer("DiagnosticsMetadata").definedBy(ROOT_PACKAGE + ".diagnostics.metadata..")
    .layer("Context").definedBy(ROOT_PACKAGE + ".context..")
    .layer("References").definedBy(ROOT_PACKAGE + ".references..")
    .layer("Types").definedBy(ROOT_PACKAGE + ".types..")
    .layer("Configuration").definedBy(ROOT_PACKAGE + ".configuration..")
    .layer("Cfg").definedBy(ROOT_PACKAGE + ".cfg..")
    .layer("Index").definedBy(ROOT_PACKAGE + ".index..")
    .layer("Formatting").definedBy(ROOT_PACKAGE + ".formatting..")
    // Листовые foundation-пакеты
    .layer("Infrastructure").definedBy(ROOT_PACKAGE + ".infrastructure..")
    .layer("Client").definedBy(ROOT_PACKAGE + ".client..")
    .layer("Databind").definedBy(ROOT_PACKAGE + ".databind..")
    .layer("Events").definedBy(ROOT_PACKAGE + ".events..")
    .layer("Jsonrpc").definedBy(ROOT_PACKAGE + ".jsonrpc..")
    .layer("Recognizer").definedBy(ROOT_PACKAGE + ".recognizer..")
    .layer("Utils").definedBy(ROOT_PACKAGE + ".utils..")
    .layer("Websocket").definedBy(ROOT_PACKAGE + ".websocket..")

    // --- Outgoing whitelist'ы: от чего каждый слой вправе зависеть ---

    // Точка входа и головы
    .whereLayer("Application").mayOnlyAccessLayers("Cli")
    .whereLayer("Cli").mayOnlyAccessLayers(
      "Configuration", "Context", "Infrastructure", "Mcp", "Providers", "Reporters", "Utils")
    .whereLayer("Mcp").mayOnlyAccessLayers(
      "Configuration", "Context", "Infrastructure", "Providers", "Types", "Utils")
    // Lsp вдобавок резолвит протокольные Data-DTO (CodeLensData/CompletionData/InlayHintData)
    // в ответ на resolve-запросы, поэтому зависит от соответствующих фич.
    .whereLayer("Lsp").mayOnlyAccessLayers(
      "Client", "CodeLenses", "Completion", "Configuration", "Context", "Events", "Infrastructure",
      "InlayHints", "Jsonrpc", "Providers", "Utils")

    // Фасад providers композирует все фичи и домены под собой
    .whereLayer("Providers").mayOnlyAccessLayers(
      "Client", "CodeActions", "CodeLenses", "Color", "Commands", "Completion", "Configuration",
      "Context", "DocumentHighlight", "DocumentLink", "Events", "Folding", "Formatting", "Hover",
      "Infrastructure", "InlayHints", "References", "Rename", "SemanticTokens", "Types", "Utils")

    // Потребители движка диагностик: публичный фасад встраивания (binding, бывш. корневой BSLLSBinding,
    // используется внешним SonarQube-плагином) и репортёры. Так заперт бывший цикл
    // configuration↔diagnostics / context↔diagnostics — фундамент зависит лишь от словаря metadata.
    .whereLayer("Binding").mayOnlyAccessLayers(
      "Configuration", "Context", "Diagnostics", "DiagnosticsMetadata")
    .whereLayer("Reporters").mayOnlyAccessLayers(
      "Configuration", "Context", "Diagnostics", "DiagnosticsMetadata")

    // Поставщики отдельных фич
    .whereLayer("CodeActions").mayOnlyAccessLayers(
      "CodeLenses", "Configuration", "Context", "Diagnostics", "DiagnosticsMetadata", "Types", "Utils")
    // Index — кэш идентификаторов тестов по документу сбрасывается по его жизненному циклу.
    .whereLayer("CodeLenses").mayOnlyAccessLayers(
      "Client", "Commands", "Configuration", "Context", "Databind", "Events", "Index", "Types")
    .whereLayer("Commands").mayOnlyAccessLayers("Databind", "InlayHints")
    // Utils содержит общий канонический словарь ключевых слов.
    .whereLayer("Completion").mayOnlyAccessLayers("Configuration", "Context", "Types", "Utils")
    .whereLayer("Color").mayOnlyAccessLayers("Configuration", "Context", "Utils")
    .whereLayer("DocumentHighlight").mayOnlyAccessLayers("Context", "References", "Utils")
    .whereLayer("DocumentLink").mayOnlyAccessLayers(
      "Configuration", "Context", "DiagnosticsMetadata", "Types", "Utils")
    .whereLayer("Folding").mayOnlyAccessLayers("Configuration", "Context", "Utils")
    .whereLayer("Hover").mayOnlyAccessLayers("Configuration", "Context", "References", "Types", "Utils")
    .whereLayer("InlayHints").mayOnlyAccessLayers(
      "Configuration", "Context", "Databind", "Hover", "References", "Types", "Utils")
    .whereLayer("Rename").mayOnlyAccessLayers(
      "Client", "Configuration", "Context", "Events", "References")
    // Client — поддержка многострочных токенов берётся из возможностей клиента, как у прочих фич.
    .whereLayer("SemanticTokens").mayOnlyAccessLayers(
      "Client", "Configuration", "Context", "Events", "References", "Types", "Utils")

    // Движок диагностик
    .whereLayer("Diagnostics").mayOnlyAccessLayers(
      "Cfg", "Configuration", "Context", "DiagnosticsMetadata", "Formatting", "Infrastructure",
      "Recognizer", "References", "Types", "Utils")

    // Домены-фундамент.
    .whereLayer("Configuration").mayOnlyAccessLayers(
      "DiagnosticsMetadata", "Events", "Infrastructure", "Utils")
    // Events — ради добавления рабочей области: контекст узнаёт по нему, что она готовится в фоне.
    .whereLayer("Context").mayOnlyAccessLayers(
      "Client", "Configuration", "DiagnosticsMetadata", "Events", "Infrastructure", "Utils")
    // Сведения системы типов индекс ссылок получает через собственные SPI (SelfMemberResolver,
    // WorkspaceNames), реализованные в types; поиск ссылок средствами системы типов —
    // ReferenceFinder'ы в types.references.
    .whereLayer("References").mayOnlyAccessLayers(
      "Configuration", "Context", "Infrastructure", "Utils")
    // Client — ради индикатора хода работы: доразрешение типов возврата после наполнения
    // рабочей области идёт минутами и обязано показывать прогресс, как и само наполнение.
    .whereLayer("Types").mayOnlyAccessLayers(
      "Cfg", "Client", "Configuration", "Context", "Events", "Index", "Infrastructure",
      "References", "Utils")
    // Кэш графов знает о документе, чей разбор кэширует, и о базе индексов — она задаёт
    // сброс по жизненному циклу документа.
    .whereLayer("Cfg").mayOnlyAccessLayers("Context", "Index", "Infrastructure", "Utils")
    // База индексов: знает только про события жизненного цикла документа.
    .whereLayer("Index").mayOnlyAccessLayers("Context")
    .whereLayer("Formatting").mayOnlyAccessLayers("Configuration", "Utils")

    // Листья: ни от чего внутри проекта не зависят
    .whereLayer("Infrastructure").mayOnlyAccessLayers("Client")
    .whereLayer("DiagnosticsMetadata").mayNotAccessAnyLayer()
    .whereLayer("Client").mayNotAccessAnyLayer()
    .whereLayer("Databind").mayNotAccessAnyLayer()
    .whereLayer("Events").mayNotAccessAnyLayer()
    .whereLayer("Jsonrpc").mayNotAccessAnyLayer()
    .whereLayer("Recognizer").mayNotAccessAnyLayer()
    .whereLayer("Utils").mayNotAccessAnyLayer()
    .whereLayer("Websocket").mayNotAccessAnyLayer()

    .as("Полная карта зависимостей: каждый пакет проекта — слой с положительным whitelist'ом "
      + "разрешённых зависимостей, выведенным из его роли");

  // --- Ацикличность чистых доменов ----------------------------------------------------------------
  // Ацикличность всего проекта обеспечивает карта слоёв выше: разрешённых обратных рёбер в ней нет.
  // Это правило дополнительно режет граф по top-level пакетам. Пакеты ядра (configuration, context,
  // diagnostics, providers, фичи) в срез не входят не из-за циклов, а из-за нарезки: top-level срез
  // diagnostics склеил бы движок с листовым словарём diagnostics.metadata, от которого зависят
  // configuration и context, и дал бы ложный цикл. aop тоже не входит (его рёбра — артефакт
  // compile-time weaving AspectJ, а не исходных зависимостей).

  static final Set<String> ACYCLIC_DOMAINS = Set.of(
    "cfg", "cli", "client", "codelenses", "commands", "databind", "events", "index", "infrastructure",
    "jsonrpc", "mcp", "recognizer", "references", "reporters", "types", "utils", "websocket"
  );

  static final SliceAssignment ACYCLIC_DOMAIN_SLICES = new SliceAssignment() {
    @Override
    public SliceIdentifier getIdentifierOf(JavaClass javaClass) {
      var prefix = ROOT_PACKAGE + ".";
      var packageName = javaClass.getPackageName();
      if (packageName.startsWith(prefix)) {
        var rest = packageName.substring(prefix.length());
        var dot = rest.indexOf('.');
        var topLevel = dot < 0 ? rest : rest.substring(0, dot);
        if (ACYCLIC_DOMAINS.contains(topLevel)) {
          return SliceIdentifier.of(topLevel);
        }
      }
      return SliceIdentifier.ignore();
    }

    @Override
    public String getDescription() {
      return "ацикличные доменные пакеты вне ядра";
    }
  };

  @ArchTest
  static final ArchRule acyclic_domains_stay_free_of_cycles = slices()
    .assignedFrom(ACYCLIC_DOMAIN_SLICES)
    .should().beFreeOfCycles();

  // --- Внедрение зависимостей ---------------------------------------------------------------------
  // Предпочтительно конструкторное внедрение (Lombok @RequiredArgsConstructor). @Autowired на полях
  // и сеттерах — нежелателен. Исключения — классы из списка ниже, где конструкторное внедрение
  // невозможно: AspectJ-аспекты и logback-appender (создаются вне Spring-контейнера), self-инъекция
  // в code lens (циклична), именованные бины/провайдеры. Новый @Autowired вне списка валит сборку.

  private static final Set<String> ALLOWED_AUTOWIRED_CLASSES = Set.of(
    ROOT_PACKAGE + ".aop.MeasuresAspect",
    ROOT_PACKAGE + ".aop.SentryAspect",
    ROOT_PACKAGE + ".codelenses.DebugTestCodeLensSupplier",
    ROOT_PACKAGE + ".codelenses.RunAllTestsCodeLensSupplier",
    ROOT_PACKAGE + ".codelenses.RunTestCodeLensSupplier",
    ROOT_PACKAGE + ".context.DocumentContext",
    ROOT_PACKAGE + ".context.computer.AbstractComplexityComputer",
    ROOT_PACKAGE + ".diagnostics.AbstractMetadataDiagnostic",
    ROOT_PACKAGE + ".infrastructure.LanguageClientAwareAppender",
    ROOT_PACKAGE + ".reporters.ReportersAggregator"
  );

  @ArchTest
  static final ArchRule no_members_should_be_injected_via_autowired = noMembers()
    .that().areDeclaredInClassesThat(
      DescribedPredicate.describe(
        "вне списка легитимных @Autowired",
        (JavaClass javaClass) -> !ALLOWED_AUTOWIRED_CLASSES.contains(javaClass.getFullName())))
    .should().beAnnotatedWith(Autowired.class)
    .because("предпочтительно конструкторное внедрение (Lombok @RequiredArgsConstructor); "
      + "оставшиеся @Autowired — AspectJ-аспекты, logback-appender и self-инъекция, "
      + "которые нельзя внедрить через конструктор");

  /**
   * Исключает сгенерированные {@code package-info} из анализа: это не классы предметной области,
   * и без фильтра они ломали бы правила по простому имени класса.
   */
  static final class DoNotIncludePackageInfo implements ImportOption {
    @Override
    public boolean includes(Location location) {
      return !location.contains("package-info");
    }
  }
}
