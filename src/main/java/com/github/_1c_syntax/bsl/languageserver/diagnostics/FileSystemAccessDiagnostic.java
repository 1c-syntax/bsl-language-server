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

import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticParameter;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticScope;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticSeverity;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticTag;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticType;
import com.github._1c_syntax.bsl.languageserver.types.TypeService;
import com.github._1c_syntax.bsl.languageserver.types.model.MemberKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeKind;
import com.github._1c_syntax.bsl.languageserver.types.model.TypeSet;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.bsl.Constructors;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.utils.CaseInsensitivePattern;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Map.entry;

@DiagnosticMetadata(
  type = DiagnosticType.VULNERABILITY,
  severity = DiagnosticSeverity.MAJOR,
  minutesToFix = 3,
  tags = {
    DiagnosticTag.SUSPICIOUS
  },
  scope = DiagnosticScope.BSL,
  activatedByDefault = false
)
public class FileSystemAccessDiagnostic extends AbstractFindMethodDiagnostic {
  public static final String NEW_EXPRESSION = "File|Файл|xBase|HTMLWriter|ЗаписьHTML|HTMLReader|ЧтениеHTML" +
    "|FastInfosetReader|ЧтениеFastInfoset|FastInfosetWriter|ЗаписьFastInfoset|XSLTransform|ПреобразованиеXSL" +
    "|ZipFileWriter|ЗаписьZipФайла|ZipFileReader|ЧтениеZipФайла|TextReader|ЧтениеТекста|TextWriter|ЗаписьТекста" +
    "|TextExtraction|ИзвлечениеТекста|BinaryData|ДвоичныеДанные|FileStream|ФайловыйПоток" +
    "|FileStreamsManager|МенеджерФайловыхПотоков|DataWriter|ЗаписьДанных|DataReader|ЧтениеДанных";

  public static final String GLOBAL_METHODS = "ЗначениеВФайл|ValueToFile|КопироватьФайл|FileCopy" +
    "|ОбъединитьФайлы|MergeFiles|ПереместитьФайл|MoveFile|РазделитьФайл|SplitFile|СоздатьКаталог|CreateDirectory|" +
    "УдалитьФайлы|DeleteFiles|КаталогПрограммы|BinDir|КаталогВременныхФайлов|TempFilesDir" +
    "|КаталогДокументов|DocumentsDir|РабочийКаталогДанныхПользователя|UserDataWorkDir" +
    "|НачатьПодключениеРасширенияРаботыСФайлами|BeginAttachingFileSystemExtension" +
    "|НачатьУстановкуРасширенияРаботыСФайлами|BeginInstallFileSystemExtension" +
    "|УстановитьРасширениеРаботыСФайлами|InstallFileSystemExtension" +
    "|УстановитьРасширениеРаботыСФайламиАсинх|InstallFileSystemExtensionAsync" +
    "|ПодключитьРасширениеРаботыСФайламиАсинх|AttachFileSystemExtensionAsync|" +
    "КаталогВременныхФайловАсинх|TempFilesDirAsync|КаталогДокументовАсинх|DocumentsDirAsync" +
    "|НачатьПолучениеКаталогаВременныхФайлов|BeginGettingTempFilesDir" +
    "|НачатьПолучениеКаталогаДокументов|BeginGettingDocumentsDir" +
    "|НачатьПолучениеРабочегоКаталогаДанныхПользователя|BeginGettingUserDataWorkDir" +
    "|РабочийКаталогДанныхПользователяАсинх|UserDataWorkDirAsync" +
    "|КопироватьФайлАсинх|CopyFileAsync|НайтиФайлыАсинх|FindFilesAsync|НачатьКопированиеФайла|BeginCopyingFile" +
    "|НачатьПеремещениеФайла|BeginMovingFile|НачатьПоискФайлов|BeginFindingFiles" +
    "|НачатьСозданиеДвоичныхДанныхИзФайла|BeginCreateBinaryDataFromFile" +
    "|НачатьСозданиеКаталога|BeginCreatingDirectory" +
    "|НачатьУдалениеФайлов|BeginDeletingFiles|ПереместитьФайлАсинх|MoveFileAsync" +
    "|СоздатьДвоичныеДанныеИзФайлаАсинх|CreateBinaryDataFromFileAsync|СоздатьКаталогАсинх|CreateDirectoryAsync" +
    "|УдалитьФайлыАсинх|DeleteFilesAsync";
  private static final Pattern GLOBAL_METHODS_PATTERN = getPattern(GLOBAL_METHODS);

