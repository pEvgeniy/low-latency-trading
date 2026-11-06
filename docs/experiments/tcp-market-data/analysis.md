# LLT-013.2 — Linux TCP/UDP comparison, 6 ноября 2026

TCP decoder корректно проходит fragmentation/coalescing, partial writes и EOF
tests. В 20 измеряемых TCP JVM доставлены все 2000000 сообщений в строгом порядке.
При 100K/s UDP missing5305/500000 (1,061%); при10K/s missing0/500000.
Это недоставка к концу drain, а не доказательство конкретной причины kernel drops.

## Среда и проверка

VirtualBox LLT-Linux, Ubuntu kernel7.0.0-42-generic, 4vCPU, MemTotal8127372kB,
guest CPU model Intel Core i5-13600KF; host physical placement не контролируется.
OpenJDK21.0.12.1, whole-JVM taskset0,2, -Xms256m -Xmx256m, default GC/JVM options.
Два platform workers одной JVM, один nanoTime clock, IPv4 loopback.
Каждый сценарий:2warmup×20000 +100000measurement messages,5fresh JVM,
циклический порядок сценариев. Всего30JVM, всеexit0. Tests/build не параллельны
измерениям; Gradle daemon остановлен перед suite; после suite Java processes нет.

Linux `testSchedulerLab`:23tests, включая9TCP, failures/errors/skips0.
Windows `clean build`:317tests (307trading-orderbook +10memory-layout-lab), ошибок0.
См. [JUnit XML и log](validation/tests.log), [итоговая verification](validation/verification.txt).
Raw commands/environment/hashes — [metadata](run-001/metadata.json),
[CSV всех JVM](run-001/results.csv), [median/min/max](run-001/summary.json).

TCP sources/test/runner SHA-256 совпадают с Linux metadata. Linux UDP source
отличается от текущего Windows baseline только formatting/comments/import order;
нормализованный source совпал. Его точный
[snapshot](run-001/raw/UdpMarketDataLab.java.txt) сохранён и проверен по SHA-256
metadata. Buildscript hash совпал. Перенос существующих remote изменений не выполнялся.

## Наблюдаемые результаты

В таблице — **медианы пяти JVM**, а не percentiles объединённого потока.
Missing — сумма пяти measurement runs, знаменатель500000 для каждой строки.

| Transport | Rate msg/s | NODELAY | p50 us | p99 ms | p99.9 ms | max ms | Missing | Process CPU % |
|---|---:|---|---:|---:|---:|---:|---:|---:|
| UDP | 10000 | — | 1,823 | 0,280 | 3,889 | 7,471 | 0 | 196,746 |
| TCP | 10000 | true | 98,813 | 1,329 | 2,560 | 10,637 | 0 | 122,887 |
| TCP | 10000 | false | 119,711 | 0,961 | 2,170 | 8,120 | 0 | 117,018 |
| UDP | 100000 | — | 1,603 | 8,837 | 9,471 | 10,082 | 5305 | 175,733 |
| TCP | 100000 | true | 55,963 | 1,077 | 4,518 | 13,288 | 0 | 119,868 |
| TCP | 100000 | false | 69,617 | 2,015 | 6,265 | 12,958 | 0 | 121,512 |

| Transport/rate/NODELAY | p99 min..max пяти JVM, ms | Median actual send msg/s | Median actual receive msg/s |
|---|---:|---:|---:|
| UDP/10K | 0,181..0,285 | 10000,096 | 10000,098 |
| TCP/10K/true | 0,896..1,406 | 9999,956 | 9999,964 |
| TCP/10K/false | 0,825..1,073 | 9999,985 | 9999,975 |
| UDP/100K | 0,274..56,549 | 100000,870 | 100000,828 |
| TCP/100K/true | 0,920..34,377 | 99993,107 | 99993,686 |
| TCP/100K/false | 0,459..11,915 | 99989,240 | 99988,736 |

UDP missing по JVM при100K:4304,1001,0,0,0. Median missing0 не отражает суммарную
недоставку, поэтому в таблице выше дана сумма. Duplicates/out-of-order/invalid/
zero_sends во всех UDP runs0; TCP отклоняет нарушения sequence как failed run,
успешные runs имеют received=count. Буферы и p90 доступны в CSV.

## Интерпретация и границы

- На10K/s UDP имеет меньшие p50/p99; при100K/s UDP сохраняет малую p50, но его
  median p99 больше TCP, а два прогона имеют missing. Это не общий рейтинг
  транспортов: latency UDP описывает только доставленные unique datagrams.
- TCP_NODELAY=true при100K/s дал median p99 1,077ms против2,015ms уfalse.
  Диапазоны0,920..34,377 и0,459..11,915ms сильно пересекаются. При10K/s median
  p99, наоборот, ниже уfalse. По этим пяти JVM нельзя объявить устойчивую
  победу одного setting. Frame28bytes и pacing одинаковы для обоих TCP settings.
- UDP receiver busy-spins, TCP receiver блокируется в read. Большая TCP p50
  совместима с затратами пробуждения/scheduling, но их вклад отдельно не измерен.
  Различие CPU также включает разные режимы ожидания. 100%CPU=один logical CPU;
  UDP wall включает300msdrain, TCP — завершение EOF/join без такого drain.
- TCP latency начинается **до encode конкретного frame** и заканчивается после
  сборки всех28bytes и чтения primitive fields. Она включает encoding, partial
  writes/backpressure, transport, ожидание полного frame и decode. UDP receiver
  timestamp берётся сразу после receive, до decode: границы окончания различаются.
  Это сравнение двух application paths, не изолированная стоимость TCP/UDP stack.
- NODELAY управляет Nagle, но packets/ACK/retransmissions не захватывались.
  Batching/Nagle/ACK и host scheduling — возможные объяснения, а не установленные
  причины отдельных tail spikes. Linux loopback не моделирует физическую сеть.
- Fixed schedule догоняет опоздавшие слоты bursts; send timestamp не scheduled
  arrival time, поэтому опоздание генератора в latency отсутствует. Backpressure
  одного TCP frame может задержать начало следующего. Coordinated omission
  correction не применялась. JIT steady state и allocations/GC не профилировались.

Начальная headless загрузка VM не дала SSH; ACPI request не восстановил доступ,
hard reset был отклонён automatic approval review и не выполнялся. Пользователь
сам запустил VM, после чего завершены Linux tests и benchmark. Конфигурация VM
не менялась. К следующему этапу не переходили.

[Wire contract, API, complexity, thread ownership и источники](README.md).
