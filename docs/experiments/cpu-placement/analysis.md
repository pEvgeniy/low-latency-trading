# LLT-012.2 — результаты Linux VM, 5 ноября 2026

Код, перенос и эксперименты выполнены Codex по прямому запросу пользователя.
Это результат для guest CPU placement. Физическая SMT/P/E матрица задания
в этой среде не выполнена: проверенного соответствия guest CPUs ядрам хоста нет.

## Среда и воспроизводимость

LLT-Linux, VirtualBox, 4 vCPU / 8 GiB; kernel `7.0.0-42-generic`,
OpenJDK `21.0.12.1+1-1-24.04.4-Ubuntu`. Guest CPU model string:
`13th Gen Intel(R) Core(TM) i5-13600KF`. Linux показывает четыре cores,
один thread на core, один socket/NUMA node, siblings: `0`, `1`, `2`, `3`.
Это экспортированная гостю топология, не доказательство физического размещения.

`lscpu -C` показывает L1d 48 KiB, L1i 32 KiB, L2 2 MiB и L3 24 MiB на
экспортируемый instance; в госте каждый shared_cpu_list содержит один CPU.
По этим данным нельзя заключать о фактическом sharing LLC хоста.
Снимки находятся в [raw](run-001/raw) и [sysfs.json](run-001/sysfs.json).

MAIN всегда guest CPU 2, OTHER guest CPU 0, allowed mask 0–3.
По пять fresh JVM на baseline / same-vcpu / other-vcpu; 2 s warmup и 5 s
measurement, `-Xms256m -Xmx256m`, остальные JVM settings по умолчанию.
Фактический elapsed 5.00006–5.01035 s. Конкурент — такой же Java workload,
все записанные masks его потоков совпали с выбранным CPU; readiness проверена
по завершению warmup, конкурент жив до конца основного процесса.
После каждого run конкурент остановлен, exit 143. Все 15 measured JVM exit 0.
После suite процессов workload и Gradle workers не обнаружено.

Порядок scenarios менялся между rounds; точный порядок сохранён в
[runs.csv](run-001/runs.csv). Температура, host CPU affinity/load, turbo/frequency,
interrupts и host scheduler не контролировались. Build/tests и timing suite
не выполнялись одновременно. Начало suite: 12:39:22 по Москве.

Исходники перенесены архивом в `/home/progg/IdeaProjects/low-latency-trading`;
SHA-256 Java source, test и runner совпали с Windows-источниками.
Source SHA-256: `bea4f17e0e34607315a3fdc216e0508843e07743cb08f3c196dbbdc9a6f86885`.
[Metadata](run-001/metadata.json) содержит source/class/runner hashes и параметры;
raw содержит Git HEAD/status. Документация дописана после измерений.

## Throughput основного процесса

Одна op — xorshift iteration, не CPU instruction. Mops/s — миллионы таких
итераций за секунду wall-clock времени измерительного участка.

| MAIN | Конкурент | Медиана, Mops/s | Min–max, Mops/s | К baseline |
|---|---|---:|---:|---:|
| guest CPU 2 | Нет | 579.465 | 565.414–588.709 | 0.00% |
| guest CPU 2 | Тот же guest CPU 2 | 288.087 | 283.264–297.621 | −50.28% |
| guest CPU 2 | Другой guest CPU 0 | 586.417 | 583.426–592.083 | +1.20% |

Пять отдельных throughput значений на сценарий:

| Round | Baseline | Same vCPU | Other vCPU |
|---|---:|---:|---:|
| 1 | 565.414 | 288.087 | 591.235 |
| 2 | 585.324 | 297.621 | 586.417 |
| 3 | 588.709 | 291.324 | 585.964 |
| 4 | 579.465 | 285.113 | 583.426 |
| 5 | 571.181 | 283.264 | 592.083 |

На том же vCPU throughput примерно вдвое ниже во всех пяти rounds. Это
согласуется с разделением CPU time между runnable JVM на одном guest CPU.
Task-clock/context-switch counters не собирались, поэтому точное распределение
CPU time и вклад JVM/guest/host scheduler отдельно не установлены.

Other-vcpu не дал сопоставимого падения. Разница медиан +1.20% при пересекающихся
диапазонах не доказывает ускорение от фоновой нагрузки и не устанавливает
отсутствие физической конкуренции. Пять повторов и эта VM не дают основания
приписывать небольшие изменения частотам, кешам или конкретным execution units.

Исходная физическая матрица остаётся такой:

| Размещение из задания | Статус |
|---|---|
| MAIN на проверенном P-core, без конкурента | Недоступно; измерен guest CPU baseline |
| MAIN + физический SMT sibling | Недоступно; guest siblings singleton |
| MAIN + другой проверенный P-core | Недоступно; измерен другой guest CPU |
| MAIN + проверенный E-core | Недоступно; P/E mapping неизвестен |

Same-vcpu нельзя использовать вместо SMT: у SMT разные hardware threads,
а здесь процессы делят один guest logical CPU. Guest affinity не резервирует
CPU хоста. [taskset](https://man7.org/linux/man-pages/man1/taskset.1.html) задаёт
CPU affinity в ОС, а [sysfs topology](https://docs.kernel.org/admin-guide/cputopology.html)
описывает экспортированную ядру топологию.

Perf и SchedulerJitterLab для этих размещений не запускались. Сравнения
throughput с одновременными jitter percentiles нет. Memory bandwidth,
NUMA latency и производительность OrderBook не измерялись.

## Verification

- `schedulerLabClasses` + `testSchedulerLab` прошли до общего build и повторно
  после него: 4 JUnit tests, failures/errors 0. Новый test проверяет CLI default,
  positive duration и отклонение zero/negative/malformed/overflow/лишних аргументов
  до warmup. Три прежних теста SchedulerJitterLab также прошли.
- [Повторная проверка](validation/lab-recheck.log), [JUnit XML](validation/junit).
- Полный `clean build :trading-orderbook:schedulerLabClasses` **не прошёл**:
  внешний `timeout 240s` завершил его с [exit 124](validation/clean-build.exit).
  До остановки лог показал ошибки существующих `MpscRingBufferStressTest` (gate
  timeout) и `QuotePipelineTest.invalidQuoteIsJournaledButCannotChangeStrategyState`
  (TimeoutException). Итогового полного JUnit report нет.
- Во время общей проверки SSH временно перестал отвечать. После завершения
  timeout процессов Gradle/test worker не осталось; отдельная попытка остановить
  test worker через Guest Additions сообщила, что PID уже отсутствует.
  Причина stalls/timeouts не установлена; source тестов/очередей не менялся.
  [Лог общей проверки](validation/clean-build.log).
- Runner проверил число ops, batch divisibility, elapsed ≥ 5 s и согласованность
  throughput с ops/elapsed. Медианы сохранены в [summary.json](run-001/summary.json).

Результат подтверждает сильную конкуренцию при размещении двух JVM на одном
guest CPU в этих условиях. Для вывода о физическом SMT нужен отдельный запуск
с подтверждённой физической топологией и placement.
