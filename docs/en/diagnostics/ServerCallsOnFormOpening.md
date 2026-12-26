# Server call when opening a managed form (ServerCallsOnFormOpening)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description

A direct call to a server method in the client-side `OnOpen` or `OnReopen` handler of a managed form can add a server round trip and increase the time it takes to open the form. For a server function with return value reuse, this can happen on the first call.

The diagnostic reads the event binding from the form metadata. It checks statically resolved calls to accessible server methods of the same form, including methods without form context, and to exported methods of common modules with the Server call flag enabled. At least one compilation context must allow a client-to-server transition outside the local file-mode part of the form. Runtime conditions can further restrict the call. Calls inside client wrappers and implicit server calls require separate analysis.

The diagnostic is disabled by default. Enable it to look for opportunities to reduce server round trips. A finding alone does not mean the call can be removed.

## Examples

The form binds the `OnOpen` event to the `PrepareInterface` procedure.

```bsl
&AtClient
Procedure PrepareInterface(Cancel)
    LoadInitialData();
EndProcedure

&AtServer
Procedure LoadInitialData()
    // Populate form attributes.
EndProcedure
```

When the initial data is already available at form creation, populate the attributes in `OnCreateAtServer`. When reopening an existing form, check whether the data needs refreshing. The right change depends on the purpose of the call and on the inputs available in each event.

If the call starts standard generation of a report based on the Data Composition System, check whether `GenerateOnOpen = True` can be passed when opening the form or set in `OnCreateAtServer`.

## Sources

- [Server call optimization, sections 4.2 and 7.1](https://kb.1ci.com/1C_Enterprise_Platform/Guides/Developer_Guides/1C_Enterprise_Development_Standards/Client_server_interaction/Server_call_optimization/)
