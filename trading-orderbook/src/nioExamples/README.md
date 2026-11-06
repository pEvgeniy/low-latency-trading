# Читаемый приём market data через Java NIO

Этот пример показывает путь bytes → frame → event → handler. Он отделён от
`experiments` и не зависит от benchmark decoders, метрик и harness. Единственная
связь с основным кодом — `BookEvent.Add` и `Side`. Новых библиотек нет.

Начни с [UdpReceiver.java](java/org/hft/examples/nio/UdpReceiver.java): весь UDP-путь
виден в одном файле. Затем прочитай
[MarketDataCodec.java](java/org/hft/examples/nio/MarketDataCodec.java),
[TcpReceiver.java](java/org/hft/examples/nio/TcpReceiver.java) и
[TcpFrames.java](java/org/hft/examples/nio/TcpFrames.java).
[ExampleSender.java](java/org/hft/examples/nio/ExampleSender.java) позволяет увидеть
оба пути в действии. Это реализация Codex по прямому запросу, для чтения и разбора.

## Что происходит

UDP: `select()` будит event loop → `receive()` забирает datagram → `flip()` открывает
полученные bytes для чтения → decoder создаёт событие → handler печатает результат.
За одну readiness обрабатываем всё доступное до `receive() == null`.
Один datagram содержит ровно 40 bytes. Buffer имеет размер 41: если пришло больше
40 bytes, в том числе с truncation, ошибка размера обнаруживается.

TCP: сначала `accept()` ожидает одного клиента в blocking mode. После подключения
channel переводится в nonblocking mode и регистрируется на `OP_READ`. Затем
`select()` → `read()` → `flip()` → разбор всех полных frames → `compact()`.
`read() == 0` означает ожидание следующей readiness; `read() == -1` означает EOF.
При EOF посередине frame выбрасывается `EOFException`.

TCP — поток bytes. Заголовок frame: `bodyLength:int=40`, за ним 40-byte body.
Один read может принести половину заголовка, часть body или несколько frames.
`mark()` запоминает начало frame, `reset()` возвращает к нему, если body ещё неполное.
`compact()` переносит неполный хвост в начало buffer и оставляет место для нового read.
Полный frame здесь 44 bytes; accumulation buffer — 4096 bytes.

После обработки selected key удаляем из `selectedKeys()`. Регистрация channel
в selector остаётся. Readiness означает возможность попытаться выполнить I/O,
но сама по себе не означает, что полное сообщение уже доступно.

## Формат body

Тот же согласованный учебный формат LLT-015.1, BIG_ENDIAN, только ADD:

| Offset | Поле | Тип |
|---|---|---|
| 0 | sequence | long > 0 |
| 8 | timestamp | long, sender System.nanoTime |
| 16 | orderId | long > 0 |
| 24 | priceTicks | long > 0 |
| 32 | quantity | int > 0 |
| 36 | eventType | byte, ADD=1 |
| 37 | side | byte, BUY=1 / SELL=2 |
| 38 | reserved | short=0 |

Decoder читает relative getters, проверяет значения и возвращает immutable
`ReceivedAdd(sequence, timestamp, BookEvent.Add)`. Объекты намеренно создаются:
их удобно читать, печатать и сохранять после переиспользования buffer.
Handler вызывается синхронно на том же потоке. Книга в примере не создаётся.

## Запуск

Открой корень репозитория. Сначала собери пример:

```powershell
$env:JAVA_HOME="$env:USERPROFILE/.jdks/corretto-21.0.4"
.\gradlew.bat :trading-orderbook:nioExamplesClasses
```

Затем в **каждом из двух терминалов**, открытых в корне репозитория, задай:

```powershell
$java="$env:USERPROFILE/.jdks/corretto-21.0.4/bin/java.exe"
$cp='trading-orderbook/build/classes/java/nioExamples;trading-orderbook/build/classes/java/main'
```

UDP, терминал 1:

```powershell
& $java -cp $cp org.hft.examples.nio.UdpReceiver
```

Дождись `UDP listening`, затем в терминале 2:

```powershell
& $java -cp $cp org.hft.examples.nio.ExampleSender udp
```

Receiver выведет три `ReceivedAdd`. Остановка UDP receiver — Ctrl+C.

TCP, терминал 1:

```powershell
& $java -cp $cp org.hft.examples.nio.TcpReceiver
```

Дождись `TCP waiting`, затем в терминале 2:

```powershell
& $java -cp $cp org.hft.examples.nio.ExampleSender tcp
```

TCP receiver выведет три события и завершится, когда sender закроет соединение.
Для следующего TCP sender сначала запусти receiver заново. Все sockets привязаны
к loopback: UDP9001 / TCP9002. Номера портов видны прямо в main.

В IntelliJ можно запускать те же три `main`: сначала receiver, затем ExampleSender
с program argument `udp` либо `tcp`. Также доступны Gradle tasks `nioUdpReceiver`,
`nioTcpReceiver`, `nioSender -PnioTransport=udp|tcp`; для двух одновременно работающих
программ выше показан прямой запуск Java после сборки.

## Границы примера и проверка

Один поток владеет receive buffer, decoder и callback: синхронизация не нужна.
Медленный handler задерживает чтение sockets. Ошибка протокола или handler завершает
пример; ресурсы закрываются через try-with-resources. TCP обслуживает одно соединение.
Sequence сохраняется, но gap detection, deduplication, recovery и изменение книги
не реализованы. Timestamp передаётся как поле: latency здесь не измеряется.

Разбор события — O(1), обработка batch — O(n). TCP compact копирует оставшийся
неполный хвост, меньше 44 bytes при валидном протоколе. Buffers переиспользуются;
на событие создаются ReceivedAdd и BookEvent.Add. Это осознанный вариант для чтения.

```powershell
.\gradlew.bat :trading-orderbook:testNioExamples
```

Семь tests проверяют поля, validation, все варианты разрезания двух TCP frames,
побайтовый ввод, coalescing, invalid length, clean/truncated EOF и UDP loopback,
включая oversized datagram. Они входят в `clean build`.

Первоисточники: [Selector и selected keys](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/Selector.html),
[ByteBuffer и compact](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/ByteBuffer.html#compact()),
[DatagramChannel.receive и truncation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/DatagramChannel.html#receive(java.nio.ByteBuffer)).
