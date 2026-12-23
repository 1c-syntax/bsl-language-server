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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github._1c_syntax.bsl.languageserver.context.computer.MethodSymbolComputer;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextContentChangedEvent;
import com.github._1c_syntax.bsl.languageserver.context.events.DocumentContextSymbolTreeRebuiltEvent;
import com.github._1c_syntax.bsl.languageserver.context.symbol.EventHandlerClassifier;
import com.github._1c_syntax.bsl.languageserver.context.symbol.EventMethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.MethodSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.RegionSymbol;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SelfMemberClassifier;
import com.github._1c_syntax.bsl.languageserver.context.symbol.SymbolTree;
import com.github._1c_syntax.bsl.languageserver.context.symbol.VariableSymbol;
import com.github._1c_syntax.bsl.languageserver.util.CleanupContextBeforeClassAndAfterEachTestMethod;
import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import lombok.SneakyThrows;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEvent;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@CleanupContextBeforeClassAndAfterEachTestMethod
@RecordApplicationEvents
class DocumentContextTest {

  @Autowired
  private ApplicationEvents applicationEvents;

  @Test
  void testRebuild() throws IOException {

    var documentContext = getDocumentContext("./src/test/resources/context/DocumentContextRebuildFirstTest.bsl");
    assertThat(documentContext.getTokens()).hasSize(39);

    File file = new File("./src/test/resources/context/DocumentContextRebuildSecondTest.bsl");
    String fileContent = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
    documentContext.rebuild(fileContent, documentContext.getVersion() + 1);
    assertThat(documentContext.getTokens()).hasSize(16);
  }

  @Test
  void rereadingSameContentIsNotAChange() {
    // given
    var documentContext = getDocumentContext();
    var content = documentContext.getContent();

    // when: тот же самый текст разобран заново — так бывает после освобождения
    // вторичных данных, когда документ понадобился снова.
    documentContext.rebuild(content, documentContext.getVersion() + 1);

    // then
    assertThat(documentContext.isContentChangedOnLastRebuild()).isFalse();
  }

  @Test
  void rereadingSameContentKeepsSymbolTree() {
    // given: документ освобождён — так бывает, когда он больше не нужен
    var documentContext = getDocumentContext();
    var content = documentContext.getContent();
    var symbolTree = documentContext.getSymbolTree();
    documentContext.clearSecondaryData();

    // when: тот же текст понадобился снова
    documentContext.rebuild(content, documentContext.getVersion() + 1);

    // then: дерево то же самое, а текст снова разобран
    assertThat(documentContext.getSymbolTree()).isSameAs(symbolTree);
    assertThat(documentContext.getAst()).isNotNull();
  }

  @Test
  void rebuildWithOtherContentBuildsNewSymbolTree() {
    // given
    var documentContext = getDocumentContext();
    var symbolTree = documentContext.getSymbolTree();

    // when
    documentContext.rebuild(documentContext.getContent() + "\nПроцедура Ещё() КонецПроцедуры",
      documentContext.getVersion() + 1);

    // then
    assertThat(documentContext.getSymbolTree()).isNotSameAs(symbolTree);
    assertThat(documentContext.getSymbolTree().getMethodSymbol("Ещё")).isPresent();
  }

  @Test
  void rereadingSameContentWhenMethodIsClassifiedOtherwiseRebuildsSymbolTree() throws IllegalAccessException {
    // given: после построения дерева методы модуля стали обработчиками событий — например,
    // у типа модуля зарегистрировали события
    var documentContext = getDocumentContext();
    var symbolTree = documentContext.getSymbolTree();
    EventHandlerClassifier everyMethodIsHandler = (document, name) -> true;
    FieldUtils.writeField(documentContext, "eventHandlerClassifier", everyMethodIsHandler, true);

    // when
    reread(documentContext);

    // then
    assertThat(documentContext.getSymbolTree()).isNotSameAs(symbolTree);
    assertThat(documentContext.getSymbolTree().getMethods())
      .isNotEmpty()
      .allMatch(EventMethodSymbol.class::isInstance);
  }

