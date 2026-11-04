# LLT-011.1 — Tiered Compilation, OSR и runtime type profile

Дата: 30 октября 2026. Реализация и запуски выполнены Codex по прямому запросу;
это не отметка о самостоятельной реализации учащегося.

## Сценарий и гипотезы

`JitCompilationLab` находится в отдельном `jitLab` source set модуля
`trading-orderbook`, без dependencies на production-код и без новых библиотек.
OrderBook и Ring Buffer не изменены. Исходного «примера выше» в запросе нет:
для воспроизводимости здесь явно зафиксированы выбранные формулы.

`PricingRule.apply(long)` имеет две реализации: `TightRule` возвращает `price+1`,
`WideRule` — `price+7`. Обе final, stateless и создаются **до** первой фазы.
Таким образом, эксперимент меняет observed receiver profile уже загруженных
классов, не смешивая это с появлением новой реализации при class loading.

В `hotLoop(rule, iterations, seed)` суммируется
`apply(rule, (i + (long) seed) & 1023)`. Статический `apply` содержит единственный
interface call site. Receiver неизменен внутри одного вызова hotLoop, а меняется
между вызовами. Seed читается из CLI; выбран 17.

| Фаза | Вызовы hotLoop | Итерации в вызове | Receiver |
|---|---:|---:|---|
| osr-tight | 1 | 4 000 000 | TightRule |
| mono-tight | 12 000 | 256 | TightRule |
| new-wide | 12 000 | 256 | WideRule |
| mixed | 12 000 | 256 | TightRule / WideRule через один вызов |

Гипотезы: длинный первый вызов вызовет OSR; профиль одного receiver позволит
C2 встроить его реализацию; добавление второго receiver изменит compilation
decisions. Последнее само по себе не гарантирует deoptimization.
Критерии: `%` и BCI в compilation log; `inline (hot)` и `TypeProfile` в inlining
log; изменение состава типов. Если таких записей нет, соответствующий эффект
по этому запуску не подтверждён. Искусственные thresholds, force-inline и
запреты компиляции не применялись.

Контракт: один application thread; `rule != null`, `iterations >= 0`, seed в
0..1023. При нарушении — NPE / IAE до цикла; ноль итераций даёт 0. Для заданных
правил сумма помещается в long даже при `Integer.MAX_VALUE` итераций.
Время O(iterations), дополнительная память O(1); в валидном теле цикла нет явных
allocations. Это не утверждение о zero-allocation всей JVM. Передача произвольной
mutable PricingRule потребовала бы собственного thread-safety контракта.

## Воспроизведение

