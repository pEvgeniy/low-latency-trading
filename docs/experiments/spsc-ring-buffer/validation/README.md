# Подтверждение padding: повторные JVM и CPU affinity

22 октября 2026. Исследование по запросу пользователя, алгоритм SPSC не менялся.
Результаты полного запуска находятся в raw/. Числа throughput относятся к доставленным
и проверенным сообщениям, а не к сумме offer+poll или retries.

## Что сравнивалось

Обе версии загружают **один и тот же аннотированный SpscRingBuffer.class** из
build/classes/java/contendedSpsc. Различается только `-XX:+RestrictContended` (A,
padding запрещён для пользовательского класса) / `-XX:-RestrictContended` (B, разрешён).
Classpath, JVM flags, cached sequences, capacity1024, offer/poll, message validation
и workload внутри каждого размещения одинаковы. Один SHA-256 bytecode сохранён
в manifest.json. Скрипт также удаляет import/annotations из generated source и требует
точного совпадения с baseline source. Основной production source не менялся.

Для каждого из четырёх размещений выполнено **6 независимых JVM на каждую версию**,
итого48 workers. Шесть соседних пар чередуют A/B и B/A; начальный порядок меняется
между размещениями. JVM выполняются последовательно, tests/JOL не работают одновременно.
В каждой JVM3 warmup,1 allocation diagnostic,5 measurement trials. При подготовке каждой
серии создаются два platform threads, buffer и reusable target; потоки живут всю серию.
Это повторные forks с прогревом методов в той же JVM, не один прогон с общей JIT history.

Unpinned / different cores / SMT: N=10000000 на каждую серию. Same logical CPU:
N=10000 на каждую серию **у обеих версий**. В этом режиме два busy-spin потока
конкурируют за один execution context и зависят от OS preemption; N уменьшен для
ограничения времени эксперимента. Его абсолютный throughput нельзя напрямую сравнивать
с режимами N=10 млн. Это диагностика scheduler contention, не основной performance baseline.
Warmup same-CPU тоже укорочен; самостоятельного доказательства steady-state JIT здесь нет.

Duration: от открытия start latch до join обоих actors. Включает wakeup, генерацию bid/ask,
offer/poll/spin, проверки всех сообщений и termination/join. Выделение объектов,
affinity/native calls, native verification, logging и allocation sampling вне timed loop.
Во время timed trials нет native calls или clock на каждое сообщение.

## Топология и фактическое закрепление

Windows/x64 GetLogicalProcessorInformationEx определил14 физических cores,20 logical
processors,1 package. Cores0 и1 — SMT-capable с EfficiencyClass1 (выбраны одинаковые
классы производительности). Полные masks и соответствия — raw/topology.json.

| Размещение | Producer logical CPU | Consumer logical CPU | Проверенная связь |
|---|---:|---:|---|
| unpinned | OS | OS | Без pinning |
| different_cores | 0 | 2 | Разные physical cores0/1 одного package |
| smt_siblings | 0 | 1 | Два logical CPU physical core0 |
| same_logical_cpu | 0 | 0 | Один logical CPU, time slicing |

Дополнительный WindowsThreadAffinity helper использует Java21 FFM preview для Kernel32.
Каждый actor **до ready/start и до sampling/timing** вызывает SetThreadAffinityMask
с одним битом. Повторный setter проверяет предыдущую mask, GetCurrentProcessorNumber
проверяет текущий CPU. Каждая серия каждого pinned fork имеет обе подтверждённые записи
requested=observed в log. Если mask/CPU не совпадает или native call не работает,
worker завершается ошибкой/timeout; скрипт не принимает такую серию.

Helper поддерживает только Windows/x64 processor group0, CPU0..63. Выбор основан
на OS topology и allowed process mask; не делались предположения о соседстве номеров CPU.
Фиксируются только actors, JVM compiler/GC/service threads не закрепляются.
Ядра не эксклюзивны: OS interrupts и другие процессы не исключены.

