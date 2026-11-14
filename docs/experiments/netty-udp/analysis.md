# LLT-015.2 — результаты 7 ноября 2026

Обе реализации доставили весь workload без ошибок. Netty обеспечил тот же
primitive callback contract с явным ByteBuf ownership. В этой локальной серии
median p99 у Netty ниже, median p50 немного выше; диапазоны p99 пересекаются.
Преимущество одного transport по latency или стабильная CPU-стоимость не доказаны.

## Условия и correctness

Windows11 build26200, Corretto21.0.4+7-LTS, Intel Family6/Model183, 20 logical CPUs.
Все JVM threads ограничены process mask15 (logical0–3), без отдельной привязки ролей.
Netty4.2.20.Final NIO, pooled allocator, fixed rx41, SO_RCVBUF/SO_SNDBUF actual1MiB.
NIO использует тот же SELECTOR/drain алгоритм LLT-014.2, адаптированный под40 bytes.
Исторические 24-byte результаты не включены в сравнение.

12 fresh JVM: 3 forks ×2 rates ×2 modes; в каждом два1s warmups, затем5s traffic
и300ms drain. Порядок A/B чередуется между forks. Warmups прогревают JIT и общий
allocator; каждый run создаёт новый receiver/EventLoop. Поэтому receiver-local
allocator cache и первый receive не прогреты отдельно, их стоимость входит
в measured traffic. Сортировка, startup/teardown channel и warmup исключены из CPU window.

Каждый 10K run: sent=received=50000; каждый100K run: sent=received=500000.
Во всех12 runs missing/invalid/duplicates/out-of-order/zero-sends=0, checksum одинаков
между transport: 4250650000 на10K, 380006500000 на100K. Всего получено3300000
measured datagrams; warmup не включён в это число.

`clean build :trading-orderbook:prepareNettyUdpComparison` PASS:338 tests,
failures/errors/skips0. Пять новых tests включают EmbeddedChannel ref-count checks,
invalid branches/consumer exception, equivalence с NIO decoder и actual loopback
truncation/EventLoop ownership. Initial loopback fixture ожидал отправку empty datagram
через JDK write(empty); это ожидание исправлено, empty input покрыт EmbeddedChannel.

## Latency и throughput

Числа latency — **median трёх per-JVM quantiles**, не percentile объединённых samples.
Max в таблице — самый большой observed max среди трёх JVM. Endpoint — вход
в consumer после binary decode/validation, timestamp — перед encode/send.

| Rate | Transport | Actual send / receive, msg/s (median) | p50, µs | p99, µs | p99.9, µs | Worst max, µs |
|---|---|---:|---:|---:|---:|---:|
| 10K | NIO SELECTOR | 10000.184 /10000.177 | 11.0 | 53.8 | 109.1 | 9980.1 |
| 10K | Netty | 10000.186 /10000.178 | 11.4 | 43.2 | 110.7 | 4387.4 |
| 100K | NIO SELECTOR | 100000.060 /99999.984 | 10.5 | 38.2 | 185.9 | 6004.2 |
| 100K | Netty | 100000.052 /99999.962 | 11.0 | 32.5 | 112.3 | 2183.1 |

Ranges p99:10K NIO41.1–53.9µs, Netty40.9–47.4µs;
100K NIO28.6–48.5µs, Netty19.3–41.0µs. Отдельный NIO run на10K имел
p99.9=5048.9µs, на100K —4142.9µs; median скрывает эти outliers, поэтому raw
и ranges обязательны. Причины tails не профилировались. Timestamp после pacing
не включает задержку sender перед фактической отправкой; средний actual rate
не исключает catch-up bursts.

## CPU и heap allocation accounting

CPU окно около5.30–5.31s: traffic +drain +stop barrier. Receiver CPU — NIO worker
либо Netty EventLoop; process CPU включает sender, JIT/GC и framework threads.
Ниже receiver CPU и process CPU представлены median[min–max] по3 JVM.

| Rate | Transport | Receiver CPU, ms | Process CPU, % одной CPU | Receiver heap B/received (median) |
|---|---|---:|---:|---:|
| 10K | NIO | 0 [0–46.875] | 94.971 [93.640–97.250] | 47.949 |
| 10K | Netty | 109.375 [78.125–734.375] | 98.856 [94.492–107.779] | 54.687 |
| 100K | NIO | 703.125 [578.125–2265.625] | 105.468 [101.577–130.394] | 46.928 |
| 100K | Netty | 1890.625 [609.375–2312.500] | 124.284 [105.396–135.597] | 52.710 |

Нулевые thread CPU deltas NIO10K не означают нулевой CPU cost. Counters здесь
квантуются шагами15.625ms и имеют большой разброс; точная причина нулевых deltas
не установлена. [ThreadMXBean](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadMXBean.html)
не гарантирует nanosecond accuracy при nanosecond precision. Sender в основном
spin: его median CPU около4.75–4.94s. Разница process CPU medians не изолирует
стоимость receiver; ranges CPU пересекаются. Из этих данных нельзя получить
надёжный коэффициент CPU overhead Netty или ns/message для EventLoop.

Allocation accounting receiver thread (`getThreadAllocatedBytes` delta / received):
10K NIO47.826–47.969B, Netty53.171–54.747B;
100K NIO46.784–47.051B, Netty52.235–52.947B.
Разница medians6.738B/datagram на10K и5.782B на100K. Это JVM heap estimate всего
receiver path, включая selector/framework wrappers и boundary tasks, без native
direct memory и без sender allocations. Это не JMH decoder metric; результаты
LLT-015.1 с UDP timing не складываются. Типы выделяемых объектов не атрибутировались.
Pooling не обещает zero heap allocation; его эффект отдельно не измерялся.

## Что даёт инфраструктура Netty

В реализованном варианте Bootstrap задаёт transport/options и lifecycle;
EventLoop владеет I/O, decoding и sequencing; pipeline вызывает handler и
направляет failures; ChannelFuture/submit позволяют дождаться startup, stop barrier
и закрытия; allocator и autoRelease задают ownership буферов. Самостоятельный NIO
путь вручную управляет Selector, readiness drain, stop/wakeup и worker lifecycle.
Готовая инфраструктура уменьшает объём такой ручной координации, добавляя framework
work и обязательный reference-count contract. Текущий тест использует один channel;
масштабирование на множество channels не измерялось.

С release на success/invalid/exception пройденных путей проблем не обнаружено:
EmbeddedChannel buffers заканчивают с refCnt0; stderr всех12 measured JVM пуст.
Retained allocator arenas не являются автоматически утечкой. Долговременный native
memory soak и heap/direct/pooling A/B в этот этап не входят.

## Артефакты и ограничения

- [Runner и методика](README.md), [PowerShell](run.ps1), [summary generator](summarize.py).
- [Per-run CSV](run-001/results.csv), [medians и ranges](run-001/summary.json),
  [окружение](run-001/environment.json), [JDK](run-001/java-version.txt).
- [Source SHA-256](run-001/source-sha256.csv), [dependencies](dependencies.txt),
  [clean build log](validation.log), [JUnit](validation/TEST-org.hft.experiments.netty.NettyUdpReceiverTest.xml).

Desktop scheduling, общий process mask без per-role pinning, короткие runs и три
forks ограничивают выводы. JIT/GC и external system noise могут влиять на tails/CPU;
их причины не доказаны. Это end-to-end comparison выбранных конфигураций,
не универсальная оценка Netty и не перенос результатов Linux VM.
