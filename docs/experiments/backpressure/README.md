# LLT-009.1 — Backpressure Policies

Реализация и исследование Codex по прямому запросу пользователя, 25 октября 2026.
Production `MpscRingBuffer` не меняется и не подменяется generated variant.
Все policy и runner classes находятся в existing `experiments` source set.
Correctness tests — отдельный `backpressureTest`, входит в check/build.

## Гипотезы и критерии

- SPIN может сократить successful-send latency за счёт CPU. Проверяем latency и CPU
  отдельно; не подтверждаем гипотезу при обратном результате либо большом разбросе.
- PARK может экономить producer CPU, увеличивая latency. Если разницы нет или latency
  меньше, соответствующая часть гипотезы не подтверждена этим workload.
- YIELD может зависеть от scheduling. Смотрим разброс trials; без повторных forks и
  контроля cores нельзя приписывать весь разброс только yield.
- REJECT прекращает отправку на первом FULL. Проверяем короткий путь отказа отдельно
  от successful sends и учитываем rejected IDs, не объявляя их потерянными accepted.

## Политики и остановка

Каждый producer имеет свой `BackpressureSender`, вызывающий исходный `queue.offer`.
На false он увеличивает локальный FULL counter и делает onSpinWait, yield, parkNanos(10000)
либо возвращает false для REJECT. После park/yield условие проверяется заново;
park может вернуться досрочно и не является точным таймером.
Каждая попытка проверяет interrupt и общий failure; coordinator отменяет workers
при ошибке consumer, deadline30s или внешнем прерывании. Все threads daemon;
ошибка/timeout не превращается в успешный результат с нулевыми потерями.
Это cancellation между вызовами offer; остановить поток посреди внутреннего CAS loop
неизменённой очереди оболочка принудительно не может.

## Workload

Capacity1024,1/4producers +1consumer;65 536 уникальных сообщений суммарно за trial.
На каждого producer равное число IDs; payload (id,id+1), отправки одного producer
последовательны. Consumer для каждого сообщения выполняет2048 итераций зависимой
цепочки xor/shift/multiply, сохраняя результат в volatile sink один раз после trial.
В основном run consumer не использует park или per-message clocks в throughput pass.
Число итераций не считается действительным service time. Скорость — реально
consumed / wall time, включая тестовую работу и проверку payload; для REJECT также виден недогруз
consumer после завершения короткого burst. Это effective trial throughput, не выделенный
предел service rate consumer. Во всех trials считаются только успешно доставленные сообщения.

Пилот `run-2026-10-25` с parkNanos(100000) раз в64 сообщений остановлен: elapsed около15.8s
на65 536 сообщений, что согласуется примерно с15ms на пробуждение. Поэтому основной
run использует CPU work. Пилот помечен ABORTED, его partial CSV не входит в результаты.
Задержка PARK producer по-прежнему10µs requested; реальная длительность не предполагается
равной10µs. Пилот не используется для сравнения политик.

- CLOSED: producers вызывают wrapper максимально быстро; retry удерживает то же сообщение.
- SCHEDULED: aggregate target1 000 000 arrivals/s, общий epoch и фиксированные абсолютные
  deadlines. Ordinal=sequence*P+producerId; deadline=epoch+ordinal*1e9/rate.
  Расписание не сдвигается после FULL: генератор догоняет пропущенные сроки.
  Следующее сообщение создаётся только после завершения отправки предыдущего.
  Следовательно, retry создаёт обратную связь: это scheduled generator с измеренным lag,
  а не безусловно чистый open-loop. REJECT также не считается чистым open-loop, если
  реальные delays и lag показывают неспособность поддерживать target.

Один JVM fork на (load,P,policy,pass):32 JVM последовательно, фиксированная shuffle
seed20261025. Каждый fork выполняет ровно5 full-size warmup и10 measurement trials.
Threads/queue создаются заново на trial, JVM и JIT прогреваются между trials.
Никаких одновременных benchmarks/tests, affinity или новых JVM flags.
Порядок отдельных trials не является независимыми fork repetitions.

## Границы метрик

THROUGHPUT и LATENCY — отдельные JVM/pass с одинаковыми workload parameters.
Закрытый throughput не делает per-message nanoTime или occupancy sampling.
В scheduled throughput часы нужны для pacing и измерения lag; устранить их без
изменения load model невозможно. CPU измеряется дважды на worker через ThreadMXBean.