  @Test
  void rereadingSameContentWhenAssignmentBecomesSelfPropertyRebuildsSymbolTree() throws IllegalAccessException {
    // given: голое присваивание «А = 0» завело переменную, а потом у своего типа модуля
    // появился реквизит А
    var documentContext = getDocumentContext();
    var symbolTree = documentContext.getSymbolTree();
    assertThat(symbolTree.getVariables()).extracting(VariableSymbol::getName).contains("А");
    SelfMemberClassifier nameIsSelfProperty = (document, name) -> "А".equals(name);
    FieldUtils.writeField(documentContext, "selfMemberClassifier", nameIsSelfProperty, true);

    // when
    reread(documentContext);

    // then: присваивание обращается к реквизиту, переменной нет
    assertThat(documentContext.getSymbolTree()).isNotSameAs(symbolTree);
    assertThat(documentContext.getSymbolTree().getVariables())
      .extracting(VariableSymbol::getName)
      .doesNotContain("А");
  }

  @Test
  void refreshedSymbolTreeGetsComplexityOfItsOwnMethods() throws IllegalAccessException {
    // given: сложность посчитана по дереву, а потом методы модуля стали обработчиками событий
    var documentContext = getDocumentContext();
    documentContext.getCognitiveComplexityData();
    documentContext.getCyclomaticComplexityData();
    EventHandlerClassifier everyMethodIsHandler = (document, name) -> true;
    FieldUtils.writeField(documentContext, "eventHandlerClassifier", everyMethodIsHandler, true);

    // when: дерево перепроверено и построено заново по тому же тексту
    assertThat(documentContext.getServerContext().refreshSymbolTree(documentContext.getUri())).isTrue();

    // then: сложность есть у методов нового дерева
    assertComplexityCoversMethodsOf(documentContext);
  }

  @Test
  void failedSymbolTreeRebuildOnRereadFromDiskIsRetriedByNextReread() throws IllegalAccessException {
    // given: документ освобождён, его дерево устарело, а построение нового дерева при
    // перечитывании с диска упало
    var documentContext = getDocumentContext();
    var serverContext = documentContext.getServerContext();
    documentContext.getSymbolTree();
    serverContext.tryClearDocument(documentContext);
    var newTreeFails = new AtomicBoolean(true);
    FieldUtils.writeField(documentContext, "eventHandlerClassifier",
      everyMethodIsHandlerButNewTreeFailsWhile(newTreeFails), true);
    assertThatThrownBy(() -> serverContext.rebuildDocument(documentContext))
      .isInstanceOf(IllegalStateException.class);

    // when: причина сбоя ушла, и документ перечитан с диска снова
    newTreeFails.set(false);
    serverContext.rebuildDocument(documentContext);

    // then: дерево построено заново
    assertThat(documentContext.getSymbolTree().getMethods())
      .isNotEmpty()
      .allMatch(EventMethodSymbol.class::isInstance);
  }

  @Test
  void failedSymbolTreeRefreshOfReleasedDocumentReleasesItsContent() throws IllegalAccessException {
    // given: документ освобождён, его дерево устарело, а построение нового дерева падает
    var documentContext = getDocumentContext();
    var serverContext = documentContext.getServerContext();
    documentContext.getSymbolTree();
    serverContext.tryClearDocument(documentContext);
    FieldUtils.writeField(documentContext, "eventHandlerClassifier",
      everyMethodIsHandlerButNewTreeFailsWhile(new AtomicBoolean(true)), true);

    // when: перепроверка перечитывает текст с диска и падает на построении дерева
    var uri = documentContext.getUri();
    assertThatThrownBy(() -> serverContext.refreshSymbolTree(uri))
      .isInstanceOf(IllegalStateException.class);

    // then: перечитанный ради неё текст снова освобождён
    assertThat(serverContext.getDocumentState(documentContext)).isEqualTo(DocumentState.WITHOUT_CONTENT);
    assertThat(FieldUtils.readField(documentContext, "content", true)).isNull();
  }