Из корня репозитория, PowerShell:

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/corretto-21.0.4'
.\gradlew.bat clean build :trading-orderbook:jitLabClasses --console=plain
& .\docs\experiments\jvm-jit\run.ps1 -JdkHome $env:JAVA_HOME
```

Для другого JDK 21 указать его путь. Скрипт перезаписывает выбранную папку;
для нового исследования задавать `-OutputDir <новая-папка>`.
Один запуск без сбора файлов: `gradlew.bat :trading-orderbook:jitCompilationLab`.

Три последовательных независимых JVM на каждый режим: порядок в каждом блоке
`-Xint`, `-XX:TieredStopAtLevel=1`, default. Затем две отдельные JVM:

```text
java -XX:+PrintCompilation -cp <classes> org.hft.experiments.jit.JitCompilationLab 17
java -Xbatch -XX:+UnlockDiagnosticVMOptions -XX:+PrintCompilation -XX:+PrintInlining -cp <classes> org.hft.experiments.jit.JitCompilationLab 17
javap -classpath <classes> -c -p <main> <main>$PricingRule <main>$TightRule <main>$WideRule
```

`<classes>` — `trading-orderbook/build/classes/java/jitLab`, `<main>` — полное
имя JitCompilationLab. Script передаёт имена nested classes без shell expansion.
Каждый worker ограничен 120 s; nonzero exit, stderr или неверный checksum
останавливает сбор. Unit tests/сборка не выполнялись одновременно с timing runs.

`-Xbatch` используется **только** в inlining worker: гипотеза — ожидание завершения
компиляции даст увидеть monomorphic C2 до смены receiver. При пробном запуске
с глобальным PrintInlining и background compilation C2 успевал собрать уже оба
типа. Итоговый inlining log с `-Xbatch` подтверждает сначала один, затем два типа.
Это изменение scheduling компилятора, поэтому его время не входит в сравнение.
Результаты пробного запуска не входят в таблицу ниже.

Окружение: Corretto 21.0.4+7-LTS, OpenJDK 64-Bit Server VM, Windows
10.0.26200 (Windows 11), Intel Core i5-13600KF. Affinity, P/E placement,
частоты CPU и фоновая активность ОС не контролировались. JVM flags каждого
worker записаны в его файле, hash Java source — в `source-sha256.txt`.

## Байткод

Полный результат — [bytecode.txt](bytecode.txt).

- `apply`: `aload_0`, `lload_1`, **BCI 2 `invokeinterface`**, `lreturn`.
  Параметр `3` у invokeinterface учитывает receiver и два slots аргумента long.
- `hotLoop`: BCI 0..31 — валидация; 32..35 — инициализация sum/i;
  **37 — заголовок цикла**, 40 `if_icmpge 66` — выход;
  43..59 — вычисление и накопление; 55 `invokestatic apply`;
  60 `iinc 5,1`; **63 `goto 37` — backedge**; 66..67 — возврат.
- Отдельного opcode «for» нет: цикл выражается условным и обратным переходами.
  Long-сумма использует `ladd`/`lstore`; индекс — int. Реализации правил занимают
  4 и 6 bytes. `invokedynamic` в печати main/phase относится к string concatenation.

## Наблюдения PrintCompilation

Полный [compilation.log](compilation.log), выборка
[compilation-lab.txt](compilation-lab.txt). Compilation IDs относятся только
к этому процессу, не являются стабильными идентификаторами методов.

| ID | Уровень | Метод | Наблюдение |
|---:|---:|---|---|
| 250 / 253 | 3 / 4 | static apply | C1, затем C2 |
| 251 / 254 | 3 / 4 | TightRule.apply | отдельные compilations реализации |
| 252 / 255 | 3 / 4 | hotLoop @ 37 | `%`: OSR, вход в заголовок цикла |
| 346 | 4 | hotLoop | обычный entry, без `%` и `@ 37` |
| 350, 352, 358 | 4 | apply / hotLoop | последующие compilations после смены профиля |

Слева время в ms от старта VM, затем ID, flags, compilation level, метод и
размер **байткода**, не native code. В inlining worker `b` означает blocking
compilation из-за `-Xbatch`. `%` обозначает OSR compilation; запись о компиляции
сама не показывает точный момент перехода application thread в native code.

`made not entrant` встречается и при замене C1 на C2 в первой фазе, когда
WideRule ещё не вызывался. Позднее у C2 hotLoop/apply такие записи появляются
после `PHASE new-wide`. Это согласуется со сменой оптимизированных версий;
конкретную причину каждого перехода этот лог не устанавливает.
Вывод Java и compiler threads местами перемешан внутри строк: выборка оставляет
эти строки как есть. Нельзя использовать соседство строк как строгий timeline.

## Наблюдения PrintInlining

В [inlining.log](inlining.log) сохранены compilation headers и дерево решений:

1. Строки 1060..1068: C1 для static apply сообщает `no static binding` у
   interface call; C2 ID261 встраивает TightRule.apply и показывает
   `TypeProfile (5119/5119 counts)` для TightRule.
2. Строки 1081..1085: OSR C2 ID264 встраивает static apply на BCI55 и затем
   TightRule.apply на BCI2; профиль 46080/46080 — один тип.
3. Строки 1663..1672: до new-wide есть новые OSR/обычная C2 версии hotLoop
   (ID356/357), обе с TightRule-only profile 94208/94208.
4. Строки 1685..1699: после new-wide старые C2 ID357 и ID261 становятся
   not entrant; ID363 встраивает **обе** реализации в apply,
   ID364 — обе реализации через apply в hotLoop. В последнем профиле
   WideRule 132/94340 и TightRule 94208/94340.

Таким образом, новый профиль здесь остался bimorphic и позволил встроить оба
маленьких метода. Эти counts — накопленный профиль на момент компиляции,
не доли фаз и не число всех реально выполненных операций.
Отдельная compilation TightRule.apply не доказывает, что горячий caller
вызывает её: caller может содержать собственную встроенную копию.
В phase встречается `inlining prohibited by policy` для hotLoop: отсутствие
встраивания именно этого caller/callee edge не отменяет inlining внутри hotLoop.

**Фактическая deoptimization активного frame не подтверждена.** Не собирались
runtime uncommon-trap events, JFR Deoptimization events или иной прямой trace
восстановления interpreter frames. По PrintCompilation/PrintInlining видны
смена профиля, новые compilation decisions и not-entrant transitions;
утверждать по ним, что конкретный активный вызов deoptimized, нельзя.

## Сравнение времени и результатов

В таблице ms на **всю фазу**, median [min; max] по трём JVM. Raw —
`interpreter.txt` / `c1.txt` / `tiered.txt` и варианты `-2`, `-3`;
сводные 36 строк — [timings.csv](timings.csv).

| Фаза | -Xint | C1 level 1 | Default Tiered |
|---|---:|---:|---:|
| osr-tight | 91.726 [91.280; 91.785] | 7.340 [7.332; 7.380] | 3.967 [3.898; 4.140] |
| mono-tight | 72.111 [71.199; 72.592] | 4.816 [4.807; 4.898] | 3.883 [3.831; 3.975] |
| new-wide | 72.477 [72.270; 73.270] | 6.366 [6.360; 6.379] | 3.397 [3.145; 3.583] |
| mixed | 72.434 [71.523; 73.465] | 6.385 [6.385; 6.387] | 5.866 [0.736; 6.115] |

Во всех **11 workers** checksum **3 418 482 048**, и каждая фаза совпала с
независимым oracle: 2 049 906 048 / 446 976 000 / 465 408 000 / 456 192 000.
Oracle суммирует полные циклы 0..1023 арифметической формулой и остаток;
не вызывает PricingRule и находится вне timed region.

Timed region включает вызовы hotLoop, выбор правила, loop и checksum accumulation.
Первый print marker, проверка результата и печать RESULT — вне таймера.
JVM startup целиком не измеряется, но compilation/OSR/recompilation во время
фазы входит в elapsed. Warmup не отделён: наблюдение переходных режимов —
цель упражнения. Между фазами общая история профиля, их нельзя считать
независимыми benchmarks. WideRule выполняет другую арифметику, поэтому разность
new-wide и mono-tight не является чистой стоимостью смены типа.

Это три коротких samples без JMH, confidence intervals, disassembly и контроля
CPU placement. Особенно широкий диапазон mixed у Tiered показывает зависимость
от готовности compiler code; один такой sample не доказывает конкретный механизм
ускорения. Diagnostic timings исключены. Нельзя вывести steady-state cost,
стоимость одного invokeinterface, deoptimization pause, production latency
или ускорение OrderBook. Проверки результата препятствуют простому удалению
неиспользуемого вычисления, но не запрещают законные loop optimizations JIT.

## Ответы на вопросы

1. **Interpreter, C1, C2.** Interpreter выполняет bytecodes без JIT-компиляции
   Java-метода в native code. C1 быстро создаёт оптимизированный native code;
   levels 1/2/3 различаются profiling: без него / ограниченный / полный.
   C2 (level4) тратит больше ресурсов на глубокие оптимизации.
   `-Xint` отключает JIT Java-методов; `TieredStopAtLevel=1` ограничивает JIT C1.
   Это не означает, что все методы обязательно компилируются.
2. **Runtime profiling.** Статического bytecode недостаточно, чтобы узнать
   горячие методы, вероятности веток и фактические типы receiver.
   Профиль позволяет направлять compilation budget и строить спекулятивные
   оптимизации. Политика адаптивна; обязательного маршрута через все уровни нет.
3. **OSR.** Позволяет продолжить уже выполняющийся горячий цикл в compiled
   version с переносом live state. Обычная compilation создаёт вход с начала
   метода для последующих вызовов; один длинный вызов может разогреть backedges
   без большого invocation count. Здесь OSR entry BCI37 совпадает с заголовком.
   Уровни и переходы описаны в [OpenJDK compilation policy](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/compiler/compilationPolicy.hpp).
4. **invokeinterface и native dispatch.** Bytecode задаёт семантику вызова,
   но JIT может использовать type information, guards и inlining. Вместо
   косвенного вызова возможны проверка типа и встроенная арифметика.
   В нашем логе подтверждены inlining decisions; точная последовательность
   машинных инструкций без disassembly не установлена.
5. **Появление второго типа.** Если предусмотрен fallback, он обслуживает
   новый receiver. Если спекулятивный guard ведёт в uncommon trap, возможен
   deoptimization с восстановлением interpreter state и дальнейшим reprofiling.
   Затем возможна recompilation под два типа или общий dispatch.
   Здесь подтверждён bimorphic inlining, runtime deoptimization — нет.
6. **made not entrant.** Означает, что в эту native version больше не следует
   входить заново. Это состояние nmethod, а не свидетельство преобразования
   активного frame в interpreter frames. Например, более новая compilation
   может заменить прежнюю без такого преобразования. Различать invalidation
   и выполнение deoptimization помогают [OpenJDK nmethod](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/hotspot/share/code/nmethod.cpp)
   и [Deoptimization runtime](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/runtime/deoptimization.cpp).

## Проверка и итог review

`clean build :trading-orderbook:jitLabClasses` — PASS, полный вывод в
[build.txt](build.txt). Всего 284 JUnit executions, 0 failures/errors/skipped;
сводка — [test-summary.json](test-summary.json), новые tests — [junit.xml](junit.xml).
Два JUnit tests проверяют оба правила на границах цикла
(counts 0/1/255/1023/1024/1025/4097; seeds 0/17/1023), null и неверные числа.
Проверки результатов есть также в каждом JVM worker. Исходники production
не изменены, новых dependencies нет. Следующий этап не начинался.
