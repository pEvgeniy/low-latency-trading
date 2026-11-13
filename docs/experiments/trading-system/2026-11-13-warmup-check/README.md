# Проверка warmup и стоимости по участкам trace

13 ноября 2026. Пользователь попросил сравнить прежний прогрев с дополнительным
прогревом JVM, отделив его от накопления business history. Изменена только performance
инфраструктура Codex; main runtime/business sources не менялись. Архивные runs сохранены.

## Вопрос и протокол

Гипотеза:256unpaced events в fresh JVM недостаточно для стабилизации JIT; более
длительный прогрев может существенно изменить измеряемые costs. Ускорение не является
обязательным результатом. Проверяем одинаковый state/work, повторяемость между JVM,
compiler/GC counters и профиль costs по участкам одной trace.

W2/DIRECT/CAPACITY/FIFO,seed2402,2048measured+256localwarmup,rate10000,
capacity1024,probes=true,scalar telemetry,Corretto21.0.4+7-LTS,Windows11,
heap256–768MiB. Каждая trace начинает с новых mode/exchange/client/risk/strategy
instances и одинакового seed. Local256warmup остаётся в каждом повторе: размер
истории в начале измерения одинаков, предыдущие traces к нему не добавляются.

Три блока по три fresh JVM:

- legacy:прежний single-trace протокол на текущем binary, windows disabled;
- cold:тот же warmup256,новый wrapper,windows по256events,один measured repeat;
- warm:5полных disposable traces в той же JVM,затем3повтора на новых instances,
  windows по256events во всех traces,включая disposable.

Порядок блоков:L/C/W,W/C/L,C/L/W. Всего9JVM,30trace runs:
3legacy+3cold+15disposable+9warm measurements. Повторы внутри одной JVM не считаются
независимыми forks. Главная сравнительная таблица использует только первый measured
repeat каждой JVM,то есть3независимых JVM на вариант. Число5 — проверяемая точка,
а не универсальный критерий достаточного warmup.

Новые instances не означают новый heap/JIT/cache state. Garbage,GC generations,
compiled code и compilation profiles остаются состоянием JVM; System.gc() не вызывается.
Поэтому это проверка эффекта дополнительного JVM conditioning,а не чистая причинная
изоляция только JIT. Предыдущие instances не используются бизнес-логикой нового повтора.

## Инструментация и её границы

`llt.windowEvents=256` включает предвыделенные cumulative checkpoints только DIRECT;
по умолчанию0,выключено. Дельты:elapsed,owner allocated bytes,GC count/collection time,
CompilationMXBean total compilation time. Final checkpoint включает drain; суммы
окон точно совпадают с whole-phase elapsed/allocated counters.

Boundary MXBean reads и clock calls имеют observer overhead и входят в whole phase;
следующее окно включает работу чтения counters на предыдущей границе. Это не
индивидуальные request latency samples. DIRECT может иметь ответ предыдущего события
на границе окна; окна относятся к итерациям producer/owner loop,не отдельным batches.
Вывод файлов,oracle и сериализация выполняются после measured counters.

CompilationMXBean — агрегатное время compiler threads,не задержка application thread.
Оно может превышать wall time при параллельной компиляции; его нельзя вычитать из
elapsed. Малое значение не доказывает оптимальность всех методов или отсутствие
deoptimizations. GC millis — collector-reported collection time,не pause histogram.

## Результат

Медианы первых measured traces трёх JVM каждого варианта:

| Вариант | Средняя стоимость,µs/event | Пачка2048,ms | Owner B/event | Compiler time,ms | GC reported,ms |
|---|---:|---:|---:|---:|---:|
| Прежний протокол,без окон | 806,12 | 1650,92 | 2 099 228 | не измерялось | 29 |
| Warmup256,с окнами | 818,83 | 1676,96 | 2 099 263 | 1417 | 30 |
| После5disposable traces,с окнами | 1317,01 | 2697,24 | 2 095 420 | 6 | 53 |

Дополнительный прогрев **не ускорил** обработку. В этой серии первые warm measurements
медленнее cold в каждой паре JVM-блоков. Их медианы1,317ms против0,819ms/event.
Allocations почти прежние (изменение меньше0,2%). Контроль legacy/cold806→819µs
не показывает,что именно окна объясняют warm slowdown; точный observer effect
по3forks не установлен. Legacy здесь — текущий binary с выключенными окнами,
не запуск архивного source snapshot предыдущего шага.

