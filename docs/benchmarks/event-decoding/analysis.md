# LLT-015.1 — результаты 6 ноября 2026

Все три варианта корректно читают восемь полей согласованного 40-byte формата.
В локальном JMH C дал наибольший throughput; allocation на событие близка к нулю
во всех A/B/C. Это измерение reusable decoding, не сравнение allocating decoder с pooling.

| Вариант | Throughput, млн events/s | JMH error, ± млн events/s | gc.alloc.rate.norm, B/event | Measurement GC count |
|---|---:|---:|---:|---:|
| A — heap primitive fields | 139,084 | 3,760 | 0,00004954 | 0 |
| B — direct primitive fields | 154,178 | 3,300 | 0,00004464 | 0 |
| C — direct flyweight | 295,777 | 5,667 | 0,00002326 | 0 |

Error — 99,9% confidence interval half-width из JMH, 15 observations (3 forks × 5 iterations).
В этом прогоне интервалы throughput не пересекаются. B/A ≈ 1,109, C/B ≈ 1,918.
GC profiler показывает около 0,007 MB/s для каждого варианта: малый остаточный фон
не означает выделение отдельного объекта на событие. Более высокая скорость C
также уменьшает нормализованный B/event при сходном allocation rate всей JVM.
Точное zero allocation всей JVM из этих результатов не следует.

## Что именно сравнивалось

Данные heap/direct побайтно соответствуют одним ожидаемым значениям. A/B используют
один PrimitiveEventDecoder; C использует один FlyweightEventDecoder на worker.
Общие framing checks, чтение каждого поля один раз и одинаковый Blackhole consumption.
В timed loop отсутствуют domain validation, генерация сообщений, sockets и BookEvent.
Одно JMH invocation проходит 1024 сообщения; нормализация выполнена на одно событие.
Данные подготовлены и проверены вне measurement. Полный контракт и команды —
[README](README.md); [raw log](run-001/jmh.txt), [JSON](run-001/results.json).

A/B материализуют primitive fields в mutable decoder, C сохраняет buffer/offset
и читает bytes через getters. Для этого workload все восемь значений потребляются
до переиспользования buffer, поэтому наблюдаемая семантика совпадает. В общем API
primitive decoder хранит копию, а flyweight зависит от lifetime buffer; эти контракты
нельзя считать взаимозаменяемыми при асинхронной передаче или повторном чтении полей.

Возможные причины разницы: inlining, устранение/сохранение field stores, bounds checks,
специализация heap/direct access. Это гипотезы; assembly и compiler logs не собирались,
конкретная CPU/JIT-причина не доказана. C/B — сравнение представления decoder на одном
типе buffer; из него нельзя вывести преимущество direct над heap. B/A сравнивает
buffer при одном decoder, но локальный результат не гарантирует того же эффекта
при другом working set/JDK/CPU. Production decoder по одному прогону не заменяем.

## Проверки и окружение

`clean build :trading-orderbook:jmhClasses` — PASS, 326 tests, failures/errors/skips: 0.
Новые tests: 3 decoder и 2 UDP adapter/integration. Setup дополнительно сверяет
каждое поле A/B/C со значениями fixture во всех measured JVM до warmup.
UDP smoke: два события дошли до Consumer<BookEvent> как точные detached Add обеих
сторон; книга не изменяется. Invalid datagrams отклоняются до callback.

CPU: Intel Core i5-13600KF, 20 logical processors доступны process. Windows
10.0.26200 (Java os.name: Windows 11), amd64. Physical RAM не фиксировалась.
JDK: Amazon Corretto 21.0.4.7.1, HotSpot 21.0.4+7-LTS; default G1.
Gradle Wrapper 9.6.0, JMH 1.37. Один thread, 3 sequential fresh forks,
warmup 5×1 s, measurement 5×1 s, GC profiler; Blackhole mode: compiler.
JVM args: только Gradle-inherited encoding/locale properties, полный список в JSON.
Специальные tuning flags не добавлялись. Tests завершены до запуска JMH.

Parent commit: `4f294b90d6e26219b49c8a5942184cc20419807b` + рабочие изменения LLT-015.1;
точные SHA-256 измеренных исходников — [source manifest](run-001/source-manifest.json).
JUnit свидетельства и сводка — [validation](validation/summary.json).

Ограничения: один desktop session, порядок A→B→C, без CPU affinity и isolation,
без температурных/frequency counters. Рабочий набор 40 KiB на buffer, многократно
переиспользуется; cache/TLB поведение большого feed не исследовалось. В timing входит
loop/Blackhole и общие framing checks. Стоимость создания direct memory/cleaner
и domain events исключена. Это throughput, не network latency или E2E p99.
Следующий этап не начат; полная L3-интеграция остаётся на конец Stage 5.
