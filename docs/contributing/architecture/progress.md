# Ход упорядочивания архитектуры

Журнал раундов: что сделано, чем проверено, какое ограничение против регрессии добавлено.
Решения — в [decisions.md](decisions.md), открытые задачи — в [backlog.md](backlog.md).

## Исходное состояние

- Карта зависимостей пакетов уже закреплена ArchUnit-правилом с whitelist'ом на каждый пакет;
  известный цикл — `references` ↔ `types`. Ацикличность пакетов вне ядра проверяется отдельно.
- Закреплены конвенции именования (диагностики, провайдеры, репортёры, команды, события),
  запрет stdout/stderr и `java.util.logging`, конструкторное внедрение.
- Инвентаризация энтропии (три независимых сканирования: утилиты, LSP-фичи,
  конфигурация/контекст/CLI/MCP) сведена в [backlog.md](backlog.md).

## Раунд 1. Поиск и чтение файла конфигурации

- **Проблема.** Три копии порядка поиска файла, две копии чтения JSON; битый JSON ронял
  загрузку конфигурации (ловился только `IOException`, а `JacksonException` в Jackson 3 —
  непроверяемое исключение).
- **Сделано.** `ConfigurationFiles.locate/read`; на него переведены
  `LanguageServerConfiguration`, `GlobalLanguageServerConfiguration`,
  `LanguageServerConfigurationFactory`. Удалены дубли маппера и цепочек `if`. См. ADR-0002.
- **Проверка.** Сначала красные тесты на битый и неверно типизированный JSON
  (`LanguageServerConfigurationTest`, `GlobalLanguageServerConfigurationTest`), затем
  контрактный `ConfigurationFilesTest`; тесты пакета `configuration`, `BSLLSBindingTest`,
  `ArchitectureTest` — зелёные.
- **Ограничение.** `ArchitectureTest.configuration_files_are_parsed_only_by_configuration_files`.

## Раунд 2. Кэш идентификаторов тестов и мёртвые `spring.cache.*`

- **Проблема.** `TestRunnerAdapter.getTestIds` кэшировался через `@Cacheable("testIds")` по
  `DocumentContext`, который равен другому по одному URI: после правки документа code lens'ы
  показывали прежний список тестов, записи удалённых документов не освобождались. Свойства
  `spring.cache.cache-names`/`spring.cache.caffeine.spec` (в `application.properties` и копией в
  `BSLLSBinding`) не действовали: собственный `@Primary CacheManager` отключает автоконфигурацию.
- **Сделано.** `TestRunnerAdapter` переведён на канонический механизм кэшей по документу —
  `AbstractDocumentLifecycleClearableIndex` (сброс на правку, перепривязку, закрытие, удаление,
  очистку) плюс сброс на смену конфигурации. Мёртвые свойства удалены.
- **Проверка.** Красный тест `TestRunnerAdapterTest.whenDocumentContentChanged_thenTestIdsAreRecomputed`
  → зелёный; тесты `codelenses`, `BSLLSBindingTest`, `CacheConfigurationTest`, `ArchitectureTest`.
- **Ограничение.** `ArchitectureTest.cacheable_methods_should_not_be_keyed_by_document_context`
  (проверено: на прежней реализации правило падает). В whitelist `CodeLenses` добавлен `Index`.

## Раунд 3. Мёртвый код

- **Сделано.** Удалены методы без единого вызова в `src/main` и `src/test`:
  `WorkspaceBeanScope.getAllInstances`, `ServerContextProvider.getDocumentUnsafeNoLock`, обе
  перегрузки `SemanticTokensHelper.addTokenRange`, `DiagnosticHelper.isCorrespondenceType`.
  Исправлено устаревшее имя `McpServerInfoCustomizer` → `McpServerInfoConfigurer` в комментариях.
- **Оставлено осознанно.** `CommandSupplier.needRefreshCodeLensesAfterExecuteCommand` — точка
  расширения plugin-интерфейса, симметричная обновлению inlay hints; не мёртвый код, а пока
  неиспользованная возможность. NPE при resolve code lens с неизвестным id не воспроизводим:
  все id зарегистрированы как подтипы Jackson, неизвестный id падает при разборе данных.
- **Проверка.** Компиляция; тесты `semantictokens`, `WorkspaceBeanScopeTest`,
  `ServerContextProvider*`, `ArchitectureTest`.

## Раунд 4. Состояние подсказок сложности

- **Проблема.** `AbstractComplexityInlayHintSupplier.enabledMethods` — `HashMap` с вложенными
  `HashSet`: пишется командой переключения (исполнитель workspace-сервиса), читается при
  построении подсказок (исполнитель text document) — гонка. Состояние не освобождалось при
  удалении документа и «переезжало» на документ, заведённый заново по тому же URI.
- **Сделано.** Конкурентные коллекции, атомарное переключение через `compute`, сброс по
  `ServerContextDocumentRemovedEvent`. Канонический `AbstractDocumentLifecycleClearableIndex`
  здесь не подходит намеренно: включённые методы обязаны переживать правку документа.
- **Проверка.** Красный тест `CognitiveComplexityInlayHintSupplierTest.testCleanupOnDocumentRemoved`
  (утечка состояния роняла и соседний тест) → зелёный; тесты `inlayhints`, `commands`.
- **Ограничение.** Машинной проверки нет: поле объявлено как `Map`, тип реализации ArchUnit не
  видит. Кандидат — статический анализ (Error Prone/SpotBugs), см. backlog.

## Раунд 5. Системы координат в `UnreachableCodeDiagnostic`

- **Проблема.** Диагностика смешивала две системы координат: позиция токена строилась с
  1-based строкой ANTLR и сверялась с 0-based диапазонами уже найденных блоков (`Ranges.create`),
  а границы веток препроцессора (`PreprocessorDeadCode.branches`) строились 1-based. Вложенный
  недостижимый код на последней строке найденного блока сообщался повторно, пересекающимся
  диапазоном.
- **Сделано.** Везде — LSP-координаты: `Positions.create(Token)` вместо ручной сборки,
  границы веток препроцессора переведены в 0-based.
- **Проверка.** Красный тест `UnreachableCodeDiagnosticTest.testNestedUnreachableCodeOnLastLineIsReportedOnce`
  → зелёный; исходная фикстура (18 диапазонов, включая ветки препроцессора) не изменилась.

## Раунд 6. Канонические `Positions`/`Ranges` вместо ручных копий

- **Сделано.** Ручная сборка LSP-позиции из токена (`getLine() - 1`, `getCharPositionInLine()`)
  заменена на `Positions.create/createEnd` в `FlowLayout`, `VariableTypeInlayHintSupplier`,
  `SourceDefinedMethodCallInlayHintCollector`, `InsertionWithoutChangeAndValidateDiagnostic`,
  `EventHandlerInvalidSignatureDiagnostic`. Удалён `RewriteMethodParameterDiagnostic.compare` —
  дословная копия `Ranges.compare(Position, Position)`.
- **Не тронуто.** Остальные `getLine() - 1` — арифметика над номерами строк (длины, отступы,
  индексы массивов строк), а не построение позиции; копии с иной семантикой (`encloses` без
  особого случая EOF) перечислены в backlog.
- **Проверка.** Тесты затронутых диагностик и `inlayhints`; поведение не менялось.
- **Ограничение.** Машинного запрета нет: ArchUnit не различает арифметику номеров строк и
  построение позиции.

## Раунд 7. URI в SARIF и наблюдаемость сбоев слушателей

- **Проблема 1.** `FileInfo.path` относителен каталогу `-w`, а `SarifReporter` строил URI через
  `Path.toUri()` — от рабочего каталога процесса. При `-w`, отличном от рабочего каталога, все
  URI в отчёте указывали не туда.
- **Сделано.** `ReportContext` получил `workspaceDir` — единственный источник «относительно чего
  заданы пути файлов»; `AnalyzeCommand` передаёт `-w`, SARIF разрешает путь от него. При
  умолчании (`-w .`) вывод не меняется — `ReporterOutputFormatTest` (побайтовая фиксация) зелёный.
- **Проблема 2.** `EventPublisherAspect` логировал исключение слушателя события как
  `e.toString()` — без стека: сбой в подписчике (индексы, провайдеры) был почти не диагностируем.
- **Сделано.** Исключение передаётся логгеру целиком.
- **Проверка.** Красные тесты `SarifReporterTest.fileUriIsResolvedAgainstWorkspaceDir` и
  `EventPublisherAspectListenerFailureTest` (закоммичены отдельно до исправления) → зелёные;
  тесты `reporters`, `aop`, `AnalyzeCommand*`, `ArchitectureTest`. Перед раундом прогнаны
  `types`, `diagnostics`, `cfg` — 519 тестовых классов, все зелёные.

## Раунд 8. Выбор режима запуска по подкоманде

- **Проблема.** `MainApplication` до старта Spring выбирал тип веб-приложения и профили по
  вхождению токена в любое место аргументов: `analyze -w <каталог>` (документированная опция
  рабочей области) считался websocket-режимом и поднимал servlet-контейнер на порту 8025;
  алиас `--websocket` не распознавался; токен `mcp` в значении любой опции включал MCP-профили.
- **Сделано.** `MainApplication.subcommandName` — единственное правило «какую подкоманду выберет
  picocli» (первый аргумент, совпавший с именем или алиасом подкоманды; значение `-c`
  пропускается). Имена и алиасы читаются из аннотаций `@Command` подкоманд — второй копии списка
  нет.
- **Проверка.** Красные `MainApplicationModeTest.modeIsTakenFromSubcommandNotFromAnyArgument` и
  `websocketAliasesSelectServletMode` → зелёные; `MainApplicationTest`, `ArchitectureTest`.

## Раунд 9. «Метод в позиции» — одна реализация в `SymbolTree`

- **Проблема.** Поиск метода, в котором стоит позиция, был написан пять раз:
  `ExpressionTypeInferencer`, `CompletionProvider`, `CompilationContextMemo`,
  `CompilationContextResolver` (inline), `InsertionWithoutChangeAndValidateDiagnostic` (свой цикл
  по родителям — тот же результат: методы BSL не вкладываются).
- **Сделано.** `SymbolTree.getMethodSymbolAtPosition(Position)` — рядом с
  `getSymbolAtPosition`, которым он пользуется; все пять мест переведены, приватные копии и
  ставшая сквозной обёртка `CompletionProvider.enclosingMethod` удалены.
- **Проверка.** Красный `SymbolTreeTest.getMethodSymbolAtPositionFindsMethodThroughNestedSymbols`
  (на заглушке) → зелёный; тесты `context.symbol`, `types.compilation`, `CompletionProvider*`,
  `InsertionWithoutChangeAndValidateDiagnosticTest`.

## Раунд 10. Одно имя для «ближайшего предка по правилу» в `Trees`

- **Проблема.** `Trees.getRootParent(ctx, int)` и `Trees.getAncestorByRuleIndex(ctx, int)`
  делегировали в один и тот же `org.antlr.v4.runtime.tree.Trees.getAncestor(ctx, int)` — по
  байткоду форка ANTLR это **ближайший** строгий предок. Javadoc и имя `getRootParent` обещали
  «самого верхнего»: два имени одной семантики, одно из них вводит в заблуждение (вызовов
  23 и 34 соответственно). Перегрузка с `Collection<Integer>` вела себя так же.
- **Сделано.** Каноническое имя — `getAncestorByRuleIndex` (для одного правила и для набора);
  обе двухаргументные перегрузки `getRootParent` удалены, 22 вызова переведены. Однаргументный
  `getRootParent(ctx)` действительно возвращает корень — оставлен, javadoc уточнён.
- **Проверка.** Компиляция; тесты `utils`, `context`, `references`, `semantictokens` и всех
  затронутых диагностик (103 тестовых класса).

## Раунд 11. Поиск предка: ручные циклы и «ancestor-or-self»

- **Сделано.** Три ручных цикла подъёма по родителям (`MagicNumberDiagnostic` ×2,
  `MagicDateDiagnostic`) заменены на `Trees.getAncestorByRuleIndex(…) != null`. Две копии
  «сам узел или ближайший предок» (`ExpressionAtPosition`, `NewExpressionReferenceFinder`)
  заменены новым `Trees.getAncestorOrSelfByRuleIndex`; пояснение, зачем родитель терминала
  считается кандидатом, перенесено к единственному месту, где оно нужно.
- **Проверка.** Красный `TreesTest.ancestorOrSelfConsidersNodeItselfThenAncestors` (на
  заглушке) → зелёный; тесты `references`, `types.inferencer`, `MagicNumber`/`MagicDate`.

## Раунд 12. Фильтр видов code action по LSP

- **Проблема.** Фильтр `only` проверялся в трёх местах тремя способами, и везде — точным
  сравнением строк. По LSP виды иерархичны: запрос `source` (меню «Source Action…») обязан
  включать `source.fixAll`, `refactor` — `refactor.rewrite` и т.п. Исправление всего файла по
  запросу `source` не возвращалось вовсе.
- **Сделано.** `CodeActionSupplier.isKindRequested` / `isKindExplicitlyRequested` — единственное
  место, где читается `only`; на них переведены `CodeActionProvider`, `AbstractQuickFixSupplier`,
  `SourceFixAllCodeActionSupplier`.
- **Проверка.** Красный `CodeActionProviderTest.testOnlyMatchesKindHierarchy` → зелёный; тесты
  code actions.
- **Ограничение.** `ArchitectureTest.code_action_kind_filter_is_read_only_by_canonical_predicate`:
  `CodeActionContext.getOnly()` вызывает только `CodeActionSupplier` (на промежуточном варианте,
  где провайдер читал `only` сам, правило падало).

## Раунд 13. Глубокий `QuickFixSupplier`

- **Проблема.** `QuickFixSupplier` отдавал двухшаговый API (`getQuickFixClass` →
  `getQuickFixInstance`), и каждый из трёх вызывающих повторял цепочку «найти класс → проверить
  → получить экземпляр → вызвать»; построение параметров fix-all (контекст с диагностиками и
  видом `quickfix`) было скопировано в `FixAllCodeActionSupplier` и `SourceFixAllCodeActionSupplier`.
- **Сделано.** Две операции, скрывающие поиск провайдера и параметры fix-all:
  `getQuickFixes(diagnostic, …)` и `getFixAllQuickFixes(code, diagnostics, …)`; старый API удалён,
  поставщики сократились до одного вызова.
- **Проверка.** `QuickFixSupplierTest` переписан под новый контракт (красный на заглушках →
  зелёный); тесты code actions и quick fix'ов.

## Раунд 14. Разложение выражения для метрик сложности

- **Проблема.** `CognitiveComplexityComputer` и `CyclomaticComplexityComputer` держали дословные
  копии `flattenExpression`/`flattenMember`/`flattenOperation` (~45 строк) — различие только в
  том, что когнитивная запоминала разобранные вложенные выражения.
- **Сделано.** Пакетный `BoolOperationSequence.of(expression, onExpression)` — одна реализация;
  когнитивная передаёт `ignoredContexts::add`, цикломатическая — пустой обработчик. Маркер
  `-1` получил имя `SPLITTER_TYPE`.
- **Проверка.** Тесты вычислителей, диагностик, code lens'ов и inlay hints сложности,
  `SmokyTest`, `ReporterOutputFormatTest` — значения метрик не изменились.
- **Проверено попутно.** Гипотеза о двойном счёте операторов во вложенных выражениях
  цикломатической сложностью (вложенные выражения не помечаются разобранными) опровергнута
  пробным тестом: `А И Б ИЛИ В` и `А И (Б ИЛИ В)` дают одно значение.

## Раунд 15. Параметры поставщиков code lens / inlay hints

- **Проблема.** Правило раздела `parameters` у поставщиков («нет записи или объект настроек —
  включён, `false` — выключен; настройки — в объекте») было записано пять раз: два одинаковых
  `supplierIsEnabled` (`CodeLensesConfiguration` — приватный, `InlayHintsConfiguration` —
  публичный, его звал провайдер), два одинаковых `readFlag` во флагах inlay hints и разбор
  `complexityThreshold` в `AbstractMethodComplexityCodeLensSupplier`.
- **Сделано.** `configuration.SupplierParameters.isEnabled/setting` — единственное толкование
  формата; все пять мест переведены, копии удалены. У диагностик правило другое (учитывает
  `activatedByDefault` и режим `mode`) — их не объединял.
- **Проверка.** Красный `SupplierParametersTest` (на заглушках) → зелёный; тесты
  `configuration`, `codelenses`, `inlayhints`, провайдеров.

## Сверка: полный `check`

- Полный прогон после раундов 1–15: 5903 теста, упал один —
  `CompletionContextFilteringTest.changingJsonConfigurationAppliesToTheNextRequestWithoutReparsing`
  ожидал `MismatchedInputException` от `update` с отвергнутым файлом. Это прямое следствие
  раунда 1: исключение заменено логом с сохранением прежних настроек. Суть теста (`null` для
  примитивной настройки не применяется, значение сохраняется) не изменилась; ожидание
  исключения заменено на «не бросает». Изменение контракта отражено в ADR-0002 и вынесено на
  подтверждение. `check -x test` (spotless, javadoc, jacoco) — зелёный.

## Раунд 16. Обработка запросов к документу в `BSLTextDocumentService`

- **Проблема.** 37 обработчиков запросов повторяли одно тело в 10–14 строк: найти документ по
  URI → при отсутствии вернуть ответ по умолчанию → выполнить обработку через
  `withFreshDocumentContext[Nullable]`; два последних метода были сквозными обёртками над
  третьим, различаясь только аннотацией nullability.
- **Сделано.** `onDocument(uri, ifMissing, request)` — единственное место этого протокола;
  обёртки слиты в один `withFreshDocumentContext` с `<T extends @Nullable Object>`. Обработчик
  запроса теперь — одно выражение; класс сократился с 1210 до 912 строк. Уведомления
  `didChange`/`didClose` со своей блокировкой оставлены как были. Ответы по умолчанию сохранены
  без изменений (в т.ч. непоследовательные `null`/пустой список — см. backlog).
- **Проверка.** Тесты `lsp`, `websocket`, `ArchitectureTest` (188 тестов); javadoc, spotless.
- **Ограничение.** `ArchitectureTest.text_document_requests_go_through_on_document`: в
  `BSLTextDocumentService` документ через `getDocumentUnsafe` ищут только `onDocument`,
  `didChange`, `didClose` (на прежней реализации правило нарушено 38 раз).

## Раунд 17. Дефолты настроек: код ↔ JSON-схема

- **Проблема.** Значения по умолчанию заданы в полях классов опций и повторены в `default`
  JSON-схемы конфигурации (подсказки редактора), без всякой сверки.
- **Сделано.** Контрактный `ConfigurationSchemaDefaultsTest`: обходит вложенность `properties`
  схемы и сверяет каждый скалярный и списковый `default` с сериализованной конфигурацией по
  умолчанию (workspace и глобальной). Первый прогон нашёл расхождение: у `traceLog` схема
  предлагала `""`, а в коде по умолчанию `null`. Это не косметика — подставленная редактором
  пустая строка превращается в `new File("")`, и сервер пишет ошибку «Can't create LSP trace
  file». `default` у `traceLog` из схемы удалён (документация и так говорит «по умолчанию не
  заполнено»). Второе отличие — порядок элементов множества `annotations` — артефакт; списки
  сравниваются по составу.
- **Ограничение.** Сам контрактный тест: новое поле опций с `default` в схеме, не совпадающим с
  кодом, роняет сборку. Документация (`ConfigurationFile.md`, обе локали) пока сверяется вручную.

## Раунд 18. Схема параметров диагностик ↔ код

- **Проблема.** `schema.json` (ссылки) и `parameters-schema.json` (определения параметров)
  генерируются задачей `updateJsonSchema` из `@DiagnosticParameter`, но хранятся в репозитории
  и перегенерируются вручную. Четыре диагностики (`CurrentRowAccess`,
  `DeprecatedHttpConnectionMethod`, `InsertionWithoutChangeAndValidate`,
  `SuspiciousChangeAndValidate`) в схеме отсутствовали — редактор не подсказывал и не
  проверял их параметры.
- **Сделано.** Схемы перегенерированы `updateJsonSchema` (вывод генератора принят как есть,
  включая `\uXXXX` в одной строке `schema.json` — эквивалентный JSON). Контрактный
  `DiagnosticParametersSchemaTest`: у каждой диагностики есть ссылка и определение, дефолт
  каждого параметра совпадает с кодом, в схеме нет описаний несуществующих диагностик.
- **Ограничение.** Сам тест; на прежних схемах он падает ровно на четырёх пропущенных
  диагностиках. Подсказка при падении — запустить `./gradlew updateJsonSchema`.

## Раунд 19. Документация диагностик: раскладка и шаблон

- **Проблема.** Страницы диагностик генерируются наполовину: автоматические блоки вставляет
  `updateDiagnosticDocs`, ориентируясь на заголовок раздела описания. У четырёх английских
  страниц (`CurrentRowAccess`, `DeprecatedHttpConnectionMethod`,
  `InsertionWithoutChangeAndValidate`, `SuspiciousChangeAndValidate`) заголовок был
  `## Diagnostic description` вместо шаблонного `## Description` — генератор дублировал шапку
  страницы. В `docs/en/diagnostics/` лежала страница `WrongMetadataInQuery.md` на русском языке
  для диагностики, которой в истории репозитория никогда не было (попала с посторонним merge).
- **Сделано.** Заголовки приведены к шаблону (генератор после этого изменений не даёт),
  страница-сирота удалена. Контрактный `DiagnosticDocsLayoutTest`: у каждой диагностики
  (`@DiagnosticMetadata`) есть страница в обеих локалях, страниц без диагностики нет, раздел
  описания назван по шаблону.
- **Проверка.** Тест красный на исходном состоянии (сирота) → зелёный; `DiagnosticInfosTest`.
- **Дополнительно.** `DiagnosticResourcesParityTest`: у каждого `*_ru.properties` диагностики
  есть `*_en.properties` с тем же набором ключей (сейчас 192 пары в паритете; проверено, что
  удаление ключа роняет тест).

## Раунд 20. Подвал справки CLI

- **Сделано.** Подвал `Copyright(c) …` был записан в семи `@Command` (в четырёх — 2018-2025,
  в трёх — 2018-2026). Теперь одна константа `cli.CommandHelp.FOOTER`.
- **Проверка.** Тесты `cli`, `MainApplication*`, `ArchitectureTest`.

## Раунд 21. Расширения файлов исходников

- **Сделано.** Расширения `bsl`/`os` были записаны в `BSLFiles` и дважды glob'ами в
  `BSLLanguageServer` (наблюдение за файлами и фильтры файловых операций). Источник —
  `FileType` (тип документа и так определяется по расширению через имя константы):
  добавлен `FileType.getExtension()`, оба списка glob'ов в `BSLLanguageServer` выводятся из него.
  `BSLFiles` (пакет `utils` не может зависеть от `context`) оставлен со своим списком, совпадение
  закреплено тестом `BSLFilesTest.listBslFilesFindsExactlyFileTypeExtensions`.
- **Проверка.** Тесты `lsp`, `BSLFilesTest`, `DocumentContextTest`.

## Раунд 22. Обновление подсветки при смене конфигурации

- **Проблема.** Code lens, inlay hints и диагностики по `LanguageServerConfigurationChangedEvent`
  просят клиента обновиться, семантические токены — нет, хотя подсветка строк-шаблонов зависит
  от `semanticTokens.strTemplateMethods`: после правки настройки подсветка оставалась прежней до
  правки файла.
- **Сделано.** `SemanticTokensProvider.handleConfigurationChanged` → `workspace/semanticTokens/refresh`
  (при поддержке клиентом).
- **Проверка.** Красный `SemanticTokensRefreshTest.semanticTokensRefreshOnLanguageServerConfigurationChange`
  → зелёный; тесты `semantictokens`, `ArchitectureTest`.

## Раунд 23. Обновление inlay hints по готовности индексов

- **Проблема.** Подсказки о типах переменных (`VariableTypeInlayHintSupplier` → `TypeService`) и
  о параметрах вызовов (индекс ссылок) считаются по данным, которые появляются после открытия
  документа: индекс ссылок — по `ServerContextPopulatedEvent`, типы конфигурации — по
  `ConfigurationTypesRegisteredEvent`. Семантические токены и диагностики на эти события
  обновляются, inlay hints — нет: подсказки, запрошенные до готовности, оставались неполными
  до правки файла.
- **Сделано.** `InlayHintProvider` отправляет `workspace/inlayHint/refresh` на оба события.
- **Проверка.** Красный `InlayHintRefreshTest` (на пустых обработчиках) → зелёный; тесты
  `inlayhints`, `lsp`, `ArchitectureTest`.
- **Дополнительно.** То же для code lens: линзы по индексам (`BeanUsagesCodeLensSupplier`)
  обновляются по `ServerContextPopulatedEvent` (красный
  `CodeLensProviderTest.testCodeLensRefreshesWhenServerContextIsPopulated` → зелёный).

## Раунд 24. `findMethodAt` в диагностиках обработчиков событий

- **Сделано.** Две дословные копии `findMethodAt` (`EventHandlerInvalidSignatureDiagnostic`,
  `EventHandlerOutsideEventRegionDiagnostic`) заменены каноническим
  `SymbolTree.getMethodSymbolAtPosition` (раунд 9): позиция — начало диагностики на
  объявлении метода, методы не вкладываются, результат тот же.
- **Проверка.** Тесты обеих диагностик, включая их quick fix'ы.

## Раунд 25. Дерево разбора «если текст есть»

- **Проблема.** «Получить AST, а без текста документа — пустой ответ» было написано пятью
  копиями: два приватных `safeGetAst` (`OpenDataObjectInference`, `ExpressionAtPosition`) и три
  inline `try/catch (DocumentContentUnavailableException)` (`KeywordReferenceFinder`,
  `NewExpressionReferenceFinder`, `SignatureHelpProvider`).
- **Сделано.** `DocumentContext.findAst(): Optional<FileContext>`; пять мест переведены, копии
  удалены. Два `safeGetAst` в `FormExpressionInference`/`PropertyMethodInference` оставлены: они
  намеренно глотают любой `RuntimeException` (с обоснованием в комментарии) — это другая
  политика, сужение её меняет поведение.
- **Проверка.** Красный `DocumentContextTest.findAstIsPresentOnlyWhileDocumentHasContent` (на
  заглушке) → зелёный; тесты `references`, `types.inferencer`, `SignatureHelp*`.

## Сверка: полный `check` после раундов 16–25

- 840 тестовых классов, 5922 теста, ни одного падения; spotless, javadoc, jacoco — зелёные.

## Раунд 26. Оставшийся мёртвый код

- **Сделано.** Удалён пустой слушатель `FormatProvider.handleEvent(LanguageServerConfigurationChangedEvent)`
  и поле `AbstractDiagnosticReporter.serverContextProvider`, которым не пользовался ни один
  наследник (из конструкторов `CodeQuality`/`GenericIssue`/`Sarif`-репортёров убран лишний
  параметр).
- **Проверка.** Тесты `reporters`, `formatting`, `FormatProvider*`, `AnalyzeCommand*`,
  `ArchitectureTest`.

## Раунд 27. Идентификатор поставщика

- **Проблема.** Правило «идентификатор поставщика = имя класса без суффикса роли с маленькой
  буквы» — протокольное: идентификатор служит ключом в `parameters` конфигурации и
  дискриминатором `id` в JSON данных линз/подсказок/аргументов команд. Оно было записано тремя
  копиями в `default getId()` у `CodeLensSupplier`, `InlayHintSupplier`, `CommandSupplier`.
- **Сделано.** `databind.SupplierIds.of(class, roleSuffix)` — единственная реализация
  (`databind` — единственный пакет, доступный всем трём фичам по карте зависимостей, и в нём уже
  живут помощники JSON-разбора данных поставщиков); `getId()` в трёх интерфейсах делегирует ему.
- **Проверка.** Красный `SupplierIdsTest` (на заглушке) → зелёный; тесты `codelenses`,
  `inlayhints`, `commands` и их провайдеров.

## Раунд 28. Разбор полезной нагрузки LSP-объектов

- **Проблема.** Разбор `data`/аргументов (уже объект своего класса, либо JSON после
  передачи клиенту) был написан четырьмя копиями: `CodeLensProvider`, `InlayHintProvider`,
  `CompletionProvider`, `CommandProvider`. Нагрузку-`Map` разбирала только копия автодополнения;
  остальные превратили бы её в `toString()` — не JSON.
- **Сделано.** `utils.LspPayloads.read(mapper, payload, type)`; четыре места переведены.
  Попутно ушли лишние `@SneakyThrows` (исключения Jackson 3 непроверяемые).
- **Проверка.** Красный `LspPayloadsTest` (на заглушке) → зелёный; тесты провайдеров, `lsp`,
  `codelenses`, `inlayhints`, `commands`, `ArchitectureTest`.

## Итог этапа

- **Финальная сверка.** Полный `check` после раундов 1–28: 842 тестовых класса, 5928 тестов, ни
  одного падения; spotless, javadoc, jacoco — зелёные.
- **Исправленные дефекты** (каждый — с красным тестом до исправления): битый JSON конфигурации
  ронял загрузку (1); устаревшие test id в code lens после правки (2); гонка и утечка состояния
  подсказок сложности (4); повторная диагностика недостижимого кода (5); URI в SARIF от
  рабочего каталога процесса вместо `-w` (7); `analyze -w` поднимал servlet-контейнер, `--websocket`
  не распознавался (8); фильтр видов code action не по LSP (12); схема предлагала
  ломающий дефолт `traceLog` (17); в схеме не было параметров четырёх диагностик (18);
  подсветка и подсказки не обновлялись после смены конфигурации и наполнения индексов (22–23).
- **Канонизация** (одна реализация вместо копий): поиск/чтение файла конфигурации,
  метод по позиции, ближайший предок по правилу, позиции из токенов, параметры поставщиков,
  идентификатор поставщика, разбор LSP-нагрузки, AST «если текст есть», протокол обработки
  запроса к документу, разложение выражения для метрик, quick fix'ы, подвал CLI, расширения
  файлов.
- **Машинные ограничения, добавленные на этапе**: 5 правил ArchUnit (чтение конфигурации,
  `@Cacheable` по `DocumentContext`, фильтр видов code action, обработчики запросов через
  `onDocument`, плюс расширение whitelist'а) и 5 контрактных тестов (дефолты схемы ↔ код,
  схема параметров диагностик ↔ код, раскладка документации диагностик, паритет ресурсов
  ru/en, расширения `BSLFiles` ↔ `FileType`).
- **Не сделано и почему** — в [backlog.md](backlog.md): решения мейнтейнера (контракты CLI и
  отчётов, цикл `references` ↔ `types`, пустые ответы LSP, политика ошибок `update`, правки
  `CLAUDE.md`), крупные изменения (общий компонент обновления клиента), а также рассмотренные и
  отклонённые варианты с обоснованием.

## Раунд 29. Разрыв цикла `references` ↔ `types`

- **Сделано.** См. ADR-0003: три finder'а на системе типов перенесены в `types.references`;
  `ReferenceIndexFiller` спрашивает про глобальные имена, self-типы модулей и библиотеки OneScript
  через SPI `references.WorkspaceNames` (реализация `types.registry.WorkspaceNamesImpl`).
  Пакет `references` больше ничего не импортирует из `types`.
- **Ограничение.** В карте слоёв `References` больше не может зависеть от `Types`; `references` и
  `types` вошли в правило ацикличности срезов. Попутно исправлен устаревший комментарий: ядро
  исключено из этого правила не из-за циклов (их нет), а из-за того, что top-level срез склеил бы
  `diagnostics` с листом `diagnostics.metadata`.
- **Проверка.** Тесты `references`, `types.references`, `types.registry`, `Hover*`,
  `AssignToReadOnlyPropertyDiagnosticTest`, `ArchitectureTest` (119 классов).

## Раунд 30. Разбор путей от MCP-клиента

- **Проблема.** `mcp/CLAUDE.md` требует разбирать значения от клиента только через
  `McpWorkspaceFolders`, но `McpDocumentReader` разбирал путь документа сам
  (`startsWith("file:") ? Absolute.uri : Absolute.uri(new File(…))`) — без починки windows-вида
  `file://D:\…`, которую рабочие папки проходят. Такой URI документа падал сырой ошибкой разбора
  вместо подсказки о регистрации рабочей папки.
- **Сделано.** `McpWorkspaceFolders.toDocumentUri` рядом с `toWorkspaceFolderUri` (общая починка
  и определение схемы); `McpDocumentReader` переведён на него.
- **Проверка.** Красные `McpWorkspaceFoldersTest.documentUri*` (на заглушке) → зелёные; тесты `mcp`.
- **Ограничение.** `ArchitectureTest.mcp_client_paths_are_normalized_by_workspace_folders`: в `mcp`
  строковые `Absolute.uri/path` вызывает только `McpWorkspaceFolders` (на прежнем
  `McpDocumentReader` правило нарушено).

## Итог второго захода (раунды 29–30)

