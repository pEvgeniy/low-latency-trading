# FalseSharingBenchmark: полный прогон

2026-10-18. Java21 OpenJDK21+35-2513, JMH1.37, Throughput, 3forks,
5×1s warmup,5×1s measurement. Два workers в одной группе, по одному на каждый counter.
Прогон завершён BUILD SUCCESSFUL примерно за1минуту. Код benchmark/OrderBook не менялся.

## Результат

| Группа | Throughput, млн increments/s | JMH error99,9% | Средние forks, млн increments/s |
|---|---:|---:|---|
| adjacent | 73,182 | ±5,136 | 79,051 /69,647 /70,847 |
| padded | 369,010 | ±6,593 | 369,725 /366,264 /371,042 |

Padded/adjacent по средним scores: **5,042×**, или +404,24% throughput.
Это отношение средних, а не отдельный показатель с вычисленным CI.
CI group scores не пересекаются: adjacent68,046–78,318млн/s,
padded362,417–375,603млн/s. Диапазоны отдельных measurement observations также раздельны:
adjacent64,388–79,647млн/s, padded347,380–372,865млн/s.

Эффект присутствует во всех forks данного прогона. Adjacent менее стабилен между JVM,
но этот разброс существенно меньше разрыва групп. Результат локальный, не обещание5×
для любого CPU/размещения/приложения.

Group score — сумма throughput двух writers; один op — один increment, не пара.

| Worker | Adjacent, млн/s | Padded, млн/s |
|---|---:|---:|
| A | 37,012 | 184,466 |
| B | 36,170 | 184,544 |

Оба workers выигрывают; общий результат не объясняется только ускорением одного
потока при остановке другого. Это не E2E latency и не atomic increment benchmark.

## Объяснение

Потоки обновляют разные volatile-поля. Если эти поля попадают на одну cache line,
записи с разных cores требуют согласования владения/инвалидации копий линии.
False sharing возникает на уровне физического размещения, даже при отсутствии
логической зависимости счётчиков. Padding разделяет поля и может уменьшить такой traffic.
Механизм описан в [официальном JMH FalseSharing sample](https://github.com/openjdk/jmh/blob/1.37/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_22_FalseSharing.java).

JOL на той же Java21 build ранее проверил actual field offsets:
adjacent16/24 (8B), padded16/152 (136B). У padded не может быть общей линии64/128B
между этими полями. Относительные offsets adjacent не гарантируют совместную линию
при каждом абсолютном адресе объекта; адреса, миграции и hardware coherence events
в этом прогоне не измерены. Поэтому результат **хорошо согласуется с false sharing**,
но не является прямым измерением числа cache-line transfers.

Плата за padding: payload вырос с32 до160B, не считая JMH wrappers.
Этот trade-off относится к layout учебного specimen; автоматически переносить padding
или полученный коэффициент в OrderBook оснований нет.

Каждый counter имеет одного writer. Volatile ++ включает read и write и не становится
атомарным multi-writer increment. Volatile write happens-before последующего volatile
read того же поля; lifecycle/group-state publication обеспечивает JMH.

## Allocations/GC

| Метрика | Adjacent | Padded |
|---|---:|---:|
| gc.count за measurement | 0 | 0 |
| gc.alloc.rate, JMH MB/sec | 0,007897 | 0,007922 |
| gc.alloc.rate.norm, B/increment | 0,00011364 | 0,00002253 |

GC pauses не объясняют разницу: в measurement collections не было.
Allocated bytes в секунду почти одинаковы — около8,1КиБ/s. Более низкое B/op у padded
согласуется с нормализацией примерно одинакового служебного потока allocations на
большее число increments; точные allocation sites не профилировались.
В самих benchmark methods new/boxing/Collections отсутствуют.

## Воспроизводимость и ограничения

- CPU i5-13600KF,14physical/20logical processors; Windows11Pro10.0.26200,
  HypervisorPresent=true. Machine metadata сохранены после завершения benchmark.
- CPU affinity не задавалась; фактические P/E cores/SMT siblings, scheduling,
  migrations, frequencies, thermal/power state не записаны. Это может менять величину эффекта.
- Группы измерялись последовательно (сначала adjacent, затем padded), не чередованием A/B.
- Нет JFR/CPU profiling/hardware counters, изменения JVM flags или production logic.
- Новый full run:6fork JVM,15 measurement observations на группу. Предыдущий короткий
  smoke-check не включён в эти числа.
- Source был untracked; HEADc003d9b8953deefd3e23aef8f39196e8fb709aa7 не содержит всего
  измеренного dirty tree. Source snapshot/hash сохранены рядом с results.json после run.
- Warning о недоступном JOL Instrumentation относится к отдельной layout-проверке;
  JOL не подключён к measured JMH forks.

## Артефакты

results.json/jmh.txt — исходные измерения; analysis.json — производные значения;
machine.json/environment.json — окружение; source-hashes.json/source snapshot — код;
layout-java21.txt — отдельный JOL run; launcher.txt — Gradle completion log.

Повторять в **новой** папке, не перезаписывая сохранённый результат:

```powershell
.\gradlew.bat :trading-orderbook:jmh `
  '-PjmhInclude=org.hft.benchmarks.FalseSharingBenchmark.*' `
  '-PjmhOutputDir=docs/benchmarks/NEW-false-sharing' --console=plain
```

Учебный вывод: независимые переменные могут конкурировать за физический ресурс —
cache line. В данном двухпоточном эксперименте изменение layout дало крупную разницу
throughput при одинаковой работе writers и отсутствии measurement GC.
