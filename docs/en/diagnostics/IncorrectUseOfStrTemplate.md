# Incorrect use of "StrTemplate" (IncorrectUseOfStrTemplate)

<!-- Блоки выше заполняются автоматически, не трогать -->
## Description
<!-- Описание диагностики заполняется вручную. Необходимо понятным языком описать смысл и схему работу -->
When using the `StrTemplate` method, you must carefully compose the template string and pass the correct number of parameters. So, it is quite easy to make mistakes when passing values for `StrTemplate`.

It is important to remember that
- `StrTemplate` only accepts parameters from `%1` to `%10`
- if you want to pass a number immediately after the template, you need to add parentheses - `"%(1)45"`

The diagnostic checks a local variable when every path to the call yields the same string.
It follows string literals and copies of other local variables.
A branch that returns before the call does not contribute a value. A loop may run zero times.
The diagnostic skips the check if the value depends on a function result or a call may have changed it by reference.

## Examples
<!-- В данном разделе приводятся примеры, на которые диагностика срабатывает, а также можно привести пример, как можно исправить ситуацию -->

Option 1 - the number of values passed after the template string is not equal (less or more) to the maximum number from a string like %N inside the template string

  - `StrTemplate("Name (version %1)"); // not passed required parameter for %1`
  - `StrTemplate("%1 (version %2)", Name); // not passed required parameter for %2`

Option 2 - no values are passed at all, except for a formatted string due to the large number of parentheses inside a simple expression with `NStr` and `StrTemplate`:

  - `StrTemplate(NStr("en='Name (version %1)'", Version()));`

Here mistake not closed parenthesis for `NStr`. As a result, the expression after evaluating `NStr` becomes empty. 
It is rather difficult to detect such an error by reading the code due to the presence of parentheses. And you can only catch it at runtime by getting an exception.

Correct option
  - `StrTemplate(NStr("en='Name (version %1)'"), Version());`

Option 3 - correct example of passing digits immediately after a template value
  - `StrTemplate("%(1)2", "MyString"); // "MyString2"`

Option 4 - template in a local variable

```bsl
Template = "%1 / %2";
Copy = Template;
Template = GetTemplate();
Result = StrTemplate(Template, Name); // Unknown template
Result = StrTemplate(Copy, Name); // Missing argument for %2
```

## Sources
<!-- Необходимо указывать ссылки на все источники, из которых почерпнута информация для создания диагностики -->
<!-- Примеры источников

* Источник: [Стандарт: Тексты модулей](https://its.1c.ru/db/v8std#content:456:hdoc)
* Полезная информация: [Отказ от использования модальных окон](https://its.1c.ru/db/metod8dev#content:5272:hdoc)
* Источник: [Cognitive complexity, ver. 1.4](https://www.sonarsource.com/docs/CognitiveComplexity.pdf) -->

- [Standard: Localization Requirements (RU)](https://its.1c.ru/db/v8std/content/763/hdoc)