  @Test
  void frozenDocumentRereadThatRebuildsSymbolTreeGetsComplexityOfItsOwnMethods() throws IllegalAccessException {
    // given: у замороженного документа посчитана сложность, а потом методы модуля стали
    // обработчиками событий
    var documentContext = getDocumentContext();
    documentContext.getCognitiveComplexityData();
    documentContext.getCyclomaticComplexityData();
    documentContext.freezeComputedData();
    EventHandlerClassifier everyMethodIsHandler = (document, name) -> true;
    FieldUtils.writeField(documentContext, "eventHandlerClassifier", everyMethodIsHandler, true);

    // when: тот же текст перечитан, и дерево построено заново
    reread(documentContext);

    // then: сложность есть у методов нового дерева
    assertComplexityCoversMethodsOf(documentContext);
  }

  private static void assertComplexityCoversMethodsOf(DocumentContext documentContext) {
    var methods = documentContext.getSymbolTree().getMethods();
    assertThat(methods).isNotEmpty().allMatch(EventMethodSymbol.class::isInstance);
    assertThat(documentContext.getCognitiveComplexityData().methodsComplexity().keySet())
      .containsAll(methods);
    assertThat(documentContext.getCyclomaticComplexityData().methodsComplexity().keySet())
      .containsAll(methods);
  }

  @Test
  void rereadingSameContentThatRebuildsSymbolTreeIsTreeRebuildNotContentChange() throws IllegalAccessException {
    // given: голое присваивание «А = 0» завело переменную, а потом у своего типа модуля
    // появился реквизит А
    var documentContext = getDocumentContext();
    SelfMemberClassifier nameIsSelfProperty = (document, name) -> "А".equals(name);
    FieldUtils.writeField(documentContext, "selfMemberClassifier", nameIsSelfProperty, true);

    // when: тот же текст перечитан, и дерево построено заново
    applicationEvents.clear();
    reread(documentContext);

    // then: текст прежний, а дерево построено заново — символы уже не те, что были
    assertThat(documentEvents(documentContext))
      .hasSize(2)
      .satisfiesExactly(
        event -> assertThat(event)
          .isInstanceOfSatisfying(DocumentContextContentChangedEvent.class,
            changed -> assertThat(changed.isContentChanged()).isFalse()),
        event -> assertThat(event).isExactlyInstanceOf(DocumentContextSymbolTreeRebuiltEvent.class)
      );
  }

  @Test
  void rereadingSameContentWithUpToDateSymbolTreeIsNotTreeRebuild() {
    // given
    var documentContext = getDocumentContext();

    // when: тот же текст перечитан, дерево годно
    applicationEvents.clear();
    reread(documentContext);

    // then
    assertThat(documentEvents(documentContext))
      .noneMatch(DocumentContextSymbolTreeRebuiltEvent.class::isInstance);
  }

  @Test
  void contentChangeIsNotReportedAsTreeRebuild() throws IllegalAccessException {
    // given: дерево построено при других ответах классификатора
    var documentContext = getDocumentContext();
    SelfMemberClassifier nameIsSelfProperty = (document, name) -> "А".equals(name);
    FieldUtils.writeField(documentContext, "selfMemberClassifier", nameIsSelfProperty, true);

    // when: текст изменился
    applicationEvents.clear();
    documentContext.getServerContext().rebuildDocument(
      documentContext, documentContext.getContent() + "\n", documentContext.getVersion() + 1);

    // then: о новом дереве говорит изменение содержимого, перестройкой по тому же тексту это
    // не считается
    assertThat(documentEvents(documentContext))
      .hasSize(1)
      .first()
      .isInstanceOfSatisfying(DocumentContextContentChangedEvent.class,
        changed -> assertThat(changed.isContentChanged()).isTrue());
  }

