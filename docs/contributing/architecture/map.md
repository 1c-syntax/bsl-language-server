# Карта архитектуры

Снимок фактической структуры: модули верхнего уровня пакета
`com.github._1c_syntax.bsl.languageserver`, их ответственность, направление зависимостей, владельцы
изменяемого состояния и машинно-проверяемые стандарты. Карта описывает код, а не намерения:
граф зависимостей получен из `import` (раунд 49); при расхождении прав код или карту, а
ограничения — в `ArchitectureTest`.

Как пересобрать граф: для каждого каталога верхнего уровня собрать уникальные
`import com.github._1c_syntax.bsl.languageserver.<пакет>` (см. команду в progress.md, раунд 49).

## Модули

| Пакет | Ответственность | Точка входа / публичный контракт |
|---|---|---|
| `cli` | подкоманды picocli (`lsp`, `analyze`, `format`, `mcp`, `websocket`, `version`) | `*Command` (`Callable<Integer>`) |
| `lsp` | обвязка LSP4J: `BSLLanguageServer`, `BSLTextDocumentService`, `BSLWorkspaceService` | `onDocument(uri, ifMissing, request)` — единственный вход документных запросов |
| `providers` | адаптация возможностей LSP к подсистемам, тонкий слой | `XxxProvider` по запросу LSP |
| `codeactions`, `codelenses`, `color`, `commands`, `completion`, `documenthighlight`, `documentlink`, `folding`, `formatting`, `hover`, `inlayhints`, `rename`, `semantictokens` | реализации отдельных возможностей (реестры supplier'ов) | `XxxSupplier`, вызываются только своим провайдером |
| `context` | рабочая область и документ: `ServerContext`, `DocumentContext`, символы, вычислители | `ServerContextProvider`, `DocumentContext`, `SymbolTree` |
| `references` | индекс вхождений и резолюция символа под курсором | `ReferenceIndex`, `ReferenceResolver`, SPI `ReferenceFinder`, `WorkspaceNames` |
| `types` | система типов (вывод, реестр, OneScript, формы) | `TypeService` (фасад) |
| `diagnostics` | движок диагностик и сами правила | `BSLDiagnostic`; словарь `diagnostics.metadata` — лист без обратных зависимостей |
| `cfg` | граф потока управления | `ControlFlowGraphIndex` |
| `configuration` | глобальная и per-workspace конфигурация, чтение файла | `LanguageServerConfiguration`, `ConfigurationFiles` |
| `reporters` | отчёты `analyze` (SARIF, JSON, generic…) | `XxxReporter`, `ReportContext` |
| `mcp` | инструменты Model Context Protocol | `McpWorkspaceFolders` — единственный разбор путей клиента |
| `index` | основа индексов, сбрасываемых по жизненному циклу документа | `AbstractDocumentLifecycleClearableIndex` |
| `events` | события жизненного цикла workspace и сервера (только URI, без контекста) | `ApplicationEvent`-наследники |
| `aop` | публикация событий, замеры, Sentry (AspectJ CTW) | `EventPublisherAspect`, `Pointcuts` |
| `infrastructure` | Spring-обвязка: скоупы, executor'ы, кеши | `WorkspaceScope`, `CacheConfiguration` |
| `client` | состояние подключённого клиента | `ClientCapabilitiesHolder`, `LanguageClientHolder` |
| `utils` | чистые утилиты без доменных зависимостей (лист) | `Trees`, `Ranges`, `Positions`, `Regions`, `Keywords`, `NavigationLinks`, … |
| `binding`, `databind`, `jsonrpc`, `recognizer`, `websocket` | узкая инфраструктура (привязка конфигурации, Jackson, JSON-RPC, распознаватель кода, транспорт) | — |

## Ключевые понятия и их единственная реализация

Где искать реализацию понятия и что не даёт появиться второй. «Сторож» — машинная проверка:
правило `ArchitectureTest` или случай `CanonicalImplementationsTest`; где сторожа нет, единственность
держится картой слоёв и обзором.

| Понятие | Реализация | Сторож |
|---|---|---|
| Рабочая область и маршрутизация документа | `ServerContextProvider`, `ServerContext` | `layer_dependencies_are_respected` |
| Текст документа, дерево разбора, символы | `DocumentContext` (`getAst`/`findAst`, `getSymbolTree`) | случай `DocumentContext.findAst()` |
| Документный запрос LSP | `BSLTextDocumentService.onDocument` | `text_document_requests_go_through_on_document` |
| Конфигурация сервера и чтение её файла | `LanguageServerConfiguration`, `ConfigurationFiles` | `configuration_files_are_parsed_only_by_configuration_files` |
| Тип выражения и члены типа | `TypeService` (фасад) над `TypeRegistry` | карта слоёв: `types` — домен, фичи ходят через фасад |
| Символ под курсором и вхождения | `ReferenceResolver`, `ReferenceIndex` | карта слоёв |
| Вычисление диагностик и их источник | контракт `DiagnosticComputer` (+ `SOURCE`), реализация `DefaultDiagnosticComputer` | `layer_dependencies_are_respected`, `SourceImportsTest` |
| Метаданные диагностик | `DiagnosticInfo`, `DiagnosticInfos` | случай `DiagnosticInfo` (чтение `@DiagnosticMetadata`) |
| События жизненного цикла | `EventPublisherAspect` (AOP), а не ручной `publishEvent` | `events_are_published_only_by_aspects` |
| Персистентный кеш | `infrastructure` (`CacheConfiguration`, `EhcacheRegistrar`) | `ehcache_stays_inside_infrastructure`, `cacheable_methods_should_not_be_keyed_by_document_context` |
| Пути от MCP-клиента | `McpWorkspaceFolders` | `mcp_client_paths_are_normalized_by_workspace_folders` |
| Фильтр вида code action | канонический предикат | `code_action_kind_filter_is_read_only_by_canonical_predicate` |
| Ключевые слова 1С на двух языках | `Keywords` | случай `Keywords` |
| Позиции и диапазоны | `Positions`, `Ranges`, `Trees.findInnermostEnclosing` | случаи `getEnclosingMethodSymbol`, `findInnermostEnclosing` |
| Блок кода 1С в markdown подсказок | `hover/BslCodeBlock.of` | случай `hover.BslCodeBlock.of` |
| Локализованные строки | `Resources` | случай `Resources` (`ResourceBundle.getBundle`) |
| Журнал | `@Slf4j` | случай `@Slf4j` |
| «Файла документа больше нет» | `FileUris.isGone` | случай `FileUris.isGone` |
| Встроенный JSON-ресурс | `BuiltinResources.open` | случай `BuiltinResources.open` |
| Контракт для клиентов | снимки `lsp/server-capabilities.json`, `mcp/tools.json` | `initializeDeclaresCapabilitiesSnapshot`, `toolsContractMatchesSnapshot` |
| Маршрутизация события между Spring-контекстами | `EventPublisherAspect.findContext` | `EventPublisherAspectRoutingTest` |
| Настройка поставщика ожидаемого типа | `SupplierParameters.setting(…, type)` | случай `SupplierParameters.setting(…, type)` |
| Идентификатор поставщика (ключ в `parameters`) | `SupplierIds.of` по суффиксу роли | `*_suppliers_should_end_with_their_role_suffix` |
| Имя типа `Структура`/`ФиксированнаяСтруктура` на двух языках | `DiagnosticHelper.isStructureType`/`isFixedStructureType` | обзор (раунд 173) |
| Правила директив управляемой формы | `CompilationContextResolver.usesFormDirectives` | случай `usesFormDirectives` |
| Имя объекта метаданных по ссылке | `MdoPropertyAccessors.name` | случай `MdoPropertyAccessors.name` |
| Описание у объявления | javadoc вплотную к объявлению | `DocCommentPlacementTest` |
| Позиция по смещению и каретка правой части (тесты) | `TestUtils.positionAt`/`positionOf`/`positionOfLastSegmentOfRhs` | случаи `TestUtils.*` в `testCases` |
| Тестовые фикстуры и заглушки | `AbstractCommonModuleDiagnosticTest`, `EventHandlerResolverStubs`, `SemanticTokensTestHelper` | случаи `EventHandlerResolverStubs`, `SemanticTokensTestHelper` |

**Отвязка домена от фреймворков и внешних сервисов** (замер, раунд 163). Доменные пакеты
(`context`, `types`, `references`, `diagnostics`, `cfg`) из Spring берут только аннотации внедрения
и события; EhCache, HTTP, Sentry, MCP и servlet в них не встречаются; из LSP4J — модель протокола
(`Either`), а не сервисы. Jackson в `types` и одной диагностике читает встроенные JSON-ресурсы.

## Направление зависимостей

Фактический граф (пересобран в раунде 141 по `import`; стрелка — «импортирует»). Листья — без
зависимостей от других пакетов проекта: `utils`, `events`, `client`, `databind`, `jsonrpc`,
`recognizer`, `websocket`.

```
cli               -> configuration context infrastructure mcp providers reporters utils
lsp               -> client configuration context events infrastructure jsonrpc providers utils
mcp               -> configuration context infrastructure providers types utils
providers         -> client codeactions codelenses color commands completion configuration context
                     documenthighlight documentlink events folding formatting hover inlayhints
                     references rename semantictokens types utils
codeactions       -> codelenses configuration context diagnostics types utils
codelenses        -> client commands configuration context databind events index types
commands          -> databind inlayhints
completion        -> configuration context types utils
color, folding    -> configuration context utils
documenthighlight -> context references utils
documentlink      -> configuration context diagnostics types utils
hover             -> configuration context references types utils
inlayhints        -> configuration context databind hover references types utils
rename            -> client configuration events
semantictokens    -> configuration context events references types utils
reporters         -> configuration context diagnostics
binding           -> configuration context diagnostics
diagnostics       -> cfg configuration context formatting infrastructure recognizer references types utils
types             -> cfg client configuration context events index infrastructure references utils
references        -> configuration context infrastructure utils
cfg               -> context index infrastructure utils
formatting        -> configuration utils
index             -> context
context           -> client configuration diagnostics(.metadata) events infrastructure utils
configuration     -> diagnostics(.metadata) events infrastructure utils
infrastructure    -> client
aop               -> (рёбра AspectJ-weaving: client configuration context diagnostics events
                     infrastructure types utils)
```

От фасада `providers` зависят только головы сервера (`cli`, `lsp`, `mcp`): до раунда 141
`diagnostics` и `codeactions` ссылались на его константу `SOURCE`, и это ребро было видно только в
исходниках — см. `SourceImportsTest` ниже.

Пояснения к неочевидным рёбрам:

- `context`/`configuration` → `diagnostics` — только словарь `diagnostics.metadata` (коды, типы,
  важность), который сам ни от чего не зависит; движок диагностик подключается к `context` через
  интерфейс `DiagnosticComputer` (инверсия зависимости). Цикла по коду нет.
- `references` ↛ `types` — разорвано ADR-0003: индексатор спрашивает систему типов через SPI
  `WorkspaceNames`, реализованный в `types`.

Закреплено: `ArchitectureTest.layer_dependencies_are_respected` (белый список слоёв) и
`acyclic_domains_stay_free_of_cycles` (ацикличность доменов `ACYCLIC_DOMAINS`).

## Владение изменяемым состоянием

Три уровня жизни (см. корневой `CLAUDE.md`): синглтоны приложения, `@WorkspaceScope` (по экземпляру
на рабочую область) и prototype `DocumentContext`. Производные данные сбрасываются **по событиям**,
которые публикует `aop/EventPublisherAspect`, а не вызовами из бизнес-логики.

| Состояние | Владелец (скоуп) | Чем сбрасывается |
|---|---|---|
| документы рабочей области, метаданные конфигурации | `ServerContext` (workspace) | мутаторы `ServerContext` → события `ServerContextDocument*`, `ServerContextCleared` |
| AST, токены, `SymbolTree`, вторичные данные файла | `DocumentContext` (prototype) | `rebuild`/`clearSecondaryData`; `freezeComputedData` |
| вхождения символов | `references.model.*Repository`, `ReferenceIndex` (workspace) | `ReferenceIndexFiller` по `DocumentContextContentChanged`/`…BindingChanged`/`…Removed` |
| реестр типов и члены | `TypeRegistry` (workspace) | epoch при (де)регистрации источников; `ConfigurationTypesRegisteredEvent` |
| индексы «документ → данные» | наследники `AbstractDocumentLifecycleClearableIndex` (workspace) | события жизненного цикла документа (общая база) |
| конфигурация | `GlobalLanguageServerConfiguration` (синглтон), per-workspace `LanguageServerConfiguration` | `*ConfigurationChangedEvent` |
| возможности клиента | `ClientCapabilitiesHolder` (синглтон) | `LanguageServerInitializedEvent` |

## Публичный интерфейс пакетов (замер, раунд 96)

Из 861 публичного top-level класса 486 не используются ни одним классом вне своего пакета
(замер ArchUnit по прямым зависимостям). Основная доля — расширяемые точки, которые Spring
находит по аннотации, а не по ссылке: диагностики (217 из 240), поставщики линз, подсветки,
свёртки, hover, inlay hints, семантических токенов, code actions. Их публичность — часть
модели расширения и внешнего контракта (сервер подключается и как библиотека, классы
диагностик адресуются внешними интеграциями), а не утечка. Узкие публичные поверхности — у
пакетов-фундаментов: `utils` (3 из 41 только внутри), `configuration` (3 из 34), `providers`,
`completion`, `events`, `client` (0). Сужение — решение мейнтейнера (бэклог).

## Права доступа и данные

- Аутентификации у сервера нет; сетевые режимы (`websocket`, MCP по HTTP) слушают все
  интерфейсы — решение мейнтейнера (бэклог, «Высокий приоритет»).
- Хранилища данных нет: состояние — в памяти рабочих областей и в кешах; чтение файлов
  документа — одно место (`DocumentContext`), файла конфигурации — `ConfigurationFiles`
  (закреплено ArchUnit).
- Кеши — три вида, у каждого своё назначение:
  1. **Персистентный (между запусками)** — EhCache, только в `infrastructure`. Модуль объявляет
     кеш через `EhcacheRegistrar`: имя и типы. Закреплено `ehcache_stays_inside_infrastructure`.
  2. **Мемоизация в памяти с вытеснением или слабыми ключами** — Caffeine прямо у владельца данных.
     Примеры: `CompilationContextIndex` со слабыми ключами по `SymbolTree`, `ControlFlowGraphIndex`,
     кеш общих модулей `ServerContext`.
  3. **Записи «документ → данные», сбрасываемые по жизненному циклу документа** — наследники
     `AbstractDocumentLifecycleClearableIndex`.

  Spring `@Cacheable` поверх менеджера из `infrastructure/CacheConfiguration` используют
  `TestSourcesProvider` и `CheckedWordsHolder`.

## Машинно-проверяемые стандарты

- `ArchitectureTest` (ArchUnit): именование и размещение диагностик, провайдеров, репортёров,
  команд CLI и событий; запрет `System.out/err` и `java.util.logging`; запрет `@Autowired` на
  полях; карта слоёв и ацикличность; единственные точки для чтения файла конфигурации, фильтра
  вида code action, документных запросов LSP, путей MCP-клиента; запрет ключа кеша
  `DocumentContext`.
- Контрактные тесты: `ConfigurationSchemaDefaultsTest` и `DiagnosticParametersSchemaTest` (код ↔
  JSON-схема), `DiagnosticDocsLayoutTest` и `DiagnosticResourcesParityTest` (документация и
  ресурсы диагностик в обеих локалях), `DiagnosticTestLayoutTest` (у каждой диагностики свой тест),
  `DiagnosticConfigurationContractTest` (настройка без параметров не ломает диагностику).
- `ArchitectureTest.ehcache_stays_inside_infrastructure`: EhCache — только в `infrastructure`; модуль
  объявляет свой персистентный кэш через `EhcacheRegistrar` (имя, типы ключа и значения).
- `ArchitectureTest.analysis_core_is_transport_agnostic`: ядро анализа (`cfg`, `context`,
  `diagnostics`, `index`, `references`, `types`, `utils`) говорит на словаре данных LSP4J, но не
  зависит от транспорта — сервисов и запуска LSP4J, веб/servlet-стека Spring, MCP.
- `PackageDocumentationTest`: у каждого пакета с классами есть `package-info.java` с описанием
  ответственности.
- `SourceImportsTest`: каждое ребро между пакетами по `import` есть и в байткоде. Иначе карта слоёв
  ArchUnit его не видит: javac встраивает значения строковых и примитивных констант.
- `CanonicalImplementationsTest` (27 случаев): сведённые к каноническому помощнику рецепты не
  появляются вне владельца — список случаев с владельцами в самом тесте (типы и члены, символы и
  поиск метода по позиции, `QuickFixProvider.fixEach`, `Keywords`, `SynchronousMethod`,
  `Trees.findInnermostEnclosing`, `MethodSymbol.hasAnnotation`, `cli/ParallelFiles`,
  `lsp/FileUris`, команда раннера тестов в линзах и др.).
- Контракты внешнего интерфейса: `BSLLanguageServerTest.initializeDeclaresCapabilitiesSnapshot`
  (возможности сервера — снимок JSON), `McpStreamableServerTest.toolsContractMatchesSnapshot`
  (инструменты MCP: имена, схемы параметров и аннотации — снимок `mcp/tools.json`),
  `CommonCommandOptionsTest` (общие опции команд CLI).
- Отдельный workflow CI `javadoc.yml` (`./gradlew javadoc`): `check` javadoc не запускает.
