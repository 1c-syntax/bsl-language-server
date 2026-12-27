Procedure Run() Export
    Q = New Query("SELECT &A AS X, &B AS Y");
    ReplaceParameters(Q, "&A
    |
    |&B");
    Q.Execute();
EndProcedure

Procedure ReplaceParameters(Val Q, Val Names)
    For I = 1 To StrLineCount(Names) Do
        Name = StrGetLine(Names, I);
        If Not ValueIsFilled(Name) Then
            Continue;
        EndIf;
        Q.Text = StrReplace(Q.Text, Name, "1");
    EndDo;
EndProcedure