  @Test
  void rereadingSameContentWhenNameIsNoLongerSelfPropertyRebuildsSymbolTree() throws IllegalAccessException {
    // given: дерево построено, когда А было реквизитом своего типа, — переменной у него нет,
    // и в самом дереве об этом имени ничего не сказано
    var documentContext = getDocumentContext();
    var content = documentContext.getContent() + "\n";
    var selfMemberClassifier = FieldUtils.readField(documentContext, "selfMemberClassifier", true);
    SelfMemberClassifier nameIsSelfProperty = (document, name) -> "А".equals(name);
    FieldUtils.writeField(documentContext, "selfMemberClassifier", nameIsSelfProperty, true);
    documentContext.rebuild(content, documentContext.getVersion() + 1);
    var symbolTree = documentContext.getSymbolTree();
    assertThat(symbolTree.getVariables()).extracting(VariableSymbol::getName).doesNotContain("А");
    FieldUtils.writeField(documentContext, "selfMemberClassifier", selfMemberClassifier, true);

    // when: реквизита больше нет
    reread(documentContext);

    // then
    assertThat(documentContext.getSymbolTree()).isNotSameAs(symbolTree);
    assertThat(documentContext.getSymbolTree().getVariables())
      .extracting(VariableSymbol::getName)
      .contains("А");
  }

  @Test
  void rereadingSameContentUnderOtherBindingRebuildsSymbolTree() throws IllegalAccessException {
    // given: дерево построено при другой привязке к метаданным — например, тип модуля стал
    // известен уже после разбора файла
    var documentContext = getDocumentContext();
    var symbolTree = documentContext.getSymbolTree();
    var basis = symbolTree.getBasis();
    FieldUtils.writeField(symbolTree, "basis",
      new SymbolTree.Basis(basis.moduleType(), "Другой.Объект", basis.bareSelfProperties()), true);

    // when
    reread(documentContext);

    // then
    assertThat(documentContext.getSymbolTree()).isNotSameAs(symbolTree);
  }

  @Test
  void firstBuildCountsAsChange() {
    // given, when
    var documentContext = getDocumentContext();

    // then: до первого разбора сравнивать не с чем, поэтому содержимое считается новым.
    assertThat(documentContext.isContentChangedOnLastRebuild()).isTrue();
  }

  @Test
  void rebuildWithOtherContentIsAChange() {
    // given
    var documentContext = getDocumentContext();

    // when
    documentContext.rebuild(documentContext.getContent() + "\nПроцедура Ещё() КонецПроцедуры",
      documentContext.getVersion() + 1);

    // then
    assertThat(documentContext.isContentChangedOnLastRebuild()).isTrue();
  }

  @Test
  void rebuildIsAChangeEvenWhenTextsCollideByLengthAndHash() {
    // given: два разных текста одинаковой длины, у которых совпадает String.hashCode() —
    // классическая пара "Aa" / "BB". Отпечаток, построенный на этом хэше, счёл бы правку
    // перечитыванием и оставил бы записи от прежнего текста.
    var documentContext = getDocumentContext();
    var first = "Процедура Aa() КонецПроцедуры";
    var second = "Процедура BB() КонецПроцедуры";
    assertThat(second).hasSameSizeAs(first);
    assertThat(second.hashCode()).isEqualTo(first.hashCode());
    documentContext.rebuild(first, documentContext.getVersion() + 1);

    // when
    documentContext.rebuild(second, documentContext.getVersion() + 1);

    // then
    assertThat(documentContext.isContentChangedOnLastRebuild()).isTrue();
  }

