# LLT-012.4 — результаты Linux VM, 5 ноября 2026

Реализация, перенос, tests и измерения выполнены Codex по прямому запросу.
Все 20 latency JVM завершились с exit 0, по пять на каждый сценарий.
Обе серии perf diagnostics и strace также завершились с exit 0.

## Окружение и границы

LLT-Linux, VirtualBox, 4 vCPU / 8 GiB, kernel `7.0.0-42-generic`,
OpenJDK `21.0.12.1+1-1-24.04.4-Ubuntu`, guest CPU model
`13th Gen Intel(R) Core(TM) i5-13600KF`. Allowed CPUs 0–3.
Suite началась в 17:41:26 по Москве. CPU2 для всей benchmark JVM,
CPU2 либо CPU0 для всей competitor JVM. Физические P/E/SMT placement,
host load/frequency/temperature и hardware IRQ хоста не контролировались.

Все timing/test/compilation runs выполнены в Linux. Windows использовался
для редактирования и переноса файлов. Linux-копия проекта:
`/home/progg/IdeaProjects/low-latency-trading`.
Windows HEAD `67f0fe05c5f5cee8c5e46bab0f52c56b693fbae0`, Linux HEAD
`fd7ca940a8c0a9190a4771a5b254ef6ee395af85`: код переносился архивом,
Git history VM не синхронизировалась. Поэтому воспроизводимость привязана
к hashes конкретных sources/classes/runner, а не только к Linux HEAD.

Flags `-Xms256m -Xmx256m`; GC/JIT defaults, системные настройки не менялись.
Scheduler: spin, 100 μs independent intervals, 10 000 warmup + 50 000 samples;
lateness checkpoint, без coordinated-omission correction. Конкурент готовит
ресурсы до ready marker; после marker пауза 2 s. Steady-state JIT не доказан.
Порядок сценариев rotating/reversed, между runs пауза 1 s. Конкурент жив
до конца benchmark, затем останавливается в finally. Masks его threads сохранены.
Build/tests/tracing не пересекались с основной latency suite.

## A — Scheduler Jitter

Все значения в **μs**, медиана каждого показателя пяти независимых JVM.
Max — медиана пяти observed maxima, не верхняя граница задержки.

| Сценарий | p50 | p99 | p99.9 | max |
|---|---:|---:|---:|---:|
| Baseline, CPU2 | 0.052 | 189.766 | 480.402 | 4129.456 |
| Compute / same vCPU2 | 0.050 | 4599.467 | 10616.892 | 24076.177 |
| Syscall / same vCPU2 | 0.050 | 4663.268 | 10669.424 | 30572.969 |
| Syscall / other vCPU0 | 0.052 | 161.955 | 455.956 | 3934.362 |

Диапазоны пяти p99: baseline 185.190–204.910 μs,
compute-same 4474.116–4705.432 μs, syscall-same 4614.508–4746.430 μs,
syscall-other 155.912–174.452 μs. Same-vCPU tail увеличен во всех повторах;
это подтверждает гипотезу эффекта конкуренции за один guest CPU.
Около половины CPU time для каждого из двух busy workloads согласуется
с последующими perf observations, но причинное разложение задержек не выполнено.

Compute/syscall ranges p99 и p99.9 пересекаются. Разница медиан не доказывает,
что kernel-heavy workload устойчиво хуже compute. Медианы max различаются,
но individual max очень шумны: compute 20.219–58.545 ms,
syscall-same 19.523–89.042 ms. P50 почти не меняется: большую часть checkpoints
поток достигает без длинного вытеснения, а эффект виден в tail.

Syscall на CPU0 не воспроизводит большое ухудшение same-vCPU: p99 ниже baseline
в этой suite, p99.9 ranges 386.042–585.474 и 447.321–499.157 μs пересекаются.
Это не доказанное общее ускорение и не отсутствие cross-vCPU interference.
Результат относится к этой VM и этому workload, не к bare metal/OrderBook.

## B — perf diagnostics

Один отдельный diagnostic run на сценарий, **не медианы** и не те JVM из A.
Root collector `perf stat`, target через `runuser -u progg -- taskset ... java`.
Task-clock/context switches/migrations включают wrapper, JVM startup,
warmup, все service threads и exit, а не только measured intervals.

| Сценарий | Context switches | CPU migrations | Task-clock, ms | Elapsed, s |
|---|---:|---:|---:|---:|
| Baseline | 793 | 1 | 6479.92 | 6.639 |
| Compute / same vCPU2 | 1855 | 1 | 6552.45 | 13.195 |
| Syscall / same vCPU2 | 1796 | 1 | 6529.48 | 13.162 |
| Syscall / other vCPU0 | 649 | 1 | 6536.01 | 6.629 |

