Procedure Entry()
    If False Then
        Helper();
    EndIf;
EndProcedure

Procedure Helper()
    Q = New Query("SELECT &P AS X");
    Q.Execute();
EndProcedure
