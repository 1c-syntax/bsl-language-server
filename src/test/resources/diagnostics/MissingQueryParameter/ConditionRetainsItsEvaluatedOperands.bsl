Procedure Run()
    Q = New Query("SELECT &P AS X");
    Flag = False;
    If Flag Or Enable(Flag) Then
        Q.SetParameter("P", 1);
    EndIf;
    Q.Execute();
EndProcedure

Function Enable(Flag)
    Flag = True;
    Return False;
EndFunction
