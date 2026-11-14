# Шаг 1: allocations telemetry harness

13 ноября 2026. Изменение инфраструктуры выполнено Codex по запросу двигаться к оптимизации небольшими шагами.

Гипотеза: harness вызывает `GatewayControl.status()` ради двух чисел и тем самым
копирует histories/reservations. Если заменить эти наблюдения на scalar reads,
allocations уменьшатся при одинаковых командах и итоговом состоянии.
Критерий принятия: снижение owner B/event во всех трёх A/B-парах и одинаковый
authority checksum. Ускорение по latency критерием этого короткого опыта не является.

## Изменение и контракт

Добавлены `queuedCommandCount()` и `availableTokens()`: O(1), без создания snapshots,
под существующим monitor `risk`. Чтение tokens сохраняет lazy refill из `status()`;
оба метода не dispatch/expire команды. Два отдельных чтения не образуют атомарный snapshot.
Нового happens-before protocol нет: видимость обеспечивается прежним monitor.

Только harness использует новые методы. Business-вызовы `status()`, risk rules,
matching и QuoteManager сохранены. Default telemetry теперь `scalar`;
`-Dllt.snapshotTelemetry=true` включает прежние полные snapshots для A/B на одном binary.
В summary.properties сохраняется выбранный вариант.

## Проверка

`:trading-system:build :trading-system:preparePerformance` — PASS, 51 test executions,
failures/errors/skipped 0, verifyIsolation PASS. Новый test проверяет обе очереди,
совпадение scalar/status, отсутствие отправок и expiry при чтении, явный drain
просроченных команд и lazy refill. [Лог сборки](validation.log).

## Короткий A/B

Windows, JDK 21.0.4+7-LTS, fresh JVM на каждый trial, DIRECT/W2/CAPACITY,
rate=0 (unpaced), seed=2402, 64 warmup + 512 measured source events, probes=true,
FIFO, capacity=1024, heap 256–768 MiB. Три пары с порядком A/B, B/A, A/B.
Tests закончены до измерений; preflight не обнаружил CPU activity у существующих Java
processes за двухсекундный интервал. Это не гарантирует отсутствия любого OS noise.

| Пара | Full status, B/event | Scalar, B/event | Снижение |
|---|---:|---:|---:|
| 1 | 1 136 991,20 | 1 076 638,88 | 5,31% |
| 2 | 1 137 031,39 | 1 076 874,92 | 5,29% |
| 3 | 1 137 671,86 | 1 076 356,63 | 5,39% |

Медианы: 1 137 031 → 1 076 639 B/event. Экономия в каждой паре составляет
60–61 KB/event; медиана парных относительных снижений — 5,31%. Это measured-phase
`tradingOwnerAllocatedBytes / 512`, не retained heap и не bytes одного transport message.

Во всех шести trials: correctness PASS; 512 sent/completed/fills, outstanding=0,
gatewayQueuedAtEnd=0; rejected/notSent/droppedExternal=0. Authority checksum одинаков:
`5ead0f4301b86ccf4004a6dc31710c3535dbd562d99804fb5b125d7ef4fbbdf3`.

Критерий allocations принят. Доказательства ускорения нет: медианы throughput
1111,5 и 1115,5 event/s, а направление изменения времени между парами непостоянно.
64 warmup и 512 samples не доказывают steady state и непригодны для выводов о p99.9.
До сих пор выделяется около 1 MB/event: основная стоимость business snapshots остаётся.
Этот опыт не показывает, что прежние многосекундные задержки устранены. Старые trials
на 2048 events не являются A/B-контролем: histories растут с длиной trace.

## Артефакты и повторение

- [Шесть строк результатов](summary.csv), [парные разности](pairs.json), [лог](run.log).
- [Preflight](java-preflight.json), [raw trials](raw), [source manifest](source-sha256.json), [source snapshot](sources).
- [Runner](../telemetry-step1/run.py) сохраняет команды, exit codes, исходники и raw outputs.

После сборки запустить из корня репозитория, без других нагрузок:

```text
python docs/experiments/trading-system/telemetry-step1/run.py --output <новый-каталог>
```

Существующие run directories не перезаписываются. Следующий отдельный кандидат —
исследовать business-вызовы полного risk/status snapshot; реализация этого шага ещё не начата.