  private static final Set<String> OPEN_FILE = names("ОткрытьФайл OpenFile");
  private static final String READ_WRITE = "Прочитать Read Записать Write";
  private static final String WRITE_ASYNC = " ЗаписатьАсинх WriteAsync";
  private static final Set<String> READ_WRITE_WITH_ASYNC = names(READ_WRITE + WRITE_ASYNC + " ПрочитатьАсинх ReadAsync");
  // Ключи типов — канонические имена реестра, алиасы методов включены в предварительный фильтр.
  private static final Map<String, Set<String>> FILE_METHODS = Map.ofEntries(
    entry("файл", names("""
      Существует Exists СуществуетАсинх ExistsAsync НачатьПроверкуСуществования BeginCheckingExistence
      Размер Size РазмерАсинх SizeAsync НачатьПолучениеРазмера BeginGettingSize
      ЭтоФайл IsFile ЭтоФайлАсинх IsFileAsync НачатьПроверкуЭтоФайл BeginCheckingIsFile
      ЭтоКаталог IsDirectory ЭтоКаталогАсинх IsDirectoryAsync НачатьПроверкуЭтоКаталог BeginCheckingIsDirectory
      ПолучитьТолькоЧтение GetReadOnly ПолучитьТолькоЧтениеАсинх GetReadOnlyAsync
      НачатьПолучениеТолькоЧтения BeginGettingReadOnly УстановитьТолькоЧтение SetReadOnly
      УстановитьТолькоЧтениеАсинх SetReadOnlyAsync НачатьУстановкуТолькоЧтения BeginSettingReadOnly
      ПолучитьНевидимость GetHidden ПолучитьНевидимостьАсинх GetHiddenAsync
      НачатьПолучениеНевидимости BeginGettingHidden УстановитьНевидимость SetHidden
      УстановитьНевидимостьАсинх SetHiddenAsync НачатьУстановкуНевидимости BeginSettingHidden
      ПолучитьВремяИзменения GetModificationTime ПолучитьВремяИзмененияАсинх GetModificationTimeAsync
      НачатьПолучениеВремениИзменения BeginGettingModificationTime УстановитьВремяИзменения SetModificationTime
      УстановитьВремяИзмененияАсинх SetModificationTimeAsync НачатьУстановкуВремениИзменения BeginSettingModificationTime
      ПолучитьУниверсальноеВремяИзменения GetModificationUniversalTime
      ПолучитьУниверсальноеВремяИзмененияАсинх GetModificationUniversalTimeAsync
      НачатьПолучениеУниверсальногоВремениИзменения BeginGettingModificationUniversalTime
      УстановитьУниверсальноеВремяИзменения SetModificationUniversalTime
      УстановитьУниверсальноеВремяИзмененияАсинх SetModificationUniversalTimeAsync
      НачатьУстановкуУниверсальногоВремениИзменения BeginSettingModificationUniversalTime
      """)),
    entry("записьhtml", OPEN_FILE),
    entry("чтениеhtml", OPEN_FILE),
    entry("записьxml", OPEN_FILE),
    entry("чтениеxml", OPEN_FILE),
    entry("записьjson", OPEN_FILE),
    entry("чтениеjson", OPEN_FILE),
    entry("записьfastinfoset", OPEN_FILE),
    entry("чтениеfastinfoset", OPEN_FILE),
    entry("записьzipфайла", names("Добавить Add")),
    entry("чтениеzipфайла", names("Извлечь Extract ИзвлечьВсе ExtractAll")),
    entry("xbase", names("ОткрытьФайл OpenFile СоздатьФайл CreateFile СоздатьИндексныйФайл CreateIndex "
      + "Записать Save ОчиститьФайл Zap Переиндексировать Reindex Сжать Pack")),
    entry("извлечениетекста", names("Записать Write")),
    entry("преобразованиеxsl", names("ЗагрузитьТаблицуСтилейXSLИзФайла LoadXSLStylesheetFromFile")),
    entry("файловыйпоток", names("""
      Прочитать Read ПрочитатьАсинх ReadAsync НачатьЧтение BeginRead
      Записать Write ЗаписатьАсинх WriteAsync НачатьЗапись BeginWrite
      КопироватьВ CopyTo КопироватьВАсинх CopyToAsync НачатьКопированиеВ BeginCopyTo
      УстановитьРазмер SetSize УстановитьРазмерАсинх SetSizeAsync НачатьУстановкуРазмера BeginSetSize
      СброситьБуферы Flush СброситьБуферыАсинх FlushAsync НачатьСбросБуферов BeginFlush
      Размер Size РазмерАсинх SizeAsync НачатьПолучениеРазмера BeginGetSize
      """)),
    entry("менеджерфайловыхпотоков", names("""
      Открыть Open ОткрытьАсинх OpenAsync НачатьОткрытие BeginOpen
      ОткрытьДляЧтения OpenForRead ОткрытьДляЧтенияАсинх OpenForReadAsync НачатьОткрытиеДляЧтения BeginOpenForRead
      ОткрытьДляЗаписи OpenForWrite ОткрытьДляЗаписиАсинх OpenForWriteAsync НачатьОткрытиеДляЗаписи BeginOpenForWrite
      ОткрытьДляДописывания OpenForAppend ОткрытьДляДописыванияАсинх OpenForAppendAsync
      НачатьОткрытиеДляДописывания BeginOpenForAppend
      Создать Create СоздатьАсинх CreateAsync НачатьСоздание BeginCreate
      СоздатьВременныйФайл CreateTempFile СоздатьВременныйФайлАсинх CreateTempFileAsync
      НачатьСозданиеВременногоФайла BeginCreateTempFile
      """))
  );
  private static final Set<String> OPEN = names("Открыть Open");
  private static final Set<String> BEGIN_WRITE = names("НачатьЗапись BeginWrite");
  // У этих методов один и тот же член принимает путь или поток.
  private static final Map<String, Set<String>> FILE_OR_STREAM_METHODS = Map.ofEntries(
    entry("двоичныеданные", names("Записать Write ЗаписатьАсинх WriteAsync НачатьЗапись BeginWrite")),
    entry("текстовыйдокумент", READ_WRITE_WITH_ASYNC),
    entry("табличныйдокумент", names(READ_WRITE + WRITE_ASYNC)),
    entry("графическаясхема", READ_WRITE_WITH_ASYNC),
    entry("географическаясхема", names(READ_WRITE)),
    entry("картинка", names("Записать Write")),
    entry("записьтекста", OPEN),
    entry("чтениетекста", OPEN),
    entry("записьzipфайла", OPEN),
    entry("чтениеzipфайла", OPEN)
  );
  private static final Set<String> FILE_METHOD_NAMES = Stream.concat(
    FILE_METHODS.values().stream(), FILE_OR_STREAM_METHODS.values().stream())
    .flatMap(Set::stream)
    .collect(Collectors.toUnmodifiableSet());

