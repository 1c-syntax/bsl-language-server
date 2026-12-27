Function Run(Flag)
    Q = New Query("SELECT &P");
    If Flag Then
        Q.SetParameter("P", 1);
    EndIf;
    If Not (Flag) Then
        Return Q;
    EndIf;
    Return Q.Execute();
EndFunction
