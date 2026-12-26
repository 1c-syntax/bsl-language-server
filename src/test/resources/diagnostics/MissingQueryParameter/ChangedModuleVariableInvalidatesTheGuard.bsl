Var Settings, Q;

Procedure Run() Export
    If ValueIsFilled(Settings) Then
        Q = New Query("SELECT &P AS X, &Other AS Y");
        Prepare();
        If ValueIsFilled(Settings) Then
            Q.SetParameter("P", 1);
        EndIf;
        Q.Execute();
    EndIf;
EndProcedure

Procedure Prepare()
    If ValueIsFilled(Settings) Then
        Q.SetParameter("Other", 1);
    EndIf;
    Settings = ReadSettings();
EndProcedure
