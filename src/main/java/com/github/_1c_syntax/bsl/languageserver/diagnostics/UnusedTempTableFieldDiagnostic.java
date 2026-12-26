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

import com.github._1c_syntax.bsl.languageserver.context.symbol.variable.VariableKind;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticMetadata;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticScope;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticSeverity;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticTag;
import com.github._1c_syntax.bsl.languageserver.diagnostics.metadata.DiagnosticType;
import com.github._1c_syntax.bsl.languageserver.utils.Ranges;
import com.github._1c_syntax.bsl.languageserver.utils.RelatedInformation;
import com.github._1c_syntax.bsl.languageserver.utils.Trees;
import com.github._1c_syntax.bsl.parser.BSLParser;
import com.github._1c_syntax.bsl.parser.SDBLParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

@DiagnosticMetadata(
  type = DiagnosticType.CODE_SMELL,
  severity = DiagnosticSeverity.MINOR,
  minutesToFix = 5,
  scope = DiagnosticScope.BSL,
  activatedByDefault = false,
  tags = {
    DiagnosticTag.STANDARD,
    DiagnosticTag.SQL,
    DiagnosticTag.PERFORMANCE
  }
)
public class UnusedTempTableFieldDiagnostic extends AbstractSDBLVisitorDiagnostic {

  @Override
  public ParseTree visitQueryPackage(SDBLParser.QueryPackageContext ctx) {
    if (ctx.queries().size() < 2 || Trees.treeContainsErrors(ctx) || !isLocalQuery(ctx)) {
      return ctx;
    }

    var active = new TreeMap<String, TempTable>(String.CASE_INSENSITIVE_ORDER);
    var definitions = new ArrayList<TempTable>();
    for (var statement : ctx.queries()) {
      if (statement.dropTableQuery() != null) {
        active.remove(statement.dropTableQuery().temporaryTableName.getText());
        continue;
      }

      var select = statement.selectQuery();
      var query = select.subquery().main;
      if (!isSupported(select) || !readFields(select, active)) {
        return ctx;
      }

      // Источники оператора ещё видят предыдущую версию таблицы.
      if (query.temporaryTableName != null) {
        var table = new TempTable(query.temporaryTableName.getText());
        if (!table.define(query)) {
          return ctx;
        }
        active.put(table.name, table);
        definitions.add(table);
      }
    }
    definitions.forEach(this::reportUnusedFields);
    return ctx;
  }

  private static boolean isSupported(SDBLParser.SelectQueryContext select) {
    var query = select.subquery().main;
    return query.ADD() == null
      && (query.limitations() == null || query.limitations().DISTINCT() == null)
      && select.subquery().union().isEmpty()
      && Trees.findAllRuleNodes(select, SDBLParser.RULE_subquery).size() == 1
      && Trees.findAllRuleNodes(select, SDBLParser.RULE_virtualTable, SDBLParser.RULE_inlineTableField).isEmpty();
  }

  private static boolean readFields(SDBLParser.SelectQueryContext select, Map<String, TempTable> active) {
    var sources = new Sources();
    for (var source : Trees.<SDBLParser.DataSourceContext>findAllRuleNodes(select, SDBLParser.RULE_dataSource)) {
      if (source.dataSource() == null && !sources.bind(source, active)) {
        return false;
      }
    }
    if (sources.tables.isEmpty()) {
      return true;
    }

    for (var star : Trees.<SDBLParser.AsteriskFieldContext>findAllRuleNodes(select, SDBLParser.RULE_asteriskField)) {
      if (!sources.use(star)) {
        return false;
      }
    }

    // Включая условия соединений, группировку, сортировку и итоги за пределами списка полей.
    for (var column : Trees.<SDBLParser.ColumnContext>findAllRuleNodes(select, SDBLParser.RULE_column)) {
      if (!(column.getParent() instanceof SDBLParser.IndexingItemContext) && !sources.use(column)) {
        return false;
      }
    }
    return true;
  }

