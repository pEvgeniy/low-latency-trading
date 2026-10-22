# LLT-005.1 — SPSC Ring Buffer

Измерение текущего layout через JOL без padding:
[offsets, shallow size и false-sharing гипотеза](layout/README.md).
Последующий отдельный [@Contended эксперимент](contended/README.md) группирует поля
по владельцам; production baseline остаётся без внутренних HotSpot annotations.
Подтверждение результата: [48 JVM, распределения и affinity](validation/README.md).

22 октября 2026. Codex реализовал упражнение по прямому запросу пользователя;
это не самостоятельная реализация учащегося. LLT-005.1 — номер из задания,
тема соответствует SPSC в roadmap LLT-003. Trading/Risk и следующие этапы не начаты.

## API и владение

`trading-orderbook/src/main/java/org/hft/concurrent/SpscRingBuffer.java`.
Конструктор без аргументов создаёт capacity=1024. Конструктор с capacity принимает
положительную степень двойки до 2^29 включительно; слишком большая допустимая
ёмкость всё ещё может исчерпать heap. Неверные аргументы дают IllegalArgumentException.
Все capacity ячеек доступны: sentinel cell нет. Один long[] из capacity*2 элементов,
соседние элементы хранят bid/ask. Для 1024 это 16384 bytes payload без array header.

- `offer(long bid, long ask)` — только Producer; false при наблюдаемом FULL, без записи payload.
- `poll(Message target)` — только Consumer; true копирует пару в заранее выделенный target.
  False при наблюдаемом EMPTY сохраняет target. Null всегда даёт NullPointerException,
  сообщение при этом не удаляется.
- `Message.bid()/ask()` возвращают последнюю скопированную пару. Target принадлежит Consumer;
  его нельзя читать из другого потока без отдельного протокола публикации. Следующий успешный
  poll в этот target заменяет пару. Это копия primitives, не ссылка на освобождённую ячейку.
- `capacity()` — неизменяемая ёмкость. Нет concurrent size/clear/reset/iterator API.

Ровно один Producer вызывает offer и ровно один Consumer — poll. Безопасно опубликовать
buffer до начала передачи (в runner — Thread.start). Одновременные вызовы offer несколькими
потоками или poll несколькими потоками не поддерживаются. Передача роли другому потоку
требует внешней синхронизации, как в тестах после join. Буфер не проверяет identity потоков.
Он сохраняет любые long payload, не навязывает правила цены или sequence входным данным.

Штатные offer/poll — O(1), без циклов ожидания и allocations. Память O(capacity).
Внутри нет AtomicLong, CAS, synchronized, locks или padding. Чужие cursors кешируются
в полях с единственным владельцем: cachedConsumerSequence — Producer,
cachedProducerSequence — Consumer. Это последующее улучшение по прямому запросу;
[исходники before/after и замеры](sequence-cache/README.md).
Producer retry при FULL обеспечивает backpressure без потери сообщения; политику ожидания
выбирает caller. В упражнении retries используют Thread.onSpinWait(). Busy spin потребляет CPU.

## Корректность и JMM

producerSequence — число опубликованных ячеек, consumerSequence — число освобождённых.
Курсор пишет только владелец через setRelease; свой курсор читает обычным чтением.
Чужой cursor обновляет локальный кеш через getAcquire только при исчерпании известной
границы: Producer при producer-cachedConsumerSequence>=capacity, Consumer при
consumer==cachedProducerSequence. После refresh условие проверяется повторно.
Поэтому read-modify-write/CAS не нужен. Release-публикации остаются на каждое сообщение.

Публикация: записи двух payload elements → release producerSequence → соответствующее
acquire Consumer → чтения payload. Возврат ячейки: чтения обоих элементов и копирование
в target → release consumerSequence → соответствующее acquire Producer → перезапись ячейки.
Обе цепочки необходимы: публикация без обратного подтверждения не защищает от overwrite.
Освободить ячейку можно до проверки target: Producer меняет array, но не consumer-owned копию.

