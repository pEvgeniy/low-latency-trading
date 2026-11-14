# LLT-012.1 — Scheduler Jitter & CPU Affinity

Реализация и измерения выполнены Codex по прямому запросу пользователя.
Лабораторная изолирована в `trading-labs/jvm/system` и `trading-labs/transport/network`; production-код не меняется.
Все compilation, tests и timing runs выполняются в Linux VM LLT-Linux.

## Контракт

`SchedulerJitterLab spin|park`: 10 000 warmup intervals, затем 50 000 samples,
period 100 000 ns. Lateness = max(0, actual − deadline); следующий deadline =
actual + period. Это независимые интервалы с дрейфом глобального расписания,
не открытый поток событий и не latency OrderBook. Пропущенные глобальные ticks
не считаются; coordinated-omission correction не применяется.

В spin вызывается `Thread.onSpinWait()`, в park — `LockSupport.parkNanos(remaining)`.
После каждого wakeup deadline проверяется заново. Lateness включает `nanoTime()`,
ожидание и путь цикла; overhead отдельно не вычитался. JVM flags: только
`-Xms256m -Xmx256m`; defaults GC/JIT сохранены, steady-state compilation не доказана.

Измерительный массив создаётся до цикла, сортировка и вывод — после.
В цикле нет явных allocations. Память O(samples), sorting O(samples log samples);
ожидание определяется ОС и средой, верхней границы задержки нет.
Состояние принадлежит main thread, shared mutable state отсутствует.
Неверный CLI отклоняется до измерений. Interrupt handling не является частью
контракта standalone CLI; interrupt park-thread может превратить ожидание в spin.

Percentiles — nearest rank. В формуле задания `99.9 / 100 * 50_000` округляется
выше 49 950 и выбирает rank 49 951; умножение перед делением устраняет эту ошибку
для используемых percentiles. Regression test проверяет p50/p99/p99.9 на
известной последовательности, boundaries, singleton и невалидные аргументы.
Tests не проверяют latency thresholds в шумной среде.

## Воспроизведение в Linux

Из корня Linux-копии проекта:

```bash
./gradlew clean build --no-daemon --console=plain
# Узкая correctness-проверка без прочих concurrency labs:
./gradlew :trading-labs:testSchedulerLab --no-daemon --console=plain
```

Запускать suite после завершения build, без параллельных tests/benchmarks:

```bash
python3 docs/experiments/scheduler-jitter/run.py \
  docs/experiments/scheduler-jitter/run-NEW --cpu 2
```

Output directory должен быть новым. CPU выбирается из allowed affinity mask.
Runner сохраняет kernel, JDK, lscpu/topology, siblings, список процессов, Git HEAD,
dirty status, hash Java source и точные argv. Выполняются пять отдельных JVM
на каждую из пяти конфигураций в фиксированном порядке блоков:
spin/no affinity, park/no affinity, spin/affinity, park/affinity, spin/affinity/contention.
Этот порядок не исключает time drift. Для каждого JVM timeout по умолчанию 600 s
(`--timeout-seconds`); исходный runner использовал 180 s.
`--resume` переиспользует успешные runs только при совпадении source hash,
выбранного CPU и allowed mask. Незавершённые попытки переносятся в `incomplete/`,
исходные metadata сохраняются, возобновление фиксируется в `resume.json`.

В последнем блоке один busy bash process закреплён за тем же CPU. Нагрузка
останавливается в finally, в том числе при ошибке и SIGTERM. Два отдельных
diagnostic runs `perf stat -e context-switches,cpu-migrations,task-clock`
выполняются после timing suite, с нагрузкой и без неё. Они не входят в
медианы пяти latency runs. Perf counters включают startup/warmup, JVM service
threads и exit; это не counters только измерительного цикла.

Если perf запрещён обычному пользователю, runner принимает `--sudo-perf`:
пароль sudo читается из stdin, не сохраняется и не попадает в argv. Только perf
запускается с root; JVM запускается через `runuser` от исходного пользователя.
Sysctl и постоянные permissions не меняются. Exit status и stderr perf сохраняются,
в том числе при недоступных counters. `runuser` добавляет небольшой startup overhead.

Один ручной запуск после сборки:

```bash
java -Xms256m -Xmx256m -cp trading-labs/build/classes/java/schedulerLab \
  org.hft.experiments.scheduler.SchedulerJitterLab spin
taskset -c 2 java -Xms256m -Xmx256m \
  -cp trading-labs/build/classes/java/schedulerLab \
  org.hft.experiments.scheduler.SchedulerJitterLab park
```

## Ограничения и интерпретация

Affinity ограничивает всю JVM одним guest logical CPU, включая service threads.
Она не резервирует CPU и не запрещает interrupts, kernel work или другие процессы.
Isolation требует отдельного управления размещением других workloads/IRQ и
системными настройками. Ни affinity, ни isolation гостя не контролируют host scheduler.

В VM lscpu показывает гостевую топологию. Она не устанавливает соответствие
vCPU физическим P/E-cores, SMT siblings и NUMA хоста. Busy spinning проверяет
deadline без запроса сна, но всё равно может быть вытеснен. Park освобождает
CPU на время ожидания; достижение deadline зависит от таймера и scheduling.
Context switches не требуют очистки caches, чтобы добавить задержку: время,
пока поток не выполняется, уже входит в lateness. Cache/TLB effects возможны,
но отдельно здесь не измеряются.

Отдельные изменения percentiles и perf counts не дают причинного разложения
на scheduler delay, timer wakeup, safepoints и host pauses. SMT разделяет
ресурсы physical core, NUMA меняет локальность памяти; для bare-metal сравнения
эти параметры надо контролировать. Выводы этой VM нельзя переносить на bare metal.
Медиана max пяти JVM — медиана пяти наблюдаемых максимумов, не верхняя граница.

## Первоисточники

- [Java 21 Thread.onSpinWait](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html#onSpinWait()) — hint внутри spin loop.
- [Java 21 LockSupport](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/LockSupport.html) — timed parking и spurious wakeups.
- [taskset manual](https://man7.org/linux/man-pages/man1/taskset.1.html) — CPU affinity и её границы.

Результаты и verification: [analysis.md](analysis.md).
