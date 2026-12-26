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
package com.github._1c_syntax.bsl.languageserver.context;

import com.github._1c_syntax.bsl.languageserver.configuration.Language;
import com.github._1c_syntax.bsl.languageserver.configuration.LanguageServerConfiguration;
import com.github._1c_syntax.bsl.languageserver.context.computer.CognitiveComplexityComputer;
import com.github._1c_syntax.bsl.languageserver.context.computer.ComplexityData;
import com.github._1c_syntax.bsl.languageserver.context.computer.Computer;
import com.github._1c_syntax.bsl.languageserver.context.computer.CyclomaticComplexityComputer;
import com.github._1c_syntax.bsl.languageserver.context.computer.DiagnosticComputer;
import com.github._1c_syntax.bsl.languageserver.context.computer.DiagnosticIgnoranceComputer;
import com.github._1c_syntax.bsl.languageserver.context.computer.QueryComputer;
import com.github._1c_syntax.bsl.languageserver.context.computer.SymbolTreeComputer;
import com.github._1c_syntax.bsl.languageserver.context.symbol.EventHandlerClassifier;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SelfMemberClassifier;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.mdo.MD;
import com.github._1c_syntax.bsl.parser.BSLLexer;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.parser.BSLTokenizer;
import com.github._1c_syntax.bsl.parser.SDBLTokenizer;
import com.github._1c_syntax.bsl.support.SupportVariant;
import com.github._1c_syntax.bsl.types.MDOType;
import com.github._1c_syntax.bsl.types.ModuleType;
import com.github._1c_syntax.utils.Lazy;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Locked;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.antlr.v4.runtime.Token;
import org.apache.commons.io.FilenameUtils;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.antlr.v4.runtime.Token.DEFAULT_CHANNEL;

/**
 * Контекст документа - содержит полную информацию об анализируемом файле.
 * <p>
 * Управляет синтаксическим деревом, токенизацией, символьной таблицей,
 * метриками сложности, диагностиками и другими аспектами анализа кода BSL.
 * Является центральным объектом для работы с отдельным файлом модуля.
 */
@Component
@Scope("prototype")
@Slf4j
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
//@NullUnmarked
public class DocumentContext implements Comparable<DocumentContext> {

  private static final Pattern CONTENT_SPLIT_PATTERN = Pattern.compile("\r?\n|\r");
  private static final int FINGERPRINT_CHUNK = 4096;
  private static final Map<ModuleType, Pattern> EXPORT_PATHS = Stream.of(
      ModuleType.FormModule, ModuleType.ObjectModule, ModuleType.RecordSetModule)
    .collect(Collectors.toUnmodifiableMap(Function.identity(), DocumentContext::exportPath));

  @Getter
  @EqualsAndHashCode.Include
  private final URI uri;

  @Nullable
  private String content;

  /**
   * Отпечаток последнего разобранного содержимого; {@code null}, пока документ не
   * разбирался ни разу. В отличие от самого содержимого переживает освобождение
   * вторичных данных: по нему повторный разбор отличает перечитывание того же текста
   * от настоящей правки.
   */
  private byte @Nullable [] contentFingerprint;

  /**
   * Отличалось ли содержимое, с которым документ разобран последний раз, от того,
   * с которым он был разобран до этого. У документа, разбираемого впервые, — {@code true}.
   */
  @Getter
  private boolean contentChangedOnLastRebuild = true;

  @Getter
  private int version;

  private final ServerContext context;
  @SuppressWarnings("NullAway.Init")
  @Setter(onMethod_ = {@Autowired})
  private DiagnosticComputer diagnosticComputer;

  @SuppressWarnings("NullAway.Init")
  @Setter(onMethod_ = {@Autowired})
  private ObjectProvider<CognitiveComplexityComputer> cognitiveComplexityComputerProvider;
  @SuppressWarnings("NullAway.Init")
  @Setter(onMethod_ = {@Autowired})
  private ObjectProvider<CyclomaticComplexityComputer> cyclomaticComplexityComputerProvider;

  @SuppressWarnings("NullAway.Init")
  @Setter(onMethod_ = {@Autowired})
  private OScriptModuleTypeResolver oScriptModuleTypeResolver;

  @SuppressWarnings("NullAway.Init")
  @Setter(onMethod_ = {@Autowired})
  private SelfMemberClassifier selfMemberClassifier;

  @SuppressWarnings("NullAway.Init")
  @Setter(onMethod_ = {@Autowired})
  private EventHandlerClassifier eventHandlerClassifier;