- Разорван единственный разрешённый цикл карты слоёв (`references` ↔ `types`, ADR-0003); в
  карте не осталось допущенных циклов, а `references`/`types` вошли в правило ацикличности.
- Разбор путей от MCP-клиента сведён в `McpWorkspaceFolders` и закреплён правилом ArchUnit.
- Полный `check` после раунда 29 — 842 тестовых класса без падений; раунд 30 проверен тестами
  `mcp` и `ArchitectureTest` (21 правило).
- Оставшиеся пункты backlog — либо решения мейнтейнера (контракты CLI/отчётов, ответ на запрос к
  неизвестному документу, язык сообщений, политика ошибок `update`, статический анализ,
  правки `CLAUDE.md`), либо рассмотренные и отклонённые с обоснованием варианты.

## Раунд 31. Ответ навигации под возможности клиента

- **Сделано.** Понижение `LocationLink` → `Location` для клиентов без `linkSupport` было
  скопировано в `DefinitionProvider` и `ImplementationProvider`; теперь это
  `NavigationLinks.forClient(links, linkSupport)` рядом с прочими навигационными ссылками.
- **Проверка.** Красный `NavigationLinksTest` (на заглушке) → зелёный; тесты `Definition*`,
  `Implementation*`, `ArchitectureTest`.

## Раунд 32. Готовые канонические помощники в document link и document highlight

- **Сделано.** `TypeDefinitionDocumentLinkSupplier` собирал цель ссылки `uri#Lстрока,колонка`
  вручную — теперь `NavigationLinks.toTarget`. `If`/`TryStatementDocumentHighlightSupplier`
  держали приватные копии «сам узел или предок с правилом» — заменены на
  `Trees.getAncestorOrSelfByRuleIndex`.
- **Проверка.** Поведение не меняется (переход на уже покрытые тестами функции); тесты
  `documentlink`, `documenthighlight`, `ArchitectureTest` — 109 тестов зелёные.

## Раунд 33. Мёртвая ветка поиска конструктора в signature help

- **Проблема.** `SignatureHelpProvider.resolveConstructor` искал конструктор среди членов типа по
  именам `Constructor`/`ПриСозданииОбъекта`/`OnObjectCreation` (последнее — не то имя: канон в
  `Methods.isOscriptClassConstructorName` — `OnObjectCreate`). Ветка недостижима:
  `OScriptModuleMembersProvider.collectMembers` исключает конструктор из членов, а платформенные
  ресурсы методов с такими именами не объявляют. Конструктор всегда приходил из
  `TypeService.getConstructors`.
- **Сделано.** Ветка удалена — у конструктора один источник.
- **Проверка.** Характеризующий `SignatureHelpProviderOScriptLibraryTest.signatureForLibraryClassConstructor`
  и прочие тесты signature help (78) зелёные.

## Раунд 34. Диагностики на готовых канонических функциях

Источник — сканирование дублей в `diagnostics/` (пункты, где канон уже есть и открыт).

- **Сделано.**
  - `FormDataToValue`, `WrongUseOfRollbackTransactionMethod` (два места),
    `WrongUseFunctionProceedWithCall` повторяли тело `AbstractFindMethodDiagnostic.checkGlobalMethodCall`
    своим `MESSAGE_PATTERN` (тем же, что отдан в `super`) — теперь `super.checkGlobalMethodCall`,
    как у `SetPrivilegedMode`/`DisableSafeMode`.
  - `IncorrectUseOfStrTemplate` объявлял заново три шаблона `MultilingualStringAnalyser`
    (имя `СтрШаблон`, имя `НСтр`, плейсхолдеры) — использует открытые оригиналы и `isNStrCall`.
  - `ScheduledJobHandler`, `MissingEventSubscriptionHandler` искали метод общего модуля линейным
    `equalsIgnoreCase` — теперь `SymbolTree.getMethodSymbol(String)` (тот же результат: без учёта
    регистра, первый объявленный).
- **Проверка.** Поведение не меняется; тесты шести диагностик (13) зелёные.

## Раунд 35. Имя области программного интерфейса — `Regions`

- **Проблема.** «Это область `ПрограммныйИнтерфейс`/`Public` (и `СлужебныйПрограммныйИнтерфейс`/
  `Internal`)?» решалось четырьмя копиями: регулярками в `PublicMethodsDescription`,
  `NonExportMethodsInApiRegion`, `CachedPublic` (своя сборка из `Keywords`) и `TreeSet` без учёта
  регистра в `CommonModuleMissingAPI`, тогда как канонические шаблоны уже лежали закрытыми в
  `Regions`.
- **Сделано.** `Regions.isPublicRegionName` и `Regions.isApiRegionName` поверх существующих
  `PUBLIC_REGION_NAME`/`INTERNAL_REGION_NAME`; все четыре диагностики переведены, копии удалены.
- **Проверка.** Красные `RegionsTest.publicRegionName*`/`apiRegionName*` (на заглушках) → зелёные;
  тесты четырёх диагностик зелёные (49 тестов).

## Раунд 36. «ЭтотОбъект» и переменная параметра — по одному месту в `context`

- **Сделано.**
  - `Modules.isThisObject(TerminalNode)` (принимает `null`); прежняя перегрузка для
    `ComplexIdentifierContext` делегирует в неё. `RedundantAccessToObject` (два места) и
    `ThisObjectAssign` больше не держат своих шаблонов `ЭтотОбъект|ThisObject`.
  - `MethodSymbol.getParameterVariable(ParameterDefinition)` — переменная параметра среди дочерних
    символов метода (по началу имени). Побайтные копии `getVariableByParameter` в
    `TransferringParametersBetweenClientAndServer` и `RewriteMethodParameter` удалены.
- **Найдено попутно.** У `ThisObjectAssignDiagnostic` не было тестового класса (единственная
  диагностика без него, хотя фикстура лежала). Добавлен характеризующий тест — зелёный и на
  прежней реализации.
- **Проверка.** Красные `ModulesTest` и `SymbolTreeTest.parameterVariable*` (на заглушках) →
  зелёные; тесты пяти диагностик зелёные.
- **Ограничение.** `DiagnosticTestLayoutTest`: у каждой диагностики есть `XxxDiagnosticTest` —
  наследник `AbstractDiagnosticTest` (без нового теста правило красное: `ThisObjectAssign`).

## Раунд 37. Константа-аргумент и комментарий в диапазоне

- **Сделано.**
  - `AbstractFindMethodDiagnostic.isCalledWithSingleConstant(ctx, tokenType)` — «вызов ровно с
    одним аргументом, начинающимся с константы `Истина`/`Ложь`». Цепочки-копии в
    `SetPrivilegedMode` (`FALSE()`) и `DisableSafeMode` (`getToken(tokenType, 0)`) удалены.
  - `Ranges.containsAnyToken(range, tokens)` — «хотя бы один токен целиком в диапазоне»;
    `EmptyCodeBlock` и `MissingCodeTryCatchEx` проверяют через него комментарии в блоке.
- **Проверка.** Красные `AbstractFindMethodDiagnosticTest` и `RangesTest.containsAnyToken*`
  (на заглушках) → зелёные; тесты четырёх диагностик зелёные (18 тестов вместе с контрактом
  `DiagnosticTestLayoutTest`).

## Раунд 38. Настройка диагностики без параметров (дефект)

- **Проблема (найдено при разборе общего базового класса для диагностик сложности).**
  `DiagnosticBeanPostProcessor` передаёт в `configure` карту из файла конфигурации как есть.
  `AbstractMultilingualStringDiagnostic.configure` читал `declaredLanguages` через `get` без
  значения по умолчанию: настройки вида `"MultilingualStringHasAllDeclaredLanguages": {}` (или с
  опечаткой в ключе) роняли диагностику NPE в `MultilingualStringAnalyser`.
  `MultilingualStringUsingWithTemplate` — так же.
- **Сделано.** `getOrDefault` с текущим значением — как в `UsingServiceTagDiagnostic`.
- **Проверка.** Красный `MultilingualStringHasAllDeclaredLanguagesDiagnosticTest.configurationWithoutDeclaredLanguagesKeepsDefault`
  (NPE) → зелёный.
- **Ограничение.** `DiagnosticConfigurationContractTest`: каждая диагностика принимает
  `configure(Map.of())` и после неё работает. На прежнем коде красный ровно по двум
  диагностикам многоязычных строк, по остальным — зелёный.
- **Попутно.** Общий `DiagnosticHelper.configureDiagnostic` ищет поле параметра через
  `getClass().getDeclaredField`, то есть только в самом классе: параметр, объявленный в
  абстрактном предке, через него не настраивается (`DiagnosticParameterInfo` при этом видит и
  поля предка). Сейчас такой параметр один, и его класс переопределяет `configure`, — живого
  дефекта нет; записано в backlog, учтено при выносе базового класса диагностик сложности.

## Раунд 39. Общий базовый класс диагностик сложности

- **Проблема.** `CognitiveComplexityDiagnostic` и `CyclomaticComplexityDiagnostic` — две копии
  ~100 строк: обход методов и тела модуля, сборка связанной информации. Различия — источник
  данных (`getCognitive…`/`getCyclomaticComplexityData`), значения по умолчанию и то, что
  когнитивная первой связанной информацией ставит имя метода.
- **Сделано.** `AbstractComplexityDiagnostic` держит общий алгоритм; наследники задают
  `complexityData()`, `complexityThreshold()`, `checkModuleBody()`, `relateMethodName()`.
  Параметры остались в наследниках: значения по умолчанию разные, а общий `configure` видит
  только поля самого класса (см. backlog).
- **Проверка.** Характеризующие тесты обеих диагностик (число замечаний и связанной информации —
  35 и 21) и контракты параметров/схемы/документации диагностик зелёные (34 теста).

## Раунд 40. Группы равных узлов — `Trees.groupsOfEqualNodes`

- **Проблема.** `IfElseDuplicatedCodeBlock` и `IfElseDuplicatedCondition` держали одну и ту же
  процедуру поиска повторов (поле-множество «уже найденных», двойной проход по списку,
  `Trees.equalNodes`) и сборку связанной информации; отличие — фильтр «два пустых блока не
  повтор» у первой.
- **Сделано.** Чистая функция `Trees.groupsOfEqualNodes(nodes, comparable)` — группы «первое
  вхождение + его повторы» с тем же порядком и теми же правилами, что у прежних копий
  (включая то, что узел, отвергнутый фильтром, начинает свою группу). Обе диагностики — без
  состояния, по группе на замечание.
- **Проверка.** Красные `TreesTest.groupsOfEqualNodes*` (на заглушке) → зелёные; тесты обеих
  диагностик (с проверкой связанной информации) зелёные.

## Контрольная точка: полный `check` после раунда 40

848 тестовых классов, 5946 тестов — без падений; spotless зелёный. (Javadoc `check` не
запускает — см. поправку в раунде 43.)

## Раунд 41. Терминал у курсора, ссылка-определение, типы аргументов

- **Сделано.**
  - `Trees.findTerminalNodeEndingAtPosition` — терминал, заканчивающийся у каретки (поиск на символ
    левее с проверкой конца). Копии в `SelectionRangeProvider` и `LinkedEditingRangeProvider`
    удалены. `DocumentHighlightProvider` ищет иначе (позиция слева как запасной вариант, без
    проверки конца) — оставлен.
  - `Reference.definitionOf(symbol)` — ссылка-определение символа на себя. Бин
    `rename/SymbolDefinitionReferenceFactory` (класс ради одной фабрики) удалён; `ReferencesProvider`
    строит местоположение объявления через него же.
  - `TypeService.argumentTypes(doc, args)` — типы фактических аргументов (пропущенный → `EMPTY`).
    Копии в `SignatureHelpProvider` и `PlatformMethodCallInlayHintCollector` удалены.
    `DereferenceMemberMatcher` работает по дереву выражений и отрезает хвостовые пропуски —
    другой контракт, оставлен.
- **Проверка.** Красные `TreesTest.terminalNodeEndingAtPosition*`, `ReferenceTest.definitionOf*`,
  `TypeServiceTest.argumentTypes*` (на заглушках) → зелёные; тесты rename, references, signature
  help, inlay hints, selection range, linked editing и `ArchitectureTest` — 243 теста зелёные.

## Раунд 42. Парная скобка и наборы модификаторов семантических токенов

- **Сделано.**
  - `documenthighlight/MatchingBrackets.find` (пакетный — нужен только подсветке) — парная скобка
    с учётом вложенности в обе стороны. `BracketDocumentHighlightSupplier` (круглые и квадратные
    скобки BSL) и `SDBLBracketDocumentHighlightSupplier` (круглые скобки запроса) держали по своей
    копии сканирования; различие в ответе сохранено — BSL подсвечивает скобку и без пары, SDBL нет.
  - `semantictokens/SemanticTokenModifierSets.of(defaultLibrary, static, async)` — общие наборы
    модификаторов. Таблицы констант (до восьми на класс) и выбор по флагам в шести supplier'ах
    удалены.
- **Проверка.** Красные `MatchingBracketsTest` и `SemanticTokenModifierSetsTest` (на заглушках) →
  зелёные; тесты `documenthighlight` (70) и семантических токенов (266) зелёные.

## Раунд 43. Линзы запуска и отладки теста — общий базовый класс

- **Проблема.** `RunTestCodeLensSupplier` и `DebugTestCodeLensSupplier` — две копии ~150 строк:
  линзы на тестовых методах, резолв в команду с командной строкой раннера. Различия —
  идентификатор команды, аргументы раннера, ключ заголовка, тип данных линзы и то, что отладка
  скрыта без аргументов отладки.
- **Сделано.** `AbstractTestMethodCodeLensSupplier` держит алгоритм; наследники задают
  `commandId()`, `titleKey()`, `commandArguments(options)`, `createData(...)` и (отладка)
  `isAvailable(options)`. Типы данных линз остались свои у каждого — по ним Jackson различает
  данные при резолве; общий у них только интерфейс `TestMethodData`.
- **Проверка.** Характеризующие тесты линз (81, включая `RunTest`/`DebugTest`) и `ArchitectureTest`
  зелёные; `javadoc` и `spotlessCheck` зелёные.
- **Поправка к журналу.** `./gradlew check` задачу `javadoc` не запускает (в CI она идёт отдельным
  workflow), поэтому записи «javadoc зелёный» при полных прогонах `check` (сверки после раундов
  16–25, 1–28 и 40) javadoc на деле не проверяли. Явный прогон в этом раунде нашёл битую ссылку,
  внесённую раундом 29: перенесённый в `types.references` `KeywordReferenceFinder` ссылался в
  javadoc на `AnnotationReferenceFinder` без пакета — исправлено полным именем. С этого раунда
  javadoc проверяется явно.

## Раунд 44. Строка параметра и метка типов в hover

- **Сделано.** `HoverParameters.appendParameter` (имя и тип, значение по умолчанию, описание) и
  `HoverParameters.typesLabel(types, displayName)` (имена типов через `" | "` без пустых).
  `PlatformMemberHoverBuilder` и `ConstructorHoverBuilder` держали копии обоих фрагментов;
  различаются они только тем, как берут имя параметра и отображаемое имя типа, — это теперь
  аргументы.
- **Проверка.** Красные `HoverParametersTest` (на заглушках) → зелёные; тесты hover (170) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 45. Поддержка многострочных семантических токенов — одно чтение

- **Сделано.** `SemanticTokensHelper.supportsMultilineTokens(InitializeParams)` — чтение
  `textDocument.semanticTokens.multilineTokenSupport`. Восьмистрочные цепочки-копии в
  `CommentSemanticTokensSupplier` и `BslDocSemanticTokensSupplier` удалены.
- **Проверка.** Красный `SemanticTokensHelperCapabilitiesTest` (на заглушке) → зелёный; тесты
  семантических токенов (267), `javadoc`, `spotlessCheck` зелёные.

## Раунд 46. Самый вложенный узел, содержащий позицию

- **Сделано.** `Trees.findInnermostEnclosing(tree, position, type)` и `Trees.encloses(ctx, position)`.
  `NewExpressionReferenceFinder` (самое вложенное `Новый …`) и `SignatureHelpProvider` (самый
  вложенный `doCall`) держали одинаковые рекурсивный поиск и проверку `encloses`, отличаясь только
  типом узла.
- **Проверка.** Красный `TreesTest.innermostEnclosingNode*` (на заглушке) → зелёный; тесты
  signature help, `NewExpression*`, `PlatformConstructor*`, `ReferenceResolver*`,
  `ArchitectureTest` (138) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 47. Сравнение начала токена с позицией

- **Сделано.** `Positions.compareStart(token, position)` — знак сравнения начала токена с позицией
  без создания объектов (горячие пути). Четыре копии с разными знаками сравнения —
  `KeywordCompletion.startsBefore` (`<`), `SignatureHelpProvider.tokenBefore` (`<`),
  `CodeBlockLookup.startsAfter` (`>`), `EventHandlerInvalidSignatureDiagnostic.isAfterPosition`
  (`>=`) — удалены. `SymbolTree.before` (позиция против позиции) теперь делегирует в
  `org.eclipse.lsp4j.util.Positions.isBefore` — та же логика.
- **Проверка.** Красный `PositionsTest.compareStart*` (на заглушке) → зелёный; тесты completion,
  signature help, `types.inferencer`, `SymbolTree*`, `EventHandlerInvalidSignature` (549) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 48. Кеш профилей компиляции методов — один

- **Проблема.** `CompletionMethodTargets` держал свою копию `MemberMethodProfiles` из `types`:
  тот же ключ `ProfileKey(uri, directive)` с тем же порядком и тот же
  `computeIfAbsent(… resolver.methodContext(…))`.
- **Сделано.** `MemberMethodProfiles` перенесён в `types.compilation` (рядом с
  `CompilationContextResolver`, чей результат он запоминает) и открыт; completion и
  `MemberAccessContexts` используют его.
- **Проверка.** Поведение не меняется; тесты completion, `MemberAccess*`, `types.compilation`,
  `UnavailableMemberCall` и `ArchitectureTest` (687) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Итог третьего захода (раунды 32–48)

- **Финальная сверка.** `./gradlew check javadoc` после раунда 48: 852 тестовых класса, 5959 тестов,
  ни одного падения; javadoc и spotless зелёные (javadoc запущен явно — `check` его не включает).
- **Исправленные дефекты** (с красным тестом до исправления): падение многоязычных диагностик на
  настройке без `declaredLanguages` (раунд 38); битая ссылка javadoc после раунда 29 (раунд 43).
- **Новые ограничения:** `DiagnosticTestLayoutTest` (у каждой диагностики свой тест),
  `DiagnosticConfigurationContractTest` (каждая диагностика принимает настройку без параметров).
- **Канонизация:** 20+ копий сведены к функциям `Trees`, `Ranges`, `Positions`, `Regions`,
  `Modules`, `MethodSymbol`, `Reference`, `TypeService`, `HoverParameters`,
  `SemanticTokensHelper`, `MemberMethodProfiles`, к базовым классам `AbstractComplexityDiagnostic`
  и `AbstractTestMethodCodeLensSupplier`; удалены бин `SymbolDefinitionReferenceFactory` и
  недостижимая ветка signature help.
- **Остаток backlog** — решения мейнтейнера (контракты CLI и отчётов, ответ на запрос к
  неизвестному документу, язык сообщений, политика ошибок `update`, статический анализ,
  `Асинх`/`Ждать` в `CanonicalSpellingKeywords`, правки `CLAUDE.md`) и рассмотренные и
  отклонённые с обоснованием варианты.

## Раунд 49. Карта архитектуры и обзор недостающих областей

- **Сделано.** `docs/contributing/architecture/map.md` — модули верхнего уровня с ответственностью и
  контрактом, фактический граф зависимостей (собран из `import`: для каждого каталога —
  `grep -rhoE "^import com\.github\._1c_syntax\.bsl\.languageserver\.[a-z_]+"` с уникализацией),
  владельцы изменяемого состояния и их сброс, перечень машинно-проверяемых стандартов.
- **Проверено по графу.** Рёбра `context`/`configuration` → `diagnostics` идут только в словарь
  `diagnostics.metadata` (лист) — цикла по коду нет; ребро `references` → `types` отсутствует
  (ADR-0003).
- **Области «UI/дизайн-система» и «права доступа»** к серверу языка в обычном смысле не относятся
  (нет UI; нет пользователей и ролей). По доступу найдено одно: сетевые режимы открыты всем
  интерфейсам без проверки источника — в backlog как решение мейнтейнера (высокий приоритет).

## Раунд 50. Обработка ошибок: молчаливые потери диагностической информации

Источник — обзор областей «обработка ошибок / журналирование / конфигурация».

- **Сделано.**
  - `CacheConfiguration.createEhcacheManagerWithRetry`: если все каталоги персистентного кеша
    заняты, менеджер молча переходил на кеш в памяти (а `StatusTransitioner` заглушён в
    `application.properties`) — потеря персистентности не оставляла следа. Теперь WARN с базовым
    путём, числом попыток и последней причиной.
  - `BslContextHolder.load`: ошибка чтения синтакс-помощника журналировалась одним сообщением —
    стек терялся. Теперь исключение передаётся в журнал целиком.
- **Проверка.** Красные `CacheConfigurationTest.testCreateEhcacheManagerWithRetry_FallbackToInMemory`
  (нет WARN) и `BslContextHolderTest.loadFailureIsLoggedWithItsCause` (нет throwable) → зелёные.
- **Рассмотрено и отклонено:** перевод двух ручных `LoggerFactory.getLogger` на `@Slf4j` — Lombok
  генерирует тот же байт-код, правилом ArchUnit стиль не закрепить, выигрыш — формальное
  единообразие; `System.out` в аварийном пути `ParentProcessWatcher` — срабатывает после выхода
  родительского процесса, когда stdout уже никто не читает, и класс осознанно исключён из правила
  о стандартных потоках.

## Раунд 51. `SymbolTypeIndex` не забывал удалённые документы (дефект)

Источник — обзор области «кеширование и владение состоянием».

- **Проблема.** `SymbolTypeIndex` (workspace) держит карты по `MethodSymbol` и по URI, но слушал
  только правку, перепривязку и наполнение. На удаление документа записи не стирались:
  символы методов удалённого файла, а через `getOwner()` и его `DocumentContext`, жили в индексе
  до конца жизни рабочей области. `MethodReturnTypeIndexer` при этом рассчитывает, что значения
  «стираются им же по тому же событию».
- **Сделано.** Обработчик `ServerContextDocumentRemovedEvent` → `clear(uri)`. На закрытие и
  освобождение вторичных данных записи по-прежнему не стираются — объявленные типы читаются по
  дереву символов, которое их переживает (поэтому индекс и не на общей базе
  `AbstractDocumentLifecycleClearableIndex`, которая чистит и по ним).
- **Проверка.** Красный `SymbolTypeIndexDeclaredTypesTest.removedDocumentLeavesNoRecords` (на
  заглушке обработчика) → зелёный; тесты `types.index` и `MethodReturnType*` зелёные.

## Раунд 52. Типы удалённых `.os`-файлов оставались в реестре (дефект, утечка)

- **Проблема.** `OScriptModuleMembersProvider` регистрирует каждый `.os`-документ типом и
  держит источник членов — замыкание над `DocumentContext`. Снятие (`unregister`) вызывалось
  только из `OScriptLibraryIndex.handleDocumentRemoved`, который для небиблиотечного файла
  выходит сразу. Поэтому тип обычного удалённого `.os` оставался в реестре вместе с документом;
  javadoc утверждал обратное. Хуже всего — `LambdaStringTokenizer`: на каждый запрос
  семантических токенов он заводит временный документ `virtual-lambda-<UUID>.os`, и каждый
  такой документ оставлял в реестре тип, а регистрация источника сбрасывала memo членов всех
  типов.
- **Сделано.** `OScriptModuleMembersProvider` сам слушает `ServerContextDocumentRemovedEvent` и
  снимает свои регистрации — у них один владелец; явный вызов из `OScriptLibraryIndex` удалён,
  javadoc `unregister` исправлен.
- **Проверка.** Красный `OScriptModuleMembersProviderTest.removedPlainOsDocumentUnregistersItsType`
  (на заглушке) → зелёный; тесты `types.oscript`, семантических токенов и `OScript*` (570) зелёные.

## Раунд 53. BSL-модуль удалённого и созданного заново файла отдавал старые члены (дефект)

- **Проблема.** `ConfigurationModuleMembersProvider` регистрировал источник членов модуля
  замыканием над `DocumentContext` и на удаление документа не реагировал. Файл, удалённый и
  созданный заново по тому же пути (например, при переключении ветки), — новый
  `DocumentContext`, но та же пара «URI, тип»: регистрация шла по короткому пути «уже есть» и
  только сбрасывала memo, а источник продолжал читать дерево **удалённого** документа. Члены
  модуля оставались прежними до перезапуска; удалённый документ жил в реестре.
- **Сделано.** На каждый URI — одна регистрация, чей источник читает **текущий** документ URI.
  Удаление документа обнуляет его в регистрации (члены пропадают, ссылки на удалённый документ
  нет) и снимает связь URI → тип в `GlobalScopeProvider`; созданный заново файл привязывается к
  той же регистрации — источник не задваивается (в том числе платформенные члены общего модуля).
  Пробный `TypeRegistry.removeMemberSource` по итогу не понадобился и удалён.
- **Проверка.** Красный `ConfigurationModuleMembersProviderTest.removedAndRecreatedModuleServesMembersOfTheCurrentDocument`
  (после удаления оставались методы удалённого файла) → зелёный; тесты `types.*`, completion,
  hover, `ReferenceIndex*` (2950) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 54. Охраняющие условия, скомпилированные до регистрации типов (дефект)

- **Проблема.** `GuardConditionNarrowing` запоминает скомпилированные условия по документу, а имя
  типа в `ТипЗнч(Х) = Тип("…")` разрешает через реестр при компиляции. Сбрасывался кеш только по
  жизненному циклу документа. Условие, разобранное до регистрации конфигурационных типов,
  оставалось без утверждения, и сужение не работало до правки файла — хотя
  `InferredExpressionTypeIndex` по тому же событию сбрасывается (и пересчитывал бы сужение,
  получая из этого кеша прежнее пустое условие).
- **Сделано.** Полный сброс кеша по `ConfigurationTypesRegisteredEvent` и
  `ServerContextPopulatedEvent` (переменные условия разрешаются через индекс ссылок) — так же, как
  у `InferredExpressionTypeIndex`.