Elapsed измерен runner через monotonic clock вокруг всего collector command,
включая sudo/runuser/startup/exit; это wall duration, не task-clock и не
время только samples. Все четыре JVM выполнили примерно 6.5 s CPU work;
при same-vCPU elapsed около 13.2 s. Это согласуется с time sharing.
Количество context switches выросло у обоих same-vCPU workloads.

Migration=1 не доказывает migration Java main во время timed loop:
collector запускает runuser до установки taskset mask, counters охватывают
и этот startup. Нельзя по этим process-wide counters локализовать migration.

Первая серия perf сохранена в [run-001/raw](run-001/raw), но CSV `perf -x`
не вывел elapsed time. Для полной таблицы runner дополнен записью wall duration,
и **только четыре diagnostics** повторены в
[diagnostics-001/raw](diagnostics-001/raw). Таблица B целиком относится
ко второй серии; значения двух серий не смешаны. Latency suite не повторялась.
Обе версии runner сохранены рядом с metadata и соответствуют своим SHA-256.

## Strace и interrupts/softirqs

[strace -f -c -e trace=write](run-001/raw/strace.summary): 2229 write calls,
errors 0, reported syscall time 0.337135 s, 151 μs/call под tracing.
Java сообщила 2213 полных buffers за 2 s, 1106.37 writes/s.
Summary включает также startup/stdout writes, поэтому эти counts не равны.
Это подтверждение выполнения write syscalls; отдельная трассировка каждого
fd не собиралась. Timing strace не является стоимостью чистого write syscall.
Без tracing отдельный 5 s smoke run дал 15 356 731 buffers,
3 071 228.68 writes/s; это sanity check, не пятифолковый throughput benchmark.
Smoke запускался с default JVM flags; фиксированные heap flags выше относятся
к latency/perf/strace runner, smoke не входит в их таблицы.

В guest `/proc/interrupts` видны timer, ata_piix, enp0s3, vboxguest, ahci
и local counters. Снимки до/после каждой JVM сохранены. Они описывают гостя,
не дают достоверного измерения физических IRQ хоста.

Медианы **приростов counts на CPU2** за пять benchmark windows:

| Сценарий | TIMER | SCHED | RCU | NET_RX | HRTIMER |
|---|---:|---:|---:|---:|---:|
| Baseline | 96 | 53 | 60 | 6 | 0 |
| Compute / same | 197 | 100 | 86 | 9 | 0 |
| Syscall / same | 190 | 44 | 103 | 12 | 0 |
| Syscall / other | 37 | 22 | 34 | 6 | 0 |

Окна разной длительности, таблица не нормализована в counts/s. Во время
same-vCPU window конкурент также выполняется, counters относятся ко всему
гостю/CPU, не только Java benchmark. Это число обработок, не длительность.
Ни больший TIMER, ни меньший SCHED не устанавливает причину latency spike.
Все CPU и категории: [softirq-deltas.json](run-001/softirq-deltas.json).

Отдельное примерно 2 s idle window после suite, без Java workload:
CPU2 TIMER +29, SCHED +51, RCU +15, NET_RX +1, BLOCK +3, HRTIMER +0.
[Снимки](validation) показывают, что guest выполняет системную работу
и без лабораторной Java JVM. Глобальный ftrace не включался.
Семантика счётчиков: [Linux proc documentation](https://docs.kernel.org/filesystems/proc.html).
Работа канала: [Java FileChannel](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html).
Область perf: [perf stat manual](https://man7.org/linux/man-pages/man1/perf-stat.1.html).

## Correctness и воспроизведение

`testSchedulerLab` PASS до общего build и повторно после reset:
**9 tests, failures/errors/skipped 0**, включая два новых KernelNoiseLabTest.
Проверены оба режима/positive int duration и invalid CLI до workload;
timing thresholds в tests отсутствуют. Оба реальных режима прошли smoke 5 s.
[JUnit XML и логи](validation).

Общий `clean build` не завершён. Во время попытки VM потеряла SSH response,
VirtualBox log сообщил heartbeat lag; выполнен один reset по разрешению
пользователя. Последний live output дошёл до memory-layout-lab:testClasses;
после reset durable log содержит NUL bytes и не является полным логом.
Причина недоступности не установлена. Это ограничение общей валидации проекта,
а не успешная интеграционная сборка. После reset узкие tests и все эксперименты
прошли; build/tests завершены до начала timing. Финальный process list не
содержит Java/Gradle workloads; competitors остановлены.

Source/test SHA-256 Windows/Linux совпали:

- KernelNoiseLab.java: `e9c3cb312f10de0a3ab92b49decb0e5a3b0e96bc1e3bf6ca4a6c02f59d3927a9`;
- KernelNoiseLabTest.java: `4e13218e5d2354f1fe46c75357d54e7af36a37ee6518dbf526368b5ea2995ed8`.

Source/class/runner hashes, exact argv, stdout/stderr/exit и Git metadata:
[run-001](run-001), [diagnostics-001](diagnostics-001).
Контракт, команды и ограничения: [README](README.md).
Следующий этап не запускался.
