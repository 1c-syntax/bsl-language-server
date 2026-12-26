# Getting objects nested fields data by dot in database query text (QueryNestedFieldsByDot)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description

Reading a reference field with dot notation can cause implicit joins.
For a path such as `Source.Field.Attribute`, the diagnostic looks up the source in the current query's
`FROM` clause. If metadata identifies all possible reference types of the field, it checks each type
for the requested attribute. For a common attribute, the diagnostic checks its automatic use setting
and any explicit override for each object.

* If several types have the attribute, the diagnostic warns about possible additional joins.
  The exact number of joins depends on the query.
* If only one type has the attribute, there is no warning, even for a composite field.
  For instance, when checking the `Owner` field, the diagnostic counts only catalogs with a configured owner.
* If the diagnostic cannot establish which types have the attribute, it keeps the general warning.
  This includes temporary tables and unknown types from extensions.

The general check also applies to longer paths, access to `Ref` itself and dereferences in virtual
table parameters.

## Examples

The `Object` dimension can refer to either the `Items` or the `Warehouses` catalog.
Both have a `Code`. A `REFS` condition filters rows but does not guarantee that the query avoids
extra joins. The diagnostic reports one warning on `Prices.Object.Code`.

```bsl
SELECT
    Prices.Object.Code
FROM
    InformationRegister.ObjectPrices AS Prices
WHERE
    Prices.Object REFS Catalog.Items
```

If only item codes are needed, specify the type in the select list. This expression produces no warning.

```bsl
CAST(Prices.Object AS Catalog.Items).Code
```

If the `Item` dimension refers to a single catalog, no cast is needed.

```bsl
SELECT
    Balances.Item.Description
FROM
    AccumulationRegister.Stock.Balance() AS Balances
```

### General check examples

In the select list

```bsl
OrderLines.Ref.Company AS Company
```

In a join condition on temporary tables

```bsl
FROM
    TempBalances AS Balances
        LEFT JOIN TempOrders AS Orders
        ON Balances.PartnerAnalytics.Partner = Orders.Partner
```

In a virtual table parameter

```bsl
FROM
    AccumulationRegister.CustomerBalances.Turnovers(
        &StartDate, &EndDate, ,
        PartnerAnalytics.Partner = &Partner) AS Turnovers
```

The `Currency` field is still dereferenced after the cast

```bsl
CAST(ShipmentPlan.PlanDocument AS Document.CustomerOrder).Currency.Markup
```

In a filter condition

```bsl
WHERE
    OrderLines.Ref.Date BETWEEN &StartDate AND &EndDate
```

## Sources

[Dereferencing composite reference fields in queries (RU)](https://its.1c.ru/db/v8std/content/654/hdoc)
