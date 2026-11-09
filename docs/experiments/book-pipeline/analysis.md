# LLT-018.1 — локальные результаты 9 ноября 2026

Части B/C выполнены после отдельного запроса продолжить. Читаемый correctness
pipeline сохранён; instrumentation находится в отдельном source set.

## Что выполнено

80 fresh JVM: IPC/UDP × single/SPSC × 100K/unpaced × E2E/SEGMENTS × 5 forks.
В каждой JVM два unpaced warmup по 100000 событий и один measured replay того же
размера. Итого **8 млн measured events**, received=applied=sent во всех runs,
missing_frames=unapplied=0. Все exact snapshots равны прямому replay.
Единый final checksum:
`3cb7999d558b06087cce5fdda71b810a50b4d93818c3f053423aa00e9103e698`.

Перед серией `clean build` PASS: **380 tests**, failures/errors/skipped=0.
Из них 11 correctness pipeline tests и 4 measurement harness tests. Отдельный
demo четырёх конфигураций PASS. Тесты не выполнялись одновременно с измерениями.

## Окружение и границы

Windows build 26200, Intel Core i5-13600KF, 14 physical cores / 20 logical CPUs,
около 32 GiB RAM; Corretto 21.0.4+7-LTS, Gradle 9.6.0, Aeron 1.50.4,
Agrona 2.4.0, JNA 5.17.0, SBE generator 1.40.2 отдельно от runtime.
Флаг measured JVM только `--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED`.
Отдельный запуск inspection подтвердил default G1/compressed oops; heap flags
не менялись. [Hardware](run-001/hardware.json), [JDK](run-001/java-version.txt),
[defaults inspection](run-001/jvm-defaults.txt), [environment](run-001/environment.json).

Актуальная topology: sender=CPU0/core0, receiver=CPU2/core1,
book=CPU4/core2; у всех efficiency_class=1, один package. Affinity каждого
worker проверена до traffic gate. Driver/client/JIT/GC и внешние процессы
не закреплены; CPUs не изолированы, frequency/power settings не менялись.
[Полная topology](run-001/topology.json).

Workload одинаков во всех runs: 100000 событий, книга растёт от пустой до
12500 residual orders, ADD 37.5%, EXECUTE 25%, остальные типы по 12.5%.
Это finite growing-book replay, а не steady-state книга фиксированного размера.
SBE frames и samples подготовлены до traffic window. E2E начинается перед первым
offer готового frame, включает retry/backlog, заканчивается сразу после apply.
Полные определения сегментов и accounting — в [методике](README.md).

## Минимально инструментированный E2E

Ниже медианы показателей пяти JVM, время в μs. Max — худший из пяти runs.
Медиана p99 между JVM не является pooled p99. Для unpaced rate=0.

| Transport | Book | Rate | Throughput msg/s | p50 μs | p99 μs | p99.9 μs | Max μs | Worker B/event |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| IPC | single | 100000 | 100003 | 0.400 | 804.900 | 9355.700 | 15505.900 | 194.5 |
| IPC | SPSC | 100000 | 100001 | 0.600 | 1700.800 | 7875.400 | 12039.300 | 218.5 |
| IPC | single | 0 | 5320479 | 5592.500 | 7631.501 | 7701.401 | 12619.400 | 194.5 |
| IPC | SPSC | 0 | 3111920 | 14890.299 | 20367.099 | 20371.800 | 27945.500 | 218.5 |
| UDP | single | 100000 | 99837 | 488.400 | 5683.600 | 8062.200 | 12530.900 | 194.5 |
| UDP | SPSC | 100000 | 100001 | 536.400 | 3910.000 | 7896.700 | 36031.600 | 218.5 |
| UDP | single | 0 | 263160 | 187566.200 | 335158.100 | 335266.300 | 346939.300 | 194.5 |
| UDP | SPSC | 0 | 255981 | 190479.600 | 332715.200 | 332727.400 | 362104.201 | 218.5 |

Tail variation существенна. При IPC/100K p99 single менялся от 107.1 до 5744.2μs,
SPSC — от 93.7 до 5509.5μs. При UDP/100K p99 single — 3375.4..7706.8μs,
SPSC — 3515.3..33420.5μs. По одной медиане UDP p99 нельзя объявлять выигрыш SPSC.
[Все ranges, scheduled E2E, segments и CPU](run-001/summary.csv),
[читаемые таблицы](run-001/summary.md), [raw JVM rows](run-001/results.csv).

## Что говорят segments

В diagnostic runs median p50 участка `OrderBook.apply` — 0.1μs для всех восьми
transport/mode/rate конфигураций; median p99 — 0.3..1.0μs. Это instrumented
интервал с contextual validation и allocations, не JMH service-time claim.
Нулевые quantiles decode/validation в некоторых конфигурациях показывают предел
такого clock-based instrumentation коротких участков, а не бесплатную работу.

Для IPC/single/100K diagnostic transport p50=0.2μs, book p50=0.1μs,
E2E p50=0.5μs. При unpaced transport p50 уже 10.2655ms, тогда как book p50
остаётся 0.1μs. Большой интервал включает очередь перед callback; его нельзя
называть стоимостью одного переноса сообщения через shared memory.

Для UDP/single/100K diagnostic transport p50=624.7μs, book p50=0.1μs.
При UDP/unpaced transport median p50 около 175..193ms в зависимости от mode:
большая часть наблюдаемой задержки находится до application callback.
Из этих timestamps нельзя разделить driver duty cycles, OS scheduling,
сетевой стек и другие источники backlog.

