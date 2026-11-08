# LLT-016.1 — Aeron IPC Market Data Transport

Код написан Codex по прямому запросу пользователя. Отдельный `aeronExamples`
показывает API без метрик; `aeronLab` содержит E2E harness; `aeronTest` — correctness.
Domain и остальные transports не меняются. Зависимости изолированы: Aeron client и
driver **1.50.4**, JNA **5.17.0** только для lab affinity. Версия transitive Agrona
записывается в runtime classpath, production Agrona не переключается.

## Контракт

Сохранён 40-byte BIG_ENDIAN format: sequence long@0, timestamp long@8,
orderId long@16, priceTicks long@24, quantity int@32, eventType byte@36,
side byte@37, reserved short@38. Генератор: seq=1..count, id=seq+1000,
price=10000+seq%100, quantity=seq%1000+1, ADD=1, side=seq%2+1, reserved=0.
Handler проверяет **все** значения, точную последовательность и неотрицательный
возраст timestamp того же JVM clock. Ошибка терминальна, silent skip отсутствует.

Два platform workers, один embedded MediaDriver в SHARED threading mode,
один Aeron client, Publication (не ExclusivePublication) и Subscription.
Переиспользуются direct40 и BufferClaim, per-message DTO нет. Claim завершается
commit либо abort при исключении encode. Callback не удерживает borrowed buffer.
Каждый worker владеет своими mutable counters. Main читает их только после join;
startup gate CountDownLatch и AtomicReference failure обеспечивают публикацию
состояния и остановку peer. Метрики hot path O(1), latency array O(count), сортировка
после measurement O(count log count). Это single-publisher/single-subscriber lab.

Driver использует IPC term length **64 KiB**, остальные flow-control/MTU settings
стандартные. Это ограничивает окно и делает backpressure воспроизводимым; параметры
не являются tuning-рекомендацией. Перед передачей проверяется SIZE<=maxPayloadLength.
Handler требует UNFRAGMENTED flags и length=40, в конце fragments==received==sent.
`poll(handler,32)` считает fragments; отдельного assembler здесь не требуется.

Все пять отрицательных результатов учитываются отдельно: NOT_CONNECTED,
BACK_PRESSURED, ADMIN_ACTION, CLOSED, MAX_POSITION_EXCEEDED. Первые три повторяются,
последние два терминальны. Sequence продвигается только после success/commit.
Timestamp и payload неизменны при retry. Claim создаётся один раз на publisher.
Startup/traffic/drain ограничены общим deadline; workers проверяют failure,
interruption и deadline в idle/pacing/retry/poll loops. Finally прерывает и join-ит
обоих. Aeron synchronous registration также ограничена собственным client/driver
timeout (default); deadline worker не заменяет эти внутренние timeouts.

## Управляемое заполнение окна

Для обоих API subscriber сначала получает >=64 сообщений, затем прекращает
polling. Publisher продолжает публикацию. Subscriber разрешено продолжить **только**
после реального BACK_PRESSURED, обнаруженного publisher после подтверждения pause.
Сохраняются publication position и positionLimit: остаток окна должен быть <96 байт
(32-byte data header +40 payload с frame alignment32). Это проверка исчерпания
flow-control window, а не утверждение о заполнении каждого байта трёх term buffers.
В итоге все100000 сообщений должны пройти full-field/strict sequence validation.

Тесты также проверяют оба нормальных режима/drain, обе стороны, wire offsets и
BIG_ENDIAN, corruption каждого поля, short/oversized input, wrong sequence,
startup failure propagation и deadline при невозможном темпе завершения.

## Измерения

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4'
.\gradlew.bat clean build :trading-orderbook:prepareAeronLab
powershell -NoProfile -ExecutionPolicy Bypass -File docs/experiments/aeron-ipc/run.ps1 -OutputDir docs/experiments/aeron-ipc/run-local-new
python docs/experiments/aeron-ipc/summarize.py docs/experiments/aeron-ipc/run-local-new
```

Runner требует новую output directory. Всего 20 последовательно запущенных JVM:
OFFER/CLAIM × 100000/unpaced × 5. Порядок API чередуется между forks. В каждой JVM
два warmup по 200000 unpaced messages, затем отдельные driver/workers измеряемого
прохода. Warmup прогревает код, но не сохраняет per-thread caches и не доказывает
достижения steady state. 100K:500000 messages (около5s), unpaced:5000000 messages
(фиксированный объём, длительность сообщается). Process не содержит Gradle/JMH.

Windows x64: каждый worker вызывает SetThreadAffinityMask для своего текущего OS
thread. Повторный вызов проверяет установленную mask, GetCurrentProcessorNumber
проверяет текущий CPU. По умолчанию publisher logical CPU0, subscriber logical CPU2.
Это разные logical CPUs; физическая топология/P-E/SMT принадлежность не измеряется.
Driver и client conductor не закрепляются; их scheduling/CPU влияют на E2E.
Ошибку affinity нельзя заменить незаметным unpinned run. JNA load/native calls
выполняются до measurement. Single CPU group, IDs0..63, Windows x64 only;
correctness tests portable, используют cpu=-1.

Latency starts at nanoTime перед первой encode/offer либо первой tryClaim;
заканчивается первой инструкцией handler для полного сообщения, до validation.
При OFFER входит encode+copy, при CLAIM reservation+encode+commit. Retry и ожидание
backpressure входят в обе latency; scheduled waiting до timestamp не входит.
Одинаковы workload, timestamp policy, decoder, result array и endpoints. Это latency
публикации, не response time относительно scheduled arrival: catch-up bursts
возможны, coordinated-omission correction не применяется. Handler sample сохраняется
только после полной проверки сообщения. Quantiles nearest rank по всем сообщениям.
Throughput=count/(lastReceive-firstPublishTimestamp). Единицы latency в raw — ns.

ThreadMXBean даёт CPU ns и heap allocation deltas каждого worker между началом
traffic и завершением своей роли; CPU%=CPU/worker wall time. Allocation B/s делится
на общий E2E interval. Не включает direct/mapped memory, driver/client conductor,
создание buffers/arrays и sort; это **worker heap allocation rate**, не whole-process
allocation и не утверждение zero-allocation всей системы. Counter resolution и
measurement overhead ограничивают точность коротких runs. Timing/counters, validation,
deadline/failure checks и histogram array writes входят в измеряемый path.

Raw включает per-fork CSV, stderr, command, JDK/OS/CPU environment, git state и SHA256
исходников. См. [analysis.md](analysis.md) для фактически выполненных результатов.

## Первоисточники

- [Publications & Subscriptions](https://aeron.io/docs/aeron/publications-subscriptions/)
- [BufferClaim lifecycle](https://aeron.io/docs/cookbook-content/aeron-try-claim/)
- [Aeron flow control](https://github.com/aeron-io/aeron/wiki/Flow-and-Congestion-Control)