- Throughput: consumed / elapsed. CLOSED elapsed=последний finish−первый worker begin;
  SCHEDULED elapsed=последний finish−общий epoch. Создание queue/shared arrays, запуск
  потоков, join и post-validation не включены. Per-worker создание sender/last array,
  consumer checks, CPU counter boundary, cancellation, completion checks и counters включены.
- Producer CPU: сумма CPU deltas всех producers; consumer CPU отдельно. Это CPU time,
  не wall wait. Granularity counters допускает нулевой delta для коротких REJECT trials.
- FULL: число false возвратов offer, не CAS failures. Rejected: уникальные IDs с false
  от wrapper; у REJECT FULL=rejected, у retry одно сообщение может дать много FULL.
- LATENCY timestamp создания ставится перед первым wrapper offer. Successful send
  wait=возврат успешного wrapper−creation; включает retries и policy delays.
  Rejection latency аналогично, но отдельная популяция. E2E=завершение consumer checks−creation;
  включает producer backpressure и время в очереди, исключает отставание генерации.
  E2E может быть меньше send wait: consumer способен обработать сообщение до возврата offer.
- Заранее выделенный created[id] пишется до offer и читается только после SUCCESS:
  queue publication release/acquire публикует и эту предшествующую запись.
  Нет перезаписи timestamps одного ID. Target и seen[] принадлежат consumer.
- Lag=actual generation−scheduled deadline для всех attempted IDs, включая rejected.
  Это отдельная метрика coordinated omission. Сохраняются p50/p99/p99.9/max и число
  событий позже собственного producer period (1µs для1P,4µs для4P).
  Actual generation rate=attempted/(последняя generation−epoch). Для CLOSED соответствующая
  CSV rate использует producer finish и не интерпретируется как scheduled generation rate.
- Occupancy: диагностический consumer между polls читает существующие cursors через
  read-only VarHandles. Собственный c стабилен; sample=p−c включает reservations.
  Sampling раз в256 poll iterations, не раз в256 successes. Обновление queue отсутствует.
  Max observed≤истинный maximum≤1024. Если1024 наблюдалось, maximum установлен точно;
  меньшие наблюдения остаются нижней границей. THROUGHPUT CSV использует sentinel−1.
- Percentiles: nearest rank по всем соответствующим сообщениям LATENCY trial, без sampling
  latency; empty population обозначена−1/n/a. Отчёт даёт медианы10 per-trial percentiles,
  а не pooled p99.9. Число samples явно сохранено; хвосты коротких trials нестабильны.
  Сортировка sample copies и запись CSV выполняются после timing; allocations setup
  и обработки результатов могут влиять на GC последующих trials. Zero-allocation
  всей оболочки не заявляется.

## Correctness и тесты

Decision[] пишет только producer своего ID; seen[] — только consumer. После join
каждый accepted обязан быть seen, каждый rejected обязан отсутствовать; accepted=consumed,
final EMPTY, payload invariant и отсутствие duplicates. Sequence каждого producer строго
возрастает: gaps у REJECT разрешены, но каждый accepted ID проверен отдельно.
Глобальный FIFO по claim уже задан очередью; публичный wrapper не наблюдает tickets и
не выдаёт per-producer check за доказательство глобального ticket order.

Deterministic REJECT: consumer не запущен,2048 attempts дают1024accepted/1024rejected;
после этого отдельный consumer извлекает только первые1024 в порядке.
Для SPIN/YIELD/PARK producer заполняет кольцо до первого FULL; latch разрешает тесту
запустить отдельный consumer, затем доставляются все2048.
Есть interrupt/consumer-failure cancellation tests для каждой retry policy,
worker failure injection, весь небольшой config matrix, CSV и percentile checks.

## Запуск и артефакты

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-orderbook:backpressure `
  '-PbackpressureOutputDir=docs/experiments/backpressure/NEW-run' --console=plain
python docs/experiments/backpressure/analyze.py docs/experiments/backpressure/NEW-run
```

Parent output directory должен существовать, сам output directory должен быть новым.
Успешная серия создаёт SUCCESS.txt только после всех32forks. Partial CSV не считается
завершённым исследованием. analyze.py проверяет480 строк trials и обновляет results.md,
summary.csv рядом с run. Raw CSV сохраняет warmup/measurement отдельно и все метрики;
environment files сохраняют JDK/OS/JVM args/GC/workload. Sources и hashes сохраняются
после запуска для конкретного run. [Таблицы](results.md), [анализ и ограничения](analysis.md).

## Первоисточники

- [LockSupport Java21: возвраты park и таймер](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/LockSupport.html).
- [ThreadMXBean Java21: CPU time и его точность](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadMXBean.html).
- [VarHandle Java21: memory ordering](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