  @Nullable
  private BSLTokenizer tokenizer;

  private final AtomicReference<SymbolTree> symbolTree = new AtomicReference<>(SymbolTreeComputer.empty(this));

  @Getter
  private final FileType fileType;

  @Getter
  private boolean isComputedDataFrozen;

  private volatile DocumentState state = DocumentState.WITHOUT_CONTENT;

  private volatile boolean opened;

  private final ReentrantLock computeLock = new ReentrantLock();
  private final ReentrantLock diagnosticsLock = new ReentrantLock();

  private final Lazy<String[]> contentList = new Lazy<>(this::computeContentList, computeLock);
  private final Lazy<ModuleType> moduleType = new Lazy<>(this::computeModuleType, computeLock);
  // MD-объект и mdoRef документа зависят только от его URI и конфигурации (не от содержимого),
  // а конфигурация после прочтения инвариантна на всё время жизни DocumentContext (её
  // перезагрузка в ServerContext.clear() выбрасывает все документы). Поэтому намеренно НЕ
  // сбрасываются в clearSecondaryData. Пересчитываются, только если документ заведён до
  // прочтения конфигурации (rebindToConfiguration).
  private final Lazy<Optional<MD>> mdObject = new Lazy<>(this::computeMdObject, computeLock);
  private final Lazy<String> mdoRef = new Lazy<>(this::computeMdoRef, computeLock);
  private final Lazy<ComplexityData> cognitiveComplexityData
    = new Lazy<>(this::computeCognitiveComplexity, computeLock);
  private final Lazy<ComplexityData> cyclomaticComplexityData
    = new Lazy<>(this::computeCyclomaticComplexity, computeLock);
  private final Lazy<DiagnosticIgnoranceComputer.Data> diagnosticIgnoranceData
    = new Lazy<>(this::computeDiagnosticIgnorance, computeLock);
  private final Lazy<MetricStorage> metrics = new Lazy<>(this::computeMetrics, computeLock);
  private final Lazy<List<Diagnostic>> diagnostics = new Lazy<>(this::computeDiagnostics, diagnosticsLock);

  private final Lazy<List<SDBLTokenizer>> queries = new Lazy<>(this::computeQueries, computeLock);

  public DocumentContext(URI uri, ServerContext context) {
    this.uri = uri;
    this.context = context;
    this.fileType = computeFileType(uri);
  }

  public ServerContext getServerContext() {
    return context;
  }

  @Locked("computeLock")
  public SymbolTree getSymbolTree() {
    return symbolTree.get();
  }

  /**
   * Дерево символов, не дожидаясь идущего перестроения документа: пока оно идёт, отдаётся
   * дерево прежнего содержимого.
   * <p>
   * Дерево строится под блокировкой документа, поэтому ждать его из вычисления, которое
   * держит блокировку другого документа, значит рисковать встречным ожиданием: два
   * документа, перестраиваемые одновременно, будут ждать друг друга бесконечно.
   *
   * @return последнее построенное дерево символов.
   */
  public SymbolTree getSymbolTreeNoLock() {
    return symbolTree.get();
  }

  /**
   * Текст документа.
   *
   * @return текст документа.
   * @throws DocumentContentUnavailableException если текста у документа нет.
   */
  @Locked("computeLock")
  public String getContent() {
    if (content == null) {
      throw new DocumentContentUnavailableException(uri);
    }
    return content;
  }

  /**
   * Строки текста документа.
   *
   * @return строки текста документа.
   * @throws DocumentContentUnavailableException если текста у документа нет.
   */
  @Locked("computeLock")
  public String[] getContentList() {
    return contentList.getOrCompute();
  }

  /**
   * Дерево разбора документа.
   *
   * @return дерево разбора документа.
   * @throws DocumentContentUnavailableException если текста у документа нет.
   */
  @Locked("computeLock")
  public BSLParser.FileContext getAst() {
    return requireTokenizer().getAst();
  }

  /**
   * Токены документа.
   *
   * @return токены документа.
   * @throws DocumentContentUnavailableException если текста у документа нет.
   */
  @Locked("computeLock")
  public List<Token> getTokens() {
    return requireTokenizer().getTokens();
  }

  public List<Token> getTokensFromDefaultChannel() {
    return getTokens().stream().filter(token -> token.getChannel() == DEFAULT_CHANNEL).toList();
  }

  public List<Token> getComments() {
    return getTokens().stream()
      .filter(token -> token.getType() == BSLLexer.LINE_COMMENT)
      .toList();
  }

