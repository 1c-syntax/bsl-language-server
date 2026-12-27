Procedure Run()
    Q = New Query("SELECT &Template AS X");
    Prepare(Q.Text);
    Q.Execute();
EndProcedure
Procedure Prepare(Text)
    Text = StrReplace(Text, "&Template", "&Actual");
EndProcedure