- **Проверка.** Красный `GuardConditionNarrowingCacheTest` (на заглушке условие бралось из
  запомненного) → зелёный; тесты `types.inferencer` и `GuardNarrowing*` зелёные; `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 55. Мёртвые настройки журнала и копия выбора исполняемого файла

- **Сделано.**
  - Из `application.properties` удалены уровни журнала для hibernate, hikari, Spring Data/JPA и
    `LocalVariableTableParameterNameDiscoverer`: таких библиотек нет в `runtimeClasspath`
    (проверено `gradlew dependencies`), а класса нет в нынешнем Spring — строки ни на что не
    влияли.
  - `TestRunnerAdapter` выбирал исполняемый файл раннера сам (`SystemUtils.IS_OS_WINDOWS ? …`) —
    теперь `TestRunnerAdapterOptions.getExecutableForCurrentOS()`, как у линз.
- **Проверка.** Поведение не меняется; тесты `codelenses`, `MainApplication*`,
  `BSLLanguageServerTest` зелёные.

## Раунд 56. Кеш семантических токенов рос, пока документ открыт (дефект)

- **Проблема.** `SemanticTokensProvider.tokenCache` получал новый `resultId` на каждый полный
  запрос, а старый снимался только при успешной дельте. Клиент, не пользующийся дельтой, копил по
  массиву токенов всего документа на запрос — до закрытия документа.
- **Сделано.** На документ хранятся два последних результата: дельту клиент запрашивает от
  последнего полученного, а предпоследний нужен, когда ответ с последним до клиента не дошёл
  (запрос отменён после расчёта) — так же устроены существующие тесты дельты «v1 → полный v2 →
  дельта от v1». Более старые вытесняются; сброс по закрытию/удалению документа — как раньше.
- **Проверка.** Красный `SemanticTokensProviderTest.onlyRecentResultsOfDocumentAreKept` (на
  прежнем коде дельта от вытесненного результата считалась) → зелёный; тесты семантических
  токенов (259), `javadoc`, `spotlessCheck` зелёные. Первая версия (один результат на документ)
  уронила три теста дельты — по ним и выбран размер истории.

## Раунд 57. Автодополнение на документе без текста отвечало пустым списком (дефект)

- **Проблема.** В `CompletionProvider` три копии сканирования строки под курсором
  (`dotCompletionInfo`, `currentLineInfo`, `isDotCompletion`) были обёрнуты в
  `catch (Exception) { return null/false; }`. Тела бросать могли лишь одно —
  `DocumentContentUnavailableException` (текста нет: документ закрыт и освобождён), — и его
  глушили: клиент получал пустой список («предложить нечего») вместо «содержимое изменилось»,
  которым отвечают остальные запросы (канонический путь `onDocument`, раунд 16) и после которого
  клиент переспрашивает.
- **Сделано.** Одно сканирование `currentLineInfo` без перехвата; признак «после точки» —
  `LineInfo.afterDot()`; `dotCompletionInfo` и `isDotCompletion` выводятся из него.
- **Проверка.** Красный `BSLTextDocumentServiceTest.completionAfterCloseFailsAsContentModified`
  (пустой список) → зелёный; тесты completion и `BSLTextDocumentServiceTest` (419) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 58. Имя файла конфигурации — одна константа

- **Проблема.** `.bsl-language-server.json` было записано строкой в пяти местах Java-кода: дефолты
  `@Value` у `GlobalLanguageServerConfiguration`, `LanguageServerConfiguration` и
  `LanguageServerConfigurationFactory`, инициализаторы полей `LanguageServerConfiguration`,
  константа `ConfigurationFileSystemWatcher`. Смена имени требовала бы правки каждого, а
  наблюдатель за файлами разошёлся бы с поиском файла молча.
- **Сделано.** `ConfigurationFiles.DEFAULT_FILE_NAME` (владелец поиска и чтения файла); все места
  ссылаются на неё (в `@Value` — конкатенацией констант). `application.properties` остаётся
  внешним источником Spring-свойств.
- **Ограничение.** `ConfigurationFilesTest.defaultFileNameLiteralLivesOnlyInConfigurationFiles`:
  скан `src/main/java` — имя файла строкой встречается только в `ConfigurationFiles` (на прежнем
  коде красный по четырём файлам).
- **Найдено попутно (backlog).** Наблюдатель при незаданном файле узнаёт новый файл конфигурации
  по имени по умолчанию, а не по `app.configuration.path`: при переопределённом пути созданный
  позже файл не подхватится без перезапуска.

## Контрольная точка: `./gradlew check javadoc` после раунда 58

853 тестовых класса, 5967 тестов — без падений; javadoc и spotless зелёные.

## Раунд 59. Очистка одной рабочей области снимала отметки другой (дефект)

- **Проблема.** `ReferenceIndexFiller` — синглтон, а набор `filled` («документ проиндексирован»)
  один на все рабочие области, тогда как данные индекса — per-workspace репозитории. При
  удалении рабочей области A обработчик делал `filled.clear()` — снимал отметки и B. Если
  регистрация типов B заканчивалась позже, её документы не получали повторной индексации
  self-членов до правки (узкая гонка multi-root).
- **Сделано.** На очистке контекста отметки снимаются только у его документов: на первом
  наполненном документе — у всех оставшихся документов этого контекста, вместе с разовой
  очисткой индекса; следующие события находят свою отметку уже снятой и ничего не делают —
  без квадратичного прохода.
- **Проверка.** Красный `ReferenceIndexFillerWorkspacesTest` (отметки B стирались) → зелёный;
  тесты `references`, `ServerContextProvider*`, `MultiWorkspace*` (197) зелёные.

## Раунд 60. Второй парсер JSON (Jackson 2) — удалён

- **Проблема.** Проект читает JSON Jackson 3 (`tools.jackson`), но `KeywordMetadataLoader`
  импортировал `com.fasterxml.jackson.databind`/`core` — Jackson 2, приходящий транзитивно. Две
  библиотеки для одной задачи с разной политикой исключений: у Jackson 2 ошибка разбора — это
  `IOException`, у Jackson 3 — непроверяемое `JacksonException`.
- **Сделано.** Загрузчик переведён на Jackson 3; поведение «битый ресурс → пустые метаданные»
  сохранено перехватом `IOException | JacksonException` (как у `ConfigurationFiles`, раунд 1).
- **Проверка.** Характеризующий `KeywordMetadataLoaderTest.malformedResourceReturnsEmpty` зелёный и
  до, и после перехода.
- **Ограничение.** `ArchitectureTest.no_classes_should_use_jackson_2` — запрет зависимостей от
  `com.fasterxml.jackson.databind..`/`core..` (аннотации `com.fasterxml.jackson.annotation` у
  Jackson 3 свои и разрешены); на прежнем коде красный ровно по этому загрузчику.

## Раунд 61. Встроенные ресурсы `types/registry` — через `BuiltinResources`

- **Сделано.** `BuiltinQueryTables` открывал свой ресурс в обход `BuiltinResources.open`
  (`getResourceAsStream` + собственная проверка на `null`) — теперь так же, как остальные
  загрузчики пакета; отсутствие ресурса по-прежнему даёт пустой список и WARN (в сообщение
  добавлен путь ресурса).
- **Проверка.** Тесты `BuiltinQueryTables*`, `QueryTable*`, `Sdbl*` зелёные.

## Раунд 62. Быстрое исправление `UselessTernaryOperator` не работало у клиента (дефект)

Источник — обзор области «API и контракты данных».

- **Проблема.** Исправление читало `data` диагностики проверкой
  `instanceof DiagnosticAdditionalData`. Внутри сервера это объект, а в запросе code action
  клиент присылает диагностику обратно, и LSP4J отдаёт `data` JSON-деревом — проверка не
  проходила, и исправление по реальному LSP не предлагалось. Тест передавал объекты в памяти и
  этого не видел; остальные потребители нагрузок уже читают её через `LspPayloads.read`.
- **Сделано.** `data` читается через `LspPayloads.read` (объект или JSON-дерево).
- **Проверка.** Красный `UselessTernaryOperatorDiagnosticTest.quickFixIsBuiltFromDiagnosticDataSentBackByClient`
  (`data` — Gson-дерево, как от клиента: исправлений 0) → зелёный; `ArchitectureTest`,
  тесты code action зелёные.

## Раунд 63. Путь файла в JSON-отчёте — от каталога проекта (дефект)

- **Проблема.** `FileInfo.path` относителен каталогу проекта (`-w`), а `JsonReporter` писал его
  как есть: Jackson сериализует `Path` через `toUri()`, то есть разрешает относительный путь от
  рабочего каталога процесса. При `-w`, отличном от него, «полный путь к файлу» (так в
  `docs/reporters/json.md`) указывал не туда — та же ошибка, что раунд 7 исправил у SARIF.
- **Сделано.** `JsonReporter` берёт `workspaceDir` из `ReportContext` и пишет путь, разрешённый от
  него. При умолчании (`-w .`) вывод прежний — побайтовый `ReporterOutputFormatTest` зелёный.
- **Проверка.** Красный `JsonReporterTest.filePathIsResolvedAgainstWorkspaceDir` (путь вёл в
  рабочий каталог процесса) → зелёный; тесты `reporters` и `AnalyzeCommand*` (16 классов)
  зелёные.
- **Остальные находки обзора контрактов** меняют видимый вывод (TSLint, SARIF/Generic, важность,
  JUnit, CodeQuality, схема `codeLens`, MCP, CLI) — в backlog как решения мейнтейнера.

## Раунд 64. Переключатели линз тестов — в схеме и документации

- **Проблема.** `codeLens.parameters` принимает `runTest`, `runAllTests`, `debugTest` (идентификаторы
  supplier'ов линз тестов), но их не было ни в `schema.json`, ни в `ConfigurationFile.md` обеих
  локалей: редактор с подсказками по схеме их не предлагал, а документация молчала.
  `ConfigurationSchemaDefaultsTest` ходит только от схемы к коду и такого не видит.
- **Сделано.** Три ключа добавлены в схему и в обе локали документации (описания сверены с
  кодом: «Запустить все тесты» стоит над первым методом файла, «Отладить тест» показывается
  только при заданных `testRunner.debugTestArguments`).
- **Ограничение.** `SupplierIdsSchemaTest`: набор ключей `codeLensParameters`/`inlayHintParameters`
  в схеме равен набору идентификаторов бинов-supplier'ов (направление «код → схема» и обратно);
  на прежней схеме красный ровно по трём ключам.

## Контрольная точка: `./gradlew check javadoc` после раунда 64

855 тестовых классов, 5973 теста — без падений; javadoc и spotless зелёные.

## Итог четвёртого захода (раунды 49–64)

- **Карта архитектуры** (`map.md`): модули, фактический граф зависимостей, владельцы состояния,
  перечень машинных проверок.
- **Обзор недостающих областей** — кеширование и владение состоянием, обработка ошибок и журнал,
  конфигурация, API и контракты данных, сетевой доступ.
- **Исправленные дефекты** (каждый — с красным тестом до исправления): утечки и устаревшие данные
  реестра типов при удалении документов (51–53), охраняющие условия до регистрации типов (54),
  рост кеша семантических токенов (56), автодополнение без текста (57), отметки индекса между
  рабочими областями (59), быстрое исправление по данным от клиента (62), путь в JSON-отчёте (63);
  молчаливые потери диагностики в журнале (50).
- **Новые ограничения:** `no_classes_should_use_jackson_2` (ArchUnit), `SupplierIdsSchemaTest`
  (идентификаторы supplier'ов ↔ схема), скан литерала имени файла конфигурации.
- **Остаток** — решения мейнтейнера (сетевая открытость, форматы отчётов, контракты MCP и CLI,
  Sentry, перезагрузка синтакс-помощника, правки `CLAUDE.md`) и рассмотренные и отклонённые с
  обоснованием варианты.

## Раунд 65. Контекст текущей рабочей области — `ServerContextProvider.getCurrentServerContext`

Источник — остаточное сканирование `types/`, `references/`, `context/`, `cfg/`, `formatting/`,
`folding/`, `color/`, `mcp/`, `cli/`, `lsp/` и доступа к данным (раунд 64): вне `types/` и одной
мелочи в `mcp/` существенных дублей не найдено; доступ к метаданным и файлам централизован
(`DocumentContext.getMdObject`, `ServerContext.findCommonModule`/`getDocument`, чтение файла — одно
место).

- **Проблема.** Единственный параллельный путь к данным: «контекст рабочей области текущего
  потока» — `WorkspaceContextHolder.get()` → проверка на `null` → `getAllContexts().get(uri)` →
  проверка на `null` — шестью копиями (`ConfigurationGenericExpander`, `QueryTableResolver`,
  `MetadataCollectionSpecializer`, `ConfigurationTypesProvider`, `MethodReturnTypeIndexer`,
  `DiagnosticProvider`); у `ConfigurationTypesProvider` — без проверки URI (на `null` бросил бы NPE).
- **Сделано.** `ServerContextProvider.getCurrentServerContext()` (`Optional`); копии удалены.
  Модульные тесты четырёх классов заглушали внутренний путь (`getAllContexts`) — переведены на
  новый метод; выбор рабочей области по потоку проверяет `ServerContextProviderTest`.
- **Проверка.** Красный `ServerContextProviderTest.currentServerContextIsTheWorkspaceSelectedInThread`
  (на заглушке) → зелёный; тесты `types.registry`, `MethodReturnType*`, `DiagnosticProvider*`,
  `QueryTable*`, `ArchitectureTest` (84 класса) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 66. Канонические помощники вместо копий в `types/` и `mcp/`

Источник — пункты 2, 6, 7, 8 остаточного сканирования (раунд 64). Новых помощников нет: везде
уже был канонический, копии появились до него или мимо него.

- **Self-тип модуля в `EventHandlerResolver`.** Своя карта «вид модуля → русское имя обёртки»
  и `mdoSpecificQualifiedName` повторяли `ConfigurationModuleMembersProvider.selfTypeQualifiedName`
  — того, кто этот тип регистрирует; разойтись они могли молча (обработчик не нашёл бы событие).
  Резолвер берёт имя у провайдера; семейства (`ModulePlatformTypeNames.familyName`) и особый
  случай общего модуля остались как были.
- **`Неопределено`.** Пять приватных копий `new TypeRef(PRIMITIVE, "Неопределено")`
  (`ReturnTypeFromBodyInference`, `OpenDataObjectInference`, `ExpressionTypeInferencer`,
  `GuardConditionNarrowing`, `FormParametersRegistrar`) ссылаются на `TypeRef.UNDEFINED`.
- **Поиск метода по имени** в `DeclaredParameterTypeResolver.localMethod` — линейный проход
  `getMethods()` вместо `SymbolTree.getMethodSymbol` (тот же поиск без учёта регистра, по
  упорядоченному массиву). Модульный тест заглушал `getMethods()` — переведён на канонический метод.
- **Первый возвращаемый тип члена** — три копии тела `MemberDescriptor.returnType()`
  (`CompletionProvider`, `GlobalMemberSearchTool`, `GlobalMemberInfoTool`) заменены вызовом.
- **Проверка.** Поведение не меняется, новых тестов нет; `types.inferencer`, `types.registry`,
  `*Completion*`, `mcp`, `*EventHandler*`, `ArchitectureTest` (1630 тестов) и `*Hover*`
  зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 67. Параметр метода по имени — `MethodSymbol.getParameterDefinition`

Источник — пункт 5 остаточного сканирования (раунд 64).

- **Проблема.** «Параметр метода с таким именем без учёта регистра» — восемь копий фильтра по
  `getParameters()`: пять в `DeclaredParameterTypeResolver` (два цикла и три потока, один из них
  через `anyMatch`), `SymbolTypeIndex.describedParameterTypes`,
  `VariableSymbolMarkupContentBuilder.docFieldIndex`, `AnnotationParamSymbolMarkupContentBuilder`.
  Обратный запрос («переменная параметра») уже был каноническим — `getParameterVariable`.
- **Сделано.** `MethodSymbol.getParameterDefinition(String)` рядом с `getParameterVariable`;
  копии удалены. Оставлены поиски, которым нужен ещё и **номер** параметра
  (`DeclaredParameterTypeResolver.typesOf` — для контракта события по позиции,
  `EventContractFormatter`), и сопоставление параметров **аннотации**
  (`OScriptMetaAnnotationResolver`) — это другой список.
- **Тесты.** `SymbolTreeTest.parameterDefinitionIsFoundByNameIgnoringCase` красный на заглушке →
  зелёный. Мок `MethodSymbol` в `DeclaredParameterTypeResolverTest` вызывает реальный метод по
  умолчанию (`thenCallRealMethod`) — иначе мок отвечает пустым.
- **Проверка.** `context.symbol`, `types.inferencer`, `types.index`, `types.oscript`, `*Hover*`,
  `*MarkupContentBuilder*`, `*AutumnNavigation*` (114 классов, 867 тестов) зелёные; `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 68. Специализация дженерика по имени объекта — `TypeRegistry.findSpecialization`

Источник — пункт 3 остаточного сканирования (раунд 64).

- **Проблема.** «У дженерика ровно один параметр → подставить имя объекта → найти
  зарегистрированную специализацию» — шесть копий: `CatalogOwnerTypesRegistrar`,
  `RegisterTypesRegistrar` (три: достройка членов, расширение записи, `specializedByName`),
  `ConfigurationTypesProvider.registerHierarchySuppressions`,
  `MetadataCollectionSpecializer.registerOwnMetadata`. Расходились в мелочи: три копии
  отбрасывали «специализацию», совпавшую с самим дженериком (подстановка не изменила имени),
  остальные нет — и вешали бы члены, подавления и расширения на сам дженерик, то есть на все
  объекты семейства сразу.
- **Сделано.** `TypeRegistry.findSpecialization(generic, argument)` с проверкой всех трёх
  условий; копии и `RegisterTypesRegistrar.specializedByName` удалены. Привязка параметра
  (`bindings`) там, где она нужна дальше (`registerMemberExpansion`, достройка членов регистра),
  строится после поиска. Не копия и не тронута — `registerEnumValueExpansion`: тип менеджера
  ей передан, специализацию она не ищет.
- **Тесты.** `TypeRegistrySpecializationTest.findSpecializationReturnsRegisteredSpecializationOfSingleParameterGeneric`
  красный на заглушке → зелёный (найдена; не зарегистрирована; не дженерик; подстановка
  вернула сам дженерик).
- **Проверка.** `types.registry`, `types.inferencer`, `*Completion*`, `*Hover*`,
  `ArchitectureTest` (160 классов, 1492 теста) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 69. Уточнение коллекции под её строку — `CollectionReturnsSpecializer.register`

Источник — пункт 4 остаточного сканирования (раунд 64), последний из найденных.

- **Проблема.** Регистрация уточнённых членов коллекции («найти строку таблицы значений →
  override коллекции поверх членов обобщённой с подменой строки и выгрузкой») — три копии:
  `FormDataTypesRegistrar.specializeCollectionReturns` (данные формы), `RegisterTypesRegistrar`
  (набор записей), `ConfigurationTypesProvider.registerTabularSectionPlatformMembers`
  (табличная часть). Наружу из `CollectionReturnsSpecializer` торчали две детали —
  `specialize` и `unloadedRow`, — которые каждый собирал сам.
- **Сделано.** `CollectionReturnsSpecializer.register(...)`; `specialize` и `unloadedRow` стали
  приватными — модуль углубился: снаружи одна операция вместо трёх шагов. Приватный
  `specializeCollectionReturns` в `FormDataTypesRegistrar` оставлен однострочным: у него четыре
  вызова и javadoc о том, зачем уточнение нужно любой коллекции данных формы.
- **Тесты.** Новый `CollectionReturnsSpecializerTest.registeredCollectionReturnsItsOwnRow`
  красный на заглушке → зелёный.
- **Проверка.** `types.registry`, `types.inferencer`, `*Completion*`, `*Hover*`,
  `ArchitectureTest` (161 класс, 1493 теста) зелёные; `javadoc`, `spotlessCheck` зелёные.
- **Итог остаточного сканирования раунда 64:** все восемь пунктов закрыты (65–69).

## Контрольная точка: `./gradlew check javadoc` после раунда 69

`BUILD SUCCESSFUL in 12m 20s`: 856 тестовых классов, 5977 тестов, падений нет.

## Раунд 70. `format` без найденных файлов — сообщение об ошибке

Источник — бэклог («завершается с кодом 1 без сообщения»).

- **Проблема.** Если путь существует, но BSL/OS-файлов в нём нет, `format` возвращал 1 молча:
  у несуществующего пути причина в журнале была, у пустого каталога — нет.
- **Сделано.** Сообщение уровня ERROR с переданными путями; код возврата 1 прежний (его
  закрепляет тест, и он часть поведения CLI).
- **Тесты.** `FormatCommandTest.callReturnsOneWhenNoFilesFound` дополнен проверкой записи в
  журнале — красный до исправления, зелёный после.
- **Проверка.** `FormatCommandTest` (8 тестов), `spotlessCheck` зелёные.

## Раунд 71. Точки внедрения «ОСени» — `AutumnComponentInferencer.injectionCandidates`

Источник — сканирование `codeactions/`, `types/oscript/` и др. после раунда 69 (бэклог, пункт 4).

- **Проблема.** «Какие объявления класса могут быть точками внедрения» — параметры конструктора
  и поля модуля, без повторов параметров среди переменных дерева (`VariableKind.PARAMETER`) —
  было записано дважды: индексом точек внедрения (обратная навигация «кто внедряет желудь») и
  code action перехода к производителю. Новый вид точки, добавленный в одном месте, потерялся бы
  в другом — переходы в обе стороны разошлись бы.
- **Сделано.** Статический `injectionCandidates(SymbolTree)` и запись `InjectionCandidate`
  рядом с `InjectedBean`; внедряется ли желудь, по-прежнему решает `injectedBean`. Статический
  — чтобы модульные тесты индекса, мокающие инференсер, видели настоящий перечень.
- **Тесты.** `AutumnComponentInferencerTest.injectionCandidatesAreConstructorParametersAndModuleFieldsOnce`
  красный на заглушке → зелёный.
- **Проверка.** `types.oscript`, `*Autumn*`, `codeactions` (35 классов, 270 тестов) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 72. Фиксация и отказ от файла отчёта — в `ReportFile`

Источник — бэклог, пункт 3 сканирования после раунда 69.

- **Проблема.** Шесть файловых репортёров повторяли окончание жизненного цикла: `endReport` —
  `commit()` и строка журнала «… report saved to …», `abortReport` — «закрыть, если файл
  открыт». Общий базовый класс не подходит: часть репортёров наследует
  `AbstractDiagnosticReporter`, часть — нет.
- **Сделано.** `ReportFile.commit(reportName)` фиксирует и пишет строку журнала (тот же текст),
  `ReportFile.discard(reportFile)` отказывается от начатого отчёта; безымянный `commit()` стал
  приватным. У репортёров ушли собственные логгеры — журналировать им больше нечего.
- **Тесты.** `ReportFileTest.commitWithReportNameAnnouncesWhereReportIsSaved` и
  `discardDeletesOpenedReportAndToleratesUnstartedOne` красные на заглушках → зелёные.
- **Проверка.** `reporters` (включая побайтовый `ReporterOutputFormatTest`), `AnalyzeCommandTest`
  (16 классов, 57 тестов) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 73. Типы параметров `.os`-метода — по имени, через `DescribedTypeResolver`

Источник — бэклог, пункт 1 сканирования после раунда 69.

- **Дефект.** `OScriptModuleMembersProvider.toMemberDescriptor` собирал типы членов класса из
  описания сам и сопоставлял строки секции «Параметры» с параметрами **по номеру**. Описание,
  перечисляющее параметры не в порядке сигнатуры или пропускающее один, давало параметру чужой
  тип; у BSL-модулей то же описание читалось верно — описание к параметру привязывает разбор
  метода, по имени (`ParameterDefinition.getDescription()`). Кроме того, у `.os` терялся тип
  элемента коллекции («Массив из Строка» → просто `Массив`) и не отсекалось пояснение за именем.
- **Сделано.** Типы параметров — `DescribedTypeResolver.parameterTypes`, как у BSL; у резолвера
  появился общий `types(List<TypeDescription>)`. Тип возврата `.os` по-прежнему — первая
  резолвящаяся запись (правило отличается от BSL — вынесено в бэклог как решение). Свой
  `resolveTypes` удалён.
- **Тесты.** Новый `OScriptMethodDescriptionTypesTest` — описание с переставленными параметрами
  и `Массив из Строка`: красный (первому параметру доставалось `Число`) → зелёный.
- **Проверка.** `types.oscript`, `types.registry`, `*Hover*`, `*Completion*`, `*SignatureHelp*`
  (150 классов, 1466 тестов) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 74. Тип прилепляемой коллекции «ОСени» — через `DescribedTypeResolver`

Источник — тот же пункт 1, вторая копия.

- **Дефект.** `AutumnCollectionIndex` резолвил тип возврата `Получить()` по сырому имени записи:
  «ФиксированныйМассив из Строка» в реестре не находилось, и тип коллекции оставался неизвестным
  (срабатывал запасной путь по имени коллекции). Типы элементов коллекции не разбирались вовсе.
- **Сделано.** Тип — `DescribedTypeResolver.types`, тот же разбор, что у параметров и
  возвращаемых значений BSL и `.os`. Индекс зависит от резолвера вместо реестра, свой
  `resolveTypes` удалён.
- **Тесты.** `AutumnCollectionIndexTest.getterReturnedTypeIsReadWithoutExplanationTail` красный →
  зелёный; прочие тесты индекса (имена без пояснения) не изменились.
- **Проверка.** `types.oscript`, `*Autumn*`, `codeactions` (36 классов, 272 теста) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 75. Индекс «имя → значения» с удалением вклада документа — `UriScopedNameIndex`

Источник — бэклог, пункт 2 сканирования после раунда 69.

- **Проблема.** Одна и та же пара карт — «имя в нижнем регистре → конкурентное множество» и
  обратная «URI → имена» для точечного удаления вклада документа — была написана четырежды:
  `AutumnBeanIndex`, `AutumnInjectionPointIndex` и дважды в `TypeRelationIndex` (родители и
  интерфейсы). Отличия — только во внешнем виде: у одних значение несёт свой URI, у
  `TypeRelationIndex` значение и есть URI, у родителя имя одно, а не множество.
- **Сделано.** `types/oscript/UriScopedNameIndex<V>` с функцией «значение → документ»: `add`,
  `get` (без учёта регистра), `namesOf(uri)`, `removeByUri`, `clear`. Все четыре копии сведены к
  нему; приведение регистра, удаление опустевших имён и разбор обратной карты ушли из индексов.
- **Тесты.** Новый `UriScopedNameIndexTest` — три поведенческих теста красные на заглушке →
  зелёные (`clear` на заглушке проходит вырожденно и сторожит реализацию).
- **Проверка.** `types.oscript`, `*Autumn*`, `codeactions`, `codelenses`, `*Implementation*`,
  `ArchitectureTest` (56 классов, 364 теста) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 76. Остаток сканирования: javadoc `Trees.encloses`, копия в `ModuleReference`, отказы

- **`Trees.encloses`** — javadoc обещал «позиция на границах узла», а конец не включается (как у
  `Ranges.containsPosition(Range, …)`). Поведение верное и нужное `findInnermostEnclosing`;
  исправлено описание, а поведение закреплено характеризующим тестом
  `TreesTest.enclosesIncludesStartAndExcludesEnd` (прямых тестов у метода не было).
- **`ModuleReference.extractMethodNameFromModifier`** повторял цепочку `accessCallMethodName` того
  же класса — теперь вызывает её. Прочие null-безопасные цепочки «вызов → имя метода» в
  провайдерах заканчиваются разным (текст, токен, диапазон) — трёхстрочные, оставлены.
- **Отклонены с обоснованием** (бэклог): аннотации конструктора `.os` тремя способами (разные
  блокировки и круг файлов — намеренно), сборка refactor-`CodeAction` (отличия видимы клиенту).
- **Итог сканирования после раунда 69:** четыре существенных находки закрыты (71–75), две
  отклонены, мелочь закрыта; в `inlayhints/`, `rename/`, `aop/`, `websocket/` дублей не найдено.
- **Проверка.** `TreesTest`, `*ModuleReference*`, `*CommonModule*`, `references` (81 класс,
  341 тест) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка: `./gradlew check javadoc` после раунда 76

`BUILD SUCCESSFUL in 12m 14s`: 858 тестовых классов, 5987 тестов, падений нет.

## Раунд 77. Специализация дженерика семейства — по разу, а не по разу на дженерик

Источник — второе, углублённое сканирование `types/` (после раунда 76).

- **Дефект.** `ConfigurationTypesProvider.registerFamilySpecializations` обходил дженерики
  семейства и на каждый одно-параметрический звал `ConfigurationGenericExpander`, который сам
  обходит те же дженерики. При k дженериках с общим параметром (у справочника — ссылка, объект,
  менеджер, выборка, список…) каждая специализация регистрировалась k раз, а
  `registerSpecialization` на каждый вызов добавляет источник членов. Результат выглядел верным
  (дедуп по имени в `getMembers`), но каждая копия вычислялась при каждом пересчёте членов.
- **Сделано.** Экспандер зовётся по разу на имя параметра семейства.
- **Тесты.** `ConfigurationTypesProviderHelpersTest.tryRegister_specializesEachFamilyGenericOnce`
  (шпион реестра, два дженерика семейства) — красный (два вызова) → зелёный.
- **Проверка.** `types.registry`, `types.inferencer`, `*Completion*`, `*Hover*` (160 классов)
  зелёные.

## Раунд 78. Ссылка `См.` на объект метаданных с английским видом

Источник — то же углублённое сканирование `types/`.

- **Дефект.** `SymbolTypeIndex.resolveMetadataPath` собирал имя типа из вида, как он записан в
  ссылке, и русского суффикса: `См. Catalog.Товары.Товары` давало `CatalogТабличнаяЧасть.…` и
  `CatalogОбъект.…` — таких имён не регистрирует никто (английские алиасы —
  `CatalogTabularSection.…`/`CatalogObject.…`), и параметр оставался без типа. Русская запись
  того же пути работала.
- **Сделано.** Вид нормализуется к русскому через `MDOType.fromValue` — тот же разбор вида, что
  у запросов и диагностик; неизвестное слово остаётся как есть.
- **Тесты.** `MetadataSeeRefInferenceTest.seeRefWithEnglishKindResolvesLikeRussianOne` (табличная
  часть и реквизит объекта через `Catalog.`) — красный (пусто) → зелёный; фикстура
  `MetadataSeeRef.bsl` дополнена методом с английскими ссылками.
- **Проверка.** Все тесты `types` (304 класса, 2477 тестов) зелёные; `javadoc`, `spotlessCheck`
  зелёные.

## Раунд 79. Вложенные соединение и ВЫБОР в подсветке запроса — закреплено тестами

Источник — сканирование `documenthighlight/` и др. после раунда 76: утверждалось, что подсветка
берёт внешнее соединение вместо вложенного в подзапрос и внешний `ВЫБОР` вместо вложенного в его
операнд (ручной поиск узла вместо `Trees.findInnermostEnclosing`).

- **Проверено — дефекта нет.** Тесты на оба случая зелёные на текущем коде: обход
  `Trees.findAllRuleNodes` отдаёт внутренний узел раньше внешнего, поэтому первый подходящий и есть
  самый вложенный. Ручной поиск оставлен — он не расходится с каноническим по результату.
- **Тесты оставлены как сторожа**: `SDBLJoinDocumentHighlightSupplierTest.joinInsideSubqueryHighlightsItselfNotTheEnclosingJoin`,
  `SDBLCaseDocumentHighlightSupplierTest.caseNestedInOperandHighlightsItselfNotTheEnclosingCase` —
  поведение на вложенности до сих пор не было закреплено ничем.

## Раунд 80. Свёртка рангов автодополнения — `CompletionPriority.Fold`

Источник — бэклог, пункт 8 углублённого сканирования.

- **Проблема.** Свёртка «есть доступная альтернатива / есть недоступная → ранг» была записана
  четырежды (`CompletionContextEvaluation` ×3, `CompletionMethodEvaluation`), а готовый для неё
  `CompletionPriority.combine(int[])` не вызывался нигде: массив не подходит циклам с досрочным
  выходом (`rankSharedReceiverUnion` возвращает `null` посреди обхода).
- **Сделано.** Накопитель `CompletionPriority.Fold` (`add`/`result`); четыре копии сведены к нему,
  мёртвый `combine(int[])` удалён, `combine(boolean, boolean)` стал приватным.
- **Тесты.** Новый `CompletionPriorityTest` — шесть из девяти случаев красные на заглушке
  (три «всё доступно» совпадают с ответом заглушки) → зелёные.
- **Проверка.** `completion`, `*Completion*` (32 класса, 372 теста) зелёные; `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 81. Сборка `DiagnosticInfo` — одним рецептом фабрики

Источник — тот же пункт 8.

- **Проблема.** «Классы диагностик → `new DiagnosticInfo(класс, конфигурация, интернер)`» — четыре
  копии: три метода `DiagnosticInfosFactory` и `DiagnosticInfos.init`.
- **Сделано.** `init` и обе карты фабрики строятся из `createDiagnosticInfos`; `DiagnosticInfos`
  больше не держит интернер. Обе карты `DiagnosticInfos` по-прежнему над одним списком
  экземпляров — `refresh()` обходит только `byCode` (отмечено комментарием).
- **Не сделано (решение):** удаление не вызываемых в коде `createDiagnosticInfosByCode`/`ByClass` —
  фабрика публична через `BSLLSBinding`, это внешний контракт.
- **Проверка.** Поведение не меняется, новых тестов нет; `diagnostics.infrastructure`,
  `BSLLSBindingTest`, `*DiagnosticInfo*`, `*DiagnosticProvider*` и др. (10 классов, 51 тест)
  зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 82. Обходы канонических помощников в `types/`

Источник — пункт 7 углублённого сканирования `types/`.

- `TableCollectionInference.resolveMember` повторял `TypeRegistry.findMember` (тот же поиск через
  `MemberLookupSession`) по каждому типу получателя — теперь зовёт его. Модульный тест
  `ReturnBodyMemberLookupReuseTest` мокал реестр и стаб `getMembers` — мок теперь вызывает
  настоящий `findMember` (`thenCallRealMethod`), счётчик просмотров проверяет то же.
- `SymbolTypeIndex.findLocalFunction` — линейный проход методов вместо
  `SymbolTree.getMethodSymbol(name).filter(isFunction)`.
- `ConfigurationModuleMembersProvider.register` собирал русское имя self-типа модуля сам, мимо
  `selfTypeQualifiedName`, по которому self-тип ищет резолвер обработчиков (раунд 66), — теперь
  имя одно; английский алиас по-прежнему строится рядом.
- **Проверка.** Все `types`, `*EventHandler*`, `*Hover*`, `*Completion*` (347 классов) зелёные
  после правки мока; `javadoc`, `spotlessCheck` зелёные.

## Раунд 83. Имя ссылочного типа владельца — `FormPlatformTypes.typeNameWithSuffix`

`CatalogOwnerTypesRegistrar.refTypeName` побуквенно повторял `FormPlatformTypes.typeNameWithSuffix`
(«`Справочник.Х` → `СправочникСсылка.Х`») — удалён. Общий помощник для остальных мест, где имя
типа склеивается из вида, суффикса и имени, отклонён (бэклог, пункт 4). Тесты `types.registry`
(78 классов) зелёные.

## Раунд 84. Типизированная коллекция — `CollectionReturnsSpecializer.registerCollection`

Источник — пункт 1 углублённого сканирования `types/`.

- **Проблема.** Три шага «тип элемента — своя строка → наследование свойств обхода от обобщённой
  коллекции → уточнение членов под строку» повторялись в пяти местах (набор записей, табличная
  часть объекта, три вида коллекций данных формы), и в трёх из них — с одинаковым
  предупреждением: порядок первых двух шагов обязателен, иначе обход теряет колонки.
- **Сделано.** `registerCollection` выполняет шаги в нужном порядке; копии и приватная обёртка
  `FormDataTypesRegistrar.specializeCollectionReturns` удалены. Строки набора записей в данных
  формы оставлены на `register`: наследование свойств там делает вызывающий для всех видов
  данных формы (отмечено комментарием) — порядок при этом верный.
- **Тесты.** `CollectionReturnsSpecializerTest.registeredTypedCollectionIteratesOverItsOwnRow`
  красный на заглушке → зелёный.
- **Проверка.** Все `types`, `*Hover*`, `*Completion*` (339 классов, 2912 тестов) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 85. Конфигурационный тип с английским именем — `TypeRegistry.registerConfigurationType(ru, en)`

Источник — пункт 3 углублённого сканирования `types/`.

- **Проблема.** «Завести тип по русскому имени и, если английское есть и отличается, — алиас»
  было записано восемь раз (`FormTypeFactory`, `ConfigurationTypesProvider` ×6 с приватным
  `registerWithAlias`, `ConfigurationModuleMembersProvider`, `XdtoTypesProvider`) с разными
  проверками: где-то на `null`, где-то на пустоту, где-то ни на что.
- **Сделано.** Перегрузка `registerConfigurationType(ru, en)` с одной проверкой (`null`, пустое,
  совпадающее — без алиаса); приватный `registerWithAlias` удалён. Отображаемое имя по-прежнему
  задаёт вызывающий — у разных видов типов оно своё (у XDTO и форм — полные имена, у
  объектных типов — от специализации), различие осознанное. Подозрение сканирования на `XdtoTypesProvider`
  (нет проверки пустого английского имени) не подтвердилось: префиксы языков разные, имя никогда
  не пустое и не совпадает.
- **Тесты.** `TypeRegistryRegistrationTest.registerConfigurationTypeWithEnglishNameResolvesByBothNames`
  красный на заглушке → зелёный.
- **Проверка.** Все `types`, `*Hover*`, `*Completion*`, `*EventHandler*` (347 классов, 2955 тестов)
  зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 86. Параметр с другими типами — `ParameterDescriptor.withTypes`

Источник — пункт 6 углублённого сканирования `types/`.

- **Проблема.** Четыре места (`MemberDescriptor.specialize`, `PlaceholderBinder`,
  `CollectionReturnsSpecializer`, `StructureParameterFieldsRegistrar`) пересобирали параметр
  шестиаргументным конструктором, переписывая все поля ради одного — типов; пропуск любого поля
  (например, `variadic`) терял бы его молча.
- **Сделано.** `withTypes` рядом с уже существовавшим `withVariadic`; четыре места сведены к нему.
  Аналог для сигнатур (`withReturnTypes`) и обход `MdoMemberFactory.property` — оставлены в
  бэклоге: места различаются (часть сбрасывает `generic`, часть меняет и параметры).
- **Тесты.** `ParameterDescriptorTest.withTypesKeepsEverythingButTypes` красный на заглушке →
  зелёный.
- **Проверка.** Все `types`, `*Hover*`, `*Completion*`, `*SignatureHelp*` (343 класса, 2972 теста)
  зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 87. Подсветка парного ключевого слова при курсоре сразу за ним

Источник — сканирование `documenthighlight/` после раунда 76 (пункт 5).

- **Дефект.** `DocumentHighlightProvider` находит токен и при курсоре сразу за ним (повтор на
  символ левее), но поставщики подсветки метода и области искали свою конструкцию по исходной
  позиции курсора. За `КонецПроцедуры` / `#КонецОбласти` курсор стоит уже за концом диапазона
  (конец исключён) — и подсветки не было, хотя у `Процедура`/`#Область` в той же позиции
  (сразу за словом) она есть.