SPSC queue_hop при IPC/100K: median p50=0.2μs, p99=56μs;
при IPC/unpaced — p50=358.5μs, p99=501.4μs. UDP/100K: p50=0.3μs,
p99=99.7μs; UDP/unpaced: p50=77.4μs, p99=2676.3μs.
Это ожидание и обработка очереди при данной нагрузке, не константная цена hop.
Например, unpaced IPC/SPSC имеет median 152439 failed slot offers на 100000 событий
в E2E runs. У UDP/unpaced median publication backpressure retries: 546193
для single и 653318 для SPSC. Retry counters не являются числом потерянных событий.

Instrumentation заметно меняет результат: IPC/single/unpaced median E2E p50
5.5925ms в E2E и 10.2659ms в SEGMENTS. Это разные execution modes и независимые
JVM; разность нельзя точно объявить чистой стоимостью nanoTime. Для пользовательской
E2E оценки следует читать E2E mode, segments использовать для диагностики.
Quantiles сегментов ни в одном выводе не складываются.

## CPU и allocations

При 100K/s busy-spin workers близки к одному logical CPU каждый: sender/receiver
обычно около 94..100%, SPSC book около 98..100%. SPSC добавляет активный book worker.
Для коротких unpaced IPC runs ThreadMXBean CPU/wall ratios местами выше 100%
(например, median 142.6% sender single). Это предел точности accounting коротких
окон; такой результат нельзя интерпретировать как использование одним потоком
более одного CPU. Raw nanoseconds сохранены без clipping; CPU % этой группы
не подходит для точного сравнения utilisation. Наблюдаемые CPU deltas имеют
крупные ступени 15.625ms. Длиннее CPU-only experiment не выполнялся.

Median process CPU ns/event для unpaced IPC: single 468.8, SPSC 1093.8;
для unpaced UDP: single 5312.5, SPSC 8281.2. Это process-wide CPU windows,
включая coordinator и background threads, также с ограничениями Windows accounting.
Sender pacing spin делает CPU при nominal rate высоким даже без полезной работы.

Worker allocation: single 194.5B/event, SPSC 218.5B/event во всех rate/transport
группах. Поля sender/receiver/book сохранены раздельно. Дополнительный Delivery
создаётся SPSC adapter; локальная разность 24B/event согласуется с этим wrapper,
но allocation profiler для строгой атрибуции не запускался. Книга осталась immutable
object baseline. В 12 из 80 measured windows наблюдался GC, максимум aggregate
GC time 6ms. Без timeline нельзя приписать конкретный latency outlier GC.

## Ответы на вопросы задания

1. **Стоимость L3 обновления относительно транспорта.** В этих diagnostic runs
   apply обычно занимает около 0.1μs по p50, тогда как transport зависит от backlog:
   от 0.2μs IPC/100K до сотен ms UDP/unpaced. Under-load transport — response time
   до callback, а apply — instrumented локальный участок. Это разные величины;
   книга влияет на накопление очереди, даже когда её отдельное обновление короткое.

2. **Оправдан ли отдельный SPSC book thread?** В данной IPC серии median unpaced
   throughput упал с 5.32 до 3.11млн msg/s, E2E p50 вырос с 5.59 до 14.89ms,
   worker allocation вырос. UDP throughput близок — 263K против 256K msg/s,
   tail variation велик, дополнительный worker требует CPU. Подтверждённого
   выигрыша для этого workload нет. Receiver и книга разделены ownership-wise,
   но конечная очередь возвращает backpressure receiver; полной независимости нет.
   Выбор для другого workload/CPU budget по этим данным не делается.

3. **Сохранился ли выигрыш decoder optimizations в E2E?** Не установлено:
   эта матрица использует один strict generated SBE decoder/adapter. Старый manual
   benchmark имеет другой wire contract и границы. Для причинного вывода нужен
   отдельный A/B с теми же L3 bytes, field validation, adapter и workload; он сейчас
   не добавлялся. Из того, что backlog велик, не следует, что decoder не влияет
   на capacity и tails около насыщения.

## Что ограничивает выводы

Windows desktop с unpinned driver/JIT/GC, без CPU isolation, frequency control и
с coarse коротким CPU accounting. Только пять JVM на cell, короткий paced run
около секунды, два warmup не доказывают JIT steady state. Объём книги растёт,
состав операций synthetic; IPC и UDP используют default Aeron buffering/threading.
При unpaced маленький total stream может сильно обгонять обработку и накапливаться
в publication/transport buffers; E2E включает это ожидание. CPU affinity не устраняет
внешний шум. Recovery/controlled packet loss, extended steady-state и profiler
timeline здесь не исследованы; настройки после просмотра результатов не подбирались.

Timestamp sidecar требует одной JVM. NIC timestamping, cross-host clock sync и
аппаратные counters не измерялись. Allocations относятся к workers внутри traffic,
а не всей JVM. Метрики успешного replay не описывают latency потерянных сообщений;
неполные/невалидные runs должны отклоняться runner.

## Воспроизводимость

[Методика и команда запуска](README.md), [completion marker](run-001/completed.json),
[source SHA-256](run-001/source-sha256.json), [runtime SHA-256](run-001/runtime-sha256.json),
[source snapshots](run-001/sources/), [correctness verification](run-001/verification/).
Git HEAD и working tree diff сохранены; untracked implementation включён в snapshots.
Архивы предыдущих экспериментов и raw results не изменялись.