  @Test
  void rebuildIsAChangeWhenLongTextDiffersOnlyAtTheEnd() {
    // given: длинный текст — отпечаток собирается из него по кускам, а правка стоит
    // далеко за первым из них.
    var documentContext = getDocumentContext();
    var comment = "// " + "ж".repeat(10_000) + "\n";
    documentContext.rebuild(comment + "Процедура А() КонецПроцедуры", documentContext.getVersion() + 1);
    documentContext.rebuild(comment + "Процедура А() КонецПроцедуры", documentContext.getVersion() + 1);
    assertThat(documentContext.isContentChangedOnLastRebuild()).isFalse();

    // when
    documentContext.rebuild(comment + "Процедура Б() КонецПроцедуры", documentContext.getVersion() + 1);

    // then
    assertThat(documentContext.isContentChangedOnLastRebuild()).isTrue();
  }

  @Test
  void frozenDocumentDropsSecondaryDataWhenContentReallyChanged() throws IllegalAccessException {
    // given: документ заморожен — так область поступает с файлом, который никто не открывал.
    var documentContext = getDocumentContext();
    documentContext.getDiagnostics();
    documentContext.freezeComputedData();

    // when: файл изменился на диске и перечитан.
    documentContext.rebuild(documentContext.getContent() + "\nПроцедура Ещё() КонецПроцедуры",
      documentContext.getVersion() + 1);

    // then: посчитанное по прежнему тексту сброшено. Заморозка — политика хранения, а
    // изменение содержимого — факт, и факт сильнее: иначе диагностики остались бы от
    // текста, которого больше нет.
    var diagnostics = FieldUtils.readField(documentContext, "diagnostics", true);
    assertThat(FieldUtils.readField(diagnostics, "value", true)).isNull();
  }

  @Test
  void frozenDocumentDropsDiagnosticsWhenRereadRebuildsSymbolTree() throws IllegalAccessException {
    // given: у замороженного документа посчитаны диагностики, а потом методы модуля стали
    // обработчиками событий
    var documentContext = getDocumentContext();
    documentContext.getDiagnostics();
    documentContext.freezeComputedData();
    EventHandlerClassifier everyMethodIsHandler = (document, name) -> true;
    FieldUtils.writeField(documentContext, "eventHandlerClassifier", everyMethodIsHandler, true);

    // when: тот же текст перечитан, и дерево построено заново
    reread(documentContext);

    // then: диагностики, посчитанные по прежним символам, сброшены
    var diagnostics = FieldUtils.readField(documentContext, "diagnostics", true);
    assertThat(FieldUtils.readField(diagnostics, "value", true)).isNull();
  }

  @Test
  void frozenDocumentKeepsSecondaryDataOnRereadOfSameContent() throws IllegalAccessException {
    // given
    var documentContext = getDocumentContext();
    documentContext.getDiagnostics();
    documentContext.freezeComputedData();

    // when: тот же самый текст перечитан заново.
    documentContext.rebuild(documentContext.getContent(), documentContext.getVersion() + 1);

    // then: пересчитывать нечего — ради этого заморозка и заведена.
    var diagnostics = FieldUtils.readField(documentContext, "diagnostics", true);
    assertThat(FieldUtils.readField(diagnostics, "value", true)).isNotNull();
  }

  @Test
  void rebuildWithRepeatedVersionLeavesFingerprintOfLoadedTree() {
    // given: разбор с тем же номером версии содержимое не применяет — дерево остаётся прежним.
    var documentContext = getDocumentContext();
    var first = "Процедура Первая() КонецПроцедуры";
    var second = "Процедура Вторая() КонецПроцедуры\nПроцедура Третья() КонецПроцедуры";
    documentContext.rebuild(first, 1);
    documentContext.rebuild(second, 1);
    assertThat(documentContext.isContentChangedOnLastRebuild())
      .as("содержимое не применялось — значит и не менялось")
      .isFalse();

    // when: тот же текст приходит с новым номером версии и наконец применяется.
    documentContext.rebuild(second, 2);

    // then: разбор обязан считаться изменением. Если бы отпечаток записался в неприменённом
    // разборе, здесь вышло бы «не менялось», и записи по прежнему дереву остались бы жить.
    assertThat(documentContext.isContentChangedOnLastRebuild()).isTrue();
    assertThat(documentContext.getSymbolTree().getMethods()).hasSize(2);
  }

