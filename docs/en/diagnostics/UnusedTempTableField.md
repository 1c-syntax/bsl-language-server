# Unused temporary table field (UnusedTempTableField)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description

This diagnostic finds fields that no subsequent query in a batch reads from a temporary table.
Unused fields can increase the amount of data written to the table.
The diagnostic highlights the field alias and links to the first read of the table.
It does not report individual fields if the table itself is never read.

The diagnostic is disabled by default. It checks local queries in the main block of a method or module.
The query text must be a single string literal assigned immediately after `New Query`.
You can set parameters before calling `Execute()`.
The diagnostic skips queries with an external temporary tables manager, dynamic text or calls
that return intermediate data.

All fields selected `INTO` a temporary table must have explicit aliases.
Tables from metadata and tables passed as query parameters also need explicit aliases.
If you omit `AS I` after `Catalog.Items` in the example below, the diagnostic skips the entire batch.

The diagnostic considers all reads, including join conditions, filters, grouping, ordering,
totals and index fields. Selecting `T.*` uses every field of `T`.
A `DROP` statement or another `INTO` with the same name ends the lifetime of the previous table.
The diagnostic skips batches with ambiguous names, unions, `SELECT DISTINCT`, nested queries or virtual tables.

## Examples

```bsl
Q = New Query;
Q.Text =
"SELECT I.Ref AS ItemRef, I.Code AS Code
|INTO T FROM Catalog.Items AS I;
|SELECT T.ItemRef FROM T AS T";
Result = Q.Execute();
```

The second query reads only `ItemRef`, so the diagnostic highlights the alias `Code`.
Adding `WHERE T.Code = &Code` to the second query or reading `T.Code` in another query
in the batch clears the diagnostic.

Before removing a field, check whether this will affect the result columns or row count.
There is no automatic fix.

## Sources

* [1C Standard No. 777, Using temporary tables (in Russian)](https://its.1c.ru/db/v8std#content:777:hdoc)
* [Diagnostic discussion](https://github.com/1c-syntax/bsl-language-server/issues/5125)