FFM/helper — отдельная compileSpscAffinity task с --release21 --enable-preview,
класс отсутствует в обычном runtimeClasspath. Runner загружает helper только при
заданных spsc.producerCpu/spsc.consumerCpu. Во всех validation workers, включая
unpinned и обе padding версии, одинаково заданы --enable-preview и
--enable-native-access=ALL-UNNAMED, чтобы различался только RestrictContended.
Это экспериментальная инфраструктура, не production dependency и не новая логика очереди.

## JOL и correctness

Перед прогонами JOL повторён на том же аннотированном классе с выключенным/включённым
padding. Restricted offsets: producer16, consumer24, cachedConsumer32, cachedProducer40.
Enabled: producer152, cachedConsumer160, consumer296, cachedProducer304.
Windows cache topology сообщает line size64B (raw/topology.json); JOL его не измеряет.
Группы16B отделены128B промежутком: при64B cache lines разные группы не могут разделять
одну линию независимо от адреса начала объекта. Пара внутри группы не обязана
помещаться в одну линию. JOL offsets подтверждают layout, не coherence traffic.
Ограничения JOL0.17 trailing @Contended size и Instrumentation warning сохранены:
см. [предыдущее исследование](../contended/README.md).

Обычный build и те же115 correctness tests на restricted annotated variant прошли;
enabled variant также прошёл115 tests (Gradle подтвердил up-to-date inputs).
Одинаковые FIFO/full/empty/model/overflow/skew tests применяются к обеим версиям.
В runtime скрипт принимает только Processed=N, Invalid=0, ожидаемое число всех фаз
и allocation counters=0/0. Проверки payload ожидают точный sequence и ask=bid+1,
после join очередь должна быть пуста — это выявляет пропуски, дубликаты и reorder.
Один preliminary smoke запуск проверил native helper, счётчики и bounded выполнение
всех четырёх размещений; его числа не включены в итоговую статистику.

## Воспроизведение

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat build :trading-orderbook:testContendedSpsc `
  :trading-orderbook:testContendedSpscRestricted `
  :trading-orderbook:compileSpscAffinity :trading-orderbook:experimentsClasses `
  :memory-layout-lab:spscContendedLayoutRestricted `
  :memory-layout-lab:spscContendedLayout --console=plain
python docs/experiments/spsc-ring-buffer/validation/run_validation.py `
  --jdk C:/Users/progg/.jdks/openjdk-21
```

Python3 использует только standard library (ctypes, subprocess, csv, statistics).
Default output: trading-orderbook/build/reports/spsc-validation. Каждый worker ограничен180s,
subprocess timeout завершает его; успешный summary не создаётся при ошибке.
Доступны параметры --forks, --warmups, --measurements, --messages, --same-cpu-messages,
--timeout, --output; --topology-only выводит топологию без запуска нагрузки.
Следует выбирать новый output dir для нового исследования; raw/ — сохранённый полный запуск.

## Интерпретация распределений

Единица независимого наблюдения — JVM fork. Для каждого fork берётся медиана пяти
measurement rates. Summary содержит min/median/max, sample standard deviation,
IQR (inclusive quartiles), range и все6 fork medians. В fork_results.csv также сохранён
min/max каждого fork, в trial_results.csv — все240 measurement rates. All_phases.csv
содержит warmup/diagnostic/measurement counters, environments/logs хранятся по workers.
Тридцать trials одного размещения/варианта не считаются30 независимыми JVM.

Это распределения throughput серий, не распределение message latency. Анализ
не доказывает конкретные coherence events: hardware counters здесь не измерялись.
Выбор шести forks ограничивает статистическую уверенность, warmup ограничен тремя
сериями, состояние частот/температуры CPU не контролируется. Размещения проверялись
последовательно, а не в случайном порядке; A/B чередовались внутри размещений.

## Фактические результаты

