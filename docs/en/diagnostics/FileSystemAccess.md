# File system access (FileSystemAccess)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description
<!-- Описание диагностики заполняется вручную. Необходимо понятным языком описать смысл и схему работу -->
It is important to review your code. Be sure to pay attention to accessing the file system and using “external code”

The found sections of the code must be analyzed, a manual audit of the code must be performed for its correctness and safety.

The diagnostic reports selected constructors, global calls, and file operations on platform types. Examples include
opening a file with an HTML, XML, JSON, or Fast Infoset reader or writer, working with files and file streams,
extracting ZIP archives, and saving documents to disk. A method call requires a single resolved receiver type and a
confirmed member of that type. For overloads that accept a path or a stream, the argument must resolve to a string
or a file stream.

`globalMethods` accepts both bare names (`Method`) and qualified names (`Module.Method`). The case-insensitive
regular expression matches the entire call name. A qualified name matches the first call on a simple identifier.
This project setting matches the spelling in the source. In JSON, use `\\.` for a literal dot. Append your own
names to the default expression with `|` to keep the standard list.

The diagnostic does not track where a path came from or check safe-mode permissions. It may report operations on
temporary files. Platform method checks depend on the types and members available to the language server, including
those supplied by the installed platform's syntax helper.

## Examples
<!-- В данном разделе приводятся примеры, на которые диагностика срабатывает, а также можно привести пример, как можно исправить ситуацию -->
```bsl
    Текст = Новый ЧтениеТекста(ПутьФайла, КодировкаТекста.ANSI); // есть замечание
    Текст = Новый ЗаписьТекста(ПутьФайла, КодировкаТекста.ANSI); // есть замечание

    ЗначениеВФайл(ПутьФайла, ЛичныеДанные); // есть замечание
    КопироватьФайл(ПутьФайла, ДругойПутьФайла); // есть замечание

    МассивИмен = Новый Массив();
    МассивИмен.Добавить(ПутьФайла);
    ОбъединитьФайлы(МассивИмен, ДругойПутьФайла); // есть замечание

    ПереместитьФайл(ПутьФайла, ДругойПутьФайла); // есть замечание
    РазделитьФайл(ПутьФайла, 1024 * 1024 ); // есть замечание
    СоздатьКаталог(ИмяКаталога); // есть замечание
    УдалитьФайлы(ПутьФайла); // есть замечание

    Receiver = New HTMLWriter;
    Receiver.OpenFile(FilePath); // HTMLWriter is resolved
    Receiver = New HTMLWriter;
    Receiver.SetString(); // keeps the output in memory

    // Both calls are reported with
    // ApplicationManagement\\.Launch|RunOSCommandHidden added to globalMethods.
    ApplicationManagement.Launch(ProgramPath);
    RunOSCommandHidden(Command);
```

## Sources
<!-- Необходимо указывать ссылки на все источники, из которых почерпнута информация для создания диагностики -->
<!-- Примеры источников

* Source: [Standard: Modules (RU)](https://its.1c.ru/db/v8std#content:456:hdoc)
* Useful information: [Refusal to use modal windows (RU)](https://its.1c.ru/db/metod8dev#content:5272:hdoc)
* Источник: [Cognitive complexity, ver. 1.4](https://www.sonarsource.com/docs/CognitiveComplexity.pdf) -->
* [File system access from application code (RU)](https://its.1c.ru/db/v8std#content:542:hdoc)
* [Standard: Application launch security (RU)](https://its.1c.ru/db/v8std#content:774:hdoc)
* [Safe operation - Developer's Guide (RU)](https://its.1c.ru/db/v8323doc#bookmark:dev:TI000000186)
