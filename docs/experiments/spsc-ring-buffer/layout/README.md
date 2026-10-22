# JOL: SpscRingBuffer с cached sequences

22 октября 2026. По запросу пользователя сначала измерен layout текущей реализации,
padding и разнесение счётчиков не добавлены. Throughput с padded-вариантом не сравнивался.
Это исторический первый замер. Последующий эксперимент с явным разрешением пользователя:
[@Contended groups, JOL и throughput](../contended/README.md).

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :memory-layout-lab:spscLayout --console=plain
```

Изолированный source set `spscLayout` существующего memory-layout-lab зависит от
trading-orderbook и jol-core0.17. SpscLayoutDemo вызывает
ClassLayout.parseClass(SpscRingBuffer.class).toPrintable() на настоящем классе,
без копии полей или specimen. Production dependencies и класс очереди не изменены.
Default build не запускает JOL; task запускается отдельно.

Результат записывается в memory-layout-lab/build/reports/spsc-layout/layout.txt,
копия полного layout/env — [jol-java21.txt](jol-java21.txt).
Java21+35-2513, Oracle OpenJDK64-Bit Server VM, Windows11/amd64,
object alignment8B, compressed references4B, compressed class pointer4B.

| Offset, bytes | Size, bytes | Поле / часть объекта |
|---:|---:|---|
| 0 | 8 | mark header |
| 8 | 4 | class header |
| 12 | 4 | capacity |
| 16 | 8 | producerSequence |
| 24 | 8 | consumerSequence |
| 32 | 8 | cachedConsumerSequence — Producer-owned |
| 40 | 8 | cachedProducerSequence — Consumer-owned |
| 48 | 4 | mask |
| 52 | 4 | entries reference |

Shallow instance size **56 bytes**, internal/external losses **0/0**.
Размер объекта не включает отдельный payload long[] и consumer-owned Message.
Offsets получены для указанной JVM; порядок полей отличается от порядка объявления.

## Что установлено и что остаётся гипотезой

Основные cursors соседние, distance8B. Все четыре mutable long занимают диапазон
offset16..47, то есть32B. Их близость согласуется с гипотезой false sharing, но layout
не измеряет coherence traffic, cache-line invalidations или влияние на throughput.

При cache line64B номер линии поля зависит от адреса начала объекта:
floor((objectAddress + fieldOffset)/64). Object alignment8B не означает alignment64B.
Если objectAddress mod64=0, основные cursors находятся в одной линии (16..23 и24..31).
Если objectAddress mod64=40, они находятся в разных линиях (56..63 и64..71).
parseClass не привязан к адресу экземпляра, поэтому утверждать «точно одна линия» нельзя.
64B здесь — явно выбранный пример для интерпретации, не значение, измеренное JOL.

При последующем сравнении размещения нужно учитывать оба cached поля: их тоже пишут
разные потоки. Разнести только два published cursors недостаточно, чтобы автоматически
исключить все взаимодействия через общие линии. True sharing при чтении чужой
публикации также останется: оно является частью протокола SPSC.

JOL при запуске сообщил:
`Unable to get Instrumentation. Dynamic Attach failed.`
Agent и дополнительные JVM flags не добавлены; offsets получены доступным JOL механизмом
introspection, отдельного подтверждения размера через Instrumentation.getObjectSize нет.
Содержимое parseClass=N/A ожидаемо, поскольку экземпляр для печати не передан.

Сборка и task завершились успешно. Unit tests очереди не расширялись: её алгоритм
и layout не менялись. Исследование текущего layout завершено; сравнение throughput
после разнесения требует отдельного варианта и не выполнено на этом шаге.

Первоисточники: [OpenJDK JOL](https://github.com/openjdk/jol),
[ClassLayout.parseClass](https://github.com/openjdk/jol/blob/master/jol-core/src/main/java/org/openjdk/jol/info/ClassLayout.java).
