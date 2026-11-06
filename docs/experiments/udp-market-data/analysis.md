# LLT-013.1 — результаты Linux VM, 5 ноября 2026

Реализация, review, тестирование и измерения выполнены Codex по прямому запросу.
Все17 JVM завершились exit0: по5 A/B/C и по1 gap/tail. Предварительно Linux
testSchedulerLab:14 tests, failures/errors/skipped0, включая5 новых UDP tests.

## Окружение и воспроизведение

LLT-Linux, VirtualBox,4vCPU/8GiB; CPU model в госте
13th Gen Intel Core i5-13600KF, kernel7.0.0-42-generic,
OpenJDK21.0.12.1+1-1-24.04.4-Ubuntu. Suite началась22:03:52 по Москве.
taskset0,2 для всей JVM, per-thread pinning отсутствует. Возможны migrations
между разрешёнными vCPU. Физические P/E/SMT, host load/frequency не контролировались.
Heap256MiB, JVM/GC defaults, socket receive/send buffers фактически1048576bytes.
Полный CLI/warmup/measurement contract — [README](README.md).

Все compilation/tests/timing runs — Linux. Windows использовался для редактирования,
переноса и проверки artifacts. Существующий Gradle source set schedulerLab;
сборочная конфигурация и production domain не менялись. Запуск correctness:

```bash
./gradlew :trading-orderbook:testSchedulerLab --no-daemon --max-workers=1 --console=plain
python3 docs/experiments/udp-market-data/run.py docs/experiments/udp-market-data/run-001
```

Tests и измерения выполнялись последовательно; во время suite Gradle/test workers
не работали. После suite `pgrep -a java` не нашёл Java processes.
Полный clean build в этой лабораторной не запускался; проверен весь schedulerLab.
Linux Git HEAD fd7ca940a8c0a9190a4771a5b254ef6ee395af85 отличается от Windows
HEAD39d112b12009faebf44b57fb1aba2aa6b0b07d03: переносились конкретные файлы,
Git history VM не синхронизировалась. Source/test/runner SHA-256 совпали между
Windows и Linux; hashes sources/classes сохранены в [metadata](run-001/metadata.json).

## Сводка пяти независимых JVM

В таблице медиана каждого показателя по пяти runs, а не объединённые percentiles.
Latency указана в ns. Каждый A/B/C run: attempted100000, sent100000.

| Metric | A:10000/s | B:100000/s | C:unpaced |
|---|---:|---:|---:|
| Send throughput,msg/s |10000.099|100000.861|718773.701|
| Receive throughput,msg/s |10000.098|100000.662|644770.570|
| Received |100000|100000|97587|
| Gaps |0|0|2413|
| Missing |0|0|2413|
| Duplicates |0|0|0|
| Out of order |0|0|0|
| Latency p50,ns |1706|1584|1552|
| Latency p90,ns |5728|1844|1816|
| Latency p99,ns |73533|9651006|4250148|
| Latency p99.9,ns |4688497|10558740|5154026|
| Latency max,ns |12613921|10679956|5256630|
| Process CPU,% |196.894|175.897|130.534|

CPU100% соответствует одному logical CPU. Worker CPU ns и wall ns каждого run
в CSV; process CPU окно включает drain300ms, worker startup/join, исключает
warmup и сортировку. C короткий, поэтому drain существенно влияет на CPU fraction.
Generator использует park только при remaining>100µs; при интервалах100/10µs
основное ожидание оказывается spin. A поэтому почти полностью занимает два vCPU.

Медиана B missing0 скрывает два runs с missing:686 и3458. Суммарно по пяти runs
B недополучено4144 из500000; C39260 из500000. Эти суммы относятся к suite,
не являются медианой. У всех17 runs invalid/zero_sends/duplicates/out_of_order0.

| Round | A missing | B missing | C missing | A p99,ns | B p99,ns | C p99,ns |
|---|---:|---:|---:|---:|---:|---:|
|1|0|686|23274|101569|19858497|19794032|
|2|0|0|0|68555|694342|26629|
|3|0|0|13573|75050|9651006|8013940|
|4|0|3458|0|73533|47719510|1559083|
|5|0|0|2413|52956|420378|4250148|

Диапазоны p99:A52956–101569ns; B420378–47719510ns; C26629–19794032ns.
Максимум среди всех samples:A28905118ns, B56657816ns, C20410031ns.
Не путать эти максимумы с медианой пяти run maxima в сводной таблице.
Фактическая send rate C648647.032–789556.168msg/s, receive560605.279–735633.872msg/s.

## Управляемая проверка gaps и завершения

Оба дополнительных runs: rate10000/s, sequence domain1..100000, предварительный
warmup как в A, затем sender намеренно пропускает один номер.

| Scenario | Skipped | Attempted/sent | Received | Gaps | Gap events | Missing | Wall,ns |
|---|---:|---:|---:|---:|---:|---:|---:|
|gap|50000|99999|99999|1|1|1|10305500189|
|tail|100000|99999|99999|0|0|1|10302176884|

gap: разрыв замечен при следующем более высоком номере; это намеренный пропуск
генератора. tail: следующего номера нет, поэтому наблюдаемого gap нет; missing
определяется из известного N. Receiver завершился после bounded drain, не завис.
Оба runs: duplicates/out_of_order/invalid/zero_sends0.
Latency всех пяти percentiles и CPU для обоих runs также сохранены в CSV.

## Выводы и ограничения

В данной suite A доставил все500000 сообщений. B/C дали недоставленные к концу
окна номера при успешном send. Гипотеза большего риска missing при повышенной
нагрузке согласуется с этой suite, но пропуски не локализованы в kernel/NIO/VM.
Monotonic ухудшение latency A→B→C не установлено: ranges B/C широкие и пересекаются.
Отдельный очень быстрый C run не доказывает устойчивую latency или capacity.

Gap — наблюдение о sequence, не доказательство network loss. Late unique packets
отмечаются отдельно; их не наблюдалось в этих runs. Recovery отсутствует.
Percentiles относятся только к уникальным доставленным валидным сообщениям,
потерянные samples исключены по определению. Send timestamp берётся перед encode;
измерение включает encode, NIO/syscalls, kernel queues, scheduling и receive path.
Это не чистая network latency и не latency OrderBook. Задержка pacing перед
timestamp не входит в latency; correction coordinated omission не применялась.
Warmup выполнен, но steady-state JIT не доказан. Allocations/GC и причины spikes
не профилировались; CPU hardware counters и network drop counters не снимались.

Review: проверки до изменения sequence/latency state; receive buffer25bytes
отвергает oversized UDP; signed nanoTime допустим; O(1) sequence work/O(N) memory;
single-owner buffers/counters, start/latch/volatile/join publication; hard deadline,
bounded joins, error propagation и close. Exact nearest-rank sorting вне measurement.
Тесты покрывают wire offsets/byte order, длины/диапазоны, timestamp validation,
late-vs-duplicate counters, percentiles, loopback/skip/tail и invalid CLI.

Artifacts: [все17 runs, CSV](run-001/results.csv), [медианы JSON](run-001/summary.json),
[raw stdout/stderr/exit/argv](run-001/raw), [JUnit и build log](validation),
[проверка counters/hashes/JUnit](validation/verification.txt).
Первоисточники и полный контракт — [README](README.md).
Следующий этап не начинался.