Среда: i5-13600KF, Oracle OpenJDK21+35-2513, Windows11/amd64, Gradle9.6.0,
Python3.11. Base HEAD8a3281a6e2a49459f10de573dbe80811270bd649 с незакоммиченным
экспериментом. Новые native/helper и source validation не меняли offer/poll.
Measured queue bytecode SHA-256:
`6fb07a2e7a975065f5a6884642b7b9219e20d1dc52eed2017065ef78c793d1e2`.
После эксперимента повторно проверено совпадение hash. Source snapshots в raw/sources/.

Все48 workers,432 фазы завершены успешно. Всего передано3241080000 сообщений,
**1620540000 на каждую версию**, Invalid=0. Полных measurement trials240,
allocation diagnostics48: Producer/Consumer0/0 bytes во всех случаях. Числа включают
warmup/diagnostic/measurement workload; smoke исключён. Wall time workers суммарно66.4s.

В таблице распределение **шести fork medians**, единицы — млн сообщений/с.
SD — sample standard deviation, IQR — Q3−Q1. Не округлённые значения и все наблюдения
сохранены в CSV; шесть medians каждого варианта приведены также в summary.csv.

| Размещение | Padding | Min | Median | Max | SD | IQR |
|---|---|---:|---:|---:|---:|---:|
| Без affinity | off | 84.072 | 131.677 | 155.429 | 27.563 | 37.003 |
| Без affinity | on | 204.442 | 244.894 | 270.482 | 26.633 | 37.631 |
| Разные physical cores0/2 | off | 49.802 | 124.510 | 155.904 | 41.006 | 49.126 |
| Разные physical cores0/2 | on | 99.960 | 211.233 | 280.364 | 72.528 | 99.944 |
| SMT siblings0/1 | off | 130.518 | 135.779 | 189.670 | 28.039 | 41.986 |
| SMT siblings0/1 | on | 293.293 | 390.784 | 408.981 | 42.529 | 13.803 |
| Один logical CPU0/0,10K | off | 0.028753 | 0.156366 | 0.229416 | 0.087195 | 0.140275 |
| Один logical CPU0/0,10K | on | 0.027903 | 0.064293 | 0.219414 | 0.089367 | 0.143527 |

![Шесть пар независимых JVM и распределения fork medians](fork-distributions.png)

Линии соединяют соседние A/B пары, whiskers показывают min/max, box — межквартильный
диапазон, горизонтальная черта — медиана. Шкалы panels разные. Plot source plot_results.py
использует matplotlib3.7.1; SVG тоже сохранён для экспорта.

Enabled padding дал более высокую median fork rate в6/6 соседних пар unpinned,
5/6 different cores и6/6 SMT. Для unpinned/SMT ranges fork medians не пересекаются,
для different cores пересекаются и одна пара показала обратный результат.
На same logical CPU выигрышей3/6, ranges сильно перекрываются, медиана enabled ниже.
Общий стабильный выигрыш для всех размещений **не подтверждён**.

Повторные forks и чередование укрепили локальное наблюдение улучшения при двух
одновременно исполняющихся actors. При этом размещение на одном logical CPU и разный
N — отдельная scheduler-bound диагностика: направление эффекта там непоследовательно,
приписывать разность medians одному padding нельзя. Конкретная hardware-причина
разницы на SMT или разных cores также не установлена: не измерялись invalidations,
cache misses, частоты CPU и compiler phase. Нельзя заключить, что SMT всегда лучше
разных cores или что получен универсальный коэффициент ускорения.

Источники:

- [Microsoft: GetLogicalProcessorInformationEx](https://learn.microsoft.com/en-us/windows/win32/api/sysinfoapi/nf-sysinfoapi-getlogicalprocessorinformationex).
- [Microsoft: SetThreadAffinityMask](https://learn.microsoft.com/en-us/windows/win32/api/winbase/nf-winbase-setthreadaffinitymask).
- [Java21 FFM Linker, preview API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/foreign/Linker.html).