  @Test
  void testClearASTData() throws IllegalAccessException {
    // given
    var documentContext = getDocumentContext();

    // when
    documentContext.clearSecondaryData();

    // then
    final Object tokenizer = FieldUtils.readField(documentContext, "tokenizer", true);
    assertThat(tokenizer).isNull();
  }

  @Test
  void documentWithoutContentReportsItsUri() {
    // given
    var documentContext = getDocumentContext();

    // when
    documentContext.clearSecondaryData();

    // then
    assertThatThrownBy(documentContext::getAst)
      .isInstanceOfSatisfying(DocumentContentUnavailableException.class,
        e -> assertThat(e.getUri()).isEqualTo(documentContext.getUri()));
    assertThatThrownBy(documentContext::getTokens).isInstanceOf(DocumentContentUnavailableException.class);
    assertThatThrownBy(documentContext::getContent).isInstanceOf(DocumentContentUnavailableException.class);
  }

  @Test
  void testMethodCompute() {

    var documentContext = getDocumentContext();

    assertThat(documentContext.getSymbolTree().getMethods().size()).isEqualTo(3);

  }

  @Test
  void testMethodParametersComputesCorrectly() {
    var documentContext = getDocumentContext();
    assertThat(documentContext.getSymbolTree().getMethods())
      .filteredOn(methodSymbol -> methodSymbol.getName().equals("ФункцияСПараметрами"))
      .flatExtracting(MethodSymbol::getParameters)
      .hasSize(4)
      .anyMatch(parameterDefinition ->
        parameterDefinition.getName().equals("Парам1")
          && !parameterDefinition.isByValue()
          && !parameterDefinition.isOptional()
      )
      .anyMatch(parameterDefinition ->
        parameterDefinition.getName().equals("Парам2")
          && parameterDefinition.isByValue()
          && !parameterDefinition.isOptional()
      )
      .anyMatch(parameterDefinition ->
        parameterDefinition.getName().equals("Парам3")
          && !parameterDefinition.isByValue()
          && parameterDefinition.isOptional()
      )
      .anyMatch(parameterDefinition ->
        parameterDefinition.getName().equals("Парам4")
          && parameterDefinition.isByValue()
          && parameterDefinition.isOptional()
      )
    ;

  }

  @Test
  void testMethodComputeParseError() {

    var documentContext =
      getDocumentContext("./src/test/resources/context/DocumentContextParseErrorTest.bsl");

    assertThat(documentContext.getSymbolTree().getMethods().isEmpty()).isTrue();

  }

  @Test
  void testGetRegionsFlatComputesAllLevels() {
    var documentContext = getDocumentContext();

    assertThat(documentContext.getSymbolTree().getModuleLevelRegions()).hasSize(2);
    assertThat(documentContext.getSymbolTree().getRegionsFlat()).hasSize(6);
  }

  @Test
  void testRegionsAdjustingCompute() {
    // given
    var documentContext = getDocumentContext();

    // when
    List<RegionSymbol> regions = documentContext.getSymbolTree().getModuleLevelRegions();

    // then
    assertThat(regions).anyMatch(regionSymbol -> !regionSymbol.getMethods().isEmpty());
  }

  @Test
  void testMethodsAdjustingCompute() {
    // given
    var documentContext = getDocumentContext();

    // when
    List<MethodSymbol> methods = documentContext.getSymbolTree().getMethods();

    // then
    assertThat(methods)
      .anyMatch(methodSymbol -> methodSymbol.getRegion().isPresent())
      .anySatisfy(methodSymbol -> methodSymbol.getRegion().ifPresent(
          regionSymbol -> assertThat(regionSymbol.getMethods()).contains(methodSymbol)
        )
      )
    ;
  }

