# LLT-004.4 — Zero-Allocation Message Passing

22 октября 2026. Реализация Codex по прямому запросу пользователя;
это не самостоятельная работа учащегося.

## Запуск и контракт

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :trading-orderbook:messageSlot --console=plain
```

Source set `experiments`, package `org.hft.experiments.messageslot`.
Новых dependencies нет. Build/test не запускают упражнение.
Параметры: `-PmessageSlotIterations=1000000`, `-PmessageSlotTimeoutMillis=30000`;
оба — положительные int. Sequence — long, поэтому умножение на 10 не переполняется
даже при максимальном разрешённом iterations.
Результаты перезаписываются в `trading-orderbook/build/reports/message-slot/`:
`correctness.txt`, `results.txt`, `environment.txt`, файлы и logs отдельных workers.
Сохранённый полный прогон находится рядом с этим README.

Один MessageSlot с четырьмя обычными long, исходно равными нулю, на worker.
Producer для sequence=1..iterations ждёт consumed==sequence-1, пишет bid=sequence*10,
ask=bid+1 и публикует published=sequence. Consumer ждёт published==sequence,
читает оба поля ровно по разу, проверяет пару и ожидаемый sequence, затем пишет consumed.
Счётчик Invalid увеличивается один раз на невалидное сообщение; даже при ошибке
Consumer возвращает подтверждение и продолжает наблюдение. Processed включает Invalid.
Все accesses к published/consumed во время передачи выполняются через VarHandle:

| Режим | Чтение | Запись |
|---|---|---|
| Plain | get | set |
| Opaque | getOpaque | setOpaque |
| Release/Acquire | getAcquire | setRelease |
| Volatile | getVolatile | setVolatile |

Два platform threads создаются один раз на всю серию сообщений. Startup latches
объединяют начало серии; внутри передачи только выбранный протокол, primitive locals
и Thread.onSpinWait(). Нет volatile stop/progress, barriers, clocks, logging,
boxing или создания message/result объектов на каждом сообщении. Access paths
инициализируются до запуска actors. Counters локальны Consumer и публикуются после join.
Это отсутствие создания объектов в transfer loop на уровне исходного кода;
allocations/GC всей JVM не измерялись, утверждения zero-GC нет.

## Ограничение времени и две фазы

Каждая пара actors работает в отдельной JVM. Supervisor ограничивает waitFor,
затем при необходимости вызывает destroyForcibly и ждёт завершения до 5 секунд.
Таким образом, зависший Plain не оставляет spin threads для следующих режимов.
Interrupt supervisor тоже вызывает cleanup. Timeout включает JVM startup и всю
серию, это предел времени worker, а не доказательство нарушения JMM или deadlock.
При отказе OS завершить процесс harness сообщает ошибку.

Сначала четыре correctness workers без замера времени, затем четыре новых timed
workers. Если Release/Acquire или Volatile получили Invalid либо timeout в correctness,
timing не запускается и команда завершается с ошибкой. Ошибки гарантированных режимов
в timed phase тоже завершают команду с ошибкой. Ошибки/timeout Plain и Opaque — исходы
эксперимента и не запрещают последующие режимы.

При timeout частичные counters недоступны: Processed/Invalid=unknown,
Duration=unavailable, Status=TIMEOUT. Чтение racy progress ради отчёта не используется.
При успешном завершении проверены число сообщений, границы Invalid и конечные sequence.

Duration: от открытия общего start latch до успешного join обоих actors.
Создание JVM/threads/slot и запись файлов исключены; пробуждение workers, передача,
проверки каждого payload и завершение/join включены. Обе фазы проверяют payload.
Отдельная correctness phase не прогревает JIT новой timed JVM. Это один cold-process
timing на режим, без warmup, повторений и анализа распределений, не latency benchmark.
Сравнивать эти значения как доказательство превосходства режима нельзя.

## Почему нужны оба направления

Для Release/Acquire запись payload предшествует release published. Acquire Consumer,
наблюдающий соответствующий sequence, упорядочивает последующие чтения payload после
этих записей. После чтений Consumer делает release consumed. Acquire Producer,
получивший это подтверждение, упорядочивает следующую перезапись после чтений Consumer.
Эти две цепочки обеспечивают публикацию данных и безопасное повторное использование.
Volatile даёт необходимые ordering guarantees и дополнительно общий порядок volatile accesses.

Opaque обеспечивает atomic/coherent accesses одного флага, но не публикацию двух
других полей. Plain также не обеспечивает нужный порядок; plain long, в отличие от
opaque long, не имеет общей гарантии атомарности на всех платформах. Успех одного
запуска не доказывает корректность этих вариантов. Thread.onSpinWait() не добавляет
memory-ordering guarantees. Thread.start/join публикуют начальное/конечное состояние
для harness, но не заменяют синхронизацию сообщений в процессе передачи.

Контракт — ровно один Producer и один Consumer, без внешних обращений к слоту.
Shared state O(1), payload work O(N); число spin iterations и время ожидания не ограничены
самим протоколом. Ни release/acquire, ни volatile не дают deadline или scheduler fairness.

## Локальные результаты и проверки

OpenJDK 21+35-2513 / Oracle, Windows 11 / amd64, 20 available processors.

| Режим | Correctness Processed | Correctness Invalid | Timed Invalid | Duration, ms |
|---|---:|---:|---:|---:|
| Plain | 1000000 | 859941 | 74394 | 141.995 |
| Opaque | 1000000 | 0 | 0 | 73.810 |
| Release/Acquire | 1000000 | 0 | 0 | 132.225 |
| Volatile | 1000000 | 0 | 0 | 77.098 |

Timed Processed=1000000 и Status=COMPLETED во всех режимах.
Plain ошибки наблюдались; конкретная JIT/CPU причина не исследовалась.
Ноль ошибок Opaque не меняет его гарантий. Результат не доказывает JMM сам по себе.

`clean build :trading-orderbook:experimentsClasses` прошёл, затем эксперимент запускался отдельно.
Дополнительно: iterations=1 прошёл в обеих фазах всех режимов, iterations=0 отклонён.
iterations=2147483647 с timeout=500 ms дал четыре bounded timeouts;
гарантированные режимы перевели команду в ошибку, results.txt не создан (timing пропущен).
Проверка выполнялась прямым запуском main с classpath build/classes/java/experiments,
с отдельными output dirs, поэтому полный результат сохранён.

Первичные источники:

- [Java 21 VarHandle: access modes и ordering](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
- [JLS 21 §17.4.5: happens-before, Thread.start/join](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