  @Locked("computeLock")
  public String getText(Range range) {
    Position start = range.getStart();
    Position end = range.getEnd();

    String[] contentListUnboxed = getContentList();

    if (start.getLine() > contentListUnboxed.length || end.getLine() > contentListUnboxed.length) {
      throw new ArrayIndexOutOfBoundsException("Range goes beyond the boundaries of the parsed document");
    }

    var startString = contentListUnboxed[start.getLine()];
    var sb = new StringBuilder();

    if (start.getLine() == end.getLine()) {
      sb.append(startString, start.getCharacter(), end.getCharacter());
    } else {
      sb.append(startString.substring(start.getCharacter())).append("\n");
    }

    for (int i = start.getLine() + 1; i <= end.getLine() - 1; i++) {
      sb.append(contentListUnboxed[i]).append("\n");
    }

    if (start.getLine() != end.getLine()) {
      sb.append(contentListUnboxed[end.getLine()], 0, end.getCharacter());
    }

    return sb.toString();
  }

  public Locale getScriptVariantLocale() {
    return getScriptVariantLanguage().getLocale();
  }

  /**
   * Язык исходников проекта: для конфигурации с заданным {@code ScriptVariant} —
   * именно он (русский/английский); для OS-файлов и проектов без mdclasses-конфы —
   * {@link LanguageServerConfiguration#getLanguage()}.
   * <p>
   * Этот язык — преобладающий в коде. Completion/format/canonicalization keyword'ов
   * пишут именно в нём, чтобы соответствовать стилю проекта (а не персональным
   * настройкам интерфейса).
   */
  public Language getScriptVariantLanguage() {
    if (fileType == FileType.OS) {
      // Единственная поправка документа к языку проекта: OneScript-файл к конфигурации
      // не относится, и её ScriptVariant про него ничего не говорит.
      return getServerContext().getLanguageServerConfiguration().getLanguage();
    }
    return getServerContext().getScriptVariantLanguage();
  }

  public MetricStorage getMetrics() {
    return metrics.getOrCompute();
  }

  public ComplexityData getCognitiveComplexityData() {
    return cognitiveComplexityData.getOrCompute();
  }

  public ComplexityData getCyclomaticComplexityData() {
    return cyclomaticComplexityData.getOrCompute();
  }

  public DiagnosticIgnoranceComputer.Data getDiagnosticIgnorance() {
    return diagnosticIgnoranceData.getOrCompute();
  }

  public ModuleType getModuleType() {
    return moduleType.getOrCompute();
  }

  /**
   * Тип модуля с учётом путей частичной выгрузки Designer или EDT без метаданных.
   */
  public ModuleType getModuleTypeWithExportPath() {
    var type = getModuleType();
    var path = getUri().getPath();
    if (type != ModuleType.UNKNOWN || path == null) {
      return type;
    }
    return EXPORT_PATHS.entrySet().stream()
      .filter(entry -> entry.getValue().matcher(path).find())
      .map(Map.Entry::getKey)
      .findFirst().orElse(type);
  }

  private static Pattern exportPath(ModuleType module) {
    var groups = Arrays.stream(MDOType.values())
      .filter(owner -> ModuleType.byMDOType(owner).contains(module))
      .map(owner -> Pattern.quote(owner.groupName()))
      .collect(Collectors.joining("|"));
    var ext = module == ModuleType.FormModule ? "(?:Ext/Form/)?" : "(?:Ext/)?";
    return Pattern.compile("/(?:" + groups + ")/[^/]+/" + ext + Pattern.quote(module.getFileName()) + "$",
      Pattern.CASE_INSENSITIVE);
  }

  public SupportVariant getSupportVariant() {
    return getMdObject().map(MD::getSupportVariant).orElse(SupportVariant.NONE);
  }

  public Optional<MD> getMdObject() {
    return mdObject.getOrCompute();
  }

  /**
   * Возвращает строковое представление ссылки связанного с объектом объекта метаданных 1С либо строку URI для
   * остальных случаев
   *
   * @return Строковое представление ссылки
   */
  public String getMdoRef() {
    return mdoRef.getOrCompute();
  }

  public List<SDBLTokenizer> getQueries() {
    return queries.getOrCompute();
  }

  public List<Diagnostic> getDiagnostics() {
    return diagnostics.getOrCompute();
  }