- **Сделано.** `SubroutineDocumentHighlightSupplier` и `RegionDocumentHighlightSupplier` ищут
  конструкцию по началу найденного токена; у области, если токена не дали, — по курсору, как
  раньше.
- **Тесты.** `SubroutineDocumentHighlightSupplierTest.endProcedureKeywordWithCursorRightAfterItHighlightsTheProcedure`,
  `RegionDocumentHighlightSupplierTest.regionEndWithCursorRightAfterItHighlightsTheRegion` — красные
  (пусто) → зелёные.
- **Проверка.** `documenthighlight`, `*DocumentHighlight*` (13 классов, 77 тестов) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 88. Подсветка `ВЫБОР … КОНЕЦ` в запросе при курсоре сразу за `КОНЕЦ`

Тот же дефект, что в раунде 87, в подсветке языка запросов: токен находился и при курсоре
сразу за `КОНЕЦ`, а выражение `ВЫБОР` искалось по курсору — за концом выражения. Теперь — по
началу найденного токена. Соединение не тронуто: его диапазон тянется за `ПО` до конца условия,
и курсор за ключевым словом соединения из него не выходит — красного теста для него нет.
`SDBLCaseDocumentHighlightSupplierTest.endKeywordWithCursorRightAfterItHighlightsTheCase` красный
(пусто) → зелёный; тесты подсветки (13 классов) зелёные.

## Контрольная точка: `./gradlew check javadoc` после раунда 88

`BUILD SUCCESSFUL in 11m`: 859 тестовых классов, 6006 тестов, падений нет.

## Раунд 89. Сторож канонических реализаций — `CanonicalImplementationsTest`

- **Проблема.** Дубли, убранные в раундах 66–86, ничем не закреплены: следующая копия рецепта
  прошла бы сборку молча (раунд 66 сам нашёл копии, появившиеся мимо уже существовавшего
  помощника).
- **Сделано.** Параметризованный тест по исходникам: девять образцов скопированной записи — каждый
  со своим каноническим владельцем (`TypeRef.UNDEFINED`, `MemberDescriptor.returnType()`,
  `MethodSymbol.getParameterDefinition`, `TypeRegistry.findSpecialization`,
  `registerConfigurationType(ru, en)`, сборка `DiagnosticInfo`, `ReportFile.commit(name)`,
  `CompletionPriority.Fold`, `CollectionReturnsSpecializer.registerCollection`). Образцы узкие —
  ровно та запись, что копировалась: при подборе выяснилось, что «первый тип набора» в загрузчиках
  метаданных и «тип элемента + наследование» без уточнения членов — другая семантика, их образец
  не ловит.
- **Проверка сторожа.** Каждый образец проверен на версии файла до соответствующего раунда
  (`git show <коммит>~1:…`) — все девять находят исходную копию; на текущем коде — 9 из 9 зелёные.
- **Ацикличность и границы** (критерии приёмки) уже машинно проверяются: `ArchitectureTest.layer_dependencies_are_respected`
  (карта слоёв с белыми списками, без обратных рёбер) и `acyclic_domains_stay_free_of_cycles`;
  полный `check` после раунда 88 их прогнал.

## Раунд 90. Подсветка: поиск токена и ближайшего цикла — через `Trees`

Источник — бэклог, пункт 9 (остаток по `documenthighlight/`).

- `DocumentHighlightProvider` (и его копия в тестовом `DocumentHighlightTestUtils`) вручную
  повторял «токен у курсора, иначе — на символ левее»; второй шаг — это ровно
  `Trees.findTerminalNodeEndingAtPosition` (токен, не содержащий курсор, но содержащий символ
  левее, кончается у курсора). Оба сведены к `findTerminalNodeContainsPosition(…).or(…EndingAt…)`.
- `LoopStatementDocumentHighlightSupplier.findNearestLoopStatement` — ручной подъём «сам узел или
  ближайший предок с правилом из набора»; у `Trees` был такой вариант для одного правила и подъём
  по набору без самого узла. Добавлен `Trees.getAncestorOrSelfByRuleIndex(узел, набор)` —
  парный к одиночному; ручной обход удалён. Прочие ручные подъёмы (`AbstractMagicValueDiagnostic`,
  `FlowLayout`) — с ограничением глубины или другим условием, не копии.
- **Отклонено:** `addTokenHighlight` в двух базовых классах (BSL и запросы) — четырёхстрочные,
  разные иерархии; общий помощник — формальное единообразие.
- **Тесты.** `TreesTest.ancestorOrSelfByAnyRuleStartsFromTheNodeItself` красный на заглушке →
  зелёный; поведение провайдера закрыто тестами «курсор сразу за токеном» (раунды 87–88).
- **Проверка.** `TreesTest`, `documenthighlight`, `ArchitectureTest`, `CanonicalImplementationsTest`
  (16 классов, 120 тестов) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 91. Дочерние объекты формы как свойства — `FormPlatformTypes.namedProperties`

Источник — пункт 5 углублённого сканирования `types/`.

- **Проблема.** Реквизиты (`FormDataTypesRegistrar.buildAttributeMembers`), элементы
  (`FormItemTypesRegistrar.buildItemMembers`) и команды формы (`FormParametersRegistrar.buildCommandMembers`)
  становились свойствами по одному правилу — пропустить безымянные, из одноимённых без учёта
  регистра оставить первый, имя одно в обеих локалях, описание — заголовок, — записанному трижды.
  Разойдись правило (например, дедупликация) в одном месте — `Элементы.Х` и `Команды.Х` вели бы
  себя по-разному.
- **Сделано.** `namedProperties(дети, имя, заголовок, типы)`; три построителя — однострочные вызовы.
  Типы считаются для каждого именованного объекта до дедупликации — как и прежде. Параметры формы
  (`buildParameterMembers`) не тронуты: без дедупликации и без заголовка — другое правило.
  Сторож `CanonicalImplementationsTest` дополнен образцом цепочки «нейтральное имя + заголовок»
  (проверен на версии до правки).
- **Тесты.** `FormPlatformTypesNamedPropertiesTest` красный на заглушке → зелёный.
- **Проверка.** Все `types`, `*Hover*`, `*Completion*`, `*Form*` (370 классов, 3016 тестов) зелёные;
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 92. Сигнатура с другими типами возврата — `SignatureDescriptor.withReturnTypes`

Источник — пункт 6 углублённого сканирования `types/` (вторая половина; первая — раунд 86).

- **Сделано.** `withReturnTypes` рядом с `withMetadata`; три пересборки сигнатуры
  четырёхаргументным конструктором ради одного поля (`MetadataCollectionSpecializer` ×2,
  `RegisterFamilies`) сведены к нему. `CollectionReturnsSpecializer.refine` меняет и параметры, и
  возврат — оставлен конструктором; сигнатура конструктора `.os`-класса собирается заново из
  строкового описания — тоже.
- **Отклонено:** замена девятиаргументных `new MemberDescriptor(…)` в `MetadataCollectionSpecializer`
  на `MdoMemberFactory.property` — фабрика строит описание из пустой строки, а не из
  `BilingualString.EMPTY`; поведение не доказуемо то же, а выигрыш — два вызова.
- **Тесты.** `SignatureDescriptorTest.withReturnTypesKeepsEverythingButReturnTypes` красный на
  заглушке → зелёный.
- **Проверка.** Все `types`, `*Hover*`, `*Completion*`, `*SignatureHelp*` (344 класса, 2974 теста)
  зелёные; `javadoc`, `spotlessCheck` зелёные.
- **Сторож.** `CanonicalImplementationsTest` дополнен образцами полной пересборки параметра и
  сигнатуры ради одного поля (12 случаев); оба проверены на версиях файлов до правок.

## Раунд 93. Ревизия открытых пунктов бэклога

Каждый открытый пункт без пометки «решение» перепроверен по коду.

- **Устарели (уже сделано раньше, запись не обновили):** мёртвые настройки журнала и выбор
  исполняемого файла раннера тестов (раунд 55), обход `BuiltinResources.open()` (раунд 61) —
  записи исправлены.
- **Проверено, дефекта нет:** неохраняемые `Path.of(uri)` получают только `file`-URI (фильтр
  рабочих папок по схеме при `initialize`, применимость линз тестов по `file`-каталогу,
  CLI-отчёт над файлами на диске).
- **Оставлено с обоснованием:** различие реакции загрузчиков встроенных ресурсов на битый ресурс
  (быстрый отказ для ошибки сборки оправдан — решение мейнтейнера), пустые наборы в
  `MethodReturnTypeIndexer.dependentsByUri` (ограничены числом документов).
- **Итог.** Открытыми остаются только пункты, ждущие решения мейнтейнера (продуктовые, ломающие
  формат или контракт) и рассмотренные-отклонённые с обоснованием. Все пакеты прошли
  сканирование дублей, `types/` — дважды; находки сканирований закрыты или отклонены по месту.


## Контрольная точка: `./gradlew check javadoc` после раунда 93

`BUILD SUCCESSFUL in 12m 2s`: 861 тестовый класс, 6021 тест, падений нет.

## Раунд 94. Проверка критериев приёмки: отвязка ядра от транспорта и описание пакетов

- **Отвязка бизнес-логики от фреймворка — проверена и закреплена.** Ядро анализа (`cfg`, `context`,
  `diagnostics`, `index`, `references`, `types`, `utils`) пользуется из LSP4J только словарём
  данных (`Position`, `Range`, `Diagnostic`, `SymbolKind`, `Either`) — общей системой координат
  подсистем; сервисов LSP4J (`LanguageClient`, запуск), веб/servlet-стека, MCP и Spring AI в нём
  нет ни одного импорта. Из Spring — только контейнер (компоненты, события, кеш). Хранилища
  данных у сервера нет (состояние — в памяти и кеше EhCache за `CacheConfiguration`). Правило
  `ArchitectureTest.analysis_core_is_transport_agnostic` (не пустое: ArchUnit падает, если под
  `that()` не попало ни одного класса).
- **Ответственность модулей записана у каждого пакета.** Все top-level пакеты описаны
  `package-info.java` и/или `CLAUDE.md`; без описания были два подпакета — `types/references` и
  `mcp/dto`, описания добавлены. Новый сторож `PackageDocumentationTest` — красный (ровно эти
  два) → зелёный.
- **Охват областей обзора** (по журналу):

  | Область | Раунды |
  |---|---|
  | UI / дизайн-система | нет UI; слой представления — провайдеры LSP: 31–33, 41–47, 56–57, 87–90 |
  | Бизнес-логика и модель | диагностики 34–40; система типов 51–54, 65–86, 91–92; контекст 36, 46, 67 |
  | API и контракты данных | 61–64 (решения — в бэклоге: форматы отчётов, MCP, CLI) |
  | Состояние и поток данных | 49, 51–54, 59, 65 |
  | Доступ к данным и кеш | 48–49, 51–56, 61 |
  | Конфигурация и env | 49, 55, 58, 64 |
  | Ошибки и повторы | 49–50, 57, 62 |
  | Журнал и наблюдаемость | 49–50, 55; Sentry — решение |
  | Права и аутентификация | 49 (сетевые режимы без аутентификации — решение мейнтейнера) |
  | Имена, каталоги, границы | ArchUnit (именование, карта слоёв), 89, 94 |
  | Утилиты и общая инфраструктура | 40–47, 76, 90 |
  | Тесты, сборка, инструменты | 38, 60, 64, 89, 94; javadoc вне `check` — отдельный workflow |
- **Проверка.** `ArchitectureTest` (23 правила), `CanonicalImplementationsTest` (12),
  `PackageDocumentationTest` зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 95. Полнота карты слоёв — проверка, а не соглашение

- **Проверено.** Карта слоёв `layer_dependencies_are_respected` объявляет слоем каждый top-level
  пакет, кроме `aop` (рёбра AspectJ-weaving), — сверено со списком каталогов. Карта — белый
  список без обратных рёбер, поэтому направление зависимостей и ацикличность закреплены для всего
  проекта, а не только для пакетов правила `acyclic_domains_stay_free_of_cycles`.
- **Дыра.** Полнота держалась на соглашении: новый top-level пакет вне карты под правило не
  попадал. Добавлено `ensureAllClassesAreContainedInArchitectureIgnoring(aop)`.
- **Проверка сторожа мутацией.** Временный класс в новом пакете `zzprobe` валит
  `layer_dependencies_are_respected` с указанием `zzprobe.Probe`; класс удалён, правило зелёное.

## Контрольная точка: `./gradlew check javadoc` после раунда 95

`BUILD SUCCESSFUL in 11m 23s`: 862 тестовых класса, 6023 теста, падений нет — включая новые
правила `analysis_core_is_transport_agnostic`, полноту карты слоёв и `PackageDocumentationTest`.
В бэклог внесено решение о сужении публичного интерфейса пакетов (внешний контракт библиотеки).

## Раунд 96. Замер публичного интерфейса пакетов, права доступа и данные

- **Публичный интерфейс** проверен систематически: разовым замером ArchUnit (тест удалён после
  прогона) по каждому top-level пакету посчитаны публичные классы и те из них, на которые нет
  ни одной ссылки извне пакета — 486 из 861. Разбор и вывод — в `map.md`: основная доля —
  бины-расширения, находимые Spring по аннотации (диагностики 217 из 240, поставщики фич); их
  публичность — модель расширения и внешний контракт. У пакетов-фундаментов (`utils`,
  `configuration`, `providers`, `completion`, `events`, `client`) публичная поверхность
  действительно используется извне. Сужение видимости — решение мейнтейнера (бэклог).
- **Права доступа и доступ к данным** — сведены в `map.md`: аутентификации нет (сетевые режимы —
  решение), хранилища нет; чтение документа и файла конфигурации — по одному месту, второе
  закреплено ArchUnit.

## Раунд 97. Решения мейнтейнера по отложенным пунктам

- **Загрузчики встроенных ресурсов — «писать в журнал и продолжать везде».** Пять загрузчиков
  (`GlobalScopeProvider` ×2, `BuiltinTypesJsonLoader`, `KeywordMetadataLoader`,
  `BuiltinQueryTables`) реагировали на битый ресурс по-разному: три валили старт (ловили только
  `IOException`, а Jackson 3 бросает непроверяемое), два писали WARN. Теперь у всех
  `IOException | RuntimeException` и ERROR — битый JSON и данные не той формы одинаково дают
  пустые сведения и запись в журнале. `BuiltinQueryTables.read` получил путь параметром для теста.
  Новый `BuiltinResourceLoadersTest` (битый JSON и неверная форма для каждого загрузчика) —
  7 случаев красные → зелёные.
- **`DiagnosticInfosFactory.createDiagnosticInfosByCode`/`ByClass` — оставить публичным API.**
- **Тип возврата из описания и определяемый тип в `ОписаниеТипов`** — вынесены на обсуждение:
  ишью #5028 и #5029.
- **Проверка.** `BuiltinResourceLoadersTest`, `types.registry`, `*KeywordMetadata*`,
  `*GlobalScope*` (82 класса, 755 тестов) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка: `./gradlew check javadoc` после раунда 97

`BUILD SUCCESSFUL in 13m 43s`: 863 тестовых класса, 6030 тестов, падений нет.

## Раунд 98. Кеш плейсхолдеров `TypeRef` — только для имён с плейсхолдерами

Решения мейнтейнера по отложенному: публичный интерфейс пакетов не сужать, PR не разбивать,
ишью #5028 и #5029 — отложены (записано в бэклог).

- **Дефект (память).** `TypeRef.placeholders()` клал в статический пожизненный кеш результат для
  каждого имени типа, у которого его спрашивали, — в том числе для тысяч типов конфигурации без
  единого плейсхолдера; javadoc при этом обещал «сотни» записей. Кеш копился по всем открытым
  рабочим областям до конца жизни процесса.
- **Сделано.** Имя без `<` плейсхолдеров не содержит (так их ищет и разбор `ContextNames`) — для
  него сразу пустой список без записи в кеш; javadoc приведён к факту.
- **Тесты.** `TypeRefSpecializeTest.namesWithoutPlaceholdersDoNotGrowTheCache` — красный
  (100 имён конфигурации дали 100 записей) → зелёный.
- **Проверено, не дефект:** разные уровни журнала в `ExpressionTypeInferencer` — ERROR со стеком у
  сбоя запрошенного расчёта (дефект вывода), DEBUG — у необязательного упреждающего расчёта ячеек
  и у документа, выгруженного во время вывода.
- **Проверка.** `types.model`, `types.registry` (96 классов, 906 тестов) зелёные; `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 99. Значения по умолчанию сетевых опций — один источник

- **Проверено (гипотеза бэклога).** `--server.port` и `--app.websocket.lsp-path` названы ключами
  свойств Spring: значение Spring берёт прямо из аргументов, по умолчанию — из
  `application.properties`. Поля picocli нужны только справке и разбору опций. Значение по
  умолчанию было записано трижды: в свойствах, в `defaultValue` и текстом в описании.
- **Сделано.** Описания опций берут значение из `${DEFAULT-VALUE}` (справка побуквенно та же —
  проверено на собранном jar); новый `CommandOptionDefaultsTest` сверяет `defaultValue` каждой
  опции, названной ключом свойства, с `application.properties` (непустой: проверяет обе опции).
  У `--mcp-path` значение по умолчанию — эндпоинт Spring AI, ключа в свойствах нет, сверять не с чем.
- **Проверка.** `cli`, `*MainApplication*` (11 классов, 61 тест) зелёные; `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 100. Карточка глобального свойства в MCP — через `TypeMemberDto.from`

Источник — углублённое сканирование `semantictokens/`, `hover/`, `mcp/`, `configuration/`.

- **Дефект.** `global_member_info` собирал карточку глобального свойства и перечисления вручную:
  описание — всегда русское (`description()` вместо `displayDescription(language)`), метаданные
  синтакс-помощника обнулялись (хотя описание инструмента их обещает), из объединения типов значения
  оставался первый. Функции шли через `TypeMemberDto.from` — как и тот же член в
  `global_member_search`.
- **Сделано.** Карточка свойства — `TypeMemberDto.from(member, language)`; ручная сборка удалена.
- **Тесты.** Новый `GlobalMemberInfoToolTest` (свойство с переводом, метаданными и двумя типами)
  красный → зелёный; `McpToolsTest.globalMemberInfoDescribesValuesLikeGlobalMemberSearch` сверяет
  оба инструмента на реальных членах глобального контекста.
- **Проверено, не дефект:** «необъявленный `IOException` из `Absolute.path` прерывает синхронизацию
  MCP roots» — битый путь отсекает раньше `McpWorkspaceFolders.toWorkspaceFolderUri`, который сам
  ловит `Exception`; сторож `McpRootsChangeConsumerTest.rootWhosePathCannotBeCanonicalizedIsSkippedWithoutLosingTheOthers`
  (цикл символических ссылок; только Linux/macOS).
- **Проверка.** `mcp` (18 классов, 190 тестов) зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 101. `CommitTransactionOutsideTryCatch` — по имени метода, а не по тексту оператора

Источник — углублённое сканирование `diagnostics/`.

- **Дефект (ложное срабатывание).** Фиксацией транзакции считался любой вызов глобального метода,
  в тексте которого встречается `ЗафиксироватьТранзакцию` (`find()` по `ctx.getText()`): например,
  `Сообщить("ЗафиксироватьТранзакцию не выполнена")`. Парная `BeginTransactionBeforeTryCatch`
  сравнивает имя вызываемого метода целиком (`matches()`).
- **Сделано.** Тот же разбор, что у парной диагностики: имя метода из `callStatement → globalMethodCall`.
- **Тесты.** `CommitTransactionOutsideTryCatchDiagnosticTest.methodNameMentionedInArgumentIsNotACommit`
  красный → зелёный; прежние 8 срабатываний на основной фикстуре сохранились.

## Раунд 102. `IncorrectUseOfStrTemplate` — шаблон из ближайшего присваивания

Источник — углублённое сканирование `diagnostics/`.

- **Дефект (ложное срабатывание).** Поиск значения шаблона шёл назад по операторам до первого
  присваивания переменной **константой**: присваивание неконстанты (`Шаблон = ПолучитьШаблон()`)
  пропускалось, и проверялась более ранняя, уже перезаписанная константа.
- **Сделано.** Поиск останавливается на ближайшем присваивании переменной; не константа —
  шаблон статически неизвестен, проверки нет. Присваивания другим переменным по-прежнему пропускаются.
- **Тесты.** `IncorrectUseOfStrTemplateDiagnosticTest.overwrittenConstantTemplateIsNotChecked`
  красный → зелёный; прежние срабатывания основной фикстуры сохранились.

## Раунд 103. `UsingObjectNotAvailableUnix` — и конструктор с именем типа в аргументе

Источник — углублённое сканирование `diagnostics/`.

- **Дефект (пропуск).** Диагностика брала имя типа только из `Новый COMОбъект(…)` и пропускала
  форму `Новый("COMОбъект", …)`: при пустом `typeName()` выходила сразу. Каноническое
  `Constructors.typeName` разбирает обе формы, им пользуются `FileSystemAccess`, `InternetAccess`
  и др.
- **Сделано.** Имя типа — `Constructors.typeName`.
- **Тесты.** `UsingObjectNotAvailableUnixDiagnosticTest.constructorWithTypeNameAsArgumentIsChecked`
  красный → зелёный; прежние три срабатывания сохранились.

## Раунд 104. Hover конструктора класса OneScript — ключевое слово на языке интерфейса

Источник — углублённое сканирование `hover/`.

- **Дефект.** `OScriptClassConstructorRenderer` писал заголовок `Новый Класс(…)` всегда по-русски,
  тогда как hover конструкторов платформенных типов (`ConstructorHoverBuilder`) берёт ключевое
  слово на языке интерфейса.
- **Сделано.** Ключевое слово — `Keywords.NEW` по языку конфигурации (канонический двуязычный
  словарь ключевых слов, им же пользуются форматтер и автодополнение).
- **Тесты.** `HoverProviderOScriptLibraryTest.constructorHoverOfOScriptClassUsesTheKeywordOfTheInterfaceLanguage`
  красный → зелёный.
- **Проверка.** `hover`, `*Hover*`, `ArchitectureTest` (25 классов, 194 теста) зелёные; `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 105. `type_at_position` — члены, применимые к языку карточки, как у `type_info`

Источник — углублённое сканирование `mcp/`.

- **Дефект (расхождение).** `TypeAtPositionTool` брал члены типа без языка
  (`getMembers(typeRef, fileType)`) и сам отсекал обобщённые, а карточку рендерил по-русски.
  В ответ попадали члены, применимые только к английскому написанию (устаревшие псевдонимы),
  тогда как `type_info` для того же типа их не показывает: там члены берутся перегрузкой с языком.
- **Сделано.** Члены — `TypeService.getMembers(typeRef, fileType, Language.RU)`, тот же канал, что
  у `type_info`; ручной фильтр обобщённых удалён — перегрузка с языком их уже исключает.
- **Тесты.** `TypeAtPositionToolTest.membersAreTheOnesShownForTheRenderedLanguage` (Mockito)
  красный → зелёный.
- **Проверка.** `*.mcp.*` (19 классов, 191 тест), `javadoc`, `spotlessCheck` зелёные.

## Раунд 106. Таблица синхронных методов и их асинхронных аналогов — одна

Источник — сканирование `diagnostics/` после раунда 97.

- **Дублирование.** Три диагностики держали свои копии одного знания о платформе:
  `UsingModalWindows` (12 модальных методов + карта аналогов), `UsingSynchronousCalls` (26 синхронных
  методов + та же карта целиком), `CodeAfterAsyncCall` (25 асинхронных аналогов регуляркой).
  Сверка показала, что множества согласованы: модальные — подмножество синхронных, асинхронные —
  их аналоги без `ОткрытьФорму` (немодальное открытие формы не метод с оповещением). Новый
  асинхронный метод платформы пришлось бы вносить в два-три места.
- **Сделано.** Пакетный `diagnostics/SynchronousMethod` — запись на метод: двуязычные имя и аналог,
  признак модальности, признак «аналог с оповещением». Диагностики спрашивают таблицу
  (`byName`, `analogOf`, `isCallbackAnalog`); копии регулярок и карт удалены.
- **Тесты.** `CanonicalImplementationsTest` (случай `SynchronousMethod`) красный → зелёный;
  `SynchronousMethodTest` закрепляет язык аналога, подмножество модальных и исключение
  `ОткрытьФорму`. Тесты трёх диагностик — без изменений, зелёные.
- **Проверка.** Три диагностики, `CanonicalImplementationsTest`, `ArchitectureTest`, `javadoc`,
  `spotlessCheck` зелёные.
- **Рассмотрено попутно.** Пункт 1 сканирования (проверка «модуль управляемой формы») — без
  правки: `FormType.UNKNOWN` у mdclasses возникает только из нераспознанной строки (по умолчанию
  `MANAGED`), а расхождение «нет метаданных» закреплено тестами как поведение (записано в «Ожидают
  подтверждения»). Пункт 7 (`Timeouts`, `HardcodeSecret`) отклонён: у `Новый("Тип", Параметры)`
  аргументы конструктора лежат массивом во втором аргументе, позиционная проверка к ним
  неприменима — пропуск этой формы верен.

## Раунд 107. «Метод, содержащий узел» — запрос дерева символов

Источник — сканирование `diagnostics/` после раунда 97 (пункт 4).

- **Дублирование.** Идиома «предок `RULE_sub` → `getMethodSymbol(sub)`» с ручными приведением и
  проверкой на `null` — в шести местах: `DataExchangeLoading`, `FormDataToValue`,
  `FunctionReturnsSamePrimitive`, `WrongUseFunctionProceedWithCall`, `ContextualReturnCache`,
  `ExpressionTypeInferencer.scopeOfBody`. Внутри `context/symbol` для того же уже был
  `SymbolDeclarationRanges.enclosingMethod` (им пользовался `variableInScope`).
- **Сделано.** `SymbolTree.getEnclosingMethodSymbol(node)` — поверх `enclosingMethod`, который
  теперь учитывает и сам узел объявления (`getAncestorOrSelfByRuleIndex`). Шесть мест переведены,
  частные помощники `DataExchangeLoading` (`methodSymbol`, `getSubContext`) удалены.
- **Поведение.** У `FormDataToValue` и `WrongUseFunctionProceedWithCall` «нашёлся узел метода, но не
  его символ» прежде означало «проверять», теперь — «не проверять». Состояние практически
  недостижимо: символ метода ищется по тому же диапазону имени (`SymbolDeclarationRanges.methodName`,
  включая узлы с ошибками), по которому его заводит вычислитель.
- **Тесты.** `SymbolTreeTest.enclosingMethodIsTheOneWhoseDeclarationContainsTheNode` красный →
  зелёный (он же поймал, что предок без «самого узла» не находит метод по его же объявлению);
  `CanonicalImplementationsTest` (случай `getEnclosingMethodSymbol`: на прежнем коде шесть
  срабатываний вне владельцев).
- **Проверка.** `context.symbol`, четыре диагностики, `types.inferencer`, `references`,
  `CanonicalImplementationsTest`, `ArchitectureTest` (86 классов, 572 теста), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 108. Раскраска глобальной цепочки — член по имени через `TypeRegistry.findMember`

Источник — сканирование после раунда 97 (пункт 5).

- **Дублирование.** `GlobalScopeSemanticTokensSupplier.findMember` перебирал `getMembers` руками
  («вид совпал и `matches(имя)`») — копия канонического `TypeRegistry.findMember`
  (`MemberLookupSession.first`), только без индексного пути для больших типов.
- **Сделано.** Поиск — `typeRegistry.findMember(…)`; цикл удалён.
- **Тесты.** `CanonicalImplementationsTest` (случай `TypeRegistry.findMember`) красный → зелёный;
  тесты семантических токенов — без изменений, зелёные.
- **Проверка.** `semantictokens`, `*SemanticTokens*`, `CanonicalImplementationsTest`,
  `ArchitectureTest` (28 классов, 306 тестов), `javadoc`, `spotlessCheck` зелёные.
- **Рассмотрено и отклонено (остальное в пункте 5).** Классификация «перечисление / модуль /
  прочее» у четырёх потребителей — общее ядро уже каноническое (`TypeRegistry.isEnumType` и
  `GlobalScopeProvider.uriByModuleTypeRef`), различается представление: completion отдаёт иконку
  `Module` только в `.os`, токены — `Namespace` везде, MCP — две категории. «Первый конкретный тип»
  у токенов vs `returnType()` у прочих — тоже представление: токен с неизвестным типом не красится,
  а элемент completion и карточка MCP показываются как обычное свойство. Ручной обход цепочки
  у токенов — осознанно дешёвый статический проход по первым типам (горячий путь), полный вывод
  типов на каждое звено был бы дороже.

## Раунд 109. Hover платформенного метода — вариативный параметр помечен, как у конструктора

Источник — сканирование `hover/` после раунда 97 (пункт 6).

- **Дефект (расхождение).** Hover конструктора писал вариативный параметр как `Значения...`
  (`ConstructorHoverBuilder.parameterName`), hover платформенного метода — просто `Значения`:
  у `СтрШаблон(Шаблон, Значения)` не видно, что значений может быть сколько угодно.
- **Сделано.** Имя параметра карточки — `HoverParameters.name` (одно правило для сигнатуры,
  списка вариантов вызова и списка параметров в обоих построителях); частный помощник
  конструктора удалён. Попутно исправлен javadoc `HoverParameters`: описание
  `appendNameAndType` стояло над `appendParameter`.
- **Тесты.** `PlatformMemberHoverBuilderTest.variadicParameterIsMarkedLikeInConstructorHover`
  красный → зелёный.
- **Проверка.** `hover`, `*Hover*`, `mcp`, `ArchitectureTest` (44 класса, 386 тестов), `javadoc`,
  `spotlessCheck` зелёные.
- **Рассмотрено и отклонено.** Выбор сигнатуры в hover и inlay hints — обе стороны уже стоят на
  `SignatureSelection` (типы, затем число аргументов); различие в отступном (hover берёт первую
  с оговоркой «вариант не определён», inlay — первую молча, signature help — по активному
  параметру) — это смысл фичи, а общая обёртка свелась бы к трём строкам.

## Контрольная точка после раунда 109

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 867 тестовых классов,
6048 тестов.

## Раунд 110. Замечания надёжности SonarCloud на новом коде PR

Источник — Quality Gate SonarCloud PR (рейтинг надёжности C при требуемом A, пять замечаний).

- **Мёртвые проверки на `null` (S2583, три).** Пакеты под `@NullMarked`: `classDescription` у
  `ConstructorHoverBuilder.build` и набор типов в `renderTypeSet` обоих построителей hover не бывают
  `null` по контракту. Для набора типов контракт держался не везде: конструктор
  `ParameterDescriptor` нормализовал имя, описание и умолчание, но не `types`, — теперь
  нормализует и его (`TypeSet.EMPTY`, как `SignatureDescriptor` для типа возврата), и проверки в
  отрисовке удалены без риска. Попутно `chosen` у `ConstructorHoverBuilder.build` помечен
  `@Nullable` — туда действительно передают `null` (конструкторов нет).
- **`volatile` у ссылки на изменяемый объект (S3077).** `ConfigurationModuleMembersProvider`:
  документ регистрации модуля — `AtomicReference`. Заодно закрыта гонка «проверили — записали» в
  `refreshCommonModule`: удаление документа между проверкой и записью возвращало его к жизни,
  теперь замена атомарна (`compareAndSet`).
- **Регулярка со сверхлинейным откатом (S8786)** в образце `CanonicalImplementationsTest`
  (`SignatureDescriptor.withReturnTypes`): убраны смежные квантификаторы.
- **Тесты.** `ParameterDescriptorTest.canonicalConstructorNormalizesMissingTypesToEmptySet`
  красный → зелёный.
- **Проверка.** `types.model`, `types.registry`, `hover`, `*Hover*`, `CanonicalImplementationsTest`,
  `ArchitectureTest` (121 класс, 1116 тестов), `javadoc`, `spotlessCheck` зелёные.

## Раунд 111. Quick fix заявляет только исправленные замечания

Источник — сканирование `diagnostics/` после раунда 97 (пункт 2).

- **Дефект.** Тринадцать провайдеров быстрых исправлений собирали правки в цикле по замечаниям и
  отдавали в `QuickFixProvider.createCodeActions` весь присланный список. Где правка строится не
  всегда (`UselessTernaryOperator` — замечание пришло без `data`, `CanonicalSpellingKeywords` —
  текст под устаревшим диапазоном уже не ключевое слово, `InvalidCharacterInFile` — сообщение на
  другом языке, `EventHandlerInvalidSignature` — нет контракта), действие заявляло исправленными
  и неисправленные замечания, а при отсутствии правок вовсе — предлагалось пустым.
- **Сделано.** `QuickFixProvider.fixEach(замечания, заголовок, uri, замечание → правки)` —
  канонический путь для исправлений по одному замечанию: заявляются только замечания с правками,
  без правок действия нет. `createCodeActions` больше не создаёт действие без правок. Тринадцать
  провайдеров переведены на `fixEach`, их каркас (списки, циклы, ручной учёт исправленных у
  `EventHandlerInvalidSignature`) удалён. Через `createCodeActions` остались только исправления,
  где правки общие для нескольких замечаний: слияние диапазонов (`EmptyRegion`) и перенос методов
  в область (`EventHandlerOutsideEventRegion`).
- **Тесты.** `UselessTernaryOperatorDiagnosticTest.diagnosticWithoutFixDataGetsNoQuickFix` и
  `fixAllClaimsOnlyDiagnosticsItFixes` красные → зелёные; `CanonicalImplementationsTest`
  (случай `QuickFixProvider.fixEach`) держит новые копии каркаса.
- **Проверка.** `diagnostics`, `*CodeAction*`, `CanonicalImplementationsTest`, `ArchitectureTest`
  (232 класса, 1016 тестов), `javadoc`, `spotlessCheck` зелёные.

## Раунд 112. Список рабочих папок MCP — одно правило описания и порядка

Источник — сканирование `mcp/` после раунда 97 (пункт 9).

- **Дублирование.** `list_workspace_folders` и `unregister_workspace_folder` (поле `remaining`)
  описывали снимок папок одинаково, но каждый своей копией: «`fromSnapshot` → сортировка по URI».
  Порядок, в котором агент видит папки, держался только совпадением двух копий.
- **Сделано.** `WorkspaceFolderDto.listOf(снимок)` — описание и порядок в одном месте; копии
  удалены.
- **Тесты.** `CanonicalImplementationsTest` (случай `WorkspaceFolderDto.listOf`) красный → зелёный;
  тесты инструментов — без изменений, зелёные.
- **Проверка.** `mcp`, `CanonicalImplementationsTest`, `ArchitectureTest` (21 класс, 231 тест),
  `javadoc`, `spotlessCheck` зелёные.
- **Рассмотрено и отклонено (остальное в пункте 9).** Охрана `update(File)` у двух классов
  конфигурации — одна строка в методах-мутаторах, на которых стоят пойнткаты публикации событий,
  общий предок ради неё не оправдан; регистрация наблюдателей NIO у конфигурации и у библиотек
  OneScript — разные наборы путей и жизненные циклы.

## Раунд 113. Распознавание кода в комментариях — английские ключевые слова запроса

Источник — сканирование `codelenses/`, `commands/`, `infrastructure/`, `recognizer/`, `cfg/`,
`references/` (после раунда 112).

- **Дефект.** В английской половине ключевых слов запроса `BSLFootprint` стояли кириллические
  двойники: `ТОР` — целиком кириллицей, в `WНERE` и `WНEN` — кириллическая `Н` (проверено
  побайтово), а на месте `ALLOWED` повторялось русское `ПЕРВЫЕ`. Английские `TOP`, `WHERE`, `WHEN`,
  `ALLOWED` не распознавались никогда — закомментированный английский запрос `CommentedCode` и
  `SpaceAtStartComment` видели хуже русского.
- **Сделано.** Английские ключевые слова — латиницей, `ALLOWED` на месте повтора.
- **Тесты.** `BSLFootprintTest.queryKeywordsAreRecognizedInBothLanguagesAlike` красный → зелёный;
  тесты `recognizer`, `CommentedCode`, `SpaceAtStartComment` зелёные, `spotlessCheck` зелёный.
- **Рассмотрено и отклонено.** Регистрозависимость `KeywordsDetector` — намеренная: без неё
  слова прозы («и», «не», «как») в комментариях считались бы кодом.

## Раунд 114. Индекс ссылок — вызов через переменную-модуль в аргументе вызова

Источник — сканирование после раунда 112 (`references/`).

- **Дефект (пропуск).** `ReferenceIndexFiller.visitComplexIdentifier` пропускал вызовы через
  переменную — общий модуль или класс библиотеки, — если выше стоял оператор вызова через ту же
  переменную: «чтобы не обработать голову дважды». Но голова оператора — терминал `callStatement`,
  а не `complexIdentifier` (проверено по классу парсера), поэтому под защиту попадали только
  аргументы: в `Модуль.Метод1(Модуль.Метод2())` вызов `Метод2` не индексировался — ни «Найти
  ссылки», ни переименование, ни иерархия вызовов его не видели.
- **Сделано.** Защита удалена; голову по-прежнему обрабатывает только `visitCallStatement`.
- **Тесты.** `ReferenceIndexFillerTest.callOnCommonModuleVariableNestedInCallStatementArgumentIsIndexed`
  красный → зелёный.
- **Проверка.** `references`, `*Definition*`, `*Hover*`, `*Rename*`, `*CallHierarchy*`,
  `ArchitectureTest`, `CanonicalImplementationsTest` (72 класса, 428 тестов), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 115. Обработчик `ОписаниеОповещения` из другого модуля — переход по строке-имени

Источник — сканирование после раунда 112 (`references/`).

- **Дефект.** `ReferenceIndexFiller.addCallbackMethodCall` для обработчика из другого модуля
  регистрировал верные ключи (`checkCall` — по модулям целевого объекта), а затем ещё одно
  вхождение на тот же диапазон: чужой mdoRef с видом *текущего* модуля. Такой ключ не разрешается
  ни во что, а поиск по позиции (`LocationRepository.findByPosition`) не ждёт пересекающихся
  вхождений и отдавал именно его — переход к определению и hover на строке-имени обработчика в
  модуле формы ничего не находили. «Найти ссылки» от метода работало, поэтому прежний тест
  (`getReferencesTo`) дефекта не видел.
- **Сделано.** Для обработчика чужого модуля — только ключи `checkCall`; вхождение с видом
  текущего модуля — только когда обработчик в этом же модуле.
- **Тесты.** `ReferenceIndexFillerTest.notifyDescriptionHandlerInAnotherModuleResolvesToThatModuleUnderTheCursor`
  красный → зелёный.
- **Проверка.** `references`, `*Definition*`, `*Hover*`, `*Rename*`, `*CallHierarchy*`,
  `*UnusedLocalMethod*`, `ArchitectureTest` (72 класса, 423 теста), `javadoc`, `spotlessCheck`
  зелёные.

## Раунд 116. Индекс ссылок — видимость переменной по каноническому правилу дерева символов

Источник — сканирование после раунда 112 (`references/`).

- **Дублирование с расхождением.** `ReferenceIndexFiller.findVariableSymbol` держал свою копию
  правила «из метода видны его переменные и объявленные `Перем` переменные модуля» и для неё —
  поле текущей области, выставляемое в `visitSub`. Метод с ошибками разбора копия считала
  уровнем модуля и видела из него любую переменную модуля, тогда как каноническое
  `SymbolTree.getVariableSymbolInScope` (им пользуется self-member поиск того же наполнения)
  — только `Перем` и переменные самого метода. Два поиска одного прохода могли разойтись.
- **Сделано.** Поиск переменной — `getVariableSymbolInScope(узел, имя)`; копия правила, поле
  области и его ведение в `visitSub` удалены. Расходящаяся ветка достижима только у метода с
  ошибками разбора, которые видит `nodeContainsErrors`, — построить такой вход в тесте не
  удалось; на остальных входах правила совпадают.
- **Тесты.** `ReferenceIndexFillerTest.moduleBodyVariableIsNotReferencedFromMethodWithParseErrors`
  (сторож: переменная тела модуля не видна из метода) — зелёный до и после.
- **Проверка.** `references`, `*Definition*`, `*Hover*`, `*Rename*`, `*CallHierarchy*`,
  `*DocumentHighlight*`, `*UnusedLocalVariable*`, `ArchitectureTest` (83 класса, 488 тестов),
  `javadoc`, `spotlessCheck` зелёные.
- **Не сведено.** `ReferenceIndex.getSourceDefinedSymbol` повторяет то же правило, но по имени
  области из ключа индекса, а не по узлу дерева, — узла там нет; совпадает с каноническим для
  методов без ошибок.

## Раунд 117. Линзы точек внедрения «ОСени» — канонический список кандидатов

Источник — сканирование после раунда 112 (`codelenses/`).

- **Дублирование.** `InjectionPointCodeLensSupplier` сам собирал точки внедрения: параметры
  конструктора и поля модуля, с теми же диапазонами имён, — копия
  `AutumnComponentInferencer.injectionCandidates`, которым уже пользуются индекс точек внедрения и
  действия навигации. Отличалась копия одним: линзе нужен признак «параметр конструктора», которого
  в кандидате не было.
- **Сделано.** В `InjectionCandidate` добавлен признак `constructorParameter`; линзы строятся по
  каноническому списку, копия обхода удалена.
- **Тесты.** `CanonicalImplementationsTest` (случай `injectionCandidates`) красный → зелёный;
  `AutumnComponentInferencerTest` закрепляет признак у параметра и у поля.
- **Проверка.** `types.oscript`, `codelenses`, `*CodeLens*`, `*Autumn*`, `CanonicalImplementationsTest`,
  `ArchitectureTest` (48 классов, 356 тестов), `javadoc`, `spotlessCheck` зелёные.

## Раунд 118. Граф потока управления — одно правило слияния ветвей, и у `Попытка` тоже

Источник — сканирование после раунда 112 (`cfg/`).

- **Дублирование с расхождением.** «Присоединить выходы ветвей к вершине слияния, отбросив пустой
  мёртвый хвост» было написано дважды одинаково (`Если` и `#Если`), а у `Попытка` — третьей,
  урезанной копией без отбрасывания. После `Возврат`/`ВызватьИсключение` в обеих ветках попытки в
  графе оставались пустые блоки, в которые ничего не ведёт.