  private final TypeService typeService;

  @DiagnosticParameter(
    type = String.class,
    defaultValue = GLOBAL_METHODS
  )
  private String globalMethods = GLOBAL_METHODS;

  @DiagnosticParameter(
    type = String.class,
    defaultValue = NEW_EXPRESSION
  )
  private String newExpression = NEW_EXPRESSION;
  private Pattern newExpressionPattern = getPattern(newExpression);

  public FileSystemAccessDiagnostic(TypeService typeService) {
    super(GLOBAL_METHODS_PATTERN);
    this.typeService = typeService;
  }

  private static Pattern getPattern(String expression) {
    return CaseInsensitivePattern.compile(expression);
  }

  private static Set<String> names(String aliases) {
    return Set.of(aliases.strip().toLowerCase(Locale.ROOT).split("\\s+"));
  }

  @Override
  public void configure(Map<String, Object> configuration) {
    super.configure(configuration);
    setMethodPattern(getPattern(globalMethods));
    newExpressionPattern = getPattern(newExpression);
  }

  @Override
  public ParseTree visitMethodCall(BSLParser.MethodCallContext ctx) {
    var methodName = ctx.methodName();
    var identifier = methodName == null ? null : methodName.IDENTIFIER();
    if (identifier != null) {
      var qualifier = qualifier(ctx);
      var qualifiedName = qualifier == null ? "" : qualifier.getText() + "." + identifier.getText();
      if (qualifier != null && getMethodPattern().matcher(qualifiedName).matches()) {
        diagnosticStorage.addDiagnostic(methodName, info.getResourceString("configuredMethodMessage", qualifiedName));
      } else {
        checkPlatformMethod(identifier);
      }
    }
    return visitChildren(ctx);
  }

