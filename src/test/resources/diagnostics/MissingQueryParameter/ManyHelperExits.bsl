Procedure Run(F1, F2, F3, F4, F5)
    Q = New Query("SELECT &P AS P");
    A = Choice(F1);
    B = Choice(F2);
    C = Choice(F3);
    D = Choice(F4);
    E = Choice(F5);
    If A And B And C And D And E Then
        Q.SetParameter("P", 1);
    EndIf;
    Q.Execute();
EndProcedure

Function Choice(Flag)
    If Flag Then
        Return False;
    EndIf;
    Return True;
EndFunction
