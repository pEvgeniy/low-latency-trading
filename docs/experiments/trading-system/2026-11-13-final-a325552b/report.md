# LLT-024.2 — финальный прогон после двух коммитов

Дата: 13 ноября 2026. Проверяемый commit: `a325552bc7fccaf237e47a0f5670a1414a69ae62`.

**Средняя стоимость без pacing — 17,40 мкс/event. Цель scheduled p99 < 1 мс пока не достигнута: 6,84 мс, диапазон 5,23–9,26 мс.** Correctness прошла во всех 48 traces, потерь нет. Практический ориентир целиком не принимается.

## Что зафиксировано в Git

1. `3522a58f` — History Growth Profiling и оптимизации Risk accountsByRoot, MatchingEngine historical sets, StrategyLedger normal-fill updates с проверками атомарности и replay.
2. `a325552b` — инкрементальный unresolved-orders counter в OwnOrderTracker вместо полных scans при readiness checks, tests и отдельные измерения этого изменения.

Финальный прогон выполнен после обоих коммитов. Runtime и performance Java sources в этом прогоне не менялись. Эти результаты и отчёт подготовлены отдельно от двух коммитов. Это validation текущей версии, не новый A/B с предыдущим кодом. Исторический результат step15 «190 → 22 мкс/event» получен на коротких 2048-event traces; его нельзя напрямую делить на текущий результат для оценки нового ускорения.

## Проверка correctness

Команда перед измерениями:

```powershell
.\gradlew.bat clean build :trading-system:preparePerformance :trading-system:simulationDemo
```

BUILD SUCCESSFUL. 754 test executions: trading-system 113, trading-labs 631, memory-layout-lab 10; failures/errors/skipped — 0. verifyIsolation обоих модулей и verifySbeDependencies прошли. Tests и сборка не выполнялись одновременно с benchmark.

R1–R4 replay/oracle hashes остались прежними:

| Replay | SHA-256 |
|---|---|
| R1 | `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038` |
| R2 | `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e` |
| R3 | `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca` |
| R4 | `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad` |

Во всех 48 traces: 50000 sent/completed/fills, rejected/notSent/dropped/outstanding/queued-at-end — 0. Все 48 verified-authority.bin совпали:
`a20319af21e3d747f3abc4ea5d94b7b187c802f6a547519590386deb26e53503`.
Это checksum 50000-event trace; он не обязан совпадать с checksum старого 2048-event trace. Проверены все 369 записей frozen manifest; оконные elapsed/allocated суммы точно совпадают с итогами каждой фазы.

Доказательства: [build log](validation.log), [JUnit XML](tests/), [test totals](test-totals.json), [analysis](analysis.json), [frozen manifest](committed/sha256.json).

## Условия эксперимента

- Windows build 26200, Amazon Corretto 21.0.4+7-LTS; heap `-Xms256m -Xmx768m`.
- DIRECT / W2 / CAPACITY / FIFO, seed 2402, 50000 measured events, local warmup 256, window 1000 events.
- Две независимые серии: scheduled 10000 events/s и unpaced rate=0. Три отдельные JVM на серию.
- В каждой JVM: пять полных disposable prewarm traces, затем три late measurement traces. Итого 48 traces, из них 18 late: девять на серию.
- Между traces business state создаётся заново; warmup прогревает JVM, но история предыдущего trace не переносится. Максимум 50256 заполненных own orders за trace.
- Scheduled trace длится около 5 секунд. Девять late traces дают примерно 45 секунд суммарного времени, **это не непрерывный 45-секундный run**.
- `llt.transactionDiagnostics=false`, `llt.jfrPhase=true` для owner interval counters. JFR recording и profiling agents в финальном прогоне выключены. Нет принудительного System.gc или новых JIT flags.