  /** Имя в начале простого доступа `Имя.Метод()`, в операторе или в выражении. */
  private static @Nullable TerminalNode qualifier(BSLParser.MethodCallContext ctx) {
    if (!(ctx.getParent() instanceof BSLParser.AccessCallContext access)) {
      return null;
    }
    if (access.getParent() instanceof BSLParser.CallStatementContext statement) {
      return statement.modifier().isEmpty() ? statement.IDENTIFIER() : null;
    }
    if (access.getParent() instanceof BSLParser.ModifierContext modifier) {
      return switch (modifier.getParent()) {
        case BSLParser.ComplexIdentifierContext expression when expression.modifier(0) == modifier ->
          expression.IDENTIFIER();
        case BSLParser.CallStatementContext statement when statement.modifier(0) == modifier ->
          statement.IDENTIFIER();
        default -> null;
      };
    }
    return null;
  }

  private void checkPlatformMethod(TerminalNode identifier) {
    var name = identifier.getText().toLowerCase(Locale.ROOT);
    if (!FILE_METHOD_NAMES.contains(name)) {
      return;
    }
    var receiverTypes = typeService.receiverTypesAt(documentContext, Ranges.create(identifier).getStart());
    if (receiverTypes.size() != 1 || receiverTypes.hasUnknownAlternative()) {
      return;
    }
    var receiver = receiverTypes.refs().iterator().next();
    if (receiver.kind() != TypeKind.PLATFORM) {
      return;
    }
    var typeName = receiver.canonicalKey();
    var isDirect = FILE_METHODS.getOrDefault(typeName, Set.of()).contains(name);
    var isOverloaded = FILE_OR_STREAM_METHODS.getOrDefault(typeName, Set.of()).contains(name);
    if (!isDirect && !isOverloaded) {
      return;
    }
    var targets = isDirect
      ? typeService.accessTargetsAt(documentContext, identifier, null)
      : typeService.membersAt(documentContext, identifier);
    var argumentIndex = BEGIN_WRITE.contains(name) ? 1 : 0;
    var fileMethod = targets.stream()
      .anyMatch(target -> receiver.equals(target.owner())
        && target.descriptor().kind() == MemberKind.METHOD
        && target.descriptor().sourceSymbol() == null
        && (isDirect || hasFileArgument(target.argTypes(), argumentIndex)));
    if (fileMethod) {
      var language = documentContext.getServerContext().getLanguageServerConfiguration().getLanguage();
      diagnosticStorage.addDiagnostic(Ranges.create(identifier), info.getResourceString("platformMethodMessage",
        typeService.displayName(receiver, language), identifier.getText()));
    }
  }

  private static boolean hasFileArgument(List<TypeSet> arguments, int index) {
    if (index >= arguments.size()) {
      return false;
    }
    var types = arguments.get(index);
    return !types.isEmpty() && !types.hasUnknownAlternative() && types.refs().stream().allMatch(ref ->
      (ref.kind() == TypeKind.PRIMITIVE && ref.canonicalKey().equals("строка"))
        || (ref.kind() == TypeKind.PLATFORM && ref.canonicalKey().equals("файловыйпоток")));
  }

  @Override
  public ParseTree visitNewExpression(BSLParser.NewExpressionContext ctx) {
    Constructors.typeName(ctx).ifPresent((String typeName) -> {
      var matcherTypeName = newExpressionPattern.matcher(typeName);
      if (matcherTypeName.matches()) {
        diagnosticStorage.addDiagnostic(ctx);
      }
    });
    return super.visitNewExpression(ctx);
  }
}