  private void reportUnusedFields(TempTable table) {
    if (table.reader == null) {
      return;
    }
    var related = RelatedInformation.create(documentContext.getUri(), Ranges.create(table.reader),
      info.getResourceString("tableRead", table.name));
    for (var field : table.fields.values()) {
      if (!table.used.contains(field.getText())) {
        diagnosticStorage.addDiagnostic(field, info.getMessage(field.getText(), table.name), List.of(related));
      }
    }
  }

  // Для разрешения неквалифицированных полей важны все источники текущего оператора.
  private static final class Sources {
    private final Set<String> aliases = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, TempTable> tables = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    private boolean bind(SDBLParser.DataSourceContext source, Map<String, TempTable> active) {
      var name = source.table() == null ? null : source.table().tableName;
      var alias = source.alias() == null ? name : source.alias().name;
      if (alias == null || !aliases.add(alias.getText())) {
        return false;
      }
      if (name == null) {
        return true;
      }
      var table = active.get(name.getText());
      if (table == null) {
        return false;
      }
      tables.put(alias.getText(), table);
      if (table.reader == null) {
        table.reader = name;
      }
      return true;
    }

    private boolean use(SDBLParser.AsteriskFieldContext star) {
      if (star.tableName == null) {
        tables.values().forEach(TempTable::useAll);
        return true;
      }
      var alias = star.tableName.getText();
      var table = tables.get(alias);
      if (table != null) {
        table.useAll();
      }
      return aliases.contains(alias);
    }

    private boolean use(SDBLParser.ColumnContext column) {
      if (column.mdo() != null || column.mdoName == null && aliases.size() != 1) {
        return false;
      }
      var alias = column.mdoName == null ? aliases.iterator().next() : column.mdoName.getText();
      var table = tables.get(alias);
      return table == null ? aliases.contains(alias) : table.use(column);
    }
  }

  private static final class TempTable {
    private final String name;
    private final Map<String, SDBLParser.IdentifierContext> fields = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Set<String> used = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private SDBLParser.@Nullable IdentifierContext reader;

    private TempTable(String name) {
      this.name = name;
    }

    private boolean define(SDBLParser.QueryContext query) {
      for (var field : query.columns.fields) {
        if (field.alias() == null || field.alias().AS() == null) {
          return false;
        }
        var alias = field.alias().name;
        if (fields.put(alias.getText(), alias) != null) {
          return false;
        }
      }
      // Индекс относится к результату ПОМЕСТИТЬ, а не к его источникам.
      for (var index : Trees.<SDBLParser.IndexingItemContext>findAllRuleNodes(query, SDBLParser.RULE_indexingItem)) {
        if (index.column() == null || index.column().mdoName != null || !use(index.column())) {
          return false;
        }
      }
      return true;
    }

    private boolean use(SDBLParser.ColumnContext column) {
      var field = column.columnNames.getFirst().getText();
      used.add(field);
      return fields.containsKey(field);
    }

    private void useAll() {
      used.addAll(fields.keySet());
    }
  }

  // Только законченный литерал между созданием нового запроса и обычным Выполнить().
  private boolean isLocalQuery(SDBLParser.QueryPackageContext ctx) {
    var position = Ranges.create(ctx.getStart()).getStart();
    var token = Trees.findTerminalNodeContainsPosition(documentContext.getAst(), position);
    if (token.isEmpty() || !(token.get().getParent() instanceof ParserRuleContext parent)) {
      return false;
    }
    BSLParser.StatementContext statement = Trees.getAncestorByRuleIndex(parent, BSLParser.RULE_statement);
    if (statement == null || statement.assignment() == null || Trees.treeContainsErrors(statement)
      || !(statement.getParent() instanceof BSLParser.CodeBlockContext block) || !isTopLevel(block)) {
      return false;
    }
    var assignment = statement.assignment();
    var target = assignment.lValue();
    var value = assignment.expression();
    var literal = value.member(0).constValue();
    if (target.IDENTIFIER() == null || literal == null || literal.string() == null
      || literal.string().getChildCount() != 1 || value.getStart() != literal.getStart()
      || value.getStop() != literal.getStop()
      || !Trees.findAllRuleNodes(literal, BSLParser.RULE_preprocessor).isEmpty()) {
      return false;
    }
    var name = target.IDENTIFIER().getText();
    if (!target.getText().equalsIgnoreCase(name + ".Текст") && !target.getText().equalsIgnoreCase(name + ".Text")) {
      return false;
    }
    int index = Trees.getChildren(block).indexOf(statement);
    if (index < 1 || !createsQuery(block.getChild(index - 1), name)) {
      return false;
    }
    return documentContext.getSymbolTree().getVariableSymbolInScope(target, name)
      .filter(variable -> variable.getKind() == VariableKind.DYNAMIC || variable.getKind() == VariableKind.LOCAL)
      .isPresent() && hasLocalExecution(block, index + 1, name);
  }

