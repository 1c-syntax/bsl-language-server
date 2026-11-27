# Server calls in form events (ServerCallsInFormEvents)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description

Syntax Assistant prohibits calls to &AtServer form methods from certain client event handlers. Such calls pass control and the form context to the server.

The diagnostic reports direct, unqualified calls to local form methods when compilation contexts confirm a client-to-server transition. It identifies events from handler bindings in managed form metadata.

| Event owner | Checked events |
| --- | --- |
| Managed form | BeforeWrite, AfterWrite, ActivationProcessing, BeforeStart, BeforeExecute |
| Form table | BeforeAddRow, BeforeRowChange, BeforeEditEnd, BeforeExpand, BeforeCollapse, BeforeDeleteRow, OnActivateField, OnActivateRow, OnActivateCell, OnStartEdit, OnEditEnd, OnCurrentParentChange, OnHover |
| Text box | AutoComplete, EditTextChange, StartChoice, StartListChoice, ChoiceProcessing, TextEditEnd |
| Calendar field | OnActivateDate, OnPeriodOutput |
| Spreadsheet document field or graphical schema field | OnActivate |

The existing handler name suffix check also applies to OnActivateRow and StartChoice. Calls to &AtServerNoContext fall outside the form context restriction.

Syntax Assistant 8.5.1 lists OnHover for the thin, web, and thick clients. The check uses the same clients for graphical schema field OnActivate, BeforeStart, and BeforeExecute. Calendar field events are checked in the thin and thick clients.

The write events covered are the managed form's client-side BeforeWrite and AfterWrite. Server-side write events and field events with the same names have their own contracts. BeforeClose and OnClose prohibit any server call during application shutdown. The diagnostic skips this runtime condition, implicit calls caused by property changes, and calls through intermediate procedures.

## Example

The managed form's metadata binds BeforeWrite to CheckBeforeWrite.

```bsl
&AtClient
Procedure CheckBeforeWrite(Cancel, WriteParameters)
    UpdateAttributesAtServer(); // Prohibited contextual server call.
EndProcedure

&AtServer
Procedure UpdateAttributesAtServer()
    // Work with form attributes.
EndProcedure
```

If the logic only needs explicit parameters and can run outside the form context, use an &AtServerNoContext method that accepts those parameters.

## Sources

* 1C:Enterprise 8.3.27.1786 and 8.5.1.1423 Syntax Assistant, the event entries listed above.
* [1C:Enterprise Developer Guide, Syntax Assistant and form module sections](https://1c-dn.com/library/tutorials/1c_enterprise_developer_guide_8_3_27/)
* [Server call checking in event handlers (Russian)](https://its.1c.ru/db/pubv8devui/content/282/hdoc)
* [GitHub #545](https://github.com/1c-syntax/bsl-language-server/issues/545), [#3473](https://github.com/1c-syntax/bsl-language-server/issues/3473), [#3852](https://github.com/1c-syntax/bsl-language-server/issues/3852)
