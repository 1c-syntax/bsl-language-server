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

import com.github._1c_syntax.bsl.languageserver.util.TestUtils;
import org.eclipse.lsp4j.Diagnostic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static com.github._1c_syntax.bsl.languageserver.util.Assertions.assertThat;

class MissingQueryParameterDiagnosticTest extends AbstractDiagnosticTest<MissingQueryParameterDiagnostic> {
  MissingQueryParameterDiagnosticTest() {
    super(MissingQueryParameterDiagnostic.class);
  }

  @Test
  void historicalFixture() {
    assertThat(getDiagnostics()).isEmpty();
    var executing = getText("MissingQueryParameterDiagnostic").replace("//РезультатЗапроса", "РезультатЗапроса");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(executing, context)), true)
      .hasRange(7, 34, 44)
      .hasRange(35, 34, 44)
      .hasRange(63, 34, 44)
      .hasSize(3);
  }

  @Test
  void repeatedLiteralKeepsEachUtf16Range() {
    var source = getText("MissingQueryParameter/RepeatedLiteralKeepsEachUtf16Range");
    var document = TestUtils.getDocumentContext(source, context);
    org.assertj.core.api.Assertions.assertThat(document.getQueries()).hasSize(2);
    assertThat(getDiagnostics(document), true).hasRange(1, 45, 49).hasRange(5, 30, 34).hasSize(2);
  }

  @Test
  void reachableExecutions() {
    var source = getText("MissingQueryParameterPaths");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(3, 52, 60).hasRange(82, 30, 36).hasSize(2);
    org.assertj.core.api.Assertions.assertThat(diagnostics)
      .extracting(diagnostic -> diagnostic.getMessage().getLeft())
      .containsExactlyInAnyOrder(diagnosticInstance.getInfo().getResourceString("possible", "Условие"),
        diagnosticInstance.getInfo().getResourceString("possible", "Номер"));
    org.assertj.core.api.Assertions.assertThat(diagnostics)
      .flatExtracting(Diagnostic::getRelatedInformation)
      .extracting(info -> coordinates(info.getLocation().getRange()))
      .containsExactlyInAnyOrder("13/25/34", "84/6/15");
  }

  @Test
  void missingBindingOnOneVersionThroughAlias() {
    var source = getText("MissingQueryParameterPaths").replace("З.УстановитьПараметр(\"Код\", Код);", "");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(32, 27, 31).hasSize(3);
    org.assertj.core.api.Assertions.assertThat(diagnostics)
      .filteredOn(diagnostic -> diagnostic.getRange().getStart().getLine() == 32)
      .singleElement().satisfies(diagnostic -> {
        org.assertj.core.api.Assertions.assertThat(diagnostic.getMessage().getLeft())
          .isEqualTo(diagnosticInstance.getInfo().getResourceString("possible", "Код"));
        org.assertj.core.api.Assertions.assertThat(diagnostic.getRelatedInformation())
          .extracting(info -> coordinates(info.getLocation().getRange())).containsExactly("38/14/23");
      });
  }

  @Test
  void missingBindingForAnotherMode() {
    var source = getText("MissingQueryParameterPaths").replace("ПоРежиму(\"Все\")", "ПоРежиму(\"Другие\")");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(107, 13, 19).hasSize(3);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
      "NewQuery, 1",
      "NewQueryNoError, 0",
      "QueryTextNoError, 0",
      "QueryTextWithoutNewQuery, 0",
      "QueryTextWithNewQueryForOtherText, 0",
      "QueryTextThenNewQuery, 1",
      "SetParamBeforeQueryText, 0",
      "SetParamBeforeQueryTextWithFewParams, 0",
      "StrReplaceForQueryText, 0"
  })
  void queryConstruction(String example, int expectedCount) {
    var sample = getText("MissingQueryParameter/" + example);
    assertThat(getDiagnostics(TestUtils.getDocumentContext(sample, context))).hasSize(expectedCount);
  }

  static Stream<Arguments> scenarios() {
    return Stream.of(
      Arguments.of("Q01", 1, 4, "1/30/32", "missing", ""),
      Arguments.of("Q02", 6, 11, "6/30/37", "missing", "7/10/19"),
      Arguments.of("Q03", 13, 18, "", "clear", ""),
      Arguments.of("Q04", 20, 26, "21/30/35", "missing", ""),
      Arguments.of("Q05", 28, 35, "31/30/40", "missing", ""),
      Arguments.of("Q06", 37, 41, "38/23/31", "missing", ""),
      Arguments.of("Q07", 43, 47, "43/43/48,43/56/62", "missing", ""),
      Arguments.of("Q08", 49, 52, "49/52/58", "missing", ""),
      Arguments.of("Q09", 54, 58, "54/35/43", "missing", ""),
      Arguments.of("Q10", 60, 63, "60/68/75", "missing", ""),
      Arguments.of("Q11", 65, 71, "65/30/35", "possible", ""),
      Arguments.of("Q12", 73, 81, "", "clear", ""),
      Arguments.of("Q13", 83, 89, "83/30/35", "possible", ""),
      Arguments.of("Q14", 91, 102, "", "clear", ""),
      Arguments.of("Q15", 104, 114, "", "clear", ""),
      Arguments.of("Q16", 116, 121, "116/30/32", "missing", ""),
      Arguments.of("Q17", 123, 126, "", "unknown", ""),
      Arguments.of("Q18", 128, 132, "", "unknown", ""),
      Arguments.of("Q19", 134, 138, "", "unknown", ""),
      Arguments.of("Q20", 140, 143, "", "clear", ""),
      Arguments.of("Q21", 145, 148, "", "unknown", ""),
      Arguments.of("Q22", 150, 157, "151/30/32", "missing", ""),
      Arguments.of("Q23", 159, 163, "", "clear", ""),
      Arguments.of("Q24", 165, 168, "242/21/31", "missing", ""),
      Arguments.of("Q25", 170, 175, "171/15/22", "missing", ""),
      Arguments.of("Q26", 177, 182, "178/35/40", "missing", ""),
      Arguments.of("Q27", 184, 188, "", "unknown", ""),
      Arguments.of("Q28", 190, 196, "190/30/35", "possible", ""),
      Arguments.of("Q29", 198, 205, "198/30/35", "missing", "200/14/23,202/14/28"),
      Arguments.of("Q30", 207, 212, "", "clear", ""),
      Arguments.of("Q31", 214, 223, "214/30/35", "possible", ""),
      Arguments.of("Q32", 225, 236, "225/30/35", "possible", "")
    );
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("scenarios")
  void scenario(String id, int first, int last, String primary, String outcome, String related) {
    var lines = getText("MissingQueryParameterScenarios").lines().toList();
    var source = new StringBuilder();
    for (int i = 0; i < lines.size(); i++) {
      if (i + 1 >= first && i + 1 <= last || i + 1 >= 238) {
        source.append(lines.get(i));
      }
      source.append('\n');
    }
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source.toString(), context));
    org.assertj.core.api.Assertions.assertThat(diagnostics).as(id)
      .extracting(diagnostic -> coordinates(diagnostic.getRange()))
      .containsExactlyInAnyOrderElementsOf(split(primary));
    for (Diagnostic diagnostic : diagnostics) {
      var name = source.toString().lines().toList().get(diagnostic.getRange().getStart().getLine())
        .substring(diagnostic.getRange().getStart().getCharacter() + 1, diagnostic.getRange().getEnd().getCharacter());
      var messageKey = outcome.equals("possible") ? "possible" : "diagnosticMessage";
      org.assertj.core.api.Assertions.assertThat(diagnostic.getMessage().getLeft())
        .isEqualTo(diagnosticInstance.getInfo().getResourceString(messageKey, name));
      if (!related.isEmpty()) {
        org.assertj.core.api.Assertions.assertThat(diagnostic.getRelatedInformation())
          .extracting(info -> coordinates(info.getLocation().getRange()))
          .containsExactlyInAnyOrderElementsOf(split(related));
      }
    }
  }

  @Test
  void querySnapshotAndMutation() throws Exception {
    var original = Files.readString(Path.of("src/test/resources/semantictokens/snapshots/query.bsl"));
    assertThat(getDiagnostics(TestUtils.getDocumentContext(original, context))).isEmpty();
    var mutant = original.replaceFirst("(?m)^.*УстановитьПараметр\\(\"Дата\", Дата\\);\\R", "");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(mutant, context));
    assertThat(diagnostics, true).hasRange(13, 45, 50).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getRelatedInformation())
      .extracting(info -> coordinates(info.getLocation().getRange())).containsExactly("22/16/25");
  }

  private static List<String> split(String ranges) {
    return ranges.isEmpty() ? List.of() : Arrays.asList(ranges.split(","));
  }

  @Test
  void queryTextPassedByReference() {
    var source = getText("MissingQueryParameter/QueryTextPassedByReference");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(6, 42, 49).hasSize(1);
    var external = source.replace("Prepare(Q.Text);", "Service.Prepare(Q.Text);");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(external, context))).isEmpty();
  }

  @Test
  void byValueRebindingDoesNotReplaceTheCallersObject() {
    var source = getText("MissingQueryParameter/ByValueRebindingDoesNotReplaceTheCallersObject");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context)), true).hasRange(1, 26, 35).hasSize(1);
  }

  @Test
  void splitParameterRetainsItsTwoSourceFragments() {
    var source = getText("MissingQueryParameter/SplitParameterRetainsItsTwoSourceFragments");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(0, 14, 42).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getRelatedInformation())
      .extracting(info -> coordinates(info.getLocation().getRange()))
      .containsExactlyInAnyOrder("1/2/9", "0/22/23", "0/28/32");
  }

  @Test
  void negatedGuardEscapesTheUnpreparedQuery() {
    var source = getText("MissingQueryParameter/NegatedGuardEscapesTheUnpreparedQuery");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
  }

  @Test
  void helperCanCreateAQueryInAnOutputParameter() {
    var source = getText("MissingQueryParameter/HelperCanCreateAQueryInAnOutputParameter");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(1, 26, 28).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getRelatedInformation())
      .extracting(info -> coordinates(info.getLocation().getRange())).containsExactly("5/6/13");
  }

  @Test
  void conditionRetainsItsEvaluatedOperands() {
    var source = getText("MissingQueryParameter/ConditionRetainsItsEvaluatedOperands");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(1, 26, 28).hasSize(1);
  }

  @Test
  void sharedGuardInHelper() {
    var source = getText("MissingQueryParameter/SharedGuardInHelper");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
  }

  @Test
  void changedModuleVariableInvalidatesTheGuard() {
    var source = getText("MissingQueryParameter/ChangedModuleVariableInvalidatesTheGuard");
    assertChangedSettings(source);
    assertChangedSettings(source.replace("Prepare();", "Bridge();")
      + "\nProcedure Bridge()\n    Prepare();\nEndProcedure\n");
  }

  private void assertChangedSettings(String source) {
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(4, 30, 32).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
      .isEqualTo(diagnosticInstance.getInfo().getResourceString("possible", "P"));
  }

  @Test
  void caughtFailureContinuesAfterHandler() {
    var source = getText("MissingQueryParameter/CaughtFailureContinuesAfterHandler");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(1, 30, 32).hasRange(2, 31, 33).hasSize(2);
  }

  @Test
  void failedTernaryArmDoesNotTerminateOtherArm() {
    var source = getText("MissingQueryParameter/FailedTernaryArmDoesNotTerminateOtherArm");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(1, 26, 28).hasRange(2, 30, 32).hasSize(2);
  }

  @Test
  void helperExitsRetainTextAndBindings() {
    var source = getText("MissingQueryParameter/HelperExits");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(8, 25, 27).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
      .isEqualTo(diagnosticInstance.getInfo().getResourceString("possible", "P"));
    var bound = source.replace("Else", "Q.SetParameter(\"P\", 1); Else");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(bound, context))).isEmpty();
  }

  @Test
  void replayLimitPreservesPossibleBindingsInBothBranchOrders() {
    var source = getText("MissingQueryParameter/ManyHelperExits");
    var inverted = source.replace("A And B And C And D And E", "Not A And Not B And Not C And Not D And Not E");
    for (var variant : List.of(source, inverted)) {
      var diagnostics = getDiagnostics(TestUtils.getDocumentContext(variant, context));
      assertThat(diagnostics, true).hasRange(1, 26, 28).hasSize(1);
      org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
        .isEqualTo(diagnosticInstance.getInfo().getResourceString("possible", "P"));
    }
    var missing = source.replace("SetParameter(\"P\"", "SetParameter(\"Other\"");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(missing, context));
    assertThat(diagnostics, true).hasRange(1, 26, 28).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
      .isEqualTo(diagnosticInstance.getInfo().getResourceString("diagnosticMessage", "P"));
  }

  @Test
  void replayLimitKeepsConditionalBindingsSeparateFromFailures() {
    var source = getText("MissingQueryParameter/BindingAfterReplayLimit");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(1, 26, 28).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
      .isEqualTo(diagnosticInstance.getInfo().getResourceString("possible", "P"));
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getRelatedInformation())
      .extracting(info -> coordinates(info.getLocation().getRange())).containsExactly("9/6/13");

    var exceptional = source.replace("EndIf;\nEndProcedure", "Else Raise \"stop\"; EndIf;\nEndProcedure");
    diagnostics = getDiagnostics(TestUtils.getDocumentContext(exceptional, context));
    assertThat(diagnostics, true).hasMessageOnRange(definite("P"), 1, 26, 28).hasSize(1);
    org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getRelatedInformation())
      .extracting(info -> coordinates(info.getLocation().getRange())).containsExactly("6/10/17");
  }

  @Test
  void unrelatedScalarsDoNotUseUpTheReplayLimit() {
    var source = getText("MissingQueryParameter/LocalVariants");
    var byValue = source.replace("Variants(A, B, C, D);", "Variants(A, B, C, D, \"\");")
      .replace("D)\n    S = \"\";", "D, Val S)");
    var byReference = source.replace("Variants(A, B, C, D)", "Variants(A, B, C, D, S)");
    var shared = "Var S;\n" + source;
    var flags = getText("MissingQueryParameter/BooleanVariants");
    for (var variant : List.of(source, byValue, byReference, shared, flags)) {
      var line = variant.equals(shared) ? 2 : 1;
      var diagnostics = getDiagnostics(TestUtils.getDocumentContext(variant, context));
      assertThat(diagnostics, true).hasRange(line, 26, 28).hasSize(1);
      org.assertj.core.api.Assertions.assertThat(diagnostics.getFirst().getMessage().getLeft())
        .isEqualTo(diagnosticInstance.getInfo().getResourceString("possible", "P"));
    }
  }

  @Test
  void helperKeepsAlternativeQueryReferencesInModuleAndOutputVariables() {
    var source = getText("MissingQueryParameter/ModuleQueryExits");
    var byReference = source.replace("Var MQ;", "").replace("Prepare(Flag)", "Prepare(Flag, MQ)");
    for (var variant : List.of(source, byReference)) {
      var diagnostics = getDiagnostics(TestUtils.getDocumentContext(variant, context));
      assertThat(diagnostics, true).hasRange(8, 27, 29).hasRange(9, 27, 29).hasSize(2);
      org.assertj.core.api.Assertions.assertThat(diagnostics).extracting(diagnostic -> diagnostic.getMessage().getLeft())
        .containsOnly(diagnosticInstance.getInfo().getResourceString("possible", "P"));
      var bound = variant.replace("MQ.Execute()", "MQ.SetParameter(\"P\", 1); MQ.Execute()");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(bound, context))).isEmpty();
    }
  }

  @Test
  void helperKeepsQueryReferenceWhenTheOtherExitHasNone() {
    var source = getText("MissingQueryParameter/ModuleQueryExits");
    var first = source.replace("MQ = Q2;", "MQ = Undefined;");
    var second = source.replace("MQ = Q1;", "MQ = Undefined;");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(first, context)), true)
      .hasMessageOnRange(possible("P"), 8, 27, 29).hasSize(1);
    assertThat(getDiagnostics(TestUtils.getDocumentContext(second, context)), true)
      .hasMessageOnRange(possible("P"), 9, 27, 29).hasSize(1);
  }

  @Test
  void parameterMapExitsKeepTheirOwners() {
    var source = getText("MissingQueryParameter/ParameterMapExits");
    var diagnostics = getDiagnostics(TestUtils.getDocumentContext(source, context));
    assertThat(diagnostics, true).hasRange(3, 27, 29).hasRange(4, 27, 29).hasSize(2);
    // Второй запрос выполняется только после успешного первого.
    org.assertj.core.api.Assertions.assertThat(diagnostics).extracting(diagnostic -> diagnostic.getMessage().getLeft())
      .containsExactlyInAnyOrder(diagnosticInstance.getInfo().getResourceString("possible", "P"),
        diagnosticInstance.getInfo().getResourceString("diagnosticMessage", "P"));
  }

  @Test
  void queryStringsKeepTheirSourceRangesAcrossHelperExits() {
    var source = getText("MissingQueryParameter/QueryStringExits");
    for (var variant : List.of(source, source.replace("&B", "&A"))) {
      var diagnostics = getDiagnostics(TestUtils.getDocumentContext(variant, context));
      assertThat(diagnostics, true)
        .hasMessageOnRange(possible("A"), 10, 21, 23)
        .hasMessageOnRange(possible(variant.equals(source) ? "B" : "A"), 12, 21, 23)
        .hasSize(2);
    }
  }

  @Test
  void substitutionsVisitEachKnownLineIncludingAfterContinue() {
    var source = getText("MissingQueryParameter/LineSubstitutions");
    var russian = source.replace("StrLineCount", "СтрЧислоСтрок").replace("StrGetLine", "СтрПолучитьСтроку");
    for (var complete : List.of(source, russian, source.replace("I = 1 To", "I = 1.0 To"),
      source.replace("|&B", "|&B\n    |"))) {
      assertThat(getDiagnostics(TestUtils.getDocumentContext(complete, context))).isEmpty();
    }
    var missingA = source.replace("Q, \"&A", "Q, \"&C");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(missingA, context)), true)
      .hasMessageOnRange(definite("A"), 1, 26, 28).hasSize(1);
    var missingB = source.replace("|&B", "|&C");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(missingB, context)), true)
      .hasMessageOnRange(definite("B"), 1, 35, 37).hasSize(1);
    var blanks = source.replace("Q, \"&A", "Q, \"").replace("|&B", "|");
    var earlyBreak = source.replace("Q.Text =", "Break; Q.Text =");
    for (var unchanged : List.of(blanks, earlyBreak)) {
      var diagnostics = getDiagnostics(TestUtils.getDocumentContext(unchanged, context));
      assertThat(diagnostics, true)
        .hasMessageOnRange(definite("A"), 1, 26, 28)
        .hasMessageOnRange(definite("B"), 1, 35, 37).hasSize(2);
    }
  }

  @Test
  void helperFailurePreservesCompletedMutations() {
    var source = getText("MissingQueryParameter/HelperFailure");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
    var missing = source.replace("SetParameter(\"P\"", "SetParameter(\"Other\"");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(missing, context)), true).hasRange(1, 26, 28).hasSize(1);
  }

  @Test
  void localHelperNeedsAReachableCaller() {
    var source = getText("MissingQueryParameter/UnreachableHelper");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
    var reachable = source.replace("False", "True");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(reachable, context)), true).hasRange(7, 26, 28).hasSize(1);
  }

  @Test
  void numericBoundsPruneOnlyProvablyEmptyLoops() {
    var source = getText("MissingQueryParameter/NumericBounds");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
    for (var bound : List.of("1", "Limit")) {
      var reachable = source.replace("To 0", "To " + bound);
      assertThat(getDiagnostics(TestUtils.getDocumentContext(reachable, context)), true).hasRange(1, 26, 28).hasSize(1);
    }
  }

  @Test
  void expressionFailureReachesHandlerAndSuccessContinues() {
    var source = getText("MissingQueryParameter/ExpressionFailure");
    for (var expression : List.of("?(Flag, Q.Execute(), False)", "Flag And Q.Execute()")) {
      var variant = source.replace("?(Flag, Q.Execute(), False)", expression);
      var diagnostics = getDiagnostics(TestUtils.getDocumentContext(variant, context));
      assertThat(diagnostics, true).hasRange(1, 26, 28).hasRange(2, 26, 28).hasRange(3, 34, 36).hasSize(3);
    }
  }

  @Test
  void comparisonFollowsThePropertyPassedToTheHelper() {
    var source = getText("MissingQueryParameter/HelperProperty");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
    for (var condition : List.of("If Options.Level > 2", "If Options.Other > 1",
      "Options.Level = 0; If Options.Level > 1", "Update(Options); If Options.Level > 1",
      "Update(Options.Level); If Options.Level > 1", "Options.ChangeLevel(); If Options.Level > 1")) {
      var variant = source.replace("If Options.Level > 1", condition);
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context)), true)
        .hasMessageOnRange(possible("P"), 11, 23, 25).hasSize(1);
    }
  }

  @Test
  void writesThroughIndexesAndAliasesInvalidatePropertyChecks() {
    var source = getText("MissingQueryParameter/HelperProperty");
    for (var mutation : List.of("Options[\"LEVEL\"] = 0;", "Options[Key] = 0;", "Update(Options[\"Level\"]);",
      "Alias = Options; Alias.Level = 0;", "Alias = Options; Alias.Insert(\"Level\", 0);",
      "Alias = Options; Change(Alias);")) {
      var variant = source.replace("If Options", mutation + " If Options");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context)), true)
        .hasMessageOnRange(possible("P"), 11, 23, 25).hasSize(1);
    }
    var unrelated = source.replace("If Options", "Options[\"Other\"] = 0; If Options");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(unrelated, context))).isEmpty();
  }

  private String withPropertyWrite() {
    return getText("MissingQueryParameter/HelperProperty").replace("If Options", "Reset(Options); If Options")
      + "\nProcedure Reset(Val X)\n    X.Level = 0;\nEndProcedure\n";
  }

  @Test
  void passingByValueProtectsTheVariableButNotTheObject() {
    var source = withPropertyWrite();
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context)), true)
      .hasMessageOnRange(possible("P"), 11, 23, 25).hasSize(1);
    var rebound = source.replace("X.Level = 0;", "X = New Structure;");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(rebound, context))).isEmpty();
  }

  @Test
  void writingToANewStructurePreservesChecksOnTheOriginalObject() {
    var source = withPropertyWrite();
    for (var write : List.of("X = New Structure; X.Level = 0;", "LocalObject = New Structure; LocalObject.Level = 5;",
      "X = Новый Структура; Alias = X; Alias.Level = 2;", "X = New Structure; X[\"Level\"] = 2;")) {
      var variant = source.replace("X.Level = 0;", write);
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context))).isEmpty();
    }
    for (var write : List.of("X = Options; X.Level = 2;", "Alias = X; Alias.Level = 2;")) {
      var variant = source.replace("X.Level = 0;", write);
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context)), true)
        .hasMessageOnRange(possible("P"), 11, 23, 25).hasSize(1);
    }
    var known = source.replace("Q = New Query;", "Options = New Structure(\"Level\", N); Q = New Query;");
    var alias = known.replace("X.Level = 0;", "Alias = X; Alias.Level = 2;");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(alias, context)), true)
      .hasMessageOnRange(possible("P"), 11, 23, 25).hasSize(1);
  }

  @Test
  void callerPropertyCheckRestrictsExecutionInsideHelper() {
    var source = getText("MissingQueryParameter/PropertyArgument");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
    var changed = source.replace("Helper(Options);", "Options.Level = 2; Helper(Options);");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(changed, context)), true)
      .hasMessageOnRange(definite("P"), 6, 26, 28).hasSize(1);
  }

  private List<String> parameterNameVariants() {
    var source = getText("MissingQueryParameter/ParameterNames");
    var shared = "Var Name;\n" + source.replace("OutName, Flag", "Flag").replace("Name, Flag", "Flag")
      .replace("OutName", "Name");
    return List.of(source, shared);
  }

  @Test
  void possibleParameterNamesSurviveHelperExits() {
    for (var variant : parameterNameVariants()) {
      var line = variant.startsWith("Var ") ? 2 : 1;
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context)), true)
        .hasMessageOnRange(possible("P"), line, 26, 28).hasSize(1);
      var bound = variant.replace("\"R\"", "\"p\"");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(bound, context))).isEmpty();
      var other = variant.replace("\"P\"", "\"S\"");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(other, context)), true)
        .hasMessageOnRange(definite("P"), line, 26, 28).hasSize(1);
    }
  }

  @Test
  void conditionalSetterUsesTheSameNameAsTheUnconditionalSetter() {
    for (var variant : parameterNameVariants()) {
      int line = variant.startsWith("Var ") ? 2 : 1;
      for (var statement : List.of("Q.Execute();", "Q.SetParameter(Name, 1);")) {
        var bound = variant.replace(statement, "If Name = \"R\" Then Q.SetParameter(\"P\", 1); EndIf; " + statement);
        assertThat(getDiagnostics(TestUtils.getDocumentContext(bound, context))).isEmpty();
        var missing = bound.replace("Name = \"R\" Then", "Name = \"P\" Then");
        assertThat(getDiagnostics(TestUtils.getDocumentContext(missing, context)), true)
          .hasMessageOnRange(possible("P"), line, 26, 28).hasSize(1);
      }
    }
  }

  @Test
  void copiesShareOneParameterNameChoiceButIndependentCallsDoNot() {
    var source = getText("MissingQueryParameter/ParameterNames")
      .replace("Q.SetParameter", "Alias = Name; Q.SetParameter")
      .replace("Q.Execute();", "If Alias = \"P\" Then Q.Execute(); EndIf;");
    var reverse = source.replace("Parameter(Name,", "Parameter(Alias,").replace("If Alias", "If Name");
    for (var bound : List.of(source, reverse)) {
      assertThat(getDiagnostics(TestUtils.getDocumentContext(bound, context))).isEmpty();
      var missing = bound.replace("= \"P\" Then", "= \"R\" Then");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(missing, context)), true)
        .hasMessageOnRange(definite("P"), 1, 26, 28).hasSize(1);
    }
    var independent = source.replace("Run(Flag)", "Run(Flag, Other)")
      .replace("Alias = Name;", "Alias = \"\"; ChooseName(Alias, Other);");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(independent, context)), true)
      .hasMessageOnRange(possible("P"), 1, 26, 28).hasSize(1);
  }

  @Test
  void conditionalCallKeepsTheParameterAndNameOnTheSamePath() {
    var source = getText("MissingQueryParameter/ConditionalName");
    var call = "Prepare(Q, Name)";
    for (var expression : List.of("?(Flag, " + call + ", False)", "Flag And " + call, "Flag Or " + call)) {
      var bound = source.replace("?(Flag, Prepare(Q, Name), False)", expression);
      assertThat(getDiagnostics(TestUtils.getDocumentContext(bound, context))).isEmpty();
      var missing = bound.replace("Q.SetParameter(\"P\"", "Q.SetParameter(\"S\"");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(missing, context)), true)
        .hasMessageOnRange(possible("P"), 1, 26, 28).hasSize(1);
    }
    var copied = source.replace("Q.SetParameter(\"P\", 1);", "")
      .replace("Q.SetParameter(Name", "Copy = Name; Q.SetParameter(Name")
      .replace("Q.Execute();", "If Copy = \"R\" Then Q.SetParameter(\"P\", 1); EndIf; Q.Execute();");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(copied, context))).isEmpty();
  }

  @Test
  void ternaryCanReturnAnAliasOfTheModifiedStructure() {
    var source = getText("MissingQueryParameter/StructureChoice");
    var fresh = "New Structure(\"Level\", 0)";
    var reversed = source.replace("Original, " + fresh, fresh + ", Original");
    var unknown = source.replace("Run(Flag)", "Run(Flag, Other)").replace("Original, " + fresh, "Original, Other");
    for (var variant : List.of(source, reversed, unknown)) {
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context)), true)
        .hasMessageOnRange(possible("P"), 1, 26, 28).hasSize(1);
      var unrelated = variant.replace("Original.Level = 2;", "Fresh = New Structure; Fresh.Level = 2;");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(unrelated, context))).isEmpty();
    }
  }

  @Test
  void separateFactoryCallsReturnDistinctStructures() {
    var source = getText("MissingQueryParameter/StructureFactory");
    var nested = source.replace("Return New Structure",
      "Return MakeInner();\nEndFunction\n\nFunction MakeInner()\n    Return New Structure");
    for (var variant : List.of(source, nested)) {
      assertThat(getDiagnostics(TestUtils.getDocumentContext(variant, context))).isEmpty();
      var alias = variant.replace("Cur = MakeStruct();", "Cur = Prev;");
      assertThat(getDiagnostics(TestUtils.getDocumentContext(alias, context)), true)
        .hasMessageOnRange(definite("P"), 1, 26, 28).hasSize(1);
    }
  }

  @Test
  void complementaryChecksEitherSetOrRemoveTheParameter() {
    var source = getText("MissingQueryParameter/ComplementaryChecks");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(source, context))).isEmpty();
    var missing = source.replace(" Or Id = Null", "");
    assertThat(getDiagnostics(TestUtils.getDocumentContext(missing, context)), true)
      .hasMessageOnRange(possible("P"), 1, 26, 28).hasSize(1);
  }

  private String definite(String parameter) {
    return diagnosticInstance.getInfo().getResourceString("diagnosticMessage", parameter);
  }

  private String possible(String parameter) {
    return diagnosticInstance.getInfo().getResourceString("possible", parameter);
  }

  private static String coordinates(org.eclipse.lsp4j.Range range) {
    return range.getStart().getLine() + "/" + range.getStart().getCharacter() + "/" + range.getEnd().getCharacter();
  }
}
