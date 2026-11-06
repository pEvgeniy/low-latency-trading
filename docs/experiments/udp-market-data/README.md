# LLT-013.1 — UDP Market Data Receiver

Реализация, tests, Linux runner и измерения — Codex по прямому запросу пользователя.
Существующий schedulerLab, Java 21, без новых dependencies; domain-код не меняется.
Это отдельный учебный wire protocol, не exchange feed или BookEvent.

## Wire contract

В исходном задании отсутствовал упомянутый пример. Для лабораторной зафиксирован
следующий формат, ровно 24 bytes, BIG_ENDIAN, один message на UDP datagram:

| Offset | Type | Field | Contract |
|---|---|---|---|
| 0 | int64 | sequence | 1..configured count |
| 8 | int64 | sendNanoTime | System.nanoTime в этой же JVM; знак не ограничен |
| 16 | int32 | priceTicks | >0, генератор посылает 10000 |
| 20 | int32 | quantity | >0, генератор посылает 10 |

Timestamp записывается перед encode/send. Receiver берёт nanoTime сразу после
возврата receive, до decode/validation. Принимается неотрицательная разность
в пределах hard deadline прогона. Сравнивать nanoTime разных JVM этим способом нельзя.
Одна JVM, два platform threads FeedGenerator/FeedReceiver, UDP unicast 127.0.0.1.
Оба DatagramChannel connected: receiver допускает только адрес/порт sender.
Два заранее выделенных direct buffers: send24/receive25. Дополнительный byte
позволяет отвергать datagrams >24, включая усечённые при receive. Короткие и
пустые datagrams тоже invalid. Invalid не меняет sequence/latency statistics.
Новые ByteBuffer в message loop не создаются. Это не утверждение zero allocation:
DatagramChannel.receive возвращает SocketAddress, поведение NIO не профилировалось.

## Counters, lifecycle и measurements

- count: диапазон sequence 1..N; skipped sequence не вызывает send.
- attempted: число вызовов send; sent: send вернул24; zero_sends: вернул0,
  без retry. Успешный send не доказывает доставку UDP.
- received: все валидные datagrams, включая duplicates; unique: впервые увиденные IDs.
- gaps: сумма отсутствовавших номеров при продвижении high-water mark;
  gap_events: количество таких продвижений. Начальный ожидаемый номер1.
- out_of_order: впервые увиденный номер ниже high-water mark; duplicates:
  номер уже был получен. Поздний duplicate учитывается только как duplicate.
- missing: N−unique после drain. Включает generator skip, send0 и недоставленные
  к окончанию окна номера; gaps не уменьшаются при поздней доставке. Ни один из
  этих counters сам по себе не доказывает сетевую потерю. Trailing missing виден
  из известного N, без появления следующего номера gap не наблюдается.
- Latency только для уникальных валидных сообщений; exact nearest-rank p50/p90/
  p99/p99.9/max по заранее выделенному long[N], sort после join. Нет samples →−1.
  Потерянные сообщения не имеют samples, tail C следует читать вместе с missing.
- Send throughput = sent/(последний send-loop timestamp−start). Receive throughput
  = unique/(последний уникальный receive timestamp−тот же start). Drain в эти
  throughput windows не включён; если последний пакет потерян, окна различаются.
- CPU percent = process CPU delta / wall delta ×100; 100% означает один logical
  CPU. Окно включает worker startup/join и drain, исключает warmup и сортировку.
  Отдельно записаны CPU ns каждого worker; receiver spins также во время drain.

Buffers, counters и latency array принадлежат соответствующему worker; общий
mutable buffer отсутствует. Ready CountDownLatch запускает generator после
инициализации receiver. volatile done публикуется после doneAt; чтение done
обеспечивает видимость doneAt. Thread.join публикует worker results main thread.
Failure публикуется AtomicReference. Один main thread координирует два workers.
Thread-safe reusable service API не предоставляется.

Receiver nonblocking/spin. Завершение через300ms после sender done независимо
от получения последнего номера. Hard deadline 15s+ceil(N/rate), либо15s для C;
ошибка worker делает run failed. Есть bounded join, interrupt и закрытие channels.
Память O(N), sequence processing O(1), итоговая сортировка O(U log U).
Это correctness/object baseline; recovery и OrderBook integration отсутствуют.

## Linux запуск

```bash
./gradlew :trading-orderbook:testSchedulerLab --no-daemon --max-workers=1 --console=plain
# После завершения tests/build, новый directory:
python3 docs/experiments/udp-market-data/run.py docs/experiments/udp-market-data/run-001
```

Runner: 5 fresh JVM на A/B/C, rotating order; каждая measured JVM перед measurement
делает два отдельных warmup sessions: по20000 при целевой A/B rate, по100000 для C.
Warmup counters/sockets исключены. Это предварительный прогрев, не доказательство
JIT steady state. A:10000/s, B:100000/s, C:unpaced, N100000. После suite отдельные
gap/tail JVM: намеренно пропускается50000/100000, rate10000/s, также с warmup.
Pacing по independent deadlines от start; park с запасом50µs, затем spin.
При опоздании generator догоняет расписание; возможны bursts. Это не точный
аппаратный rate limiter. Socket buffers запрошены1MiB, фактические значения в CSV.

Affinity: taskset0,2 для всей JVM; per-thread pinning нет, возможны migrations.
Heap256MiB, JVM defaults. CPU usage снимается без tracing; detailed packet logging
отсутствует. Внешний timeout75s; stdout/stderr/exit/argv, metadata, исходные hashes,
JDK/kernel/CPU/process lists сохранены. На latency suite другие workloads не запускаются.
Сначала correctness, затем measurements; оптимизация по результатам не выполняется.

Гипотеза: повышение offered rate может увеличить queueing/tail latency и missing.
Подтверждение требует согласованности пяти независимых JVM; если ranges сильно
пересекаются или effect нестабилен, устойчивый эффект не заявляется. Loopback путь
содержит encoding, syscall/kernel queues, scheduling и receiver wake/poll delays;
это не чистая network latency. VM/host scheduling и физическое placement не контролируются.

Первоисточники: [Java21 DatagramChannel](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/DatagramChannel.html),
[System.nanoTime](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()).

Результаты и ограничения: [analysis.md](analysis.md).