  /**
   * Сбрасывает закэшированные диагностики. Нужно, когда внешний триггер
   * (например, регистрация конфигурационных типов) меняет результат
   * вычисления диагностик, а содержимое документа не поменялось.
   */
  public void clearDiagnostics() {
    diagnosticsLock.lock();
    try {
      diagnostics.clear();
    } finally {
      diagnosticsLock.unlock();
    }
  }

  public List<Diagnostic> getComputedDiagnostics() {
    return Optional
      .ofNullable(diagnostics.get())
      .orElseGet(Collections::emptyList);
  }

  public void freezeComputedData() {
    isComputedDataFrozen = true;
  }

  public void unfreezeComputedData() {
    isComputedDataFrozen = false;
  }

  DocumentState getState() {
    return state;
  }

  void setState(DocumentState state) {
    this.state = state;
  }

  boolean isOpened() {
    return opened;
  }

  void setOpened(boolean opened) {
    this.opened = opened;
  }

  protected void rebuild(String content, int version) {
    acquireLocks();

    try {

      var fingerprint = contentFingerprint(content);
      var contentChanged = !Arrays.equals(fingerprint, contentFingerprint);

      boolean versionMatches = version == this.version && version != 0;

      if (versionMatches && (this.content != null)) {
        // Содержимое не применяется — дерево остаётся прежним. Значит и отпечаток обязан
        // описывать его, а не то, что пришло: иначе следующий разбор того же текста счёл бы
        // документ неизменившимся, и записи, построенные по прежнему дереву, остались бы жить.
        contentChangedOnLastRebuild = false;
        clearDependantData();
        return;
      }

      // Заморозка — политика («этот документ не редактируют, его вторичные данные держим»),
      // а изменение содержимого — факт. Факт сильнее: замороженным остаётся документ, который
      // после наполнения области перечитали из-за правки файла на диске, и его прежние
      // диагностики с метриками посчитаны уже по другому тексту.
      if (!isComputedDataFrozen || contentChanged) {
        clearSecondaryData();
      }

      this.content = content;
      if (tokenizer != null) {
        tokenizer.rebuild(content);
      } else {
        tokenizer = new BSLTokenizer(content);
      }
      this.version = version;
      // Перечитывание того же текста — документ освобождали, а теперь он снова нужен проходу
      // доразрешения или пакетному анализу — дерева не меняет: строить его заново значило бы
      // повторить заметную долю всего разбора ради того же результата. Устаревшее дерево
      // по прежнему тексту перестраивается отдельно (isSymbolTreeStale, rebuildSymbolTree).
      if (contentChanged) {
        replaceSymbolTree();
      }

      // Отпечаток запоминается последним, когда содержимое уже применено и дерево построено:
      // сорвавшийся разбор не должен выглядеть состоявшимся, иначе повторная попытка сочтёт
      // текст прежним и работу не переделает.
      contentFingerprint = fingerprint;
      contentChangedOnLastRebuild = contentChanged;

    } finally {
      releaseLocks();
    }

  }

