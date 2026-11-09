# LLT-012.2 — CPU Placement & SMT Contention

Реализовано Codex по прямому запросу пользователя. Workload находится в основном
проекте, в существующем `trading-labs/jvm/system` и `trading-labs/transport/network`, отдельно от domain-кода.

## Контракт workload

`TopologyComputeLab [measureSeconds]`: по умолчанию 5 s, только положительный int,
лишние аргументы отклоняются до прогрева. Warmup 2 s, batch 4096 зависимых xorshift
итераций над long. Одна op — одна итерация из трёх shift/XOR выражений, не инструкция CPU.
Каждый batch проверяется через `nanoTime`; время включает loop/clock overhead.
Используется разность времени, чтобы не зависеть от знака origin `nanoTime`.
Выход: число ops, фактические wall-clock seconds, Mops/s и observable checksum.
`count * 1000 / elapsedNanos` даёт Mops/s. Вывод locale-independent.

После warmup печатается `warmup complete`, до начала timing. Runner ждёт этот
маркер у конкурента, затем запускает основной JVM с собственным warmup.
Итог публикуется через volatile sink; это учебный workload, не полноценная
защита от всех преобразований JIT и не замена JMH. Checksum зависит от числа
итераций за отведённое время, поэтому не обязан совпадать между запусками.

В timed loop нет явных allocations. Память O(1), работа O(число итераций).
Состояние принадлежит main thread; взаимодействия между JVM через shared memory
нет. Volatile sink не протокол синхронизации измеряемых процессов.
Warmup 2 s не доказывает steady-state JIT. `taskset` закрепляет всю JVM, включая
GC/compiler/service threads: измерение относится к JVM с таким размещением.

## Запуск в Linux

```bash
./gradlew clean build :trading-labs:schedulerLabClasses --no-daemon --console=plain
# Узкая проверка лабораторной:
./gradlew :trading-labs:testSchedulerLab --no-daemon --console=plain
lscpu
lscpu -e=CPU,CORE,SOCKET,NODE,ONLINE
lscpu -C
cat /sys/devices/system/cpu/cpu*/topology/thread_siblings_list
```

После завершения build/tests, без параллельных измерительных нагрузок:

```bash
python3 docs/experiments/cpu-placement/run.py \
  docs/experiments/cpu-placement/run-NEW --main-cpu 2 --other-cpu 0
```

CPU 2 и 0 здесь — выбранные **guest logical CPUs** LLT-Linux, не P-core/SMT IDs.
Output directory должен быть новым. Runner делает пять отдельных JVM по 5 s
на каждый сценарий: baseline, конкурент на том же vCPU, конкурент на другом vCPU.
Порядок меняется между rounds, записывается в CSV; это уменьшает fixed-order bias,
но не устраняет temperature/time drift. Между сценариями пауза 1 s.
Конкурент выполняет тот же workload с лимитом 60 s, его готовность и жизнь
проверяются. После каждого измерения он останавливается в finally, включая
обработку SIGTERM/ошибок; после 5 s ожидания применяется kill.

Один measured run ограничен внешним timeout 45 s. Raw stdout/stderr/argv/exit
codes, точные ops и duration, masks потоков конкурента, JDK/kernel/topology/caches,
Git status/HEAD и SHA-256 Java source/class/runner сохраняются. Exit конкурента
после SIGTERM (например, 143 или -15) — штатная остановка нагрузки, не ошибка measured run.
Медианы считаются только из основного процесса; результат конкурента не сравнивается.

## Физические SMT и P/E cores

В текущей VM нельзя установить соответствие guest CPUs физическим ядрам хоста.
Singleton siblings не доказывают, что vCPU запущены на разных физических cores.
Поэтому runner намеренно сохраняет нейтральные guest labels. Сценарий same-vcpu
измеряет конкуренцию за один guest CPU и не является SMT-сценарием.
Гипотеза: same-vcpu снизит wall-clock throughput сильнее, чем other-vcpu;
если распределения пересекаются или эффект обратный, гипотеза не подтверждается.

Для исходной физической матрицы задания нужен Linux с проверенным placement:
MAIN на P-core, SMT его sibling, OTHER_P на другом P-core и E_CORE при наличии.
В такой среде можно запускать CLI вручную с теми же flags и повторениями:

```bash
CLASS=org.hft.experiments.topology.TopologyComputeLab
CP=trading-labs/build/classes/java/schedulerLab
# MAIN/SMT/OTHER_P/E_CORE задаются по реальной topology, не по этим именам.
taskset -c "$MAIN" java -Xms256m -Xmx256m -cp "$CP" "$CLASS" 5
# В отдельном терминале: конкурент на SMT, затем OTHER_P, затем E_CORE.
# Дождаться warmup complete, затем запустить MAIN; остановить конкурента после run.
taskset -c "$SMT" java -Xms256m -Xmx256m -cp "$CP" "$CLASS" 60
```

По этому арифметическому циклу нельзя заключать о memory bandwidth, NUMA latency,
OrderBook throughput или trading latency. Perf и SchedulerJitterLab — опциональные
отдельные диагностики; не входят в данную timing suite.

Первоисточники: [Linux sysfs topology](https://docs.kernel.org/admin-guide/cputopology.html),
[taskset manual](https://man7.org/linux/man-pages/man1/taskset.1.html).
Локальные результаты: [analysis.md](analysis.md).
