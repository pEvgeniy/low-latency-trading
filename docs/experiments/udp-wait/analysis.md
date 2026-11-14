# LLT-014.2 — Цена ожидания UDP, Linux VM, 6 ноября 2026

В этой серии **SPIN снизил p50 и p99 при обеих частотах, используя почти весь
receiver vCPU**. BLOCKING и SELECTOR дали близкие latency и меньший receiver CPU.
Все30measurement runs доставили100000/100000messages, missing/duplicates/
out-of-order/invalid/zero_sends0. Ни UdpRcvbufErrors, ни socket drops не выросли.

Это локальный результат VM loopback. Он не задаёт SLA и не доказывает, что SPIN
всегда выигрывает при другом workload, scheduling, JVM или физической сети.

![Latency против receiver CPU: пять JVM на конфигурацию](results.png)

## Условия

Java21.0.12.1, Ubuntu kernel7.0.0-42-generic, VirtualBox LLT-Linux,4vCPU,
MemTotal8127372kB, guest CPU model Intel Core i5-13600KF. Flags -Xms256m -Xmx256m.
Connected UDP read() во всех3modes, body24bytes, rx direct25bytes. Sender0,
receiver2; остальные JVM threads и wrapper наследуют mask1,3. Java SO_RCVBUF
262144bytes, kernel rb524288bytes во всех runs, SO_SNDBUF1048576bytes.
Sysctl не менялись; perf_event_paranoid сохранился4.

Шесть конфигураций ×5fresh JVM. В каждой2warmup по20000messages на той же
частоте/mode, затем100000measurement; drain100msвwarmup и300msвmeasurement.
Порядок конфигураций циклически менялся. Thread masks подтверждены дляW1/W2/M.
Pidstat/perf отсутствуют в baseline; три диагностические JVM выполнены отдельно
при100K/s с таким же workload. Pilot из3JVM тоже исключён из основной серии.

Sender timestamp — перед encode/send, receiver — сразу после read(), до decode/
validation. Поэтому сравнение endpoints одинаково. Pacing догоняет опоздавшие
слоты; generator scheduling delay до фактического send timestamp отсутствует
в latency. Percentiles — nearest-rank по delivered unique samples каждой JVM.

## Latency и фактические rates

В таблицах **медианы пяти JVM**, а не percentiles объединённого потока.
Для каждой строки total attempted=sent=received=unique500000, missing0.
В CSV сохранены также p90, generator CPU, все counters и индивидуальные values.

| Rate | Mode | Actual send msg/s | Actual receive msg/s | p50 us | p99 ms | p99.9 ms | max ms |
|---|---|---:|---:|---:|---:|---:|---:|
| 10K | BLOCKING | 10000,038 | 9999,913 | 113,987 | 1,256 | 1,875 | 2,912 |
| 10K | SELECTOR | 10000,045 | 10000,059 | 110,841 | 1,376 | 1,849 | 3,167 |
| 10K | SPIN | 10000,098 | 10000,098 | 1,753 | 0,165 | 0,703 | 1,957 |
| 100K | BLOCKING | 100000,824 | 99994,196 | 57,994 | 0,574 | 1,227 | 2,109 |
| 100K | SELECTOR | 99996,215 | 99984,085 | 57,845 | 0,874 | 1,701 | 2,145 |
| 100K | SPIN | 100000,864 | 99997,041 | 1,605 | 0,217 | 0,701 | 2,147 |

| Rate | BLOCKING p99 range, ms | SELECTOR p99 range, ms | SPIN p99 range, ms |
|---|---|---|---|
| 10K | 1,197..1,464 | 0,902..1,528 | 0,124..0,209 |
| 100K | 0,250..1,015 | 0,466..1,294 | 0,152..0,269 |

При10K p99 ranges SPIN и обоих спящих modes не пересекаются. При100K небольшое
пересечение есть между SPIN и BLOCKING. Max уSPINпри100K не лучше BLOCKING:
меньшие p50/p99 не означают улучшение каждого tail statistic. Пять forks и
короткие measurement windows не обосновывают универсальную величину ускорения.

## CPU, context switches и ожидания

Receiver CPU time измерен ThreadMXBean у живого thread в конце measurement.
CPU% делит этот time на actual measurement wall, включая drain. Process CPU%
относится к тому же окну;100%=одинlogical CPU,200%=два. Diagnostics, final close/
join и sorting исключены из clocks. Supervisor scheduling может продлить
фактический интервал drain относительно запрошенных300ms; wall_ns сохранён.

| Rate | Mode | Receiver CPU ms | Receiver CPU % | Process CPU % | Voluntary CS | Involuntary CS |
|---|---|---:|---:|---:|---:|---:|
| 10K | BLOCKING | 2984,870 | 28,975 | 126,292 | 33437 | 13 |
| 10K | SELECTOR | 3206,229 | 31,109 | 130,114 | 32301 | 12 |
| 10K | SPIN | 10340,241 | 99,993 | 196,526 | 1 | 56 |
| 100K | BLOCKING | 155,130 | 11,924 | 91,461 | 7001 | 0 |
| 100K | SELECTOR | 187,510 | 14,394 | 102,128 | 6875 | 0 |
| 100K | SPIN | 1417,065 | 99,613 | 170,991 | 2 | 16 |