  /**
   * Отпечаток содержимого — криптографическая свёртка текста.
   * <p>
   * Разрядность здесь важна: по совпадению отпечатков документ считается неизменившимся
   * и сохраняет посчитанные по нему записи. У {@code String.hashCode()} всего 32 бита, и
   * совпадения у него не редкость, а конструируемое свойство — {@code "Aa"} и {@code "BB"}
   * равны по нему при равной длине. Ошибка в эту сторону тихая: правку не заметят, и
   * записи останутся от прежнего текста.
   *
   * @param content содержимое документа.
   * @return отпечаток.
   */
  private static byte[] contentFingerprint(String content) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      // SHA-256 обязателен для любой реализации Java, поэтому сюда попасть нельзя.
      throw new IllegalStateException(e);
    }
    // Свёртываются сами кодовые единицы UTF-16, кусками: перекодирование всего текста
    // в UTF-8 обходилось дороже самой свёртки.
    var chars = new char[FINGERPRINT_CHUNK];
    var bytes = new byte[FINGERPRINT_CHUNK * Character.BYTES];
    var length = content.length();
    for (var from = 0; from < length; from += FINGERPRINT_CHUNK) {
      var count = Math.min(FINGERPRINT_CHUNK, length - from);
      content.getChars(from, from + count, chars, 0);
      for (var i = 0; i < count; i++) {
        bytes[Character.BYTES * i] = (byte) (chars[i] >> Byte.SIZE);
        bytes[Character.BYTES * i + 1] = (byte) chars[i];
      }
      digest.update(bytes, 0, Character.BYTES * count);
    }
    return digest.digest();
  }

  /**
   * Перестроить документ по содержимому его файла.
   *
   * @return {@code true}, если файл прочитан; {@code false}, если прочитать его не удалось
   *     и документ не изменился.
   */
  protected boolean rebuildFromFileSystem() {
    try {
      // Не Files.readString: тот бросает на байтах, недопустимых в UTF-8, и модуль в другой
      // кодировке не загрузился бы вовсе. Конструктор строки заменяет их символом-заменителем.
      var newContent = new String(Files.readAllBytes(Path.of(uri)), StandardCharsets.UTF_8);
      rebuild(newContent, 0);
      return true;
    } catch (NoSuchFileException e) {
      // Файл удалили раньше, чем до него дошло чтение: временный файл, удалённый каталог.
      // Это не сбой сервера — документ просто остаётся без текста.
      LOGGER.debug("Can't rebuild content from uri, file is gone: {}", uri, e);
      return false;
    } catch (IOException | IllegalArgumentException e) {
      LOGGER.error("Can't rebuild content from uri", e);
      return false;
    }
  }

  protected void clearSecondaryData() {
    acquireLocks();

    try {

      content = null;
      contentList.clear();
      tokenizer = null;
      queries.clear();
      moduleType.clear();
      clearDependantData();

      if (!isComputedDataFrozen) {
        cognitiveComplexityData.clear();
        cyclomaticComplexityData.clear();
        metrics.clear();
        diagnosticIgnoranceData.clear();
      }
    } finally {
      releaseLocks();
    }
  }

  /**
   * Пересчитать привязку документа к метаданным конфигурации — тип модуля, объект метаданных и
   * ссылку на него — и то, что от неё зависит, не разбирая текст заново.
   * <p>
   * Дерево символов строится заново по уже разобранному тексту: от привязки зависят имя модуля
   * и вид методов. Вместе с ним забываются диагностики и сложности, посчитанные по прежним
   * символам. Если текста у документа нет, дерево не перестроить — тогда забывается отпечаток
   * содержимого, и следующий разбор даже того же текста считается правкой.
   *
   * @return {@code true}, если дерево символов построено заново.
   */
  protected boolean rebindToConfiguration() {
    acquireLocks();

    try {
      moduleType.clear();
      mdObject.clear();
      mdoRef.clear();
      clearDependantData();
      cognitiveComplexityData.clear();
      cyclomaticComplexityData.clear();
      if (tokenizer == null) {
        contentFingerprint = null;
        return false;
      }
      symbolTree.set(computeSymbolTree());
      return true;
    } finally {
      releaseLocks();
    }
  }

  /**
   * Построить дерево символов заново по уже разобранному тексту, не меняя самого текста.
   * Вместе с деревом забываются диагностики и сложность, посчитанные по прежним символам.
   * <p>
   * Документ должен быть разобран: без текста строить дерево не по чему.
   */
  protected void rebuildSymbolTree() {
    acquireLocks();

    try {
      replaceSymbolTree();
    } finally {
      releaseLocks();
    }
  }

  /**
   * Устарело ли построенное дерево символов: классификаторы отвечают о методах и голых
   * присваиваниях документа иначе, чем при его построении, — их ответы держатся на членах
   * чужих модулей, — и построение заново по тому же тексту дало бы другое дерево. Дерево,
   * которое ещё не строилось, устаревшим не считается.
   *
   * @return {@code true}, если дерево построено и устарело.
   */
  @Locked("computeLock")
  public boolean isSymbolTreeStale() {
    return symbolTree.get().getBasis() != SymbolTree.Basis.NONE && !isSymbolTreeUpToDate();
  }

  /**
   * Строит дерево символов заново и забывает посчитанное по символам прежнего: диагностики и
   * сложность методов. Сложность хранится по символам, а вид символа входит в его равенство,
   * поэтому у метода, ставшего обработчиком события, посчитанная сложность не нашлась бы.
   * Замороженный документ, перечитанный с тем же текстом, иначе этого не сбрасывает.
   * <p>
   * Убедитесь, что локи установлены корректно перед вызовом метода.
   */
  private void replaceSymbolTree() {
    symbolTree.set(computeSymbolTree());
    clearDependantData();
    cognitiveComplexityData.clear();
    cyclomaticComplexityData.clear();
  }

  /**
   * Убедитесь, что локи установлены корректно перед вызовом метода.
   */
  private void clearDependantData() {
    diagnostics.clear();
  }

  private void acquireLocks() {
    diagnosticsLock.lock();
    computeLock.lock();
  }

  private void releaseLocks() {
    computeLock.unlock();
    diagnosticsLock.unlock();
  }

  private static FileType computeFileType(URI uri) {
    String uriPath = uri.getPath();
    if (uriPath == null) {
      return FileType.BSL;
    }

    FileType fileTypeFromUri;
    try {
      fileTypeFromUri = FileType.valueOf(
        FilenameUtils.getExtension(uriPath).toUpperCase(Locale.ENGLISH)
      );
    } catch (IllegalArgumentException ignored) {
      fileTypeFromUri = FileType.BSL;
    }

    return fileTypeFromUri;
  }

  private String[] computeContentList() {
    return CONTENT_SPLIT_PATTERN.split(getContent(), -1);
  }

  private BSLTokenizer requireTokenizer() {
    if (tokenizer == null) {
      throw new DocumentContentUnavailableException(uri);
    }
    return tokenizer;
  }

  private SymbolTree computeSymbolTree() {
    return new SymbolTreeComputer(this, selfMemberClassifier, eventHandlerClassifier).compute();
  }

  private boolean isSymbolTreeUpToDate() {
    return new SymbolTreeComputer(this, selfMemberClassifier, eventHandlerClassifier).isUpToDate(symbolTree.get());
  }


  private ModuleType computeModuleType() {
    var fromConfiguration = context.getConfiguration().getModuleTypeByURI(uri);
    if (fromConfiguration != ModuleType.UNKNOWN) {
      return fromConfiguration;
    }
    return oScriptModuleTypeResolver.resolve(uri).orElse(fromConfiguration);
  }

  private Optional<MD> computeMdObject() {
    return getServerContext().getConfiguration().findChild(getUri());
  }

  private String computeMdoRef() {
    return MdoRefBuilder.getMdoRef(this);
  }

  private ComplexityData computeCognitiveComplexity() {
    Computer<ComplexityData> cognitiveComplexityComputer = cognitiveComplexityComputerProvider.getObject(this);
    return cognitiveComplexityComputer.compute();
  }

  private ComplexityData computeCyclomaticComplexity() {
    Computer<ComplexityData> cyclomaticComplexityComputer = cyclomaticComplexityComputerProvider.getObject(this);
    return cyclomaticComplexityComputer.compute();
  }

  private MetricStorage computeMetrics() {
    var metricsTemp = new MetricStorage();
    final List<MethodSymbol> methodsUnboxed = symbolTree.get().getMethods();

    metricsTemp.setFunctions(Math.toIntExact(methodsUnboxed.stream().filter(MethodSymbol::isFunction).count()));
    metricsTemp.setProcedures(methodsUnboxed.size() - metricsTemp.getFunctions());

    int[] nclocData = getTokensFromDefaultChannel().stream()
      .mapToInt(Token::getLine)
      .distinct().toArray();
    metricsTemp.setNclocData(nclocData);
    metricsTemp.setNcloc(nclocData.length);

    int lines;
    final List<Token> tokensUnboxed = getTokens();
    if (tokensUnboxed.isEmpty()) {
      lines = 0;
    } else {
      lines = tokensUnboxed.getLast().getLine();
    }
    metricsTemp.setLines(lines);

    int comments = (int) getComments()
      .stream()
      .map(Token::getLine)
      .distinct()
      .count();
    metricsTemp.setComments(comments);

    int statements = Trees.findAllRuleNodes(getAst(), BSLParser.RULE_statement).size();
    metricsTemp.setStatements(statements);

    metricsTemp.setCognitiveComplexity(getCognitiveComplexityData().fileComplexity());
    metricsTemp.setCyclomaticComplexity(getCyclomaticComplexityData().fileComplexity());

    return metricsTemp;
  }

  private DiagnosticIgnoranceComputer.Data computeDiagnosticIgnorance() {
    Computer<DiagnosticIgnoranceComputer.Data> diagnosticIgnoranceComputer = new DiagnosticIgnoranceComputer(this);
    return diagnosticIgnoranceComputer.compute();
  }

  private List<Diagnostic> computeDiagnostics() {
    return diagnosticComputer.compute(this);
  }

  private List<SDBLTokenizer> computeQueries() {
    return (new QueryComputer(this)).compute();
  }

  @Override
  public int compareTo(DocumentContext other) {
    return Comparator.comparing(DocumentContext::getUri)
      .thenComparing(DocumentContext::getVersion)
      .compare(this, other);
  }
}