Один acquire Producer подтверждает освобождение целого префикса, а один acquire Consumer
публикует все сообщения до полученной producer boundary. Следующие обращения этого
же потока остаются упорядоченными после acquire; новый acquire на каждую ячейку не нужен.
Устаревшие кеши консервативны: могут преуменьшить доступное место/число сообщений,
но не разрешают запись поверх непрочитанного или чтение неопубликованного.

Расстояние между cursors находится в 0..capacity. FULL проверяется через
`producer - consumer == capacity`, EMPTY через равенство cursors. В коде кеша Producer
применяется проверка `>=capacity` до/после refresh; signed comparisons самих cursors нет.
Счётчики long могут
переполняться: subtraction по модулю 2^64 сохраняет небольшое расстояние, индекс использует
нижние биты `((int) sequence & mask)*2`. Нет signed сравнений head<tail или остатка `%`
от отрицательного sequence. Оба вида перехода проверены: Long.MAX_VALUE→Long.MIN_VALUE
и -1→0. Запаздывающее наблюдение peer cursor может временно дать FULL/EMPTY;
протокол не гарантирует scheduler fairness или deadline.

В цикле массива нет конкурентного неупорядоченного доступа к одной ячейке:
acquire/release публикует payload и отделяет его чтение от последующего reuse.
Stress test — свидетельство, не доказательство JMM и не замена JCStress.
JCStress, shutdown protocol и интеграция с OrderBook здесь не добавлены.