  private static boolean isTopLevel(BSLParser.CodeBlockContext block) {
    var parent = block.getParent();
    return parent instanceof BSLParser.SubCodeBlockContext || parent instanceof BSLParser.FileCodeBlockContext
      || parent instanceof BSLParser.FileCodeBlockBeforeSubContext;
  }

  private static boolean createsQuery(ParseTree node, String name) {
    if (!(node instanceof BSLParser.StatementContext statement) || statement.assignment() == null
      || Trees.treeContainsErrors(statement)
      || !statement.assignment().lValue().getText().equalsIgnoreCase(name)) {
      return false;
    }
    var value = statement.assignment().expression();
    var identifier = value.member(0).complexIdentifier();
    var creation = identifier == null ? null : identifier.newExpression();
    if (creation == null || creation.typeName() == null || creation.getStop() != value.getStop()
      || creation.getStart() != value.getStart()) {
      return false;
    }
    var type = creation.typeName().getText();
    return ("Запрос".equalsIgnoreCase(type) || "Query".equalsIgnoreCase(type))
      && (creation.doCall() == null || creation.doCall().getText().equals("()"));
  }

  private static boolean hasLocalExecution(BSLParser.CodeBlockContext block, int index, String name) {
    for (int i = index; i < block.getChildCount(); i++) {
      var node = block.getChild(i);
      if (!(node instanceof BSLParser.StatementContext statement) || Trees.treeContainsErrors(statement)) {
        return false;
      }
      if (!setsParameter(statement, name)) {
        return executesQuery(statement, name) && !reused(block, i + 1, name);
      }
    }
    return false;
  }

  private static boolean reused(BSLParser.CodeBlockContext block, int index, String name) {
    for (int i = index; i < block.getChildCount(); i++) {
      var node = block.getChild(i);
      if (createsQuery(node, name)) {
        return false;
      }
      if (mentions(node, name)) {
        return true;
      }
    }
    return false;
  }

  private static boolean setsParameter(BSLParser.StatementContext statement, String name) {
    var call = statement.callStatement();
    if (call == null || call.IDENTIFIER() == null || !call.IDENTIFIER().getText().equalsIgnoreCase(name)
      || !call.modifier().isEmpty() || call.accessCall() == null) {
      return false;
    }
    var method = call.accessCall().methodCall();
    var methodName = method.methodName().getText();
    return ("УстановитьПараметр".equalsIgnoreCase(methodName) || "SetParameter".equalsIgnoreCase(methodName))
      && !mentions(method.doCall(), name);
  }

  private static boolean executesQuery(BSLParser.StatementContext statement, String name) {
    ParseTree call = statement.callStatement();
    if (statement.assignment() != null && !mentions(statement.assignment().lValue(), name)) {
      call = statement.assignment().expression();
    }
    return call != null && (call.getText().equalsIgnoreCase(name + ".Выполнить()")
      || call.getText().equalsIgnoreCase(name + ".Execute()"));
  }

  private static boolean mentions(ParseTree tree, String name) {
    return Trees.findAllTokenNodes(tree, BSLParser.IDENTIFIER).stream()
      .anyMatch(node -> node.getText().equalsIgnoreCase(name));
  }
}