Context switches — точные дельты task counters между snapshots перед GO и после
DONE, а не секундные rates pidstat. Native TID сохраняется живым до snapshot:
BLOCKING ещё в read, SPIN/SELECTOR припаркованы на release latch. Последняя
парковка даёт небольшой boundary contribution в voluntary counts; закрытие
BLOCKING channel происходит позже. Сырые task status и timestamps сохранены.

| Rate | SPIN empty read attempts | SELECTOR select calls | SELECTOR readiness events |
|---|---:|---:|---:|
| 10K | 29043997 | 33024 | 33023 |
| 100K | 3740196 | 7774 | 7773 |

Это тоже медианы JVM. Empty reads включают300msdrain, когда новых messages уже
нет. Select events считают ready key, не datagrams; один key может соответствовать
нескольким queued datagrams. Последний supervisor wakeup может вернуть0 и входит
в select_calls. В неподходящих modes эти counters равны0.

При100K/s число readiness events и voluntary switches на100000messages ниже,
чем при10K/s. Это согласуется с amortization пробуждения: receiver читает несколько
queued datagrams между ожиданиями. BLOCKING/SELECTOR остаются CPU economical
и при100K, хотя их latency здесь больше SPIN. Exact scheduling/wakeup contribution
в каждой datagram не разложен отдельным trace.

## Отдельные perf/pidstat JVM

По одному diagnostic run при100K/s на mode. Perf stat прикреплён только к receiver
native TID после warmup; events context-switches,cpu-migrations,task-clock.
Запущен через sudo с разрешения пользователя, без изменения sysctl. Pidstat
`-t -u -w -p PID 1` собирался в этих же diagnostic runs.

| Mode | Perf context switches | Perf task-clock ms | Perf CPU migrations | Task-status voluntary / involuntary |
|---|---:|---:|---:|---|
| BLOCKING | 6224 | 207,56 | 1 | 6222 / 0 |
| SELECTOR | 6675 | 193,33 | 1 | 6675 / 0 |
| SPIN | 33 | 1392,19 | 1 | 1 / 32 |

Все3events counted; diagnostics missing0, socket drops0. Perf interval начинается
до GO и заканчивается после teardown, поэтому counts могут отличаться.
В этой таблице BLOCKING:6224perf против6222task-status;
для остальных суммарные switches совпали. Один migration совместим с первым
запуском уже pinned worker наvCPU2 после парковки, созданной на housekeeping
CPU; exact migration trace не снимался. Affinity masks и pidstat CPU2 подтверждены.

Perf/pidstat окна шире packet measurement и имеют другую instrumentation cost.
Их latency не смешивается с baseline, pidstat1s не используется вместо boundary
task counters. Например, первый pidstat interval содержит setup перед GO и не
обязан показывать100% даже уSPIN. Их задача — проверить характер CPU cost/switches.

## Correctness, lifecycle и ограничения

После sender completion supervisor выдерживает drain. Затем stop flag завершает
SPIN; wakeup завершает SELECTOR. Final kernel/task snapshots снимаются до close,
после фиксации CPU/wall. Close завершает ожидающий BLOCKING read, без sentinel
packets и изменения wire protocol. Ошибки вне штатного close остаются failures.
Последний missing datagram не мешает окончанию bounded run.

- Windows clean build:321tests PASS, failures/errors/skips0; окончательный
  schedulerLab после уточнения test diagnostics также PASS.
- Linux latest full schedulerLab:27tests PASS (9UDP/9TCP), failures/errors/skips0;
  2Python parsing tests PASS. Tests проверяют mode counters, пропуск последнего
  номера, alive TID перед close и отсутствие workers после возврата.
- При разработке два первых Linux full-suite runs завершились receiver hard
  deadline; повтор с test diagnostic локализовал SPIN skip=0. Standalone probe
  всех6mode/skip cases, UDP-only suite, повтор полной suite и cold-daemon full
  rerun прошли. Причина начальных failures **не установлена**, исправление
  причины не заявляется. Логи сохранены в validation, а не скрыты как successful
  measurements. В30baseline и3diagnostic JVM deadline failures не было.
- [Verification](validation/verification.txt):30+3exit0, counts, buffers, task
  identity/context deltas, affinity90+9stages, kernel loss counters и source/test/
  runner hashes проверены. После suite Java/perf/pidstat processes отсутствуют.
- [Baseline CSV](run-001/results.csv), [summary](run-001/summary.json),
  [metadata](run-001/metadata.json), [diagnostic CSV](diagnostic-001/results.csv).
  Каждый raw directory содержит commands/stdout/stderr/exit, before/after kernel
  и task status, affinity, actual buffers, timing; diagnostic directories —
  дополнительно perf.csv/perf.command.json/pidstat.txt.
- [Границы, API contracts, thread ownership и источники](README.md),
  [plot script](plot.py), [SVG](results.svg).

Гипотеза о цене ожидания поддержана этой серией: SPIN потребляет почти весь
receiver vCPU и здесь улучшает p50/p99 без потерь. BLOCKING/SELECTOR дают близкие
latency при меньшем CPU cost. Выбор требует решения о выделенных CPU resources
и допустимых tails; переход к следующему этапу не выполнялся.