Динамика внутри JVM warm-варианта,медианы по3forks:

| Trace | Средняя стоимость,µs/event | Compiler time,ms |
|---|---:|---:|
| Disposable1 | 801,17 | 1211 |
| Disposable2 | 1145,78 | 2898 |
| Disposable3 | 1301,90 | 1036 |
| Disposable4 | 1306,47 | 697 |
| Disposable5 | 1282,97 | 109 |
| Measurement1 | 1317,01 | 6 |
| Measurement2 | 1293,67 | 1 |
| Measurement3 | 1284,88 | 1 |

Три поздних measurements имеют ranges1245,60–1400,00µs/event между всеми forks;
внутри forks ranges1284,88–1329,57 /1245,60–1253,74 /1311,97–1400,00.
Таким образом,256events не обеспечивали малую compiler activity в measured phase.
После5полных traces активность резко меньше,но это не универсальное доказательство
steady state. **Причина замедления после conditioning не установлена**:
понадобятся отдельные CPU/JIT diagnostics при одинаковом business state.
Из этого опыта нельзя заключать,что любой warmup вреден или что JIT обязательно
порождает плохой код; heap/cache/GC состояния также меняются.

## История внутри одной trace

После5disposable traces,первые measurements,медианы по3forks:

| Измеряемые события | µs/event | Owner B/event |
|---|---:|---:|
| 1–256 | 410,82 | 650 743 |
| 257–512 | 565,92 | 1 035 467 |
| 513–768 | 1068,18 | 1 507 958 |
| 769–1024 | 1021,36 | 1 861 774 |
| 1025–1280 | 1483,27 | 2 215 893 |
| 1281–1536 | 1630,56 | 2 806 868 |
| 1537–1792 | 2116,90 | 3 160 842 |
| 1793–2048 | 2087,58 | 3 523 815 |

От начала к концу allocations/event увеличиваются примерно5,4раза,elapsed/event —5,1раза.
Рост не строго монотонен по времени. Это согласуется с имеющимися copies/scans растущего
state,но одна таблица не отделяет все причины времени. Увеличить warmup на том же
экземпляре означало бы также изменить стартовый размер истории — здесь этого не делали.

Старые≈790µs были результатом конкретного short/fresh-JVM протокола,а не гарантированной
steady-state производительностью. Старые A/B allocation reductions относятся к их
протоколу; величины time gains для warmed JVM ещё не перепроверены. Корректность состояния
сохраняется,доказательства достижения [цели](../performance/targets.md) нет.

## Валидация и артефакты

System build/preparePerformance PASS:67test executions,failures/errors/skipped0,
verifyIsolation PASS. Два новых tests:original vs repeated fresh-state authority equality;
полное покрытие окон,partial last window,точные sums elapsed/allocations/GC;
invalid repeat bounds до создания output. [Лог](validation.log),[summary](validation-summary.json).

Все30traces:correctnessPASS,2048sent/completed/fills,256warmup fills;
outstanding/gatewayQueued/rejected/notSent/droppedExternal=0. SHA-256 каждого authority
binary проверен,checksum прежний во всех:
`19e3e9aeea65523f7125e154a01ca1c6c7a006c842764310cf77afc3a1500f2b`.
Проверены340frozen manifest entries. [Verification](verification.json).
Tests закончены до trials;Java CPU preflight за2s не обнаружил activity,
другой OS noise не исключён. JVM flags сохранены,tests/JFR одновременно не запускались.

[Все30runs](summary.csv),[окна](windows.csv),[progression](progression.csv),
[analysis](analysis.json),[raw](raw),[лог](run.log),[preflight](java-preflight.json),
[compiled/source snapshot](instrumented),[копия runner](runner.py).
Live [runner](../warmup-check/run.py),[анализатор](../warmup-check/analyze.py).

После build/preparePerformance,без конкурирующей нагрузки:

```text
python docs/experiments/trading-system/warmup-check/run.py --output <новый-каталог>
python docs/experiments/trading-system/warmup-check/analyze.py <каталог>
```

Default TradingBenchmarkMain продолжает прежний single-trace protocol; новая методика
явно запускается WarmupComparisonMain с JVM properties prewarmRounds/measurementRepeats.
Business source changes не делались. Следующий шаг — объяснить cold/warm divergence
профилированием и применять fresh-state warmed repetitions к дальнейшим A/B;
длительный growing-history эксперимент остаётся отдельной проверкой устойчивости.
