# LLT-012.4 — Syscall Pressure & Kernel Noise

Код, tests и эксперименты выполнены Codex по прямому запросу пользователя.
Существующий `schedulerLab`, Java 21, без новых dependencies и изменений domain.

## Контракт

`KernelNoiseLab compute|syscall <seconds>` принимает положительный int duration;
невалидный CLI отклоняется до workload. Compute выполняет dependent xorshift
по 4096 операций, публикует checksum через volatile sink после цикла.
Syscall заранее создаёт direct buffer 256 bytes и открывает `/dev/null` через
FileChannel. Цикл записывает весь buffer, учитывает partial writes и отклоняет
отсутствие progress. Данные отбрасываются устройством; физический SSD не является
приёмником. `writes` — число полных buffers, не гарантированное число syscalls.
Оба режима проверяют прошедшее время через разность nanoTime, без абсолютного
deadline overflow. Ready marker означает готовность ресурсов, не завершение JIT.

Workload state принадлежит main thread; thread-safe API не предоставляется.
Память O(1), время O(числа batches/writes), duration проверяется между batches.
Внутри loops нет явных Java allocations; zero-GC всей JVM не утверждается.
FileChannel/NIO/native путь не равен стоимости изолированного Linux write syscall.

SchedulerJitterLab не меняется: spin, 100 μs independent intervals,
10 000 warmup + 50 000 samples, nearest-rank percentiles.
Это lateness checkpoint, не latency OrderBook и не open-loop arrival stream.

## Linux workflow

```bash
./gradlew clean build :trading-orderbook:schedulerLabClasses --no-daemon --max-workers=1 --console=plain
# Отдельная проверка лабораторных:
./gradlew :trading-orderbook:testSchedulerLab --no-daemon --max-workers=1 --console=plain
# После завершения всех build/tests, новый output directory:
python3 docs/experiments/kernel-noise/run.py docs/experiments/kernel-noise/run-NEW --main-cpu 2 --other-cpu 0
# Если perf требует root: тот же runner с --sudo-perf; пароль из stdin, не argv.
```

Пять fresh JVM на сценарий: baseline, compute на CPU2, syscall на CPU2,
syscall на CPU0. Порядок rotating/reversed между rounds, пауза 1 s.
Все JVM получают `-Xms256m -Xmx256m`, GC/JIT defaults, affinity всей JVM.
Runner ждёт ready marker, даёт конкуренту 2 s settling, проверяет masks всех
его threads и liveness после benchmark. Это не доказательство JIT steady state.
Конкурент ограничен 300 s, benchmark timeout 120 s; cleanup в finally и SIGTERM.
Выход конкурента раньше benchmark делает run недействительным.

Latency suite выполняется без tracing/perf. Затем четыре отдельных perf runs:
`task-clock,context-switches,cpu-migrations`, без включения их lateness в медианы.
При --sudo-perf только collector root; через runuser Java остаётся обычным user.
Counters включают startup/warmup/service threads/exit и wrapper runuser;
они не относятся только к 50 000 measured intervals. Таблица perf содержит
один diagnostic run на сценарий. Ошибка collector сохраняется, не подменяется нулём.
Elapsed сохраняется отдельно в `.elapsed-seconds`: monotonic wall duration
всей команды collector, включая sudo/runuser. Для отдельного повторения
четырёх perf runs используйте `--diagnostics-only` с новым output directory.
После perf отдельно strace `-f -c -e trace=write` на syscall 2 s;
`-f` нужен для Java threads. Tracing существенно меняет стоимость вызовов.

Сохраняются argv/stdout/stderr/exit, source/class/runner hashes, Git HEAD/status,
kernel/JDK/lscpu/process list; до/после каждого benchmark — interrupts/softirqs.
CSV содержит ns, summary — μs и медиану каждого показателя пяти JVM отдельно,
включая медиану пяти max. `softirq-deltas.json` содержит массив CPU0..CPU(N-1)
для каждой категории и каждого окна. Это system-wide guest counters, не время
обработки и не причинная связь с конкретным spike. Снимки не атомарны.

## Гипотеза и границы

Same-vCPU competitor может увеличить tail lateness; относительный порядок
compute/syscall заранее не задан. Если устойчивого изменения в пяти runs нет,
гипотеза эффекта для этой suite не подтверждается. Other-vCPU проверяет влияние
размещения в госте. Time sharing, NIO, JVM и kernel work смешаны; разница не
доказывает исключительную роль kernel mode/IRQ. Host scheduler, physical SMT/P/E,
частоты и host IRQ не контролируются. Системные настройки не меняются,
глобальный ftrace не включается.

Первоисточники: [Linux proc](https://docs.kernel.org/filesystems/proc.html),
[Java 21 FileChannel](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html),
[perf stat](https://man7.org/linux/man-pages/man1/perf-stat.1.html).

Результаты: [analysis.md](analysis.md).
