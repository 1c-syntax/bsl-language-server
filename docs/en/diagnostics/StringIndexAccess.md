# String index for a known form item (StringIndexAccess)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description

The diagnostic reports a literal string index when the form item metadata makes the same item available through dot notation. Numeric and computed indices are allowed.

Dot notation allows a static analyzer to check the item name and type. The diagnostic skips names missing from the form metadata, including items added at runtime. It is disabled by default.

## Examples

```bsl
Items["Number"].Visible = False;
```

```bsl
Items.Number.Visible = False;
```

## References

- [Code typing guidelines on string literals as names (in Russian)](https://github.com/1C-Company/v8-code-style/blob/master/docs/checks/code_typification.md#использование-строковых-литералов-в-качестве-имен)
