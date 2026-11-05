# LLT-012.3 — результаты Linux VM, 5 ноября 2026

Код, перенос, tests и эксперименты выполнены Codex по прямому запросу.
Все 20 measured JVM завершились с exit 0. Это baseline виртуальной среды,
а не bare-metal measurements или latency OrderBook.

## Окружение и методика

LLT-Linux, VirtualBox, 4 vCPU / 8 GiB, kernel `7.0.0-42-generic`,
OpenJDK `21.0.12.1+1-1-24.04.4-Ubuntu`, guest CPU model
`13th Gen Intel(R) Core(TM) i5-13600KF`. Base page 4096 bytes.
Начало suite 15:14:25 по Москве. Allowed CPUs 0–3, affinity не менялась.
Host load/frequency/temperature и physical CPU placement не контролировались.

Flags: `-Xms256m -Xmx256m -Djava.io.tmpdir=/tmp`, плюс путь сохранения
smaps после timing. Default GC/JIT и системные настройки сохранены.
Для каждого режима/размера пять fresh JVM, меняющийся порядок, пауза 1 s
между JVM. Chase: `Random(42)`, 2 млн warmup + 20 млн measured accesses.
JIT steady state не доказан. Timing не пересекался с build/tests.

`/tmp` находится на `/dev/sda2`, ext4, mount `/`, options `rw,relatime`;
перед suite свободно 66 GiB. Это файловое отображение на ext4, не tmpfs.

## A — first touch и repeated touch, mmap 64 MiB

Медианы пяти независимых пар, ranges по тем же пяти JVM:

| Проход | Медиана, ms | Min–max, ms | Minor faults, range | Major faults, range |
|---|---:|---:|---:|---:|
| First | 27.103 | 26.654–31.612 | 3276–3437 | 1–1 |
| Second | 0.656 | 0.482–0.695 | 5–6 | 0–0 |

Во всех пяти парах первый проход дольше и сопровождается существенно большим
числом faults. Это согласуется с гипотезой о подготовке file-backed mapping.
Время включает работу ядра/filesystem/page cache, а также различия состояния
JIT между первым и вторым loop. Изолированная цена minor fault не измерена.
Major 1 зарегистрирован в каждой first-touch JVM; отдельно его I/O time не измерялся.

Не получилось 16384 minor faults на 16384 записи: гранулярность обработки mapping
не обязана совпадать с шагом Java loop. Smaps после обоих проходов показывает
`FilePmdMapped: 22528 kB` именно для 64 MiB `/tmp/llt-pages-*.bin (deleted)`
в каждом из пяти runs. Это 22 MiB file PMD mappings в момент снимка.
Нельзя восстановить по снимку точную гранулярность каждого fault во время
первого прохода или приписать ему весь наблюдаемый эффект.

## B — dependent pointer chasing

| Pages | Размер массива, MiB | Медиана, ns/access | Min–max, ns/access | Minor range | Major range | Checksum |
|---:|---:|---:|---:|---:|---:|---:|
| 256 | 1 | 8.87 | 8.50–9.15 | 94–104 | 0–0 | 140 |
| 4096 | 16 | 30.12 | 28.56–31.65 | 98–104 | 0–0 | 250 |
| 16384 | 64 | 101.53 | 99.88–106.79 | 100–102 | 0–0 | 5484 |

Каждая JVM после timing проверила конечную позицию цепочки; checksum совпал
во всех пяти повторах одного размера. Диапазоны времени между размерами
не пересекаются в этой suite: увеличение набора страниц сопровождается ростом
среднего времени зависимого обращения. Это подтверждает общую гипотезу memory
pressure, но не выделяет причинный вклад TLB, caches и nested translation.

1/16/64 MiB — вся storage allocation; читается один int через 4096 bytes.
При 64-byte cache line набор затрагиваемых lines около 16/256/1024 KiB,
с возможными cache-set conflicts из-за одинакового offset. Массив не обязан
начинаться на границе страницы. Счётчики minflt/majflt относятся ко всей JVM,
включая service threads и служебную работу между readings, а не только loop.
По minor 94–104 нельзя заключить, что fault произошёл в измеряемом array.
Без hardware counters всё замедление нельзя назвать стоимостью TLB misses.

## THP и фактические mappings

Политики до timing, без изменения настроек:

- enabled: `always [madvise] never`;
- defrag: `always defer defer+madvise [madvise] never`;
- shmem_enabled: `always within_size advise [never] deny force`;
- 2048kB: `always [inherit] madvise never`;
- 16/32/64/128/256/512/1024kB: `[never]`;
- HugeTLB: HugePages_Total/Free/Rsvd/Surp 0, Hugepagesize 2048 kB.

Post-measurement smaps: во всех 20 JVM суммарные `AnonHugePages` и
`ShmemPmdMapped` равны 0. `FilePmdMapped` равен 22528 kB у каждой faults JVM,
0 у каждой chase JVM. Полные снимки и [агрегаты](run-001/smaps-summary.json)
сохранены. Это состояние после измерений, не непрерывное наблюдение.
В file mapping одновременно указаны `KernelPageSize: 4 kB`, `MMUPageSize: 4 kB`
и ненулевой FilePmdMapped: первые два поля сами по себе не доказывают отсутствия
крупных mappings. Нулевой AnonHugePages не исключает все mTHP.
Семантика и ограничения: [Linux proc](https://docs.kernel.org/filesystems/proc.html),
[THP documentation](https://docs.kernel.org/admin-guide/mm/transhuge.html).

## Correctness, сбои среды и воспроизведение

`testSchedulerLab` успешно выполнен в Linux до suite, затем повторён после
suite для сохранения reports: оба раза BUILD SUCCESSFUL. Финальные
[JUnit XML](validation/lab-junit): 7 tests, failures/errors/skipped 0.
Три новых tests: invalid CLI/overflow, proc parser и полный deterministic
цикл страниц. Timing thresholds в tests не проверяются.

Полный `clean build` не подтверждён. При двух попытках VM переставала отвечать
по SSH, потребовались два разрешённых пользователем reset. В первой попытке
лог дошёл до `trading-orderbook:testClasses`; во второй сохранился пустой лог.
Причина недоступности не установлена. Это ограничение общей валидации проекта,
не успешный build. Tests лабораторной и все 20 timing JVM прошли отдельно.

После второго reset исходник скомпилирован напрямую Java 21 `javac -d
trading-orderbook/build/classes/java/schedulerLab .../VirtualMemoryLab.java`,
затем `sync`, пауза 15 s и runner. После suite финальный Gradle test также
скомпилировал lab source. После окончания Java workload/Gradle процессы
не обнаружены. Повреждённые при reset XML заменены финальными reports.

Linux-копия: `/home/progg/IdeaProjects/low-latency-trading`.
Source/test/runner SHA-256 совпали после переноса и после suite:

| Файл | SHA-256 |
|---|---|
| VirtualMemoryLab.java | `7fab71ced7095756ec402b412c10cf7f1916d5c4bb3dcaa509b5636c6134f05e` |
| VirtualMemoryLabTest.java | `af613bdd74093f1c9364a77e243c5a8b1ff7c65e6edbf33d57426aa221831d81` |
| run.py | `ca6ce8b2dac08b585a5c4975d4c650f3a6b7623e3af0589a65efc8b2e0272c94` |

[Metadata](run-001/metadata.json), [raw](run-001/raw),
[runs.csv](run-001/runs.csv), [summary](run-001/summary.json),
[build/test logs](validation). Документация дописана после timing.
Команды и границы измерения — в [README](README.md).
На следующую лабораторную не переходим без согласования.
