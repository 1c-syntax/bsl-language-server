Procedure Run()
    Q = New Query("SELECT &P AS X");
    Prev = MakeStruct();
    If Prev.Level > 1 Then Return; EndIf;
    Cur = MakeStruct();
    Cur.Level = 5;
    If Prev.Level > 1 Then Q.Execute(); EndIf;
EndProcedure

Function MakeStruct()
    Return New Structure("Level", 0);
EndFunction