  @Test
  void testUntitledSchema() {
    // given
    URI uri = URI.create("untitled:///fake.bsl");
    String fileContent = "";

    // when
    var documentContext = TestUtils.getDocumentContext(uri, fileContent);

    // then
    assertThat(documentContext.getFileType()).isEqualTo(FileType.BSL);
  }

  @Test
  void testUntitledSchemaFromVSC() {
    // given
    URI uri = URI.create("untitled:Untitled-1");
    String fileContent = "";

    // when
    var documentContext = TestUtils.getDocumentContext(uri, fileContent);

    // then
    assertThat(documentContext.getFileType()).isEqualTo(FileType.BSL);
  }

  @Test
  void rebuildFromFileSystemDoesNotThrowOnUriWithAuthority() {
    // given: LSP-клиент на UNC отдаёт file://host/share/... — у URI есть authority.
    // new File(uri) бросает IllegalArgumentException и рвёт populateContext.
    var uri = URI.create("file://192.168.113.131/share/does-not-exist.bsl");
    var documentContext = TestUtils.getDocumentContext(
      uri,
      "Процедура Тест() КонецПроцедуры",
      TestUtils.getRegisteredServerContext()
    );

    // when-then: нет файла → IOException; на Unix Path.of(file://host/...) → IAE.
    // Оба логируются, populate не рвётся.
    assertThatCode(documentContext::rebuildFromFileSystem).doesNotThrowAnyException();
  }

  @Test
  void rebuildFromFileSystemReadsFileWithBytesInvalidForUtf8(@TempDir Path tempDir) throws IOException {
    // given: модуль сохранён не в UTF-8 — кириллица комментария в windows-1251 даёт байты,
    // которых в UTF-8 быть не может.
    var file = tempDir.resolve("Module.bsl");
    Files.writeString(file, "// Комментарий\nProcedure Test()\nEndProcedure\n", Charset.forName("windows-1251"));
    var documentContext = TestUtils.getDocumentContext(
      file.toUri(),
      "Procedure Previous()\nEndProcedure\n",
      TestUtils.getRegisteredServerContext()
    );

    // when
    documentContext.rebuildFromFileSystem();

    // then: недопустимые байты заменены, а не сорвали чтение — документ разобран по файлу.
    assertThat(documentContext.getContent()).contains("Procedure Test()");
    assertThat(documentContext.getSymbolTree().getMethods())
      .extracting(MethodSymbol::getName)
      .containsExactly("Test");
  }

