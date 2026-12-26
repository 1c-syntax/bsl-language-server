&AtClient
Procedure PrepareFirstView(Cancel)
    PopulateServer();
    Result = ReadServerValue(RpcService.Lookup());
    ClientUi.Update();
    ForwardClient();
    RpcService.Internal();
    Missing();
#If Server Then
    PopulateServer();
#ElsIf ThinClient Then
    PopulateServer();
#EndIf
    RpcService.Fetch();
EndProcedure

&НаКлиенте
Процедура ОбновитьПанель(Параметры)
    ЗагрузитьБезФормы();
    LocalOnBothSides();
КонецПроцедуры

&AtServer
Procedure CreateReportForm(Cancel, StandardProcessing)
    PopulateServer();
EndProcedure

&AtClient
Procedure CloseLater()
    PopulateServer();
EndProcedure

&НаКлиенте
Процедура ПриОткрытии(Отказ)
    PopulateServer();
КонецПроцедуры

&AtClient
Procedure OnReopen(Parameters)
    PopulateServer();
EndProcedure

&AtClient
Procedure ForwardClient()
    PopulateServer();
EndProcedure

&AtServer
Procedure PopulateServer()
EndProcedure

Function ReadServerValue(Value)
    Return Value;
EndFunction

&НаСервереБезКонтекста
Процедура ЗагрузитьБезФормы()
КонецПроцедуры

&AtClientAtServerNoContext
Procedure LocalOnBothSides()
EndProcedure