- **Сделано.** `CfgBuildingParseTreeVisitor.connectBranchTails` — одно правило для всех трёх
  конструкций; копии удалены.
- **Тесты.** `ControlFlowGraphBuilderTest.tryWhoseBranchesAllExitLeavesNoUnreachableEmptyBlock`
  красный → зелёный.
- **Проверка.** `cfg`, `UnreachableCode`, `AllFunctionPathMustHaveReturn`, `*Cfg*`,
  `ArchitectureTest` (6 классов, 76 тестов), `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка после раунда 118

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 868 тестовых классов,
6059 тестов.

## Раунд 119. Completion — «после `Новый`» только при отдельном ключевом слове

Источник — сканирование после раунда 118 (`completion/`, `providers/`).

- **Дефект.** `CompletionProvider.isAfterNew` проверял `endsWith("новый"/"new")` без границы слова:
  после `Если ЭтоНовый ` completion считал позицию местом имени типа для конструктора и вместо
  ключевых слов (`Тогда`) и прочего предлагал только типы. Написания ключевого слова были ещё и
  своей копией `Keywords.NEW`.
- **Сделано.** Ключевое слово — из `Keywords.NEW`, с границей слова (перед ним не символ
  идентификатора, правило `isIdentChar` того же провайдера).
- **Тесты.** `CompletionProviderTest.identifierEndingWithNewIsNotTheNewKeyword` красный → зелёный;
  прежние тесты конструкторов после `Новый` зелёные.
- **Проверка.** `*CompletionProvider*`, `completion`, `ArchitectureTest` (10 классов, 190 тестов),
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 120. Completion без точки — недоступные в целевой версии глобальные функции не предлагаются

Источник — сканирование после раунда 118 (`providers/`).

- **Дефект (расхождение).** Члены через точку, свои члены модуля и заготовки событий completion
  отсекает по версии появления, а глобальные функции — нет: `ВопросАсинх` при целевой 8.3.10
  предлагался, и его вызов тут же помечал `UnavailableMemberCall`.
- **Сделано.** `collectGlobalFunctions` отсекает недоступное тем же
  `PlatformMemberVersions.isUnavailable`.
- **Тесты.** `CompletionProviderTest.globalFunctionUnavailableForTargetVersionIsNotOffered`
  красный → зелёный; `globalFunctionAvailableForTargetVersionIsOffered` — сторож обратного.
- **Проверка.** `*CompletionProvider*`, `completion`, `ArchitectureTest` (192 теста), `javadoc`,
  `spotlessCheck` зелёные.
- **Осталось.** Конструкторы после `Новый` (`collectPlatformConstructors`) по доступности типа
  пока не отсекаются — пункт в backlog.

## Раунд 121. Правило «нет стандартных потоков» — без исчерпания кучи в CI

Источник — падение CI PR (`build (25, ubuntu-latest)`): `OutOfMemoryError: Java heap space` внутри
ArchUnit на `ArchitectureTest.no_classes_should_access_standard_streams`.

- **Причина.** Библиотечное `GeneralCodingRules.ACCESS_STANDARD_STREAMS` — это
  `never(or(accessField(System.out), accessField(System.err), callMethod(printStackTrace)))`: чтобы
  обратить результат, условие строит событие с текстовым описанием для каждого обращения к полю и
  каждого вызова во всём коде. На CI тесты идут в одной JVM, и к этому правилу куча уже занята
  контекстами — описаниям не хватило места.
- **Сделано.** `ArchitectureTest.STANDARD_STREAMS` — то же условие (обращение к `System.out`/`err`,
  вызов `printStackTrace()` у `Throwable`), но событие создаётся только на нарушение. Правило
  выполняется за ~0,1 с.
- **Тесты.** `StandardStreamsConditionTest.eachKindOfStandardStreamAccessIsAViolation` (образцы с
  каждым видом обращения) красный на заглушке → зелёный; `classWithoutStandardStreamsPasses` —
  сторож обратного. `architecture` (44 теста), `spotlessCheck` зелёные.

## Проверка на настоящем синтакс-помощнике (HBK от мейнтейнера)

HBK подключён на место автопоиска `bsl-context` (`/opt/1cv8/x86_64/<версия>/`), загружается 2495
контекстов платформы. Все 16 классов, требующих HBK (`BSL_LANGUAGE_SERVER_RUN_HBK_TESTS=true`), —
каждый отдельным запуском: 15 зелёные (108 тестов). `BuiltinQueryTablesHbkTest` — расхождение
данных встроенного пака таблиц запросов с этой версией справки (`Справочник.Владелец` без типов,
`ПланОбмена.ВерсияДанных`): пак сгенерирован с другой версии платформы, код его разбора в PR не
менялся (только открытие ресурса). Полный набор тестов с HBK в одной JVM (3g) не проходит по
памяти — каждый HBK-класс держит в кэше контекстов свой контекст со справкой; HBK-классы гонять
отдельно.

## Раунд 122. Параметр метода из исходника — одна фабрика `ParameterDescriptor.of(определение, типы)`

Источник — сканирование после раунда 118 (пункт 1: «`MethodSymbol` → `MemberDescriptor`» в трёх
копиях).

- **Дублирование с расхождением.** Дескриптор параметра метода из исходника собирали три места:
  `SignatureHelpProvider` и `OScriptModuleMembersProvider` — с описанием параметра из комментария
  (двумя одинаковыми приватными `buildParameterDescription`), `ConfigurationModuleMembersProvider` —
  с пустым описанием. Следствие: у экспортного метода общего модуля, вызванного через
  `Модуль.Метод(`, signature help и hover не показывали документацию параметров, хотя у того же
  метода при локальном вызове она есть.
- **Сделано.** `ParameterDescriptor.of(ParameterDefinition, TypeSet)` — имя, необязательность и
  описание из объявления и комментария; типы передаёт вызывающий: их источник у потребителей
  разный по устройству (провайдеры членов — комментарий на регистрации, signature help — индекс
  объявленных типов с контрактами событий на запросе). Три места переведены, обе приватные копии
  удалены.
- **Не сведено (осознанно).** Описание метода (полное — у signature help и общего модуля,
  «назначение» — у OneScript) и правило типа возврата (объединение / первый резолвящийся / первый) —
  последнее предмет отложенного ишью #5028.
- **Тесты.** `ConfigurationModuleMembersProviderTest.commonModuleMethodParametersCarryTheirDocumentation`
  красный → зелёный; `CanonicalImplementationsTest` (случай `ParameterDescriptor.of`: на прежнем
  коде — обе копии).
- **Проверка.** `types.registry`, `types.oscript`, `types.model`, `*SignatureHelp*`, `*Hover*`,
  `CanonicalImplementationsTest`, `ArchitectureTest` (147 классов, 1358 тестов), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 123. Метка объединения типов — одна, `TypeSet.label`

Источник — сканирование после раунда 118 (пункт 2: отрисовка параметров и типов в completion,
signature help, hover).

- **Дублирование с расхождением.** «Имена типов набора через разделитель» было написано шесть раз:
  `HoverParameters.typesLabel`, `CompletionProvider.formatTypeNames`, `SignatureHelpProvider.renderTypes`,
  `EventContractFormatter`, три места `VariableSymbolMarkupContentBuilder`. Signature help разделял
  типы запятой — тем же знаком, что и параметры: `МояПроцедура(Значение: Число, Строка, Второй)`
  читалось как три параметра; hover и completion писали `Число | Строка`.
- **Сделано.** `TypeSet.label(отображаемое имя)` — имена через `" | "`, пустые и повторы
  пропускаются; форма имени (язык, короткое имя, разметка) остаётся за вызывающим. Шесть мест
  переведены, `HoverParameters.typesLabel` удалён (его тест перенесён в `TypeSetTest`).
- **Видимое изменение.** В signature help объединение типов — и у параметров, и у типа возврата —
  теперь пишется через `|`, как в hover: `Выбрать(Условие): Массив | Число`. Ожидания трёх
  параметризованных тестов `SignatureHelpProviderTest` обновлены.
- **Не сведено (осознанно).** Положение `?` (у имени в completion, у типа в signature help и hover),
  развёртка вариативных параметров (нумерация в signature help, многоточие в hover) — форма своя у
  каждого элемента интерфейса; склейка строк типов из комментария (`TypeDescription`) — другой вход.
- **Тесты.** `SignatureHelpProviderTest.unionParameterTypeIsJoinedLikeInHoverAndCompletion` красный →
  зелёный; `TypeSetTest.labelJoinsDistinctNonEmptyDisplayNamesWithBar`; `CanonicalImplementationsTest`
  (случай `TypeSet.label`: на прежнем коде — три файла).
- **Проверка.** `*SignatureHelp*`, `hover`, `*Hover*`, `*CompletionProvider*`, `completion`,
  `types.model`, `mcp`, `CanonicalImplementationsTest`, `ArchitectureTest` (74 класса, 802 теста),
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 124. Член типа и метод модуля по имени — только канонические поиски

Источник — сканирование после раунда 118 (пункт 5) и дыра в стороже раунда 108.

- **Дублирование.** Цикл «вид совпал и `matches(имя)`» поверх `getMembers` оставался в трёх местах:
  `CatalogOwnerTypesRegistrar` (свойство `Владелец`), `FormTypesProvider.eventOn`,
  `SignatureHelpProvider.resolveAccessCall`. Сторож раунда 108 их не видел: образец ждал вид
  параметром (`== kind`), а здесь константа перечисления (`== MemberKind.METHOD`). Там же
  `SignatureHelpProvider` искал локальный метод линейным перебором `getMethods()` мимо
  `SymbolTree.getMethodSymbol(имя)`.
- **Сделано.** Регистраторы — `TypeRegistry.findMember`; провайдер — новый делегат фасада
  `TypeService.findMember` (им же теперь пользуется `findSelfMember`); локальный метод —
  `SymbolTree.getMethodSymbol(имя)`. Копии удалены.
- **Тесты.** `CanonicalImplementationsTest` (случай `TypeRegistry.findMember`, образец расширен на
  квалифицированный вид) красный на трёх файлах → зелёный.
- **Проверка.** `*SignatureHelp*`, `types.registry`, `*FormTypes*`, `*CatalogOwner*`, `*EventHandler*`,
  `CanonicalImplementationsTest`, `ArchitectureTest` (98 классов, 900 тестов), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 125. Свёртка — ключевые слова из `Keywords`, а не из своих `.properties`

Источник — сканирование после раунда 118 (пункт 6).

- **Дублирование.** `CodeBlockFoldingRangeSupplier` и `RegionFoldingRangeSupplier` брали
  `Процедура`/`Procedure`, `Функция`/`Function`, `Область`/`Region` для свёрнутого текста из
  четырёх собственных `.properties` — копий `Keywords.PROCEDURE`, `FUNCTION`, `REGION`.
- **Сделано.** Ключевые слова — `Keywords.*.get(код языка исходников)`; четыре `.properties`
  удалены вместе с чтением ресурсов.
- **Тесты.** `CanonicalImplementationsTest` (случай «Keywords»: строковые ключи
  `procedure/function/regionKeyword`) красный → зелёный; тесты свёртки (свёрнутый текст областей и
  методов) — без изменений, зелёные.
- **Проверка.** `*Folding*`, `folding`, `*Resources*`, `CanonicalImplementationsTest`, `ArchitectureTest`
  (81 тест), `javadoc`, `spotlessCheck` зелёные.

## Раунд 126. Hover — ключевые слова из `Keywords`, а не из своих `.properties`

Источник — продолжение сканирования ресурсов после раунда 125.

- **Дублирование.** `DescriptionFormatter` брал `Процедура`, `Функция`, `Экспорт`, `Знач`, `Перем` для
  сигнатур, а `ConstructorHoverBuilder` — `Новый`, из своих `.properties`: копии `Keywords`. Соседний
  `OScriptClassConstructorRenderer` то же `Новый` уже брал из `Keywords.NEW`. У
  `VariableSymbolMarkupContentBuilder` остались мёртвые константы ключей `var`/`export` без самих
  ключей в его ресурсах.
- **Сделано.** Ключевые слова — `Keywords.*.get(код языка интерфейса)`: язык прежний, вывод hover не
  меняется. Семь ключей удалены из четырёх `.properties`, мёртвые константы — из
  `VariableSymbolMarkupContentBuilder`. Ключи `server`/`SERVER` в ресурсах hover и диагностик —
  подписи доступности и контекста, а не ключевые слова; оставлены.
- **Тесты.** `CanonicalImplementationsTest` (случай «Keywords» расширен: `newKeyword` и константы
  `*_KEY = "procedure|function|export|val|var"`) красный → зелёный. `ConstructorHoverBuilderTest`
  проверял имя ключа ресурса (`[newKeyword]`) — теперь проверяет само ключевое слово.
- **Проверка.** `hover`, `*HoverProvider*`, `*SelfMemberHoverTest`, `*SignatureHelp*`, `mcp`,
  `CanonicalImplementationsTest` (286 тестов) зелёные.

## Контрольная точка после раунда 126

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 869 тестовых классов,
6071 тест.

## Раунд 127. Линзы раннера тестов — одна сборка команды клиента

Источник — сканирование после раунда 118 (`codelenses/`, пункт 5).

- **Дублирование.** `RunAllTestsCodeLensSupplier.resolve` и `AbstractTestMethodCodeLensSupplier.resolve`
  каждый собирали командную строку раннера (исполняемый файл для ОС + шаблон аргументов) и команду
  клиента с аргументом `{"text": …}` — формат, о котором договорено с клиентом, жил в двух местах.
- **Сделано.** Общая база обеих линз `AbstractRunTestsCodeLensSupplier` получила
  `runnerCommand(id, заголовок, подсказка, шаблон, значения…)`; обе копии удалены.
- **Тесты.** Базовые тесты обеих линз проверяли только непустую подсказку — дополнены идентификатором
  команды, заголовком и точным аргументом `text` (зелёные до правки).
  `CanonicalImplementationsTest` (новый случай: `Map.of("text", ` вне базы) красный → зелёный.
- **Проверка.** `codelenses`, `CanonicalImplementationsTest`, `ArchitectureTest` (13 классов, 96 тестов)
  зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 128. `ReferenceIndexFiller` — однофайловые копии

Источник — сканирование после раунда 118 (`references/`, пункт 6).

- **Дублирование.** Внутри обходчика переменных: `visitForStatement` и `visitForEachStatement` —
  одно тело (переменная цикла как вхождение-определение) с двумя одинаковыми перегрузками
  `notVariableInitialization`; ещё две перегрузки (`LValue`, `ModuleVarDeclaration`) — тоже
  одно тело. Вызов метода через переменную с общим модулем или классом библиотеки — две пары
  методов (`process…MethodCalls` + `process…AccessCall`), различавшиеся только ключом владельца и
  `ModuleType`, и одинаковый поиск обоих владельцев в `visitCallStatement` и
  `visitComplexIdentifier`.
- **Сделано.** `addLoopVariableDefinition(цикл, идентификатор)`; одна
  `notVariableInitialization(ParserRuleContext, …)`; `addModuleVariableMethodCall(ключ, обращение)`
  поверх `addAccessCall(обращение, владелец, ModuleType)`. Шесть методов удалены.
- **Тесты.** Чистая переделка под существующими тестами (`testFindVariablesInForStatements`,
  вызовы через переменную общего модуля в `ReferenceIndexFillerTest`). Вызов через переменную с
  экземпляром класса библиотеки на уровне индекса ссылок проверен не был — добавлен
  `DefinitionProviderOScriptLibraryTest.methodCallOnLibraryClassVariableIsIndexedAsClassMethodCall`
  (оператор и выражение), зелёный и до правки, и после. Сторож не нужен — копии были приватными
  в одном файле.
- **Проверка.** `references`, `*Rename*`, `*ReferencesProvider*`, `*CallHierarchy*`,
  `*UnusedLocalVariable*`, `*OScriptLibrary*`, `*CommonModule*` (95 классов, 441 тест) — зелёные,
  кроме `SourceDefinedSymbolDeclarationReferenceFinderTest.bareAssignmentDeclaringPositionOfShadowedDynamicVariableIsFiltered`:
  он падает в этом наборе и без правки (на базовом коммите — так же), проходит в одиночку и
  в полном `check`. Зависимость от порядка тестов, к раунду не относится — ишью #5043.

## Раунд 129. Подсветка запроса — охватывающий узел через `Trees.findInnermostEnclosing`

Источник — сканирование `documenthighlight/` и др. после раунда 128 (пункт 1).

- **Дублирование и расхождение.** `SDBLCaseDocumentHighlightSupplier` и `SDBLJoinDocumentHighlightSupplier`
  искали охватывающий узел вручную — перебором `Trees.findAllRuleNodes` с `Ranges.containsPosition`,
  мимо `Trees.findInnermostEnclosing`. Раунд 79 оставил это как «не расходящееся по результату», и
  это было неверно. `findAllRuleNodes` отдаёт внешний узел раньше вложенного, а ручной спуск у
  `ВЫБОР` смотрел только в ветки и `ИНАЧЕ`, но не в операнд (`ВЫБОР <выражение> КОГДА`). Щелчок по
  вложенному `ВЫБОР` в операнде подсвечивал внешний. Сторож раунда 79 этого не ловил: фикстура без
  скобок разбирается bsl-parser так, что у внешнего `ВЫБОР` нет ни веток, ни `КОНЕЦ`, и его
  единственное ключевое слово оказывалось на той же строке, что проверял тест.
- **Сделано.** Оба поставщика — `Trees.findInnermostEnclosing`; ручной поиск (три метода) удалён.
- **Тесты.** `caseNestedInOperandHighlightsItselfNotTheEnclosingCase` — операнд в скобках (разбирается
  верно), проверяются ровно пять ключевых слов вложенного выражения и его `ВЫБОР`. На старом коде он
  красный: подсвечено 4 слова внешнего, начиная с его `ВЫБОР`. На новом — зелёный.
  `CanonicalImplementationsTest` (новый случай: перебор узлов с `instanceof` и `Ranges.containsPosition`)
  был красным на обоих поставщиках, теперь зелёный.
- **Проверка.** `documenthighlight`, `*DocumentHighlightProvider*`, `CanonicalImplementationsTest`
  (14 классов, 101 тест) зелёные.

## Раунд 130. `MethodSymbol.hasAnnotation(вид)`

Источник — сканирование после раунда 128 (пункт 9).

- **Дублирование.** «Есть ли у метода `&ИзменениеИКонтроль`» — одна и та же цепочка
  `getAnnotations().stream().map(Annotation::getKind).anyMatch(kind -> kind == …)` в
  `DiagnosticIgnoranceComputer`, `InsertionWithoutChangeAndValidateDiagnostic` и
  `SuspiciousChangeAndValidateDiagnostic`.
- **Сделано.** `MethodSymbol.hasAnnotation(AnnotationKind)` (метод по умолчанию); три копии сведены
  к нему. `NonExportMethodsInApiRegionDiagnostic` спрашивает другое («есть ли не пользовательская
  аннотация») — не тронут.
- **Тесты.** `SymbolTreeTest.methodHasAnnotationOfItsKindOnly` — красный на заглушке, зелёный
  после реализации. `CanonicalImplementationsTest` (новый случай) красный на старых трёх местах →
  зелёный.
- **Проверка.** `SymbolTreeTest`, `*ChangeAndValidate*`, `*DiagnosticIgnoranceComputer*`,
  `CanonicalImplementationsTest`, `ArchitectureTest` (6 классов, 64 теста), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 131. Вычислители сложности — общий каркас `AbstractComplexityComputer`

Источник — сканирование после раунда 128 (пункт 2).

- **Дублирование.** `CyclomaticComplexityComputer` и `CognitiveComplexityComputer` повторяли
  целиком:
  - состояние и `init`/`compute`;
  - вход в метод и выход из него, вход в блоки кода модуля и выход из них;
  - распознавание рекурсивного вызова и `Перейти` (по единице);
  - формирование сообщения и выбор списка вторичного места.

  Различия — только в правилах подсчёта:
  - у цикломатической — единица на имени метода;
  - у когнитивной — вложенность и пропуск уже разложенных выражений, сбрасываемый на выходе
    из блока.

  Сброс состояния в начале `compute` и `@PostConstruct init()` ничего не давали: экземпляр
  (prototype) создаётся на одно вычисление, а списки вторичных мест не сбрасывались вовсе.
- **Сделано.** Пакетный `AbstractComplexityComputer` содержит каркас. Точки расширения:
  - `onEnterMethod`;
  - `resetBlockCounters`;
  - `onBlockExit`;
  - `increment(token)` и `increment(range, величина, вложенность)`.

  Наследники оставили только свои правила. Сеттер интернера переехал в базу, поэтому в списке
  разрешённых `@Autowired` у `ArchitectureTest` вместо двух вычислителей теперь одна база.
  −347 строк в наследниках, +218 в базе.
- **Тесты.** Тесты вычислителей проверяли только сложность методов, тесты диагностик — только
  число связанных мест. Добавлены `secondaryLocationsAndModuleTotals` в оба теста вычислителей:
  точный список вторичных мест с сообщениями (`+N (nesting = M)`), места кода модуля, сложность
  файла и кода модуля. Значения сняты со старого кода, на нём тест зелёный, на новом — тоже.
- **Проверка.** `*ComplexityComputerTest`, `*ComplexityDiagnosticTest`, линзы и подсказки сложности,
  `*MetricStorage*`, `*DocumentContextTest`, `ArchitectureTest` (13 классов, 80 тестов), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 132. CLI — параллельная обработка файлов с индикатором прогресса

Источник — сканирование после раунда 128 (пункт 5).

- **Дублирование.** «Обработать файлы параллельным потоком в задаче `cliExecutor`, дождаться,
  без `-q` — ASCII-индикатор прогресса с шагом на файл» было записано трижды. В `FormatCommand` —
  двумя ветками с одинаковым потоком. В `AnalyzeCommand` — двумя перегрузками `analyze` с
  индикатором, который может быть `null`.
- **Сделано.** `cli/ParallelFiles.forEach(исполнитель, файлы, тихий режим, подпись, обработка)`;
  обе команды сведены к одному вызову, перегрузки `analyze` удалены. Переупаковка исключений
  осталась у команд: сообщения у них свои. Общий помощник «`submit(...).get()`» рассмотрен и
  отклонён — см. бэклог.
- **Тесты.** Чистая переделка под существующими тестами: оба режима, с `-q` и без, проверены в
  `AnalyzeCommandTest` и `FormatCommandTest`. `CanonicalImplementationsTest` (новый случай:
  `new ProgressBarBuilder()` вне помощника) красный на обеих командах → зелёный.
- **Проверка.** `cli`, `CanonicalImplementationsTest` (10 классов, 63 теста), `javadoc`,
  `spotlessCheck` зелёные.

## Раунд 133. Возможности сервера — один помощник `withoutWorkDoneProgress`

Источник — сканирование после раунда 128 (пункт 3).

- **Дублирование.** `BSLLanguageServer` 21 раз выключал `workDoneProgress` в опциях возможностей.
  13 фабрик (`getHoverProvider`, `getDefinitionProvider` и т. п.) только это и делали: «создать,
  выключить, вернуть». Опции без вызова (`DocumentLink`, `Completion`, `SignatureHelp`,
  `OnTypeFormatting`, `SemanticTokens`) расхождением не являются: незаданное поле в JSON не
  попадает, а по LSP отсутствие равно `false`. Поведение и состав оставлены прежними.
- **Сделано.** `withoutWorkDoneProgress(T extends WorkDoneProgressOptions)` — общий интерфейс
  lsp4j обоих видов опций: `AbstractWorkDoneProgressOptions` и
  `AbstractTextDocumentRegistrationAndWorkDoneProgressOptions`. 13 фабрик удалены, их вызовы
  заменены на `withoutWorkDoneProgress(new XOptions())`, остальные фабрики идут через помощника.
  −108/+34 строки.
- **Тесты.** То, что уходит клиенту, тестами закреплено не было: проверялись лишь отдельные
  поля на `null`. Добавлен `BSLLanguageServerTest.initializeDeclaresCapabilitiesSnapshot`: JSON
  `ServerCapabilities`, сериализованный сериализатором lsp4j, сравнивается со снимком
  `src/test/resources/lsp/server-capabilities.json`, снятым со старого кода. На старом коде тест
  зелёный, на новом — тоже. Сторож копий не добавлен: копия появилась бы в том же файле, где
  живёт помощник; от расхождения защищает снимок.
- **Проверка.** `BSLLanguageServerTest`, `ArchitectureTest`, `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка после раунда 133

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 869 тестовых классов,
6081 тест.

## Раунд 134. `MethodSymbolComputer` — одна сборка символа метода

Источник — сканирование после раунда 128 (пункт 6).

- **Дублирование.** Символ метода — конструктор класса OneScript, обработчик события или обычный —
  собирался тремя цепочками строителя с одинаковыми 11 полями. Обычный добавлял только
  `standaloneFunction`. `visitFunction` и `visitProcedure` повторяли друг друга целиком: проверку
  ключевых слов начала и конца, выбор токена начала, `Асинх`, аргументы `createMethodSymbol`. Они
  различались лишь типами контекстов и признаком функции.
- **Сделано.** Вид символа выбирает строитель, а поля задаются одной цепочкой поверх общего
  `AbstractMethodSymbol.AbstractMethodSymbolBuilder<?, ?>`. Посетители сведены к `addMethod(объявление,
  ключевое слово, конец, функция)`: состав объявления у функции и процедуры один и тот же, и
  читается он общими средствами ANTLR (`getRuleContexts`, `getToken`). −87/+48 строк.
- **Тесты.** Чистая переделка под существующими тестами: `MethodSymbolComputer*` (виды символов,
  конструктор, классификация событий), `SymbolTreeTest`, дерево символов, hover.
- **Проверка.** `*MethodSymbolComputer*`, `*MethodSymbol*`, `*DocumentSymbolProviderTest`,
  `*EventHandler*` (23 класса, 139 тестов); `context`, `hover`, `*Async*`, `*CompilerDirective*`,
  `*Annotation*` (79 классов, 429 тестов) — зелёные; `javadoc`, `spotlessCheck` зелёные.

## Раунд 135. `VariableSymbolComputer` — переменная цикла и висячий комментарий

Источник — сканирование после раунда 128 (пункт 8).

- **Дублирование.** Три перегрузки `createDescription` для присваивания, `Для` и `Для Каждого`
  различались только токеном, за которым ищется висячий комментарий. `visitForStatement` и
  `visitForEachStatement` повторяли друг друга; проверку отсутствующего имени имела только вторая.
  Цикл `Для` без имени счётчика проверен тестом: восстановление разбора имя всё равно даёт,
  дефекта нет.
- **Сделано.** `createTrailingDescription(токен)` и `addLoopVariable(имя)` с общей проверкой.
  Перегрузка для `Перем` (`createDescription(ParserRuleContext)`) — другое правило: комментарии над
  объявлением и в его строке. Она осталась, и вызов для присваивания теперь явно идёт в новую
  функцию, а не в неё. −54/+26 строк.
- **Тесты.** `VariableSymbolTest.loopWithoutVariableDoesNotBreakSymbolTree` зелёный и до правки, и
  после. Описания из висячих комментариев у присваиваний и обоих видов циклов (с комментарием и без)
  закреплены `testVariableSymbolDescription`: 12 переменных с описанием, 11 без.
- **Проверка.** `*VariableSymbol*`, `*TrailingComment*`, `*SymbolTree*`, hover переменных,
  `*HoverProviderTest`, `*ReferenceIndexFillerTest`, `*UnusedLocalVariable*` (20 классов, 118 тестов),
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 136. LSP — «файла документа больше нет» в одном месте

Источник — сканирование после раунда 128 (пункт 9).

- **Дублирование.** «URI задаёт путь, а на диске по нему ничего нет» было записано дважды и по-разному.
  `BSLTextDocumentService.isFileDeleted` сначала проверял схему `file` и ловил
  `IllegalArgumentException`. `BSLWorkspaceService` сочетал `isGone(toFile(uri))`, а `toFile` ловил
  ещё и `FileSystemNotFoundException`. Ответы совпадают: URI не из файловой системы — «не пропал».
  Но правило для таких URI жило в двух местах.
- **Сделано.** Пакетный `lsp/FileUris` с `toFile(uri)` и `isGone(uri)`; три приватных помощника
  удалены, оба сервиса идут через него. −57/+5 строк в сервисах.
- **Тесты.** Новый `FileUrisTest`: существующие файл и каталог не пропали, удалённый файл пропал,
  `untitled:` пути не задаёт и не пропадает никогда. `CanonicalImplementationsTest` (новый случай:
  `Files.notExists(` вне помощника) красный на старых сервисах → зелёный. Поведение сервисов —
  под существующими `BSLWorkspaceServiceTest` и `BSLTextDocumentServiceTest`.
- **Отклонено.** Общая база трёх событий рабочей области — см. бэклог.
- **Проверка.** `*BSLWorkspaceService*`, `*BSLTextDocumentService*`, `FileUrisTest`, `ArchitectureTest`,
  `CanonicalImplementationsTest`, `javadoc`, `spotlessCheck` зелёные.

## Раунд 137. Очистка документа — блокировку берёт `tryClearDocument`

Источник — сканирование после раунда 128 (пункт 9).

- **Дублирование.** `ServerContext.tryClearDocument` сам берёт блокировку записи документа и под
  ней перепроверяет, не открыли ли документ. `McpDocumentReader.clearDocumentQuietly` и
  `MethodReturnTypeIndexer.release` оборачивали вызов в ту же блокировку ещё раз. Блокировка
  реентерабельная (`ReentrantReadWriteLock` из `getDocumentLock`), поэтому внешний захват ничего
  не давал. Зато он внушал, что за блокировку очистки отвечает вызывающий.
- **Сделано.** Оба места зовут `tryClearDocument` напрямую. Обёртка `clearDocumentQuietly` удалена,
  её пояснение про безвредное окно перенесено к вызову. −23/+8 строк.
- **Тесты.** Чистая переделка под существующими тестами `mcp`, `MethodReturnTypeIndexer*` и
  `ServerContextTest`.
- **Проверка.** `mcp`, `*MethodReturnTypeIndexer*`, `*ServerContextTest` (21 класс, 256 тестов),
  `javadoc`, `spotlessCheck` зелёные.

## Раунд 138. CLI — общие опции закреплены контрактным тестом

Источник — сканирование после раунда 128 (пункт 4).

- **Дублирование.** `-h/--help` объявлен в шести командах (включая корневую `MainApplication`),
  `-c/--configuration` — в пяти, слово в слово. Это публичный контракт CLI.
- **Варианты.**
  1. picocli `@Mixin` — одно объявление, но два новых класса, и тесты команд, задающие
     `configurationOption` отражением (9 мест), пришлось бы переписать через поле миксина.
  2. Контрактный тест, требующий одинакового объявления у всех команд.

  Выбран второй: расхождение — единственный реальный риск копий, и тест его закрывает без
  новых сущностей. Первый — в бэклоге как отложенный.
- **Сделано.** `CommonCommandOptionsTest` по модели picocli проверяет у каждой команды-бина имена,
  метку параметра, описание и значение по умолчанию `-c`, а также имена, `usageHelp` и описание `-h`.
- **Проверка.** `CommonCommandOptionsTest` зелёный.

## Раунд 139. Подсветка `Процедура … КонецПроцедуры` — от ключевого слова, а не перебором

Источник — сканирование после раунда 128 (пункт 7).

- **Дублирование.** `SubroutineDocumentHighlightSupplier` находил метод перебором
  `SymbolTree.getMethods()` по попаданию позиции, мимо `getEnclosingMethodSymbol`. Затем заново
  искал тот же `sub` в AST перебором `subs()` со сверкой диапазонов имени, хотя щёлкнутое ключевое
  слово уже лежит в нужном узле. Соседние поставщики (`Если`, `Попытка`, циклы) идут от ключевого
  слова к охватывающему узлу.
- **Сделано.** Наличие символа проверяет `SymbolTree.getEnclosingMethodSymbol(узел)`: правило «метод
  без символа (ошибка в ключевом слове) не подсвечивается» сохранено. Пара ключевых слов берётся у
  охватывающего `procedure`/`function`. Два метода ручного поиска удалены, −61/+21 строка.
- **Тесты.** Чистая переделка под `SubroutineDocumentHighlightSupplierTest`: процедура, функция,
  курсор за `КонецПроцедуры`. Охватывающий метод ищется не через `RULE_sub`, так что сторож
  `getEnclosingMethodSymbol` не нарушен.
- **Проверка.** `documenthighlight`, `*DocumentHighlightProvider*`, `CanonicalImplementationsTest`
  (104 теста), `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка после раунда 139

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 871 тестовый класс, 6088 тестов.

## Раунд 140. Сторож поиска метода по позиции перебором

Источник — перепроверка после раунда 139: других переборов «метод, чей диапазон содержит позицию»
в исходниках нет. Прочие циклы по `getMethods()` регистрируют или индексируют все методы.

- **Сделано.** `CanonicalImplementationsTest` — случай `SymbolTree.getMethodSymbolAtPosition /
  getEnclosingMethodSymbol`: цикл по `getMethods()`, первым делом проверяющий
  `Ranges.containsPosition`. Образец проверен на прежней версии `SubroutineDocumentHighlightSupplier`
  (`git show HEAD~1:…`) — совпадает, на текущих исходниках совпадений нет.
- **Проверка.** `CanonicalImplementationsTest` зелёный.

## Раунд 141. Перепроверка карты и критериев приёмки — скрытое ребро `diagnostics → providers`

Источник — пересборка графа зависимостей для `map.md`: прежний граф снимался в раунде 49.

- **Найдено.** По `import` есть ребро `diagnostics → providers`, а с ним и цикл `providers →
  codeactions → diagnostics → providers`. Ребро держалось на одной ссылке: `DiagnosticStorage` и
  `DisableDiagnosticTriggeringSupplier` брали `DiagnosticProvider.SOURCE`. Это строковая константа,
  javac встраивает её значение, ребра в байткоде нет, и карта слоёв `ArchitectureTest` его не видела.
  Комментарий в `ArchitectureTest` эту дыру признавал, но правило ничем не закреплялось.
- **Сделано.** Источник диагностик определён в контракте вычисления диагностик —
  `DiagnosticComputer.SOURCE` (пакет `context`, доступный и ядру, и фичам, и провайдерам). Оба
  потребителя переведены на него. `DiagnosticProvider.SOURCE` оставлен синонимом того же значения:
  это публичный API, удаление — решение мейнтейнера (бэклог).
- **Сторож.** Новый `SourceImportsTest.everySourceDependencyBetweenPackagesIsVisibleToArchitectureRules`.
  Каждое ребро «пакет → пакет» по `import` обязано быть и в байткоде, иначе карта слоёв о нём не
  знает. Так карта остаётся единственным местом правил слоёв. На старом коде тест красный ровно на
  двух рёбрах (`codeactions → providers`, `diagnostics → providers`), на новом зелёный. Узкий тест
  «от `providers` зависят только головы», написанный первым, удалён как частный случай общего.
- **`map.md` обновлён.** Граф пересобран по текущим исходникам, перечень машинно-проверяемых
  стандартов дополнен (`SourceImportsTest`, 27 случаев `CanonicalImplementationsTest`, снимок
  возможностей сервера, общие опции CLI).
- **Охват областей обзора** — продолжение таблицы раунда 94:

  | Область | Раунды после 94 |
  |---|---|
  | Бизнес-логика и модель | 105–118 (диагностики, символы), 122–124 (сигнатуры, `TypeSet.label`), 131, 134–135 |
  | API и контракты данных | 133 (снимок возможностей), 138 (опции CLI) |
  | Состояние и поток данных | 113, 117, 137 (владение блокировкой очистки) |
  | Ошибки и повторы | 110, 121 |
  | Имена, каталоги, границы | 95–96 (полнота карты, публичный интерфейс), 141 (скрытые рёбра) |
  | Утилиты и общая инфраструктура | 119, 125–129, 132, 136, 139–140 |
  | Тесты, сборка, инструменты | 121 (OOM правила ArchUnit), 126/133/139 — контрольные точки `check` |
- **Проверка.** `SourceImportsTest`, `ArchitectureTest`, `CanonicalImplementationsTest`,
  `PackageDocumentationTest`, `DiagnosticProviderTest`, `DisableDiagnosticTriggering*`, `CodeActionProvider*`,
  `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка после раунда 141

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 872 тестовых класса,
6090 тестов. CI PR зелёный по раунд 141 включительно.

## Раунд 142. Журнал, конфигурация и окружение, общее состояние — прямая перепроверка областей

Источник — повторный обзор трёх областей, которые после раунда 94 проверялись только косвенно.

- **Журнал и наблюдаемость.** Логгер заводится аннотацией `@Slf4j` (поле `LOGGER` из
  `lombok.config`) в 72 классах. В двух — `DocumentChangeExecutor` и записи `DirContents` — он
  создавался вручную через `LoggerFactory.getLogger`, без причины: Lombok поддерживает и записи.
  Оба переведены на `@Slf4j`. Сторож — случай `CanonicalImplementationsTest`: `LoggerFactory.getLogger(`
  в исходниках (ArchUnit ручной логгер от сгенерированного не отличит). Красный ровно на двух
  классах → зелёный. Пустых `catch` нет. Вывод в `System.out/err` и `printStackTrace()` запрещён
  `ArchitectureTest` (раунд 121).
- **Конфигурация и окружение.** Прямых чтений окружения и системных свойств четыре, у каждого
  свой единственный владелец:
  - `OScriptLibraryRootResolver` — переменная `OSCRIPTLIB`, корень библиотек OneScript;
  - `MainApplication` — системные свойства Spring до старта контекста: отладочные флаги и путь MCP;
  - `LanguageServerConfiguration` — `user.home`, путь глобального файла конфигурации.

  Файл конфигурации читает только `ConfigurationFiles` (ADR-0002, ArchUnit). Сводить нечего.
- **Общее изменяемое состояние.** Нефинальных статических полей два, оба оправданы:
  - `BuiltinQueryTables.cache` — лениво прочитанная неизменяемая копия ресурса classpath, одна на
    процесс, под `synchronized`;
  - `LanguageClientAwareAppender.INSTANCE` — мост от аппендера, созданного Logback вне Spring,
    к бину; в списке разрешённых `ArchitectureTest`.

  Остальное состояние живёт в трёх скоупах Spring — см. таблицу владения в `map.md`.
- **Проверка.** `CanonicalImplementationsTest`, `*DocumentChangeExecutor*`, `*OScriptLibraryScanner*`,
  `ArchitectureTest`, `SourceImportsTest` (55 тестов), `javadoc`, `spotlessCheck` зелёные.

## Раунд 143. Кэш орфографии — декларация без типов EhCache

Источник — проверка критерия «бизнес-логика отвязана от хранилища и внешних библиотек»:
внешние зависимости ядра анализа по `import`.

- **Найдено.** Ядро берёт Caffeine (кэш в памяти) и JGit (чтение локальной истории для blame) — это
  библиотеки, не внешние сервисы. Но `diagnostics` зависел от EhCache. SPI `EhcacheRegistrar` должен
  прятать менеджер и персистентность в `infrastructure`, а методом `configuration(ResourcePoolsBuilder)`
  выпускал типы EhCache в модуль. Единственная реализация, `TypoCacheRegistrar`, и тестовая собирали
  в нём одну и ту же конфигурацию по умолчанию из уже объявленных типов ключа и значения —
  абстракция протекала, ничего не пряча.
- **Сделано.** Конфигурацию кэша строит `CacheConfiguration` по `keyType()`/`valueType()` декларации.
  Метод `configuration` удалён из SPI и обеих реализаций. В `diagnostics` импортов EhCache не осталось,
  у декларации — ни одного типа EhCache.
- **Сторож.** `ArchitectureTest.ehcache_stays_inside_infrastructure` — EhCache только в `infrastructure`.
  На старом коде (вместе со старым тестом) правило красное: 4 нарушения в `TypoCacheRegistrar`. На
  новом — зелёное. В `map.md` правило добавлено к машинно-проверяемым стандартам.
- **Проверка.** `ArchitectureTest`, `CacheConfigurationTest` (персистентный и в памяти),
  `*CheckedWordsHolder*`, `*EhCacheAdapter*`, `*TypoDiagnostic*`, `SourceImportsTest` (6 классов, 58 тестов),
  `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка после раунда 143

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 872 тестовых класса,
6092 теста.

## Раунд 144. Кеши и повторы — прямая перепроверка

- **Кеши.** `map.md` утверждал, что все кеши стоят за `infrastructure/CacheConfiguration`, но это
  неверно для мемоизации в памяти: Caffeine напрямую используют `CompilationContextIndex`,
  `ModuleCompilationContexts`, `ControlFlowGraphIndex`, `IndexedControlFlowGraph`, `ServerContext`.
  Копий одного кеша среди них нет, у каждого свой ключ и своя политика. Слабые ключи по
  `SymbolTree` нужны, чтобы кеш не держал выброшенное дерево; кеш на URI сбрасывается вместе с
  документом. Стандарт фактически трёхуровневый, и в `map.md` записан он:
  - персистентный кеш — EhCache только в `infrastructure` (раунд 143);
  - мемоизация в памяти — Caffeine у владельца данных;
  - записи «документ → данные» — `AbstractDocumentLifecycleClearableIndex`.

  Правка — только в описании.
- **Повторы.** Механизмов два, и смысл у них разный, поэтому сводить нечего:
  - `CacheConfiguration.createEhcacheManagerWithRetry` перебирает каталоги, если каталог
    персистентного кеша занят;
  - `McpEnqueueRetryingTransport` повторяет отказанную отправку с отступом (Reactor `Retry.backoff`,
    см. `mcp/CLAUDE.md`).

## Раунд 145. Временные заплатки и слои совместимости — перепроверка

Источник — свойство «канонической реализации»: убрать временные заплатки и бесполезные слои
совместимости. Пометок `TODO/FIXME/HACK` в исходниках шесть (без плановых `TODO mdclasses#`),
`@Deprecated` — одна.

- **Уже в бэклоге как решения мейнтейнера.** Старый ключ `--srcDir` у `format` и `@Deprecated`-поле
  `covlocData` JSON-отчёта.
- **Обоснованная заплатка с условием удаления.** `McpEnqueueRetryingTransport` и
  `McpStdioConfiguration.ConcurrentSendTransportProvider` — условие и способ проверки записаны в
  самих TODO и в `mcp/CLAUDE.md`.
- **Открытые вопросы, не заплатки.** `ExpressionTreeBuildingVisitor` (`WAIT` в дереве выражений).
- **Устаревшая пометка — удалена.** `QuickFixSupplier` просил «как-то связать quick fix с кодом
  диагностики», но связь уже есть: quick fix реализует сам класс диагностики (`QuickFixProvider`),
  и `QuickFixSupplier` находит его по коду. Других реализаций `QuickFixProvider` нет.
- **Заплатка, снятие которой меняет внешний формат — в бэклог.** `MissingSpaceDiagnostic` выясняет
  сторону для quick fix разбором текста сообщения. Перенос в `Diagnostic.data` добавит поле в
  JSON-отчёт `analyze`.
- **Проверка.** `*QuickFix*`, `*CodeActionProvider*` зелёные.

## Раунд 146. Мелкие модули — удалены три прослойки

Источник — сканирование «мелких модулей» по Остерхауту (свойство «глубоких модулей»): класс или
метод, интерфейс которого не проще реализации. Если удалить такую прослойку, сложность исчезает, а
не расползается по вызывающим. Сканирование дало 8 находок, проверены по коду.

- **`EventContractsIndex.getAllContracts`** — только передавал вызов `EventHandlerResolver.allEvents`,
  без кэша, хотя класс называется индексом и второй его метод кэширует. Единственный вызывающий —
  `CompletionProvider`, а тот уже держит `EventHandlerResolver` и зовёт его напрямую в двух местах.
  Метод удалён вместе с тестом, проверявшим, что он только передаёт вызов (`times(2)`). Вызов
  переведён на резолвер, поле `eventContractsIndex` у `CompletionProvider` удалено. Javadoc
  `allEvents` больше не ссылается на вызывающего (правило «javadoc — про контракт»): вместо этого
  записано, почему кэша нет.
- **`DiagnosticInfoRefresher`** — синглтон из одного `@EventListener`, вызывавшего
  `DiagnosticInfos.refresh()` через прокси рабочей области. Обработчик перенесён в сам
  `DiagnosticInfos` (`@WorkspaceScope`) — так уже устроены `VariableFlowAnalyzer` и
  `EventContractsIndex`. Класс удалён.
- **`ParserSymbolDescriptionAdapter`** — передавал три метода описания из bsl-parser 1:1.
  `Describable.getSymbolDescription` теперь строит описание существующим
  `SymbolDescription.of(назначение, устарела, сведения)`, который ещё и приводит `null` к пустой
  строке. Адаптер и его тест на моках удалены. Различие только в том, что для полностью пустого
  описания теперь отдаётся `EMPTY`, а не обёртка с теми же пустыми полями. Сравнения с `EMPTY` по
  ссылке в коде нет.
- **Отложено и отклонено.**
  - `TypePackProvider` — интерфейс без самостоятельного использования, но слияние с
    `PlatformTypesProvider` переименует `TypeDecl` в 14 файлах ради одного уровня. Отложено.
  - `DiagnosticObjectProvider` держит `ApplicationContext` вне вызывающих и сужает тип — оставлен.
  - `LanguageFootprint` (одна реализация) — шов распознавателя, перенесённого из Sonar; ценность
    удаления низкая.
  - `TypeRelations.isInterface` — часть заявленного API отношений типов, иначе провайдерам нужна
    вторая зависимость.
  - `SymbolTreeVisitor` (один реализатор) не даёт `context.symbol` зависеть от `diagnostics`.
- **Тесты.** Новые сторожа поведения, зелёные до правки и после:
  - `DiagnosticInfosRefreshTest` — смена языка конфигурации рабочей области обновляет ссылку на
    документацию диагностики. На шаге «только удалить `DiagnosticInfoRefresher`» тест красный,
    после переноса обработчика зелёный.
  - `SymbolTreeTest.symbolDescriptionComesFromDocComment` — назначение, «устарела» и сведения
    берутся из doc-комментария, а у метода без описания пусто.
- **Проверка.** `*EventContractsIndexTest`, `*CompletionProvider*`, `*EventHandler*`, `DiagnosticInfosRefreshTest`
  (18 классов, 217 тестов); `*SymbolTreeTest`, `*SymbolDescriptionTest`, `hover`, `*Deprecated*`,
  `*SignatureHelp*` (42 класса, 391 тест) — зелёные. Устаревшая строка в `context/CLAUDE.md` —
  в бэклоге («Правки CLAUDE.md»).

## Контрольная точка после раунда 146

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 872 тестовых класса,
6090 тестов (тест адаптера описаний удалён вместе с адаптером, добавлены два сторожа поведения).

## Раунд 147. Замечания SonarCloud по коду этой сессии

Quality Gate PR пройден: покрытие нового кода 94,5 %, дублирование 0 %, 103 новых замечания — все
code smell, ошибок и уязвимостей нет. Большинство — правила, которым проект последовательно не
следует (`S4449` про `@javax.annotation.Nullable` при JSpecify, `S2211` типы параметров лямбд,
`S1612` ссылки на метод). В коде, написанном в раундах 126–146, исправлены:
- `SubroutineDocumentHighlightSupplier` — `if … else if` без завершающего `else` (S126, critical):
  разбор вида метода — `switch` по шаблонам с явной веткой `case null, default`;
- `ParallelFiles` — локальная переменная объявлена через `var` (S6212).

Проверка: `documenthighlight`, `cli`, `CanonicalImplementationsTest`, `javadoc`, `spotlessCheck`
зелёные.

## Раунд 148. `TypePackProvider` — слит с `PlatformTypesProvider`, `TypeDecl` — запись верхнего уровня

Источник — находка 3 сканирования мелких модулей, отложенная в раунде 146.

- **Прослойка.** У `TypePackProvider` был единственный подтип, `PlatformTypesProvider`, через
  который работают все реализации. Сам он нигде не использовался как тип: ни `implements`, ни поля,
  ни параметра, ни `List<TypePackProvider>`. Служил пространством имён для записи `TypeDecl`, а его
  javadoc обещал провайдеры конфигурационных и пользовательских типов, которых нет: они
  регистрируются в реестре иначе.
- **Варианты.**
  1. Перенести `TypeDecl` внутрь `PlatformTypesProvider` — переименование по 14 файлам без
     упрощения.
  2. Сделать `TypeDecl` записью верхнего уровня пакета `types.registry`, а `getTypes()` перенести в
     `PlatformTypesProvider`.

  Выбран второй: ссылки становятся короче (`TypeDecl` вместо `TypePackProvider.TypeDecl`), интерфейс
  один.
- **Сделано.** `TypeDecl.java` — та же запись, тот же компактный и вспомогательные конструкторы,
  javadoc без несуществующих источников. `PlatformTypesProvider` объявляет `getTypes()` и
  `getFileType()`. `TypePackProvider` удалён, ссылки в 4 основных и 8 тестовых файлах переведены, в
  `TypeRegistry` исправлен javadoc об источниках типов.
- **Проверка.** `types.registry` (весь пакет), `*TypeServiceTest`, `ArchitectureTest`,
  `SourceImportsTest` (83 класса, 777 тестов), `javadoc`, `spotlessCheck` зелёные.

## Контрольная точка после раунда 148

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 872 тестовых класса,
6090 тестов. CI PR зелёный по раунд 147 включительно.

## Раунд 149. Тестовая инфраструктура — один помощник `TestUtils.qualifiedNames`

Источник — обзор области «тесты, сборка, инструменты»: дубли во вспомогательном коде тестов.

- **Дублирование.** «Полные имена типов набора» — `types.refs().stream().map(TypeRef::qualifiedName).toList()`
  — было написано в 18 тестовых классах системы типов под пятью разными именами: `names`, `qnames`,
  `qualifiedNames`, `refNames`, `typeNames`. Тело везде одно. `doc()` с собственной фикстурой у каждого
  теста — не дубль. Не дубли и `fieldNames`/`columnNames`: это другое отображение.
- **Сделано.** `TestUtils.qualifiedNames(TypeSet)`. Восемнадцать приватных копий удалены, вызовы
  переименованы в `qualifiedNames(` со статическим импортом, ставшие ненужными импорты (`TypeRef`,
  `TypeSet`, `List`) убраны. −222/+153 строки, в основном переименованные вызовы. Проверки тестов не
  менялись.
- **Сторож не добавлен.** `CanonicalImplementationsTest` смотрит основные исходники; распространять
  его на тестовый код ради одного помощника — лишний механизм.
- **Проверка.** 18 изменённых классов (173 теста) зелёные.

## Контрольная точка после раунда 149

Полный `./gradlew check` — зелёный: 872 тестовых класса, 6090 тестов.

## Раунд 150. Тестовая инфраструктура — один помощник подключения клиента для линз раннера

- **Дублирование.** Приватный `initializeServer(String clientName)` — `ClientInfo` в
  `ClientCapabilitiesHolder` плюс публикация `LanguageServerInitializedEvent` — дословно повторялся в
  `RunTestCodeLensSupplierTest`, `RunAllTestsCodeLensSupplierTest`, `DebugTestCodeLensSupplierTest`.
- **Сделано.** Пакетный `CodeLensTestClients.initializeClient(holder, publisher, clientName)`; три
  копии и ставшие ненужными импорты удалены. Проверки тестов не менялись.
- **Проверка.** Три класса (9 тестов) и `spotlessCheck` зелёные.

## Раунд 151. Доводка раунда 149 — ещё 35 копий `qnames`

- **Пропуск раунда 149.** Его поиск искал объявление с `List<String>`, а 35 классов системы типов
  объявляли ту же функцию как `private static java.util.List<String> qnames(TypeSet ts)` — с
  полностью квалифицированным типом. Запись раунда 149 о «восемнадцати копиях» была неполной.
- **Сделано.** Все 35 копий удалены (тело везде одно; в двух классах — `AccessChainOnUnionTest`,
  `JsDocVariantsTest` — функция и не вызывалась), вызовы переведены на `TestUtils.qualifiedNames`.
  Теперь `qnames(` в тестах нет ни одного.
- **Не трогал.** 18 мест, где `refs().stream().map(TypeRef::qualifiedName)` стоит внутри помощника
  другого назначения («типы по ссылке», «возвращаемые типы члена»): это не копия, а композиция.
- **Проверка.** 35 изменённых классов (295 тестов) зелёные.
- **Следующее.** Найдено ~60 копий «маркер → позиция → `expressionTypesAt`» (`at`/`infer`/
  `inferAtMarker`/`positionOf`) с дрейфом: сдвиг `+ 1` есть не везде, проверку «маркер найден» делают
  лишь некоторые (без неё `indexOf = -1` даёт неверную позицию, и тест может пройти впустую).

## Раунд 152. Тестовая инфраструктура — один `TestUtils.positionOf` вместо копий «маркер → позиция»

- **Дублирование и дрейф.** Расчёт «позиция символа на смещении от начала фрагмента текста» перед
  `TypeService.expressionTypesAt` скопирован примерно в 60 тестах системы типов в 15 вариантах: со
  сдвигом курсора `+ 1` и без, с проверкой «фрагмент найден» и без, с разным началом строки.
- **Ошибка в большинстве копий.** `content.substring(0, offset).split("\n").length - 1` даёт строку на
  единицу меньше, когда позиция — начало строки: `split` отбрасывает завершающий пустой элемент. Без
  проверки «фрагмент найден» `indexOf = -1` даёт неверную позицию (или
  `StringIndexOutOfBoundsException` при нулевом смещении) вместо понятного сообщения.
- **Красный.** `TestUtilsTest` на копии старого алгоритма: «начало строки» и «смещение за концом
  строки» — `line = 1` вместо `2`; «фрагмент не найден» — `StringIndexOutOfBoundsException` вместо
  `AssertionError`. Позиция внутри строки совпадала.
- **Сделано.** `TestUtils.positionOf(DocumentContext | String, marker, offsetInMarker)`: считает
  переводы строк, падает с `AssertionError` с текстом фрагмента, если его нет. Сдвиг курсора `+ 1`
  остаётся у вызывающего явно (`offsetInMarker + 1`) — это решение теста, а не расчёта позиции.
  Переведена самая большая группа — 37 одинаковых копий `at(marker, offset)`.
- **Проверка.** 37 классов и `TestUtilsTest` (283 теста) зелёные: ни один маркер не потерян, ни одна
  позиция не попала на начало строки.
- **Осталось.** ~25 копий в 14 других вариантах (`infer(documentContext, …)`, `inferAtMarker`,
  `positionOf` в отдельных тестах) — следующий раунд.

## Раунд 153. `TestUtils.positionOf` — ещё 23 копии в шести вариантах

- **Сделано.** Переведены копии с именами `at(documentContext, …)`, `infer(…)`, `inferAtMarker(…)`
  (со сдвигом `+ 1` и без, с проверкой маркера и без). Сдвиг курсора сохранён у каждого теста как был:
  где копия добавляла `+ 1` к символу — `offsetInMarker + 1`, где не добавляла — `offsetInMarker`.
- **Проверка.** 23 класса (112 тестов) зелёные.
- **Осталось.** Около 15 тестов, где расчёт переплетён с собственными `positionOf`/`at(dc, …)` или
  `Position` нужен ещё для чего-то, — разбираю по одному.

## Раунд 154. `TestUtils.positionOf` — копии, переплетённые с собственными помощниками

- **Сделано.** 15 тестов. Собственные `positionOf` в `GuardNarrowingTest`, `ModuleVariableFlowTest`
  удалены (вызовы идут в `TestUtils.positionOf` статическим импортом). Помощники с особой формой
  вызова остались однострочными обёртками над каноном с явным смещением:
  `positionOf(doc, text)` → смещение `1` (`CommonModuleCall…`, `RecursiveReturnType…`,
  `StructureFieldWithoutType…`); «последний символ маркера» → `marker.length() - 1`
  (`OrdinaryReportFormObjectContext…`, `ReportObjectFallbackProperties…`, это были две одинаковые
  построчные копии); «идентификатор в строке» → `line.indexOf(identifier) + 1`
  (`ModuleBodyImplicitVariableScope…`). Встроенные расчёты в `RecursiveSeeRef…`,
  `FlowSensitiveVariableType…`, `CommonModuleCall…` заменены вызовом.
- **Не трогал.** Два места в `ContextualTypeInferenceTest` ищут **последнее** вхождение
  (`lastIndexOf`) — другой контракт; отдельный помощник ради двух мест — лишний.
- **Проверка.** 15 классов (148 тестов) зелёные.
- **Осталось.** ~30 встроенных расчётов той же формы (`caret`, `offset`) в тестах типов и
  провайдеров — следующий раунд.

## Раунд 155. `TestUtils.positionAt` и сторож для тестового кода

- **Примитив.** Из `positionOf` выделен `TestUtils.positionAt(content, offset)` — «абсолютное смещение
  → позиция»; `positionOf` = «найти фрагмент (или упасть)» + `positionAt`. Нужен там, где смещение
  тест вычисляет сам: от каретки, от последней точки, от `lastIndexOf`, от `indexOf(…, from)`.
  `TestUtilsTest` дополнен случаями «начало текста» и «конец текста».
- **Сделано.** 27 встроенных расчётов в 26 тестах систем типов, провайдеров (completion, hover,
  signature help) и контекста заменены на `positionAt`; логика выбора смещения у каждого теста своя и
  не тронута. Тем самым исправлена и ошибка «начало строки» — для completion-тестов позиция в начале
  строки вполне реальна. Два места в `ContextualTypeInferenceTest`, оставленные в раунде 154 из-за
  `lastIndexOf`, тоже переведены: смещение вычисляет тест, а `positionAt` контракта поиска не задаёт —
  то решение раунда 154 было ошибкой.
- **Сторож.** `CanonicalImplementationsTest` получил второй набор случаев — для тестовых исходников
  (`testCases()`), общий проход вынесен в `assertNoCopies(root, recipe)`. Первый случай — запись
  `split("\n").length - 1`. Это пересматривает решение раунда 149 «не распространять сторож на
  тесты»: тогда копии были безвредны, здесь они несли ошибку. Красный до правки
  `ContextualTypeInferenceTest` (единственный нарушитель), зелёный после.
- **Не сделано.** Встроенные поиски маркера в переведённых тестах по-прежнему без проверки «маркер
  найден»; переводить их на `positionOf` — отдельная, менее ценная правка.
- **Проверка.** 26 классов + `TestUtilsTest` (272 теста), `CanonicalImplementationsTest` и
  `ContextualTypeInferenceTest` (59 тестов), `spotlessCheck` зелёные.

## Раунд 156. Тесты подсветки — один `assertHighlightRange`

- **Дублирование.** `assertHighlightRange(highlights, startLine, startChar, endLine, endChar)` —
  дословно одинаковый приватный помощник в девяти тестах `documenthighlight/`.
- **Сделано.** Пакетный `DocumentHighlightAssertions.assertHighlightRange`; девять копий и ставшие
  ненужными импорты (`List`, `Range`, `DocumentHighlight`) удалены. Проверки тестов не менялись.

## Раунд 157. Заглушки платформенного контекста — один `BslContextStubs`

- **Дублирование.** `providerOf(Context...)` и `holderOf(ContextProvider)` (анонимный наследник
  `BslContextHolder` без Spring) — одинаковые копии в трёх тестах `types/registry/`. Это рецепт
  подмены хранилища: изменись конструктор `BslContextHolder` — ломались бы все три.
- **Сделано.** Пакетный `BslContextStubs` (`holderOf` принимает `@Nullable` — один тест проверяет
  незагруженный контекст); копии, сопроводительный комментарий о подмене и ставшие ненужными импорты
  удалены.
- **Не трогал.** `names(members)` (пять копий) и `qualifiedNames(member)` (три) — однострочные
  отображения, которым нечему расходиться; общий помощник ради них — лишняя абстракция.

## Раунд 158. Документ из файла — существующий `TestUtils.getDocumentContextFromFile`

- **Источник.** Поиск повторяющихся шестистрочных окон по тестовому коду.
- **Дублирование.** `TestUtils.getDocumentContext(testFile.toUri(),
  FileUtils.readFileToString(testFile.toFile(), UTF_8), context)` — 20 мест в 17 тестах диагностик;
  это ровно `TestUtils.getDocumentContextFromFile(path, serverContext)`, который уже есть (то же
  чтение, тот же URI после `Absolute.uri`).
- **Сделано.** Все 20 мест переведены; импорты `FileUtils`/`StandardCharsets` удалены там, где стали
  не нужны (15 тестов).

## Контрольная точка после раунда 155

Полный `./gradlew check` (test + jacoco + spotless + javadoc) — зелёный: 873 тестовых класса,
6097 тестов. Раунды 156–158 проверены своими классами: 29 классов, 181 тест, `spotlessCheck` зелёные.
Падение `build (21, macOS-latest)` на старом коммите ветки — нестабильный
`ParentProcessWatcherTest`, не связанный с PR (ишью #5046).

## Раунд 159. Обработка ошибок — «дерево разбора, если есть текст» только через `DocumentContext.findAst()`

Источник — обзор области «обработка ошибок»: широкие `catch (RuntimeException)` в основном коде.

- **Дублирование с дрейфом.** `FormExpressionInference` и `PropertyMethodInference` держали по
  одинаковому приватному `safeGetAst(documentContext)`: `getAst()` в `try`, перехват **любого**
  `RuntimeException`, запись в журнал на `debug`, `null`. Канон уже есть — `DocumentContext.findAst()`
  («для уточнений вывода типов отсутствие текста — не ошибка, а пустой ответ»), им пользуются
  `OpenDataObjectInference` и `ExpressionAtPosition`. Копии шире канона: глушили бы и настоящую
  ошибку разбора, а не только отсутствие текста.
- **Базовое поведение закреплено.** `MutationsWithinVariableScopeTest.sitesOfVariableInDocumentWithoutTextAreEmpty`:
  переменная документа, закрытого через `ServerContext.closeDocument`, — `kindAssignmentsOf` и
  `outParameterCallsOf` пусты. Зелёный и на старом коде (характеризация перед заменой).
- **Сделано.** Оба вызова — `owner.findAst().orElse(null)`; копии, ставшие ненужными `@Slf4j` и
  импорты удалены. `ExpressionAtPositionTest.allLookupsReturnEmptyWhenAstUnavailable` подделывал
  `getAst()`, которого код уже не вызывает (заглушка ничего не проверяла, а комментарий ссылался на
  несуществующий `safeGetAst`), — теперь подделан `findAst()`.
- **Сторож.** Случай `DocumentContext.findAst()` в `CanonicalImplementationsTest`: запись
  `try { return x.getAst(); } catch`. Красный на старом коде (ровно две копии), зелёный после.
  Разбор SDBL в `QuerySelectionFieldSource` под образец не попадает — это другой токенайзер.
- **Проверка.** `architecture.*`, `types.inferencer.*` и тесты форм/выходных параметров
  (52 класса, 426 тестов), `spotlessCheck` зелёные.

## Раунд 160. Обзор после раундов 150–159: что осталось и где сошлось

Проверено в этом заходе, с результатом «правок не требуется»:

- **Обработка ошибок.** 37 широких `catch` в основном коде: 16 пишут в журнал на `warn`/`error`,
  остальные — осознанные места с собственной реакцией (откат записи отчёта, повтор отправки MCP,
  мягкий отказ от метаданных). Два ручных перехвата `DocumentContentUnavailableException` в
  `ExpressionTypeInferencer` — не рецепт `findAst()`: текст пропадает посреди долгого расчёта, и у
  каждого места своя реакция (`ctx.failed`, откат к известным типам из индекса).
- **Конфигурация и окружение.** `System.getenv`/`getProperty` — четыре места, у каждого один
  владелец (корни библиотек OneScript, флаги запуска в `MainApplication`, путь глобального конфига).
- **Границы модулей.** Листовые пакеты (`utils`, `client`, `events`, `jsonrpc`, `recognizer`,
  `websocket`, `databind`) уже заперты `ArchitectureTest.layer_dependencies_are_respected`
  (`mayNotAccessAnyLayer`).
- **Ресурсы локализации.** `Resources` — одна реализация; статические методы с явным языком не
  дубль, а параметр: вызывающие берут язык глобальной настройки или закэшированный.
  Однострочные `tr`/`getResourceString`/`getMessage` в 14 классах — удобные обёртки над бином,
  расходиться в них нечему.
- **Временные заплаты.** `TODO` в основном коде — пять, все учтены: `--srcDir` и `MissingSpace` —
  в «Ожидают подтверждения», две MCP-заплаты несут условие удаления, `ВЖДАТЬ` в дереве выражений —
  открытый вопрос модели, не заплата.
- **Копии кода.** Поиск повторяющихся окон по 6 и по 4 значащих строки в основном коде находит
  только синтаксис (`return result; }`), объявления `@DiagnosticMetadata`/`@McpTool` (аннотации в
  Java не составить) и сигнатуры интерфейсов. Тот же поиск по тестам дал раунды 150–158.

Открытыми остаются только пункты «Ожидают подтверждения» в `backlog.md` (решения мейнтейнера) и
ишью дефектов (#5028, #5029, #5031, #5032, #5035, #5036, #5043, #5046).

## Раунд 161. Тесты вывода типов по фикстуре — одна база `AbstractInferenceFixtureTest`

- **Дублирование.** 37 классов `types/` одной формы: `@Autowired TypeService`, `doc()` — чтение
  одной фикстуры, `at(marker, offset)` — типы выражения со сдвигом курсора `+ 1` внутрь выражения.
  После раунда 152 тело `at` везде одинаковое, но соглашение «курсор на символ внутрь выражения»
  по-прежнему жило в 37 копиях — то самое, что до раунда 152 и разошлось.
- **Сделано.** `types/AbstractInferenceFixtureTest` (наследник `AbstractServerContextAwareTest`):
  путь к фикстуре — параметром конструктора (у шести классов имя фикстуры не совпадает с именем
  класса, два — `.os`), `doc()`, `at()` и `typeService` — в базе. В классах удалены поле, оба
  помощника и ставшие ненужными импорты; аннотация очистки контекста осталась на каждом классе
  (она не `@Inherited`). Проверка удаления: без базы эти девять строк вернулись бы в 37 классов.
- **Проверка.** Весь пакет `types.*` (306 классов, 2495 тестов), `spotlessCheck` зелёные.

## Раунд 162. API и контракты данных — снимок контракта инструментов MCP

Источник — перепроверка областей «API и контракты данных», «доступ к данным и кеши», «права
доступа» по текущему коду (не по прошлым записям).

- **Пробел.** Возможности LSP закреплены снимком (раунд 133), а контракт MCP — нет. Имена
  инструментов проверялись тремя тестами транспортов (`McpStreamableServerTest`,
  `McpHttpServerTest`, `McpSseServerTest`), каждый со своей дословной копией списка из 15 имён,
  а схемы параметров — ничем: переименование параметра ломало бы вызовы агентов молча.
- **Сделано.** `mcp/McpToolsContract` — контракт для сравнения: имя, схема входа и аннотации,
  по имени. Описания (и инструмента, и параметров) в контракт не входят — это текст для агента,
  его правка вызовов не ломает. Снимок — `src/test/resources/mcp/tools.json`;
  `McpStreamableServerTest.toolsContractMatchesSnapshot` сверяет с ним опубликованный
  `tools/list`. Три теста транспортов берут ожидаемые имена из снимка — копий списка нет.
- **Проверка зубов.** Переименование параметра `analyze_file` в снимке → тест красный; возврат →
  зелёный. Весь пакет `mcp.*` (19 классов, 192 теста), `spotlessCheck` зелёные.
- **Перепроверено, правок не требуется.**
  - **Кеши.** EhCache — только в `infrastructure` (ArchUnit); Caffeine — у владельцев данных
    (`types/compilation`, `cfg`, `ServerContext`); `@Cacheable` — `TestSourcesProvider`,
    `CheckedWordsHolder`, как записано в `map.md`.
  - **Доступ к данным.** Текст документа с диска читает одно место — `DocumentContext`.
  - **Права доступа.** Аутентификации у сетевых режимов нет — по-прежнему решение мейнтейнера
    (бэклог, «Высокий приоритет»).
  - **UI и дизайн-система.** Своего UI у сервера нет. Представление для клиента — markdown
    hover, подписи inlay hints и code lens — собирается в своих пакетах из ресурсов локализации
    (`Resources`), строки ключевых слов — из `Keywords` (раунд 126).

## Раунд 163. Критерии «авторитетная реализация» и «отвязка домена» — проверка по коду

- **Авторитетная реализация.** В `map.md` добавлена таблица «Ключевые понятия и их единственная
  реализация»: 19 понятий, у каждого — класс-владелец и сторож (правило `ArchitectureTest`, случай
  `CanonicalImplementationsTest` или снимок контракта). Каждое имя сверено с исходниками. Без
  сторожа остаются метаданные диагностик, публикация событий, локализованные строки и встроенные
  JSON-ресурсы — у них по одному владельцу, а копий сейчас нет (поиск повторяющихся окон,
  раунд 160).
- **Отвязка домена.** Импорты доменных пакетов (`context`, `types`, `references`, `diagnostics`,
  `cfg`): из Spring — только аннотации внедрения, `@EventListener` и события; EhCache, HTTP-клиент,
  Sentry, MCP, servlet — ни одного; из LSP4J — `jsonrpc.messages.Either` (модель протокола).
  Jackson в `types/registry` — четыре загрузчика встроенных JSON (открытие ресурса уже общее —
  `BuiltinResources.open`; разбор и запасное значение у каждого свои) и одна диагностика.
- **Итог по критериям приёмки** — каждый привязан к машинной проверке: ацикличность
  (`acyclic_domains_stay_free_of_cycles`), границы (`layer_dependencies_are_respected`,
  `SourceImportsTest`), ответственность пакетов (`PackageDocumentationTest`), новые фичи в границах
  (`ensureAllClassesAreContainedInArchitecture`), единственность реализаций (таблица выше),
  внешние контракты (снимки LSP и MCP, тесты схемы конфигурации). Открытыми остаются решения
  мейнтейнера («Ожидают подтверждения» в `backlog.md`) и ишью дефектов.

## Раунд 164. Сторож публикации событий

- **Пробел.** Правило «события публикует аспект по вызову метода-мутатора, а не бизнес-логика
  вручную» записано в `context/CLAUDE.md` и соблюдается (все 18 вызовов `publishEvent` в
  основном коде — в `EventPublisherAspect`), но машинно не проверялось.
- **Сделано.** `ArchitectureTest.events_are_published_only_by_aspects`: вне `aop` нет вызовов
  `publishEvent` у `ApplicationEventPublisher` (и его наследника `ApplicationContext`).
- **Проверка зубов.** Временный класс в `lsp` с вызовом `publisher.publishEvent(...)` → правило
  красное с указанием строки; класс удалён → `architecture.*`, `spotlessCheck` зелёные.
- **В таблице понятий `map.md`** у событий теперь есть сторож. Без сторожа остаются метаданные
  диагностик, локализованные строки и встроенные JSON-ресурсы.

## Раунд 165. Сторож встроенных ресурсов classpath

- **Пробел.** Встроенные JSON-ресурсы системы типов открывает `BuiltinResources.open` — там
  выбран загрузчик классов, — но второе `new ClassPathResource(...)` ничто не запрещало. Прочие
  чтения classpath в основном коде — другие ресурсы со своим владельцем (манифест —
  `AutoServerInfo`, описания диагностик — `DiagnosticInfo`, бандлы локализации — `UTF8Control`).
- **Сделано.** Случай `types.registry.BuiltinResources.open` в `CanonicalImplementationsTest`:
  запись `new ClassPathResource(`, владелец — `BuiltinResources`. С пустым списком владельцев
  случай красный ровно на `BuiltinResources` (образец бьёт в цель), с владельцем — зелёный.
- **Без сторожа** в таблице понятий остаются метаданные диагностик и локализованные строки: у
  первых владелец — сам механизм (`DiagnosticInfo` строится по классу диагностики), у вторых один
  класс `Resources`, второго способа достать строку ресурса нет.

## Раунд 166. Сторожа для оставшихся понятий: локализованные строки и метаданные диагностик

- **Локализованные строки.** `ResourceBundle.getBundle(` в основном коде — только в `Resources`
  (UTF-8 через `UTF8Control` и интернирование строк). Случай в `CanonicalImplementationsTest`,
  владелец — `Resources`.
- **Метаданные диагностик.** Аннотацию `@DiagnosticMetadata` читает только `DiagnosticInfo`;
  остальные спрашивают его. Случай с образцом `getAnnotation(DiagnosticMetadata.class)`, владелец —
  `DiagnosticInfo`.
- **Проверка зубов.** С пустыми списками владельцев оба случая красные ровно на своих владельцах;
  с владельцами — зелёные. `architecture.*`, `spotlessCheck` зелёные.
- **Итог.** У всех 19 понятий таблицы `map.md` теперь есть машинный сторож.

## Контрольная точка после раунда 166

Полный `./gradlew check` (test + jacoco + spotless + javadoc) на `6763217f` — зелёный:
873 тестовых класса, 6104 теста. SonarCloud по PR: quality gate пройден (покрытие нового кода
94,4 %, дублирование 0,0 %). Наборы проверок CI на коммитах раундов 155–165 завершились без
упавших.

## Раунд 167. Права доступа — граница рабочей папки для инструментов MCP

Источник — полный обзор области «права доступа» (раунд 162 был короткой перепроверкой).
Аутентификации у сетевых режимов нет — это решение мейнтейнера (бэклог). Внутри же сервера
единственная граница доступа — «агент читает только файлы зарегистрированных рабочих папок».

- **Кто её держит.** Все инструменты MCP с параметром-файлом идут через `McpDocumentReader`,
  инструменты уровня папки — через `McpWorkspaceResolver`; сырой путь берёт только
  `RegisterWorkspaceFolderTool` — его назначение и есть допуск новой папки. `McpDocumentReader`
  спрашивает `ServerContextProvider.getServerContext(uri)`, у которого фолбэка на контекст по
  умолчанию нет (фолбэк — в отдельном `resolveContextForDocument` для LSP), а URI контекста по
  умолчанию — своей схемы (`bsl-language-server:`), префиксом `file:` он не бывает. Файл вне всех
  папок проверяет `McpToolsTest.fileOutsideWorkspaceErrorPointsAtRegisterTool`.
- **Не было проверено.** Граница по префиксу URI: соседняя папка с тем же началом имени
  (`ws` и `ws-other`). Префикс безопасен, только если URI папки хранится с завершающим слэшем.
- **Сделано.** Два теста `ServerContextProviderTest`: папка, добавленная по URI каталога, и
  папка, присланная клиентом без завершающего слэша. В обоих файл `ws-other/Module.bsl` рабочей
  папке `ws` не принадлежит — оба зелёные на текущем коде (граница держится нормализацией
  `addWorkspace`), теперь закреплена.
- **Проверка.** `ServerContextProvider*`, `McpToolsTest`, `McpWorkspace*`, `spotlessCheck` —
  зелёные; `ServerContextProviderTest` дважды с `--rerun`.

## Поправка к контрольным точкам: `check` не запускает `javadoc`

Записи контрольных точек (раунды 133–166) называют полный прогон «`./gradlew check` (test + jacoco
+ spotless + javadoc)». Это неточно: `tasks.check` зависит от `jacocoTestReport`, а `javadoc` в него
не входит — его гоняет отдельный workflow `javadoc.yml` (расхождение корневого `CLAUDE.md`, бэклог,
найдено в раунде 43). В журналах прогонов задачи `:javadoc` нет. Javadoc проверялся отдельно в
раундах, где это записано явно; на голове `f3e4fc9f` `./gradlew javadoc` — зелёный (предупреждения
только о ссылках на внешнюю документацию модулей). Прежние записи не переписаны — журнал не
сокращается; читать их следует как «test + jacoco + spotless».

## Раунд 168. Доступ к данным — полная опись файлового ввода-вывода

Источник — полный обзор области «доступ к данным» (в раундах 162–163 — короткие перепроверки).
Опись всех чтений и записей файлов в основном коде, у каждого вида — один владелец:

| Что | Владелец |
|---|---|
| Текст документа с диска | `DocumentContext` (`Files.readAllBytes`) |
| Файл конфигурации | `ConfigurationFiles` (ArchUnit) |
| Поиск модулей в дереве каталогов (с исключениями) | `BSLFiles.listBslFiles` — пять вызывающих (`analyze`, `format`, `ServerContext`, `BSLWorkspaceService`, MCP); фильтры путей — `PathExclusionUtils` |
| Каталоги и `lib.config` библиотек OneScript | `DirContents`, `LibConfigParser`, корни — `OScriptLibraryRootResolver` |
| Запись отчётов `analyze` | `ReportFile` |
| Запись отформатированного файла | `FormatCommand` |
| Журнал LSP в файл | `FileAwarePrintWriter` |
| Встроенные ресурсы classpath | `BuiltinResources` (сторож — раунд 165) |
| Персистентный кеш | `infrastructure` (EhCache, ArchUnit) |

Второго способа ни для одного вида нет. Единственная находка — устаревший javadoc
`PathExclusionUtils.ExclusionFilters` («фильтры для `FileUtils.listFiles`»: обход давно идёт через
`Files.walkFileTree`) — исправлен на описание контракта. `spotlessCheck`, `javadoc` зелёные.

## Раунд 169. Представление (UI) — один блок кода 1С для markdown подсказок

Источник — полный обзор области «UI и дизайн-система» (раунд 162 — короткая перепроверка). Своего
UI у сервера нет; «дизайн-система» — это markdown, который он отдаёт клиенту в hover.

- **Дублирование.** Огороженный блок кода с языком `bsl` писался руками в 12 местах шести классов
  `hover/` (`DescriptionFormatter` — пять, `PlatformMemberHoverBuilder` — два,
  `ConstructorHoverBuilder`, `KeywordSymbolMarkupContentBuilder`, `OScriptClassConstructorRenderer`,
  `PlatformMetadataRenderer`): шаблонами форматирования, сцеплением строк, дописыванием в
  `StringBuilder`, построчно через `StringJoiner`. Стандарт представления — одна запись.
- **Сделано.** `hover/BslCodeBlock.of(code)`; во всех двенадцати местах сначала собирается текст
  кода, затем он оборачивается. Вывод байт в байт прежний — его держат тесты hover, completion и
  signature help, сравнивающие markdown.
- **Сторож.** Случай `hover.BslCodeBlock.of` в `CanonicalImplementationsTest`: строковый литерал с
  оградой ```` ```bsl ````, владелец — `BslCodeBlock`. Первый образец (кавычка сразу перед оградой)
  пропускал `"\n\n```bsl\n"` в `PlatformMetadataRenderer` — обнаружено опросом исходников, образец
  расширен до «литерал, содержащий ограду», место переведено. С пустым списком владельцев случай
  красный ровно на `BslCodeBlock`. Строка в таблице понятий `map.md` добавлена.
- **Проверка.** `architecture.*`, `hover.*`, `*Hover*`, `*SignatureHelp*`, `*Completion*` (58 классов,
  644 теста), `spotlessCheck` зелёные.

## Раунд 170. Представление — заголовки разделов и пометка «устарел»: правок не требуется

- **Заголовки разделов** (`**Параметры:**` и т. п.) в `hover/` — три формы с разным продолжением:
  блок после пустой строки, текст в той же строке, имя в обратных кавычках. Общая у них только
  обёртка `**…:**` — короче вызова любого помощника; помощник лишь спрятал бы различие форм.
- **Пометка «устарел»** собирается в `DescriptionFormatter` и `PlatformMemberHoverBuilder` из
  разных ключей ресурсов, и это не дубль: по-русски «Устарела.» согласуется с процедурой и
  функцией исходника, «Устарело.» — с членом платформенного типа (свойство). Свести их в одну
  строку — склеить разный смысл ради единообразия.

## Раунд 171. Конфигурация — одно написание свойств пути к файлам конфигурации

Источник — новый вид поиска: длинные строковые литералы, повторяющиеся в трёх и более файлах
основного кода (после раунда 169 стало видно, что прежние поиски пропускают дубли этого вида).

- **Дублирование.** Выражения-подстановки Spring `${app.configuration.path:…}` и
  `${app.globalConfiguration.path:${user.home}/…}` — имя свойства и его умолчание — были написаны
  в трёх классах (`GlobalLanguageServerConfiguration`, `LanguageServerConfiguration`,
  `LanguageServerConfigurationFactory`), по шесть аннотаций `@Value`. Правка имени свойства или
  умолчания требовала трёх согласованных правок.
- **Сделано.** Константы `ConfigurationFiles.CONFIGURATION_PATH_PLACEHOLDER` и
  `GLOBAL_CONFIGURATION_PATH_PLACEHOLDER` (рядом с `DEFAULT_FILE_NAME` — у владельца поиска файла
  конфигурации); все шесть `@Value` ссылаются на них. Выражения прежние до символа — поведение не
  меняется (умолчания из `application.properties` по-прежнему первичны).
- **Сторож.** Случай в `CanonicalImplementationsTest`: `${app.configuration.path` /
  `${app.globalConfiguration.path` в исходниках, владелец — `ConfigurationFiles`. ArchUnit его не
  увидел бы: javac встраивает строковые константы в аннотации. С пустым списком владельцев случай
  красный ровно на `ConfigurationFiles`.
- **Прочее из того же поиска — не дубли.** Ссылки на библиотеки OneScript (`extends`,
  `annotations`) — в javadoc; `"bsl-language-server"` — три разных понятия (имя приложения CLI,
  имя инструмента в отчёте JUnit, источник диагностик); `"--configuration"` — опции команд CLI
  (вынос в миксин — отложен, раунд 138).
- **Проверка.** `configuration.*`, `architecture.*`, `ServerContextProviderTest`,
  `BSLLanguageServerTest` (23 класса, 163 теста), `spotlessCheck` зелёные.

## Раунд 172. Табличные коллекции — одна карта «коллекция → строка с колонками»

Источник — тот же поиск повторяющихся литералов (имена платформенных типов).

- **Дублирование.** Карта `COLLECTION_ROWS` («у таблицы и дерева значений колонки лежат полями
  строки: коллекция → её строка») была объявлена дважды — в `types/inferencer/TableCollectionInference`
  и `types/registry/FormDataTypesRegistrar`, — а имя строки таблицы значений
  (`СтрокаТаблицыЗначений`) ещё и константой в `CollectionReturnsSpecializer` и
  `TableCollectionInference`. Добавь платформа третью такую коллекцию — правок было бы три.
- **Сделано.** `types/registry/TableCollections` (`VALUE_TABLE`, `VALUE_TABLE_ROW`, `rowTypeOf`) —
  в реестре, от которого вывод типов уже зависит, а не наоборот. Обе карты и обе константы
  удалены, три класса переведены. Тест `TableCollectionsTest`.
- **Прочие имена типов из того же поиска — не дубли.** Остальные совпадения — разные смыслы:
  ключи регистрации форм, члены `TableDataKind`, список режимонезависимых типов, проверки
  `ФиксированнаяСтруктура` в двух диагностиках (обе — сравнение текста идентификатора кода, не
  тип реестра).
- **Проверка.** Весь пакет `types.*` (307 классов, 2497 тестов), `architecture.*`,
  `spotlessCheck` зелёные.

## Раунд 173. Диагностики — двуязычная проверка имени «Структура»/«ФиксированнаяСтруктура» в одном месте

- **Поправка к раунду 172.** Там проверки `ФиксированнаяСтруктура` в диагностиках названы «не
  дублем» — это неверно. `DiagnosticHelper.isStructureType`/`isFixedStructureType` уже держали
  правило «имя типа на любом языке, без учёта регистра» для узла дерева разбора, а
  `AbstractMagicValueDiagnostic.determineVariableType` повторял его для строки.
- **Сделано.** У `DiagnosticHelper` — перегрузки `isStructureType(String)` и
  `isFixedStructureType(String)`; версии для узла делегируют им; `AbstractMagicValueDiagnostic`
  переведён. Проверка `Соответствие`/`Map` осталась на месте — второго её написания нет.
  `DiagnosticHelperTest` — оба языка, регистр, отрицательный случай.
- **Проверка.** `DiagnosticHelperTest` и тесты всех шести пользователей помощника
  (`MagicNumber`, `MagicDate`, `NestedConstructorsInStructureDeclaration`,
  `NumberOfValuesInStructureConstructor`, `ExtractStructureConstructorSupplier`) зелёные.

## Раунд 174. Javadoc, оторванный от объявления

- **Скан.** Девять javadoc-комментариев не стоят вплотную к объявлению: за ними идёт ещё один
  javadoc либо пустая строка. Так остаётся описание, когда метод переносят, а комментарий
  забывают: следующий javadoc его перекрывает, `-Xdoclint` его не проверяет — в одном из них
  `{@link}` вёл на давно удалённый метод.
  - Перенесены к своим методам: `CollectionReturnsSpecializer.specialize`/`register` (описания
    съехали в раунде, где появился `registerCollection`), `Positions.createEnd(TerminalNode)`,
    `CompletionProvider.applyCallableInsertText`, `SymbolTypeIndex.resolveSimple(String)`.
  - Удалены три осиротевших описания в `FormTypesProvider`: члены уехали в
    `FormParametersRegistrar`/`FormItemTypesRegistrar` вместе со своими копиями описаний.
  - У `CommandSupplier` и `DiagnosticMetadataMapDeserializerTest` убрана пустая строка между
    javadoc и объявлением.
- **Защита.** `architecture/DocCommentPlacementTest` проходит по `src/main`, `src/test`, `src/jmh`
  и падает на javadoc, за которым идёт пустая строка или другой javadoc. Красный до правки —
  ровно на эти девять мест, ложных срабатываний нет (`package-info` с лицензией не задеты).
- **Проверка.** Защита, `CompletionProviderTest` (117), `spotlessCheck`, `javadoc` — зелёные.

## Раунд 175. Настройка поставщика ожидаемого типа — `SupplierParameters.setting(…, type)`

- **Скан.** Поиск совпадающих тел методов: `readFlag` в `VariableTypeInlayHintFlags` и
  `MethodCallInlayHintFlags` — одно и то же «прочитать настройку, отбросить значение не того
  типа»; `AbstractMethodComplexityCodeLensSupplier.getComplexityThreshold` делает то же для числа.
  Прочие совпадения тел — разная семантика или фасад над внутренним классом: `enter` в
  `PreprocessorReachability`/`PreprocessorContexts` (разные состояния ветки), `visitFile` двух
  диагностик директив, `range` у символов. Оставлены.
- **Сделано.** `SupplierParameters.setting(parameters, supplierId, name, type)` — значение
  ожидаемого типа, иначе пусто. Три читателя переведены, фильтр типа у них удалён.
- **Защита.** `CanonicalImplementationsTest`: `SupplierParameters.setting(…)` с последующим
  `.filter(` запрещён везде. Зубы: на `HEAD` до миграции шаблон находит все три места, после — ни одного.
- **Проверка.** Красный `SupplierParametersTest` на заглушке (поведение, не компиляция) → зелёный;
  `CanonicalImplementationsTest` (36), 24 класса `*InlayHint*`/`*CodeLens*` (108), `spotlessCheck`,
  `javadoc` — зелёные.
- **Контрольная точка.** Полный `./gradlew check` на `d86f87c4` — зелёный: 876 классов, 6113 тестов,
  0 падений (javadoc в него не входит, прогнан отдельно).

## Раунд 176. «Модуль обычной формы» в диагностиках директив — через `usesFormDirectives`

- **Поправка к раунду 175.** Там совпадающие `visitFile` двух диагностик директив отнесены к
  «разной семантике» без чтения кода. Это неверно: `CompilationDirectiveLostDiagnostic` и
  `CompilationDirectiveNotAllowedDiagnostic` дословно повторяли предикат «модуль известной
  неуправляемой формы», а канонический есть — `CompilationContextResolver.usesFormDirectives`:
  для модуля формы его отрицание и есть этот предикат (без сведений о форме — управляемая).
- **Сделано.** Обе диагностики спрашивают резолвер; проверка `FormModule` оставлена явно — для
  прочих видов модулей `usesFormDirectives` даёт `false`, и без неё поменялось бы поведение.
  `CompilationDirectiveLostDiagnostic` получает резолвер конструктором, как соседняя.
- **Не тронуто — другая семантика.** `UnusedLocalMethodDiagnostic.isManagedForm` без сведений о форме
  считает её **не** управляемой, `ServerSideExportFormMethodDiagnostic` без объекта метаданных не
  проверяет ничего: обе сознательно молчат там, где управляемость не доказана.
- **Защита.** `CanonicalImplementationsTest`: `getFormType() != FormType.MANAGED` запрещён везде.
  Зубы: на `HEAD` шаблон находит оба файла, после — ни одного.
- **Проверка.** Базовая линия уже закреплена тестами (`testOriginalFormModule`,
  `testOrdinaryFormModule` и управляемые случаи); `*CompilationDirective*` (4 класса, 31 тест),
  `CanonicalImplementationsTest` (37), `ArchitectureTest` (25), `SourceImportsTest`, `spotlessCheck` — зелёные.

## Раунд 177. Дефект разошедшейся копии: `НачатьТранзакцию` в конце последнего метода

- **Скан.** Совпадающий `visitFileCodeBlock` у `BeginTransactionBeforeTryCatchDiagnostic` и
  `CommitTransactionOutsideTryCatchDiagnostic` привёл к сравнению классов целиком: это две копии
  одного автомата «оператор-вызов → что идёт за ним». Копия фиксации закрывает метод
  (`visitSubCodeBlock` сообщает о висящем вызове в конце тела), копия начала — нет. Висящий
  `НачатьТранзакцию` ловился только следующим оператором либо последним оператором тела модуля,
  поэтому в конце последнего метода модуля без кода после него ошибка терялась.
- **Сделано.** Сначала тест: `beginTransactionAtEndOfLastMethodIsReported` — красный по поведению
  (0 замечаний вместо 1). Затем в диагностику начала добавлен тот же шаг закрытия метода, что у
  фиксации. Раньше висящий вызов в конце метода сообщался первым оператором следующего метода —
  на том же узле, так что для прочих модулей результат не меняется.
- **Не сделано.** Общий базовый класс для двух автоматов не заводится: обработка `Попытка`/
  `Исключение` у них разная, а общего остаётся три строки.
- **Проверка.** `BeginTransactionBeforeTryCatchDiagnosticTest` (2, прежние 7 замечаний на месте),
  `CommitTransactionOutsideTryCatchDiagnosticTest` (3), `spotlessCheck` — зелёные.

## Раунд 178. Линзы тестов: правило «только `.os`» — в одном месте

- **Скан.** Совпадающие тела конструкторов `RunAllTestsCodeLensSupplier` и
  `AbstractTestMethodCodeLensSupplier` — это просто передача зависимостей в общую базу, не дубль
  логики. Но рядом нашлась вторая копия правила применимости: `AbstractRunTestsCodeLensSupplier.isApplicable`
  уже пускает только `.os`-файлы из каталогов тестов, а `AbstractTestMethodCodeLensSupplier.getCodeLenses`
  ещё раз отбрасывал `.bsl`. `CodeLensProvider` вызывает `getCodeLenses` только после
  `isApplicable`, так что вторая проверка мёртвая, а у линзы «запустить все тесты» её и не было.
- **Сделано.** Базовая линия закреплена тестом `bslModuleInsideTestSourcesIsNotApplicable`
  (`.bsl` в каталоге тестов у клиента VS Code — не применимо; упал бы без проверки вида файла в
  `isApplicable`), затем проверка `FileType.BSL` удалена из `getCodeLenses`. Проверка
  `isAvailable` (у линзы отладки — есть ли аргументы отладки) осталась: это другое правило.
- **Не сделано.** Совпадающие `currentConfiguration()` в `ConfigurationGenericExpander` и
  `QueryTableResolver` — две приватные строки одного пакета; общий помощник был бы мелким модулем
  без выигрыша. Защиты-шаблона нет: проверка вида файла законна во многих пакетах.
- **Проверка.** 9 классов `*CodeLens*` (48 тестов), `spotlessCheck` — зелёные.

## Раунд 179. Тесты: `SemanticTokensProviderTest` — на общем `SemanticTokensTestHelper`

- **Скан.** Поиск совпадающих тел в тестовых исходниках. Самый крупный дубль:
  `SemanticTokensProviderTest` держал приватные копии `ExpectedToken`, `DecodedToken`, `decode`,
  `assertTokensMatch`, `assertContainsTokens`, `computeModifiersMask` — всё это уже есть в
  `util/SemanticTokensTestHelper`, которым пользуются десять тестов поставщиков токенов. Копии
  совпадали по смыслу (`contains(new DecodedToken(…))` и `filter(…).isPresent()` сравнивают те же
  пять полей).
- **Сделано.** Тест получает помощник через `@Import`, приватные копии удалены (−165 строк),
  чтение полей записи заменено на аксессоры.
- **Защита.** `CanonicalImplementationsTest.testCases`: `record DecodedToken(` в тестах — только в
  `SemanticTokensTestHelper`. Зубы: на `HEAD` таких записей две, теперь одна — у владельца.
- **Остальное из скана** — по большей части одинаковые шаги внутри одного тестового класса
  (подготовка фикстуры в двух тестах подряд) либо пары тестов-близнецов на соседние поставщики
  (`Toggle*ComplexityInlayHints`, `SDBL*DocumentHighlight`): у них разный предмет проверки, общий
  помощник сделал бы тесты менее читаемыми. Оставлены.
- **Проверка.** `SemanticTokensProviderTest` (61), `CanonicalImplementationsTest` (38),
  `spotlessCheck` — зелёные.

## Раунд 180. Тесты: фикстура общего модуля — `AbstractCommonModuleDiagnosticTest`

- **Скан.** Девять тестов диагностик общего модуля (`CommonModuleName*`, `CommonModuleInvalidType`)
  держали по дословной копии одной фикстуры: поля `module`/`documentContext`, две константы путей и
  метод `getDocumentContextFromFile()` (поднять контекст выгрузки, взять шпионов документа
  `ПервыйОбщийМодуль` и его объекта метаданных). Десятая копия — в
  `ExecuteExternalCodeInCommonModuleDiagnosticTest` — строит модуль из текста фикстуры самой
  диагностики, это другая фикстура; не тронута.
- **Сделано.** `AbstractCommonModuleDiagnosticTest<T>` (рядом с `AbstractDiagnosticTest`) держит
  фикстуру один раз; метод назван по делу — `initCommonModule()`: он ничего не возвращает, а
  заполняет поля. Девять тестов переведены, копии и ставшие лишними импорты удалены.
- **Без защиты-шаблона.** Путь фикстуры используют ещё два десятка тестов по другим поводам, а
  шаблон по рецепту поймал бы законные одиночные случаи; запрет понадобился бы со списком
  исключений, то есть ничего бы не держал.
- **Проверка.** Число тестов в каждом классе до и после совпадает; все 14 классов
  `*CommonModule*DiagnosticTest` (57 тестов), `DocCommentPlacementTest`, `spotlessCheck` — зелёные.

## Раунд 181. Имена поставщиков — правило `ArchitectureTest`

- **Скан.** Область «именование и границы модулей»: у провайдеров, репортеров, CLI-команд, событий
  и диагностик суффикс имени уже закреплён, у поставщиков возможностей — нет. Все 69 реализаций
  проектных интерфейсов `*Supplier` сейчас называются правильно, но для трёх семейств имя — это
  контракт: `SupplierIds.of` берёт идентификатор поставщика (ключ в `parameters` конфигурации и
  поле `id` в данных линзы/подсказки/команды) из имени класса без суффикса роли, а без суффикса
  отдаёт полное имя класса — ключ настройки молча меняется.
- **Защита.** `ArchitectureTest`:
  - `feature_suppliers_should_be_named_with_supplier_suffix` — реализация проектного интерфейса
    `*Supplier` (кроме функциональных вроде `ThrowingSupplier`) называется с суффиксом `Supplier`;
  - `code_lens_`/`inlay_hint_`/`command_suppliers_should_end_with_their_role_suffix` — суффикс роли
    берётся из той же константы интерфейса, по которой его отрезает `getId()`.
  Зубы: с подменённым суффиксом общее правило нарушено 69 раз, правило линз — 10; неподменённые
  правила при этом зелёные.
- **Проверка.** `ArchitectureTest` (29), `DocCommentPlacementTest`, `spotlessCheck` — зелёные.
- **Контрольная точка.** Полный `./gradlew check javadoc` на `2fa13e3c` (раунд 180) — зелёный:
  876 классов, 6119 тестов, 0 падений.

## Раунд 182. Тесты: мок резолвера обработчиков — `EventHandlerResolverStubs.eventHandlersAreMethodsWithContract`

- **Скан.** Четыре теста (`ReferenceIndexEventHandlerSymbol`, `MethodSymbol…`/`VariableSymbolMarkupContentBuilderEventHandler`,
  `EventHandlerInvalidSignatureDiagnostic`) повторяли один рецепт мок-бина `EventHandlerResolver`:
  контракта по умолчанию нет, а `isEventHandler` отвечает через `lookupContract`, как реальный бин.
  Общий помощник `util/EventHandlerResolverStubs` уже был, но держал только первую часть рецепта.
  Два теста (`EventHandlerParameterTypeInference`, `EventContractsIndex`) задают другое — только
  отсутствие контракта, без делегирования `isEventHandler`; `EventHandlerOutsideEventRegion` —
  `isEventHandler = false`. Их не трогали.
- **Сделано.** `EventHandlerResolverStubs.eventHandlersAreMethodsWithContract(resolver)`; четыре теста
  переведены, копии рецепта (с тремя пересказами одного комментария) удалены.
- **Защита.** `CanonicalImplementationsTest.testCases`: `.isEventHandler(…)).thenAnswer(` — только в
  помощнике. Зубы: в версиях этих четырёх файлов до правки шаблон находит все четыре.
- **Проверка.** Все `*EventHandler*`-тесты (7 классов), `CanonicalImplementationsTest` (39), `spotlessCheck` — зелёные.

## Раунд 183. Тесты: каретка на последнем сегменте правой части — `TestUtils.positionOfLastSegmentOfRhs`

- **Скан.** Семь тестов вывода типов ставят каретку в правую часть присваивания `<var> = …;`. Три
  делают иное (начало правой части, её конец, имя метода) — их не трогали. Четыре ставят её на
  последний сегмент цепочки, но тремя разными способами — разошедшиеся копии:
  `FormModuleInferenceTest` и `TableCollectionInferenceTest` пропускали точки внутри строковых
  литералов; `MetadataChainInferenceTest` литералы не пропускал, но держал точку в пределах правой
  части; `ManagerCallInferenceTest` брал последнюю точку перед `;` во всём тексте — и внутри литерала,
  и до правой части, если в ней точек нет.
- **Сделано.** Сначала тест: `TestUtilsTest` — точка внутри литерала, правая часть без точек,
  отсутствующее присваивание; красный на заглушке по поведению. Затем
  `TestUtils.positionOfLastSegmentOfRhs(content, var)` — самый строгий вариант (в пределах правой
  части, без точек литералов); четыре теста переведены, две копии `lastDotOutsideLiteral` удалены.
  Фикстуры `ManagerCall`/`MetadataChain` в слабые места их прежних копий не попадали — тесты зелёные
  без правок.
- **Защита.** `CanonicalImplementationsTest.testCases`: обход строкового литерала (`inLiteral = !…`)
  в тестах — только в `TestUtils`; шаблон записан так, чтобы не находить сам себя. Зубы: на `HEAD`
  таких копий две.
- **Найдено попутно.** Перевод смещения в `Position` по-прежнему скопирован примерно в 15 тестах
  (вариант через `chars().filter(… == '\n').count()`); защита раунда 172 ловит только вариант со
  `split`. Это следующий раунд.
- **Проверка.** `TestUtilsTest` (9), `FormModuleInference` (25), `TableCollectionInference` (10),
  `ManagerCallInference` (4), `MetadataChainInference` (1), `CanonicalImplementationsTest` (40),
  `spotlessCheck` — зелёные.

## Раунд 184. Тесты: перевод смещения в позицию — только `TestUtils.positionAt`/`positionOf`

- **Скан** (найдено в раунде 183). Перевод «смещение в тексте → `Position`» был скопирован в 16 тестах
  (около 40 мест): подсчёт `'\n'` через `chars().filter(…).count()` либо `split("\n", -1)`, начало
  строки — поиском перевода строки назад. Защита раунда 172 ловила только `split("\n").length - 1`
  без `-1`, поэтому копии накопились мимо неё.
- **Сделано** (механическая миграция поручена субагенту, его дифф проверен вручную). Все места
  переведены на `TestUtils.positionAt(content, offset)` либо `positionOf(content, marker, 0)`;
  частные помощники (`position`, `positionAtOffset`, `at`) удалены, −132/+44 строки. Две копии
  без `- 1` (`ForeignContextDocumentLifetimeTest`, `ReporterScenariosSeeRefTest.hoverContent`)
  отличаются от канона, только если смещение указывает на сам перевод строки; по их фикстурам этого
  не бывает — переведены. В `HoverProviderTypeAwareTest` прибавка к колонке перенесена в смещение:
  совпадает, пока между смещением и целью нет перевода строки (там один-два символа маркера).
- **Защита.** Случай раунда 172 расширен: в тестах вне `TestUtils` запрещены и `split("\n"[, -1])
  .length - 1`, и поиск начала строки `lastIndexOf('\n'…`. Зубы: на `HEAD` шаблон находит 16 файлов.
  Комментарий у шаблона переписан, чтобы не находить сам себя.
- **Проверка.** 16 тестовых классов (236 тестов; 4 HBK-теста `FormTableCurrentDataHbkTest` пропущены
  без `BSL_LANGUAGE_SERVER_RUN_HBK_TESTS`, их код только компилируется), `CanonicalImplementationsTest`
  (40), `spotlessCheck` — зелёные.

**Контрольная точка.** Полный `./gradlew check javadoc` на `5810ee40` (раунд 184) — зелёный:
876 классов, 6128 тестов, 0 падений.

## Раунд 185. Имя объекта метаданных по ссылке — `MdoPropertyAccessors.name`

- **Скан** (совпадающие тела в main при пороге 70 символов). «Последний сегмент mdoRef»
  (`Документ.Документ1` → `Документ1`) был написан трижды: `FormPlatformTypes.shortName` (его же
  звал `FormParametersRegistrar`), приватная копия в `RecorderIndex` и строкой в
  `RegisterTypesRegistrar.putChartName`. Все пять вызовов берут его у `MdoReference`, а своего
  аксессора имени у `MdoReference` нет. `FormDataTypesRegistrar.shortName` режет путь к данным
  формы — другое понятие, оставлен.
- **Варианты.** Оставить общим `FormPlatformTypes.shortName` — привязало бы регистры и индекс
  регистраторов к словарю форм. Новый класс-помощник — мелкий модуль. Выбрано: метод рядом с
  прочими свойствами объекта метаданных, в `MdoPropertyAccessors`, принимает `MdoReference`.
- **Сделано.** Сначала тест `MdoPropertyAccessorsTest` (красный на заглушке по поведению), затем
  `MdoPropertyAccessors.name(MdoReference)`; пять вызовов переведены, обе копии удалены.
- **Защита.** `CanonicalImplementationsTest`: `mdoRef….lastIndexOf('.')` в main — только у
  владельца. Зубы: на `HEAD` шаблон находит все три файла с копиями.
- **Проверка.** `MdoPropertyAccessorsTest` (2), `CanonicalImplementationsTest` (41), формы и регистры
  (`FormTypesProvider` 41, `OrdinaryFormParameters` 15, `RegisterRecorderTypes` 12,
  `RegisterTypesRegistrarHelpers` 8, `RegisterCommonLibraryExpansion` 9 и др.), `spotlessCheck` —
  зелёные. HBK-тесты пропущены без синтакс-помощника; путь имени плана (`putChartName`) проходит
  только HBK-тест — там подставлено то же выражение.

## Раунд 186. Поиск контекста-владельца события — один цикл (закрыт пункт бэклога раунда 181)

- **Базовая линия.** Сначала тест `aop/EventPublisherAspectRoutingTest` без Spring: аспект с двумя
  зарегистрированными мок-контекстами. Событие с `ServerContext`-источником уходит только во
  «свой» контекст; событие без него — в контекст текущего workspace (`WorkspaceContextHolder`);
  закрывающийся контекст (`getBean` бросает) пропускается. Зубы: с подменой «владелец не найден»
  (рассылка во все) падают все три теста.
- **Сделано.** Два цикла «найти Spring-контекст, чей `ServerContextProvider` подходит» (по identity
  и по URI) сведены в `findContext(contexts, условие на рабочие области)`; правило «закрывающийся
  контекст пропустить» — в одном месте. Пункт удалён из бэклога.
- **Проверка.** `EventPublisherAspectRoutingTest` (3), `EventPublisherAspectListenerFailureTest`,
  `ServerContextProviderTest` (15), `ArchitectureTest` (29), `spotlessCheck` — зелёные.

**Контрольная точка.** Полный `./gradlew check javadoc` на `876c7234` (раунд 186) — зелёный:
878 классов, 6134 теста, 0 падений.

## Раунд 187. Нехватка кучи тестовой JVM на Java 25 — события чужих рабочих областей

- **Симптом.** `build (25, *)` на CI (один форк, 4g) падал с `OutOfMemoryError` на трёх ОС;
  воспроизводится локально (JDK 25, `CI=true`). Живая куча после полной сборки мусора росла до
  4 ГБ; на базе PR (`260bd654`) — до 2,6 ГБ.
- **Ложный след.** Бисекция с метрикой «максимум живой кучи в окне 600–780 с» указала на
  тестовый коммит `dcf4ab42`. Неверно: «хорошие» прогоны шли втрое медленнее (270 классов к
  900 с против 737) и в окно попадали другие тесты. Метрика по времени не годится, сравнивать
  надо по продвижению по набору.
- **Причина.** Гистограмма живых объектов на падении: 3710 `ServerContext`, 1,2 млн
  `DiagnosticInfo` (≈6600 наборов workspace-scoped бинов) при 56 Spring-контекстах. Временный
  зонд (`TestExecutionListener` + трасса при пересоздании бинов удалённой области) показал
  механизм. `liteCleanup` сбрасывает конфигурацию каждой рабочей области из `WorkspaceBeanScope`,
  включая снятые с провайдера и виртуальные. `EventPublisherAspect` не находил провайдера-владельца
  и рассылал событие во все кэшированные Spring-контексты (до 32). Каждый чужой контекст создавал
  под этот URI свой набор бинов (`InferredExpressionTypeIndex`, `DiagnosticInfos`, `TypeRegistry`…),
  и следующая очистка того контекста разносила их дальше. То же с событиями `DocumentRemoved`
  при `removeWorkspace`: провайдер уже забыл `ServerContext`, а очистка документов публикует от
  его имени. Дефект был и на базе; набор тестов PR лишь перешёл порог в 4 ГБ.
- **Сделано.** Сначала два красных теста в `EventPublisherAspectRoutingTest` (событие рабочей
  области вне провайдеров и событие удаляемого `ServerContext` попадали в чужой контекст), затем
  `WorkspaceBeanScope.holds(URI)` и правило: без провайдера-владельца событие идёт в контексты,
  чья область держит бины текущей рабочей области; во все — только если таких нет (или
  рабочая область не задана). В боевом режиме контекст один — поведение не меняется.
- **Догонка (CI `44a0ad90`).** На Java 21 упали три теста `WorkspaceEventsTest`: события
  жизненного цикла рабочих областей (источник — сам `ServerContextProvider`) раньше рассылались во
  все контексты, а с новым правилом ушли в держателей виртуальной `file:///test-workspace`, среди
  которых не было контекста теста. Сначала красный тест маршрутизации, затем: владелец такого
  события — контекст его провайдера. `findContext` принимает условие на провайдера.
- **Проверка.** `EventPublisherAspectRoutingTest` (7), `EventPublisherAspectListenerFailureTest`,
  `WorkspaceEventsTest` (4), `WorkspaceBeanScopeTest`, `ServerContextProvider*Test` (25),
  `BSLWorkspaceServiceTest` (33), `McpWorkspace*Test` (33), `ArchitectureTest` (29),
  `SourceImportsTest` — зелёные. На CI весь набор на Java 21 шёл 10 минут вместо прежних ~25.
  Полный `test` на JDK 25 с `CI=true` (один форк, 4g) на `7356590f` — зелёный за 16 мин 18 с;
  максимум живой кучи после полной сборки — 1980 МБ (до правки — рост за 4 ГБ и OOM, на базе
  PR — 2,6 ГБ). Зонд на
  пакете `providers`: сиротских областей до правки — 53 (максимум 10 на класс), после — 26, и все
  они — виртуальная `file:///test-workspace`, которую убирает следующая очистка. Пункт бэклога о
  запасе кучи на CI закрыт.

## Раунд 188. Возможности клиента — только из `ClientCapabilitiesHolder`

- **Скан** (совпадающие тела в main). Обработчик `LanguageServerInitializedEvent` повторялся в
  `CommentSemanticTokensSupplier` и `BslDocSemanticTokensSupplier`, но интереснее отклонение от
  стандарта: семь провайдеров (`Definition`, `Completion`, `CodeLens`, `Rename`, `SignatureHelp`,
  `Implementation`, `FoldingRange`) читают возможности клиента из `ClientCapabilitiesHolder`
  (карта владения состоянием, `map.md`), а оба поставщика семантических токенов и
  `SentryScopeConfigurer` — из параметров события. Второй источник одних и тех же сведений.
  Рассмотрено и оставлено: `WrongWebServiceHandler`/`WrongHttpServiceHandler` делят пятистрочный
  пролог `check()`, а дальше правила разные (операции веб-сервиса против методов шаблонов URL с
  проверкой числа параметров) — общий базовый класс был бы лишней абстракцией.
- **Сделано.** Сначала красные тесты по поведению: `MultilineTokenCapabilityTest` (держатель
  заявляет многострочные токены, в событии параметров нет — поставщик должен их выдавать; оба
  поставщика выдавали однострочные) и `SentryScopeConfigurerTest.clientInfoTagsAreTakenFromClientCapabilitiesHolder`
  (теги `UNKNOWN`). Затем `SemanticTokensHelper.supportsMultilineTokens(ClientCapabilitiesHolder)`
  вместо версии от `InitializeParams`; оба поставщика и `SentryScopeConfigurer` читают держатель.
  Тест с клиентом в параметрах события слит с новым; тест полей-`null` переведён на держатель.
- **Карта слоёв.** `SemanticTokens` получил право на `Client` — как уже было у `CodeLenses` и
  `Rename` ради возможностей клиента.
- **Защита.** `CanonicalImplementationsTest`: `InitializeParams::getCapabilities|getClientInfo`
  и `getParams().getCapabilities|getClientInfo` в main — только у `lsp/BSLLanguageServer`
  (наполняет держатель в `initialize`). Зубы: на `HEAD` шаблон находит оба прежних места.
- **Проверка.** `MultilineTokenCapabilityTest` (2), `SemanticTokensHelperCapabilitiesTest`,
  `Comment…`/`BslDocSemanticTokensSupplierTest` (5/27), `SemanticTokensProviderTest` (61),
  `SentryScopeConfigurer*Test` (13/1), `PermissionFilter*Test` (14/6), `ArchitectureTest` (29),
  `SourceImportsTest`, `CanonicalImplementationsTest` (42), `spotlessCheck` — зелёные.

## Раунд 189. Скан без правок: сессии потока, журнал, пути конфигурации

- **Сессии в `ThreadLocal`** (`DiagnosticDeclarationSession`, `MemberLookupSession`) повторяют
  шестистрочное «открыть вложенно — при закрытии вернуть предыдущее». Других таких мест нет:
  `RootFlowComputations` держит флаг реентерабельности, `TypeRelations` — защиту от цикла,
  `WorkspaceContextHolder` — пару URI и имя. Общий помощник ради двух шестистрочных копий был бы
  лишней абстракцией — оставлено.
- **Журнал.** Логгеры — только `@Slf4j` (закреплено `CanonicalImplementationsTest`).
  Повторяющихся обработчиков `catch` сканер не нашёл. Три записи без стека (`AnalyzeCommand` —
  сообщение пользователю CLI, `LambdaStringTokenizer` — уборка виртуального документа,
  `OScriptLibraryFileSystemWatcher` — DEBUG) — осознанные. Пункт бэклога про уровни журнала в
  `ExpressionTypeInferencer` закрыт: уровни соответствуют семантике сбоя.
- **Путь глобального файла конфигурации** берут из `ConfigurationFiles.GLOBAL_CONFIGURATION_PATH_PLACEHOLDER`
  все три Spring-бина (ADR-0002); инициализатор поля в `LanguageServerConfiguration` нужен
  экземплярам, которые Jackson создаёт без Spring. Прямые `System.getenv` — одно место
  (`OScriptLibraryRootResolver`, переменная `OSCRIPT_LIB_LOCATION`).
- **`WrongWebServiceHandler`/`WrongHttpServiceHandler`** — см. раунд 188, оставлены.

## Раунд 190. Скан без правок: состояние синглтонов, привязанное к документам

- **Скан.** Синглтоны (`@Component`/`@Service` без `@WorkspaceScope` и prototype) с картами,
  ключ или значение которых — `URI`, `DocumentContext` или `ServerContext`: восемь классов.
  Реестры рабочих областей по замыслу — `ServerContextProvider`, наблюдатели файлов
  (`OScriptLibraryFileSystemWatcher`, `ConfigurationFileSystemWatcher`), `McpWorkspaceBootstrap`.
  Кэши по документу чистятся событиями жизненного цикла: `TestRunnerAdapter` — через
  `AbstractDocumentLifecycleClearableIndex`; `ReferenceIndexFiller` и `BSLTextDocumentService` —
  по удалению документа и очистке контекста.
- **Оставлено:** `SemanticTokensProvider` чистит кэш токенов своими обработчиками закрытия и
  удаления, а не общей основой. Основа сбрасывает запись и при правке содержимого, а кэш
  токенов хранит предыдущий результат ровно для расчёта дельты после правки
  (`semanticTokens/full/delta`) — другая семантика.

## Раунд 191. Скан без правок: протокольные данные `resolve`

- **Скан.** Данные, которые сервер кладёт в `CodeLens`/`InlayHint`/`CompletionItem` и получает
  обратно в `*/resolve`. Чтение полезной нагрузки — одно место, `utils/LspPayloads.read`
  (`LspPayloadsTest`), его зовут `CodeLensProvider`, `InlayHintProvider` и `CompletionProvider`.
  Конкретный класс данных выбирает поставщик (`getCodeLensDataClass`/`getInlayHintDataClass`).
- **Оставлено:** `DefaultCodeLensData` и `DefaultInlayHintData` совпадают по форме (`uri`, `id`),
  но реализуют контракты разных фич (`CodeLensData` против `InlayHintData`) и разбираются своими
  провайдерами. Общий класс связал бы `codelenses` с `inlayhints` ради формального единообразия.

## Раунд 192. Скан без правок: сборка, права доступа, интерфейс

- **Сборка.** Версии зависимостей — по одной на артефакт, кроме двух строк LSP4J
  (`org.eclipse.lsp4j`, `…websocket.jakarta`, обе `1.0.0`). Вынос в переменную оставлен:
  обновление зависимостей ботом идёт построчно, и общая переменная рискует разъехаться с ним
  сильнее, чем две соседние строки.
- **Права доступа и аутентификация.** Единственный открытый вопрос — привязка сетевых режимов
  ко всем интерфейсам без проверки источника; ждёт решения мейнтейнера (бэклог, «Высокий
  приоритет»).
- **Интерфейс и дизайн-система.** В репозитории их нет: это LSP-сервер, интерфейс редактора — в
  отдельных клиентских расширениях.

## Раунд 193. Скан без правок: внешние контракты и конвейер CI

- **Внешние контракты закреплены тестами-снимками**: возможности `initialize` —
  `BSLLanguageServerTest.initializeDeclaresCapabilitiesSnapshot`; инструменты MCP —
  `McpToolsContract`; вывод отчётов — `ReporterOutputFormatTest` (побайтово); данные `resolve` —
  `LspPayloadsTest`; схема конфигурации — `ConfigurationSchemaDefaultsTest`,
  `DiagnosticParametersSchemaTest`, `SupplierIdsSchemaTest`.
- **Конвейер CI.** Каждый новый коммит отменяет незавершённый прогон `Java CI` по PR
  (`concurrency.cancel-in-progress`), поэтому серия docs-коммитов подряд оставляет код без
  завершённой проверки. Записи раундов без кода — коммитом с `[skip ci]`, чтобы не отменять идущий
  прогон.
- **Найдено и вынесено на решение мейнтейнера:** разные сборки JDK в рабочих процессах
  (Corretto / Zulu / Temurin) — бэклог, «Высокий приоритет».

## Раунд 194. Скан без правок: доступ инструментов MCP к файлам

- **Проверено:** файл, о котором спрашивают инструменты MCP, должен лежать внутри
  зарегистрированной рабочей папки (`McpDocumentReader` → `ServerContextProvider.getServerContext`,
  иначе `IllegalArgumentException`). Принадлежность определяется префиксом строки URI. Выход за
  пределы невозможен: `Absolute.uri` схлопывает `..` (и в пути, и в URI) и дописывает `/` к
  существующему каталогу, поэтому соседний каталог с тем же началом имени (`proj` /
  `project-secret`) префиксом не проходит. Регистрация папки через MCP
  (`RegisterWorkspaceFolderTool`) отвергает несуществующий путь и файл — у зарегистрированных
  папок всегда есть завершающий `/`. Без него URI остаётся только у несуществующей папки,
  присланной самим редактором по LSP, — доверенный источник, выхода за пределы это не даёт.
- **Открыто (решение мейнтейнера):** сетевые режимы без проверки источника — бэклог,
  «Высокий приоритет».

## Раунд 195 — отменён: `@DirtiesContext` у тестов диагностик скрывает утечку рабочих областей

- **Попытка.** Десять тестов диагностик с `@DirtiesContext` без собственной конфигурации
  контекста (из 197 тестов диагностик остальные обходятся очисткой рабочих областей) переведены на
  `@CleanupContextBeforeClassAndAfterClass`, с охраной в `CanonicalImplementationsTest`.
  По отдельности и с соседями по пакету — зелёные.
- **Полный прогон** (CI `82c1ad6d`, Java 25, и локально) — 81 падение в
  `documenthighlight`/`documentlink`: `IllegalStateException` в
  `TestUtils.getDocumentContextFromFile` — это `getServerContextForFile`, когда в провайдере больше
  одной рабочей области. Значит, какой-то тест раньше по порядку оставляет в общем контексте
  несколько рабочих областей, а пересоздание контекста в одном из десяти тестов это скрывало.
  Узкий прогон (`WrongDataPathForFormElements…`, `WrongHttpServiceHandler…`, `YoLetterUsage…`,
  `BracketDocumentHighlight…`) не воспроизводит — источник раньше по порядку.
- **Отменено** (`git revert`), чтобы не держать PR красным. Находка — в бэклоге.

**Контрольная точка.** Полный `test` на JDK 25 с `CI=true` (один форк, 4g) на `35767eaf` (раунды
187–194, раунд 195 отменён) — зелёный за 26 мин 54 с, 0 падений; максимум живой кучи после
полной сборки — 2012 МБ.

## Раунд 196. Источник утечки рабочих областей из раунда 195 — дефект `removeWorkspace`

- **Поиск.** Временный зонд (`TestExecutionListener`, не закоммичен) печатал число рабочих
  областей общего контекста до и после каждого класса в полном прогоне (JDK 25, `CI=true`).
  Две области по окончании оставляет `TimeoutsInExternalResourcesDiagnosticTest` — временные
  каталоги `/tmp/bslls…`. Его же `@DirtiesContext` эту утечку и скрывал.
- **Причина.** `@AfterEach` теста удаляет каталог раньше, чем базовый
  `AbstractServerContextAwareTest.cleanupWorkspace()` зовёт `clear()`. `removeWorkspace`
  нормализует URI повторно, а `Absolute.uri` дописывает `/` только к существующему каталогу
  (замер в раунде 194). Ключ `…/bslls…/` не находится, папка остаётся. Вне тестов: каталог
  рабочей папки удалён до того, как клиент прислал её снятие.
- **Оформлено** ишью #5047 (дефект текущего кода — по правилу мейнтейнера не исправляется здесь).
  Перевод десяти тестов на лёгкую очистку ждёт исправления.
- **CI** на `35767eaf` — зелёный на всех шести сборках (Java 21/25 × ubuntu/macOS/windows).

## Раунд 197. Пересоздание контекста в тестах — разбор причин и охрана

- **Разобраны девять `@DirtiesContext` вне тестов диагностик** — все оправданы:
  своя конфигурация контекста (`@ActiveProfiles("measures")` у `MeasuresSubsystemTest` и
  `MeasureCollectorTest` — профиль ещё и связывает `MeasureCollector` с синглтоном-аспектом;
  свои бины у `OScriptLibraryFileSystemWatcherTest`, `ConfigurationFileSystemWatcherTest`,
  `VersionCommandTest`) либо изменение синглтонов, которые лёгкая очистка рабочих областей не
  сбрасывает: глобальная конфигурация (`setUseDevSite`, `setLanguage` —
  `DiagnosticDescriptionDocumentLinkSupplierTest`), `ClientCapabilitiesHolder` и
  `LanguageClientHolder` (`CodeLensProviderTest`, `InlayHintRefreshTest`,
  `SemanticTokensRefreshTest`).
- **Десять тестов диагностик** ждут ишью #5047 (раунд 196).
- **Защита.** `CanonicalImplementationsTest.testCases`: `@DirtiesContext` — только у этих 19
  классов; новый требует обоснования в списке.
- **Проверка.** `CanonicalImplementationsTest` (43), `spotlessCheck` — зелёные.