  @Test
  void rebuildFromFileSystemDoesNotReportVanishedFileAsError(@TempDir Path tempDir) {
    // given: файл удалили раньше, чем до него дошло чтение.
    var documentContext = TestUtils.getDocumentContext(
      tempDir.resolve("Module.bsl").toUri(),
      "Procedure Previous()\nEndProcedure\n",
      TestUtils.getRegisteredServerContext()
    );
    var logger = (Logger) LoggerFactory.getLogger(DocumentContext.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);

    try {
      // when
      var read = documentContext.rebuildFromFileSystem();

      // then: файл не прочитан и документ прежний, но ошибкой сервера это не считается.
      assertThat(read).isFalse();
      assertThat(documentContext.getContent()).contains("Procedure Previous()");
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR));
    } finally {
      logger.detachAppender(appender);
    }
  }

  /**
   * Классификатор, по которому каждый метод — обработчик события, так что прежнее дерево
   * устарело. Пока установлен флаг, построение нового дерева (классификация методов в
   * {@link MethodSymbolComputer}) падает, а проверка годности дерева — нет.
   */
  private static EventHandlerClassifier everyMethodIsHandlerButNewTreeFailsWhile(AtomicBoolean newTreeFails) {
    return (document, name) -> {
      if (newTreeFails.get() && StackWalker.getInstance().walk(frames -> frames.anyMatch(
        frame -> frame.getClassName().equals(MethodSymbolComputer.class.getName())))) {
        throw new IllegalStateException("построение дерева символов упало");
      }
      return true;
    };
  }

  /**
   * Перечитать тот же текст документа так, как это делает рабочая область.
   */
  private static void reread(DocumentContext documentContext) {
    documentContext.getServerContext().rebuildDocument(
      documentContext, documentContext.getContent(), documentContext.getVersion() + 1);
  }

  /**
   * События об изменении документа, опубликованные с начала теста или последней очистки.
   */
  private List<ApplicationEvent> documentEvents(DocumentContext documentContext) {
    return applicationEvents.stream()
      .filter(event -> event instanceof DocumentContextContentChangedEvent
        || event instanceof DocumentContextSymbolTreeRebuiltEvent)
      .filter(event -> event.getSource() == documentContext)
      .toList();
  }

  @SneakyThrows
  public DocumentContext getDocumentContext() {

    return getDocumentContext("./src/test/resources/context/DocumentContextTest.bsl");
  }

  private DocumentContext getDocumentContext(String filePath) {
    return TestUtils.getDocumentContextFromFile(filePath);
  }

  @Test
  void testComputeMetricsComments() {

    var documentContext =
      getDocumentContext("./src/test/resources/context/DocumentContextCommentsTest.bsl");

    assertThat(documentContext.getMetrics().getComments()).isEqualTo(8);

  }

  @Test
  void testContentList() {
    // given
    var documentContext = getDocumentContext();

    // when
    String[] contentList = documentContext.getContentList();

    // then
    assertThat(contentList).hasSize(40);
  }

  @Test
  void testContentListWithStandaloneCR() {
    // given
    var documentContext = getDocumentContext("./src/test/resources/context/DocumentContextBrokenLineFeeds.bsl");

    // when
    var contentList = documentContext.getContentList();

    // then
    assertThat(contentList).hasSize(3);
  }

  @Test
  void testEOF() {
    // given
    var documentContext = getDocumentContext();
    // when
    List<Token> tokens = documentContext.getTokens();
    Token lastToken = tokens.getLast();
    // then
    assertThat(lastToken.getType()).isEqualTo(Lexer.EOF);
    assertThat(lastToken.getChannel()).isEqualTo(Lexer.HIDDEN);
  }

  @Test
  void testUnfinishedQueryStringLiteral() {
    // given
    var content = """
      Function extractIDs ( changes )

      	s = new Query ( "
      	|
      	" );

      EndFunction""";

    // when-then
    var documentContext = TestUtils.getDocumentContext(content);
    assertThatCode(documentContext::getQueries).doesNotThrowAnyException();
  }

  @Test
  void testUnfinishedPlainStringLiteral() {
    // given
    var content = """
      Function test()

      	s = "
      	|
      	";

      EndFunction""";

    // when-then
    var documentContext = TestUtils.getDocumentContext(content);
    assertThatCode(documentContext::getQueries).doesNotThrowAnyException();
  }

  @Test
  void rebuildFromFileSystemSkipsNonPlainFileUris() {
    // given
    var baseDocument = getDocumentContext();
    var fragmentUri = URI.create(baseDocument.getUri() + "#1");
    var serverContext = baseDocument.getServerContext();
    var fragmentDocument = serverContext.addDocument(fragmentUri);
    serverContext.rebuildDocument(fragmentDocument, "Перем А;", 1);
    fragmentDocument.clearSecondaryData();

    var logger = (Logger) LoggerFactory.getLogger(DocumentContext.class);
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      // when
      var rebuilt = fragmentDocument.rebuildFromFileSystem();

      // then
      assertThat(rebuilt).isFalse();
      assertThat(appender.list)
        .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }
}
