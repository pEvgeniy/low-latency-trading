# LLT-012.3 — Page Faults & TLB Pressure

Реализовано Codex по прямому запросу. Java 21, существующий `schedulerLab`,
без production dependencies и изменений OrderBook. Все сборки, tests и
эксперименты этой лабораторной выполняются в Linux VM.

## Контракт и запуск

```bash
getconf PAGESIZE # требуется 4096
./gradlew clean build :trading-orderbook:schedulerLabClasses --no-daemon --console=plain
# Только correctness лабораторных:
./gradlew :trading-orderbook:testSchedulerLab --no-daemon --console=plain
# После завершения build/tests; новый output directory:
python3 docs/experiments/virtual-memory/run.py docs/experiments/virtual-memory/run-001
```

Runner проверяет Linux, размер страницы и свободное место в `/tmp`. Запускает
последовательно пять fresh JVM `faults 64` и по пять `chase 256|4096|16384`,
меняя порядок между rounds. Между JVM пауза 1 s; timeout одной JVM 120 s.
Flags: `-Xms256m -Xmx256m -Djava.io.tmpdir=/tmp`, без affinity. JVM defaults
GC/JIT, политика THP и системные настройки сохраняются. Runner — отдельный
инструмент; timing не включён в Gradle build/check.

```bash
java -Xms256m -Xmx256m -cp trading-orderbook/build/classes/java/schedulerLab \
  org.hft.experiments.memory.VirtualMemoryLab faults 64
java -Xms256m -Xmx256m -cp trading-orderbook/build/classes/java/schedulerLab \
  org.hft.experiments.memory.VirtualMemoryLab chase 4096
```

CLI отклоняет неизвестный режим, лишние аргументы, неположительные числа и
размеры, не представимые одним buffer/array, до allocations и измерений.
Очень большой допустимый размер всё ещё может привести к OOME/нехватке диска;
это lab CLI, не allocator с ресурсными гарантиями.

`faults`: новый sparse temp file и READ_WRITE mapping; один byte write на
каждые 4096 bytes, два прохода. Таймер охватывает только loop. File setup,
чтение counters и printf вне таймера. Файл удаляется в finally; Linux допускает
unlink живого mapping, само отображение освобождается при выходе JVM.
Это first/second touch file-backed mapping, включая filesystem/page cache/I/O,
а не изолированная стоимость anonymous minor fault. JIT/warmup двух проходов
не выровнены; нельзя приписать всю разницу исключительно page faults.

`chase`: Fisher–Yates с `Random(42)` строит одну циклическую цепочку всех
страниц. На каждом шаге следующий индекс зависит от предыдущего чтения.
Array allocation/инициализация и 2 млн warmup steps до таймера, затем
20 млн измеряемых steps. Volatile sink и проверка ожидаемой позиции цепочки
после таймера. Fixed warmup не доказывает steady-state compilation.

1/16/64 MiB — размер массива без header. Читается один int с шагом 4 KiB;
это не плотное чтение всего массива: при 64-byte cache lines полезный набор
затрагиваемых lines составляет около 16/256/1024 KiB. Одинаковый offset
в страницах может создавать cache-set conflicts. Array base не обязан быть
page-aligned. THP может менять фактическую гранулярность трансляции.
Это совместное исследование зависимого memory access, cache и translation
effects, без измерения отдельной цены TLB miss.

## Счётчики и артефакты

`/proc/self/stat` minflt/majflt — process-wide, включая JVM service threads.
Окно counters шире timed loop: включает служебную работу между чтениями,
в том числе обработку самих counters. Ненулевой minor не доказывает fault
в измеряемом array; отсутствие major не означает отсутствие filesystem I/O.

Runner сохраняет точные argv, stdout/stderr/exit, CSV, медианы пяти запусков,
min/max времени и отдельные диапазоны faults, kernel/JDK/CPU, mount `/tmp`,
meminfo, THP policy для доступных размеров, source/class/runner SHA-256,
Git HEAD/status и процессы до/после suite. Опциональный
`-Dllt.smaps.output=<path>` сохраняет `/proc/self/smaps` после всех timed
sections каждой JVM: диагностика не работает параллельно timing.
Это снимок после измерения, не непрерывное доказательство состояния mapping.

Нельзя выводить фактическое использование huge pages только из глобальной
policy или только из `KernelPageSize`/`MMUPageSize`. `AnonHugePages=0`
не исключает все mTHP. Виртуальная среда включает guest/host scheduling
и возможную nested translation, её результаты не равны bare-metal baseline.
Hardware TLB/cache counters и perf в эту suite не входят.

Tests проверяют invalid CLI, large counters и tricky comm в proc stat,
детерминизм shuffle и полный цикл без повторов для всех рабочих размеров.
Пороговых latency tests нет. Состояние workload принадлежит main thread,
thread-safe API не предоставляется; volatile sink — наблюдаемый результат.
First-touch O(bytes/4096) времени и O(bytes) virtual mapping; chase setup
O(pages × 1024) allocation/zeroing, traversal O(steps), память O(pages × 1024).
В timed loops нет явных Java allocations; zero-GC всей JVM не утверждается.

Первоисточники: [Linux proc](https://docs.kernel.org/filesystems/proc.html),
[Transparent Hugepage Support](https://docs.kernel.org/admin-guide/mm/transhuge.html).

Локальный отчёт: [analysis.md](analysis.md).