Точные команды каждого fork находятся в raw/*/command.json; [environment](environment.json), [JDK version](java-version.txt), [runner](run.py).

## Результаты

Центральное значение: median трёх late repeats внутри каждого fork, затем median трёх fork medians. Диапазон — min/max всех девяти late traces. Percentiles взяты из отдельных trace histograms; это не объединённая histogram.

| Метрика | Scheduled 10000/s | Unpaced |
|---|---:|---:|
| Elapsed всего trace | 4999,97 мс (4999,92–5003,99) | 870,02 мс (807,32–942,12) |
| Elapsed / 50000 events | 100,00 мкс (100,00–100,08) | **17,40 мкс (16,15–18,84)** |
| FullCycle p99 от фактического старта | 74,05 мкс (64,61–81,66) | 34,02 мкс (31,62–50,11) |
| ScheduledFullCycle p99 от планового старта | **6,84 мс (5,23–9,26)** | Не использовать как latency при 10000/s |
| ScheduledFullCycle p99.9 | 14,90 мс (8,41–23,72) | — |
| ScheduledFullCycle max | 19,02 мс; худший trace 27,92 мс | — |
| Owner allocated bytes/event | 47157 (24855–48444) | 25047 (24879–26719) |
| Количество GC за trace | 31 (16–32) | 11 (9–14) |
| Collector-reported GC time за trace | 150 мс (110–156) | 93 мс (84–110) |

Allocated bytes/event — счётчик allocations измеряемого owner, не retained heap и не все allocations JVM. GC time — агрегат MXBean, **не histogram stop-the-world pauses**.

При 10000/s новые события запланированы через 100 мкс. Поэтому elapsed/count около 100 мкс ожидаемо включает ожидание следующего события. Оценка средней стоимости обработки здесь — отдельная unpaced серия, 17,40 мкс/event. Обратная величина около 57,5 тыс. events/s описывает этот finite batch, а не доказанный sustained throughput.

ScheduledFullCycle отсчитывается от момента, когда событие должно было начаться согласно rate. Если поток задержался, ожидание попадает в эту метрику. FullCycle отсчитывается от фактического начала обработки и такого ожидания не показывает. Поэтому 74 мкс и 6,84 мс совместимы; последнее значение нельзя скрыть быстрым временем обработки.

В unpaced серии все события due в начале batch. Её scheduled-метрики отражают накопление времени batch и не характеризуют очередь с независимым источником 10000/s.

## Зависимость от истории и ограничения

По 90 early и 90 late окнам unpaced серии median elapsed/event: первые 10000 событий — 15,08 мкс, последние 10000 — 16,22 мкс. Среди окон без зарегистрированного GC: 14,41 → 14,84 мкс. Это описательная проверка окон, не доказательство отсутствия истории в стоимости: выборка окон отличается, GC/JIT и OS effects не устранены. [Window summary](window-stability.json), [все окна](windows.csv).

В scheduled серии median ранних/поздних окон около 100 мкс/event: pacing маскирует запас производительности. Отдельные окна короче этого уровня возможны при догоняющей обработке после задержки.

История всё ещё сохраняется. Отсутствие OOM при heap 768 MiB и 50000 events не доказывает ограниченное потребление памяти на длинном run. Это DIRECT/W2, без независимого внешнего producer; SPSC/IPC/W3 в этом прогоне не проверялись. Продолжительность непрерывного acceptance run и memory budget ещё нужно определить отдельно.

## Решение по практическому ориентиру

| Критерий | Результат |
|---|---|
| Correctness и отсутствие потерь | PASS, 48/48 traces |
| Средняя unpaced стоимость < 100 мкс/event | PASS, 9/9 late traces |
| Scheduled p99 < 1 мс при 10000/s | **FAIL, 0/9 late traces** |
| Длительная стабильность latency и bounded memory | Не доказаны этим finite experiment |

Общая цель не достигнута. Наблюдаемая средняя стоимость оставляет запас для 10000/s, но tail latency остаётся выше ориентира.

## Следующий отдельный шаг

В предыдущем step15 JFR обнаружил создание capturing callback `this::response` в due-time polling loop BenchmarkRunner.run. После ускорения business path поток чаще ждёт следующего события, поэтому этот harness allocation hotspot стал существенным. В финальном прогоне loop намеренно оставлен прежним; повышенные scheduled allocations и GC совместимы с этой гипотезой, но финальный run без JFR не доказывает, что все задержки вызваны именно ею.

Следующий небольшой эксперимент: сохранить response consumer один раз, проверить correctness и повторить **те же** 50000-event серии. Сравнить scheduled allocations, scheduled p99 и unpaced стоимость. Если tails останутся высокими, снять JFR на длинной scheduled серии и сопоставить задержки с GC pauses, compilation и scheduling. Результаты нового harness не смешивать с этим baseline.

## Воспроизведение и файлы

Runner требует HEAD a325552b и отсутствие изменений runtime/build sources. После указанной сборки, из root проекта:

```powershell
python docs/experiments/trading-system/2026-11-13-final-a325552b/run.py capture
foreach ($series in @('scheduled', 'unpaced')) {
    foreach ($fork in 0..2) {
        python docs/experiments/trading-system/2026-11-13-final-a325552b/run.py run --series $series --fork $fork
        if ($LASTEXITCODE -ne 0) { throw 'Final run failed' }
    }
}
python docs/experiments/trading-system/2026-11-13-final-a325552b/analyze.py
```

**Это команды для новой копии run directory с пустым raw/**: существующие raw results и frozen snapshot не перезаписывать. Скопировать runner/analyzer в соседний каталог той же глубины; они определяют output по своему расположению. Capture использует snapshot-step2/run.py как helper. Сохранённые classpath/command paths относятся к машине измерения.

[Все 48 traces](traces.csv) · [6 fork medians](forks.csv) · [2400 windows](windows.csv) · [Raw results](raw/) · [Frozen sources/classes](committed/) · [Анализатор](analyze.py) · [Практический ориентир](../performance/targets.md).
