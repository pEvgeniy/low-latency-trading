# Читаемый UDP receiver на Netty

Самостоятельный пример для чтения: Java 21, Netty 4.2.20.Final, без domain-классов,
метрик, benchmark harness и связи с `schedulerLab`. Реализован Codex по запросу.

Порядок чтения:

1. [UdpReceiver.java](java/org/hft/examples/netty/UdpReceiver.java) — Bootstrap,
   EventLoop, channel options и inbound handler в одном файле.
2. [MarketDataCodec.java](java/org/hft/examples/netty/MarketDataCodec.java) —
   последовательное чтение полей из ByteBuf и validation.
3. [AddConsumer.java](java/org/hft/examples/netty/AddConsumer.java) — синхронный
   callback с primitive fields.
4. [ExampleSender.java](java/org/hft/examples/netty/ExampleSender.java) — отправка
   трёх synthetic ADD через Netty.

## Путь сообщения

`Bootstrap` создаёт IPv4 `NioDatagramChannel` и связывает его с
`NioEventLoopGroup(1)`. Main ожидает `closeFuture`; EventLoop самостоятельно
обслуживает Selector, принимает datagrams и вызывает `AddHandler.channelRead0`.
Внутри handler decoder читает поля и синхронно вызывает consumer. В примере
consumer печатает ADD. Blocking `sync()` вызывается только на main/shutdown thread.

Один datagram содержит ровно 40 bytes в BIG_ENDIAN:

| Offset | Поле | Тип |
|---|---|---|
| 0 | sequence | long > 0 |
| 8 | timestamp | long, sender nanoTime |
| 16 | orderId | long > 0 |
| 24 | priceTicks | long > 0 |
| 32 | quantity | int > 0 |
| 36 | eventType | byte, ADD=1 |
| 37 | side | byte, BUY=1 / SELL=2 |
| 38 | reserved | short=0 |

Это тот же учебный body, что в `nioExamples`; TCP framing здесь не используется.
Timestamp сохраняется как значение, latency не измеряется. Sequence проверяется
на положительность; gap detection/deduplication/recovery в этом примере нет.

## ByteBuf ownership

Receiver использует `PooledByteBufAllocator.DEFAULT`. Receive capacity — 41 byte:
oversized datagram даже после truncation не станет валидным 40-byte body.
`SimpleChannelInboundHandler<DatagramPacket>` автоматически освобождает packet
и его content после `channelRead0`, включая invalid input и exception consumer.
Ручной release внутри этого handler привёл бы к double release. Consumer получает
только primitive values и не сохраняет ссылку на receive buffer.

Sender владеет своим buffer до `writeAndFlush`, после чего ownership переходит
Netty. После передачи buffer не освобождается и не изменяется вручную. Completion
write future означает завершение локальной отправки, не ACK от UDP receiver.

Decode — O(1), без нового event object на пакет; печать и инфраструктура могут
выделять объекты. Один EventLoop владеет обработкой и consumer; медленный consumer
задержит чтение socket. Main не читает mutable state handler, синхронизация между
consumer и decoder не требуется. Invalid input или consumer exception печатает
причину и закрывает channel. При Ctrl+C shutdown hook завершает EventLoop и channels.
Это минимальный пример lifecycle, без production recovery/restart policy.

## Запуск

В корне репозитория:

```powershell
$env:JAVA_HOME="$env:USERPROFILE/.jdks/corretto-21.0.4" # либо свой JDK 21
.\gradlew.bat :trading-orderbook:prepareNettyExamples
```

В каждом из двух терминалов, открытых в корне репозитория:

```powershell
$java="$env:USERPROFILE/.jdks/corretto-21.0.4/bin/java.exe"
$cp=Get-Content trading-orderbook/build/netty-examples-classpath.txt -Raw
```

Терминал 1:

```powershell
& $java -cp $cp org.hft.examples.netty.UdpReceiver
```

Дождись `Netty UDP listening`, затем в терминале 2:

```powershell
& $java -cp $cp org.hft.examples.netty.ExampleSender
```

Receiver напечатает три ADD с SELL/BUY/SELL. Остановка receiver — Ctrl+C.
Loopback port 9003 выбран отдельно от NIO UDP9001/TCP9002.
В IntelliJ запускаются те же два `main`. Также есть Gradle tasks:
`nettyUdpReceiver` и `nettySender`.

Проверка: `gradlew.bat :trading-orderbook:testNettyExamples`.
Три EmbeddedChannel tests проверяют все поля/стороны, readerIndex=3,
invalid lengths/fields и `refCnt()==0` на normal/error paths. Они входят в build.
`NioEventLoopGroup` deprecated в Netty 4.2, сохранён как в задании LLT-015.2.

Первоисточники:
[Bootstrap](https://netty.io/4.2/api/io/netty/bootstrap/Bootstrap.html),
[SimpleChannelInboundHandler](https://netty.io/4.2/api/io/netty/channel/SimpleChannelInboundHandler.html),
[reference-counted objects](https://netty.io/wiki/reference-counted-objects.html).