## Проверка и запуск

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-orderbook:spscRingBufferCorrectness --console=plain
.\gradlew.bat :trading-orderbook:spscRingBuffer --console=plain
```

Build запускает JUnit tests, но не load runner. Зависимостей не добавлено;
experiments source set получил main output для использования SpscRingBuffer.
Полный runner сначала запускает отдельную correctness JVM с 10000000 сообщений,
и только при успехе — throughput forks. При проверке каждой пары ожидаются
bid=sequence*10 и ask=bid+1, последовательности от 1 до N. После join очередь должна
быть пуста. Это выявляет пропуски, дубликаты, нарушение FIFO и несовпадающие поля.
Long sequence не переполняет payload при поддерживаемом положительном int N.

Исходный baseline прошёл 112 JUnit tests, включая 16 новых: capacity validation, исходный EMPTY,
все 1024 slots/FULL, отсутствие overwrite после false offer, сохранение target при EMPTY,
null без удаления, крайние long payloads, burst/FIFO с независимой ArrayDeque-моделью,
многократный wrap-around, cursor overflow и два потока со skew на capacity=1/2/1024.
Многопоточные JUnit tests имеют общий deadline 15s с interrupt/cleanup.
После кеширования прошли 115 tests: добавлены refresh после partial drain и новой
публикации при initial cursor=0/Long.MAX_VALUE-1/-2. Overflow fixtures устанавливают
оба основных cursor и оба кеша в согласованное начальное состояние до публикации.

Отдельный полный correctness run обработал 10000000 сообщений без ошибок.
В каждой warmup/allocation/measurement серии runner тоже проверяет каждое сообщение.
Дополнительно: N=1 прошёл, N=0 отклонён. Принудительный timeout=1ms с N=2147483647
дал ошибочный exit code, очистку процесса и пропуск throughput, без успешного results.txt.
Этот тест проверяет внешний timeout, который может сработать ещё при JVM startup.

## Метод измерения

Три последовательно запущенные отдельные JVM. В каждой:

1. Три warmup серии по 10000000 сообщений, без timing.
2. Одна отдельная allocation diagnostic серия после прогрева, без timing.
3. Пять measurement серий по 10000000 сообщений с validation.

На серию создаются один buffer, один target и два platform threads. Потоки живут всю
передачу N сообщений; новые threads на каждое сообщение не создаются. JVM/JIT общие
для warmup и measurements внутри fork, но потоки создаются заново между сериями.
Thread creation, выделение buffer/target и начальный offer/poll для linkage находятся
до замера. Startup latches ready/start — только в начале серии, не на каждое сообщение.
Нет clock/logging/counters publication в transfer loop. Producer spin-waits на FULL,
Consumer на EMPTY, поэтому workload closed loop.

Duration начинается перед открытием start latch и заканчивается после join обоих threads.
Включены пробуждение actors, генерация primitive payload, offer/poll/retry/spin,
проверка каждого сообщения и завершение/join. Финальный EMPTY check, formatting и запись
файлов исключены. Throughput = N/duration, учитывает доставленные сообщения, а не сумму
offer+poll и не число неуспешных retries. Это component throughput с validation,
не isolated operation cost, не end-to-end trading latency и не распределение message latency.

Allocation diagnostic использует com.sun.management.ThreadMXBean.getThreadAllocatedBytes
в каждом actor до/после transfer loop. Setup и termination не включены; sampling calls
не выполняются в timed trials. В трёх diagnostic сериях наблюдалось 0 bytes у Producer
и Consumer. Это приблизительный JVM counter и локальное свидетельство: весь harness
создаёт объекты, zero-GC всей JVM не заявляется. -1 в CSV означает недоступный counter.
Если counter доступен и показал allocations >0, runner останавливается до measurements.
На уровне source штатные offer/poll не создают объектов; exceptional null path может выделить NPE.

Supervisor ограничивает каждый worker JVM 180s (включая setup, все серии и file output),
при timeout/interruption вызывает destroyForcibly и bounded wait до 5s. Ошибка worker,
invalid payload или timeout прерывают запуск; успешный summary не создаётся.
Выделенный OS/JIT warmup duration не задан: три серии — ограниченный учебный прогрев,
он сам по себе не доказывает достижение steady state.

Параметры Gradle (положительные int): spscMessages=10000000, spscForks=3,
spscWarmups=3, spscMeasurements=5, spscTimeoutMillis=180000. Capacity runner фиксирована 1024.
Малые N допустимы для smoke tests, не для performance conclusions.
Отчёт: `trading-orderbook/build/reports/spsc-ring-buffer/`; результаты перезаписываются.
Рядом с этим README сохранены raw CSV, environments и summary полного запуска.

## Локальный baseline

Date: 2026-10-22. Base git HEAD: 8a3281a6e2a49459f10de573dbe80811270bd649,
working tree с незакоммиченным SPSC implementation.
CPU: 13th Gen Intel Core i5-13600KF, 20 available processors.
OS: Windows11 10.0 / amd64. Oracle OpenJDK21+35-2513, Gradle9.6.0.
Worker JVM args пустые; affinity не устанавливалась, CPU/GC/JIT profiling не выполнялись.
Другие tests/benchmarks параллельно с измерением не запускались.

| Fork | Throughput пяти trials, млн сообщений/с | Producer/Consumer allocated bytes |
|---|---|---|
| 1 | 132.129, 87.016, 89.704, 73.124, 101.675 | 0 / 0 |
| 2 | 79.572, 79.826, 60.073, 82.386, 58.501 | 0 / 0 |
| 3 | 96.210, 80.370, 96.949, 82.872, 77.871 | 0 / 0 |

По 15 trial rates min/median/max = **58.501 / 82.386 / 132.129 млн сообщений/с**.
Во всех сериях Processed=10000000, Invalid=0. Median — медиана rates серий,
не p50 latency сообщений; samples одного fork не являются независимыми JVM forks.
Разброс существенный. Нет affinity, контроля фоновых процессов/частот CPU и длительного
прогрева; результаты — предварительный локальный baseline, не production target
и не доказательство превосходства над другими очередями. Это исходный baseline;
последующее [сравнение sequence caching](sequence-cache/README.md) сохранено отдельно.

Первичные источники:

- [Java21 VarHandle: acquire/release access modes](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
- [JLS21 §17.4.5: happens-before и start/join](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
- [Java21 ThreadMXBean: allocation counters](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html).
