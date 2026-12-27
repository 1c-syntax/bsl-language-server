# Missing query parameter (MissingQueryParameter)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description

The rule checks the parameters of a `Query` before calls to `Execute`, `ExecuteBatch` and `ExecuteBatchWithIntermediateData`. It highlights the first occurrence of each missing name in the query language. Related locations point to the executions. Parameter names are case-insensitive.

If only some reachable paths set the parameter, the message describes a possible omission. On each path the rule checks the text and bindings of the instance being executed. Setting a parameter after execution affects subsequent calls. An early return, preparing a query without running it, or a commented-out call does not trigger a finding.

The analysis follows text assignments, aliases, constant concatenation and replacement, and unambiguous helpers in the same module. A dynamic text or an opaque mutation requires independent evidence from a path with a known query state.

For a short, known list of lines, the rule follows substitutions in a loop from 1 to `StrLineCount` that reads each line with `StrGetLine`.

When a helper chooses a parameter name from several strings, the rule uses the same choice when setting the parameter and comparing the variable or a copy with a string. If a conditional call changes both the name and the query parameters, the rule tracks those changes together.

The rule can match a repeated property check in a helper to a condition in the caller. Writing through an index or an alias can change the property even when the object is passed by value. Writing to a property of the same name on a new structure preserves the check on the original object. This also applies when two calls to the same helper each return a new structure.

The number of paths tracked separately is limited. When paths merge, a parameter is definitely set only if every path sets it. The rule can miss an omission if the query text becomes unknown after a merge.

The rule is disabled by default.

## Examples

The following call can execute without a value for `Warehouse`.

```bsl
Query = New Query("SELECT &Warehouse AS Warehouse");
If ApplyFilter Then
    Query.SetParameter("Warehouse", SelectedWarehouse);
EndIf;
Return Query.Execute();
```

If the query should run only when a filter is present, move the execution into the same branch. If it always needs the parameter, set it before the condition.

Both paths are valid when only the branch that sets the parameter uses it in the query text.

```bsl
Query = New Query;
If ApplyFilter Then
    Query.Text = "SELECT &Warehouse AS Warehouse";
    Query.SetParameter("Warehouse", SelectedWarehouse);
Else
    Query.Text = "SELECT NULL AS Warehouse";
EndIf;
Return Query.Execute();
```

## Sources

* [Issue describing the parameter check](https://github.com/1c-syntax/bsl-language-server/issues/536)
