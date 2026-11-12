# LLT-020.1–020.2 — MoldUDP64 + ITCH 5.0

Детерминированная лабораторная на synthetic byte fixtures и `ByteBuffer`.
Сокеты, threads и benchmarks не добавлены. Используется существующий LLT-001
`OrderBook`, итоговая аналитика — существующий `L2Projection`.

```powershell
.\gradlew.bat :trading-system:testItch
.\gradlew.bat clean build
```

Код и tests входят в стандартные main/test source roots `trading-system`.
Runtime — JDK21; JUnit подключён только к tests. Отдельных component source sets нет.

## Wire contract и первоисточники

Разбор основан на официальных документах Nasdaq, проверенных 10 ноября 2026:
[MoldUDP64 v1.00](https://www.nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/moldudp64.pdf)
и [TotalView-ITCH 5.0](https://www.nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/NQTVITCHspecification.pdf),
разделы 1.3–1.4. Это реализация выбранного подмножества, не полный feed handler.

Все числовые поля читаются big-endian независимо от `ByteBuffer.order()`.
Offsets ниже считаются от первого байта ITCH message, включая type, без Mold length prefix.

| Формат | Размер | Основные offsets |
|---|---:|---|
| Mold header | 20 | session:0/10, first sequence:10/8, count:18/2 |
| Mold block | 2 + length | unsigned length:0/2; length не включает prefix |
| ITCH common header | 11 | type:0/1, stock locate:1/2, tracking:3/2, timestamp:5/6 |
| A | 36 | ref:11/8, side:19/1, shares:20/4, stock:24/8, price:32/4 |
| F | 40 | как A, attribution:36/4 |
| E | 31 | ref:11/8, shares:19/4, match:23/8 |
| C | 36 | как E, printable:31/1, execution price:32/4 |
| X | 23 | ref:11/8, cancelled shares:19/4 |
| D | 19 | ref:11/8 |
| U | 35 | old ref:11/8, new ref:19/8, shares:27/4, price:31/4 |

`MoldUdp64Decoder.decode` проверяет весь header, count, каждый length/data block и
отсутствие trailing bytes. Count0 — heartbeat, count65535 — end of session, оба
имеют только header. Нулевая длина block допустима на уровне Mold, но не ITCH.
`MessageBlock` владеет копией bytes и выдаёт свежие read-only views.
Позиция, limit и byte order входного buffer сохраняются; offset/length ограничены
его limit. Прямые и read-only buffers поддерживаются.

`Itch50Decoder` требует точную длину для каждого типа. Декодирует все поля A/F/E/C/X/D/U,
включая metadata, six-byte timestamp, unsigned shares и исходные uint64 reference/match bits.
Сторона и printable flag валидируются, alpha-поля сохраняют right padding.
Для известных non-book типов S/R/H/Y/L/V/W/K/J/h/P/Q/B/I/N/O проверяются длина и
common header, остальной payload остаётся opaque. Это позволяет учитывать administrative
messages, не выдавая их за полностью декодированные данные. Неизвестный type отклоняется.

## Sequencing и recovery

`SessionSequenceTracker(session, firstSequence)` требует заранее известную session
(ровно 10 printable ASCII bytes, включая padding) и стартовый expected sequence.
Пустая начальная книга требует replay с начала stream; старт с середины не создаёт
необходимое предыдущее состояние. Смена session требует нового receiver, не сбрасывает
активную книгу автоматически. Session сравнивается побайтно, без trim.

Sequence — uint64 wire bits в Java `long`, сравнение через `Long.compareUnsigned`,
диагностика через `Long.toUnsignedString`. Signed boundary поддерживается;
unsigned wrap запрещён до мутации. Для data необходимо представимое next expected:
сообщение с uint64-max sequence отклоняется; heartbeat/EOS с этим next sequence допустимы.

`observe` проверяет session/range и учитывает known-next horizon, но сам не
подтверждает применение сообщений. Pipeline подтверждает только успешно применённую
непрерывную серию. Dispositions: IN_ORDER, OVERLAP, DUPLICATE, GAP, HEARTBEAT,
END_OF_SESSION. Все ITCH messages расходуют sequence, включая чужие инструменты и admin.

`ItchFeedHandler` обрабатывает переданные packet bytes независимо от их источника;
replay — сценарий подачи заранее подготовленных или записанных packets.
Handler имеет один application owner, включая queries. API:

- `onMulticast(ByteBuffer)` и `onUnicast(ByteBuffer)` используют один путь проверки.
- `view()` возвращает immutable L3/L2, expected/known-next, gap, buffer usage и state:
  SYNCED, RECOVERING или ENDED.
- `reRequest()` возвращает первый отсутствующий run как Request Packet. `encode()`
  даёт 20 wire bytes; ответы — обычные downstream packets. Pipeline разбивает большой
  gap на requests максимум65534 messages. Request codec также допускает count65535.
- Heartbeat/EOS сообщают next expected, не расходуют sequence и обнаруживают tail gap.
  Старый heartbeat не уменьшает known horizon. EOS завершает receiver только после
  восстановления всех сообщений до его next sequence; конфликтующий EOS отклоняется.

Будущие сообщения хранятся в unsigned-sorted buffer с лимитами по числу и сумме raw
ITCH bytes. Размеры задаются в конструкторе; это лимиты retained buffer, не всей JVM.
Gap не вызывает выделения памяти пропорционально его ширине. Повторные buffered
messages с одинаковыми bytes не занимают новую ёмкость; конфликтующие bytes отклоняются.
Уже применённые sequence подавляются без хранения истории payloads: неизменность
истории внутри одной trusted session — предпосылка. Поздний валидный packet,
закрывающий gap, обрабатывается одинаково с re-request response.

До active commit проверяется весь Mold packet и декодируются все ITCH blocks,
затем проверяются session/sequencing и capacity. Непрерывная серия, включая доступные
buffered messages, применяется к временной копии через тот же `OrderBook.apply`.
Публикация candidate, нового expected и buffer выполняется только после успеха
всей серии. Ошибка последнего block, invalid event или overflow buffer оставляет
полный `view()` прежним и выбрасывает exception. Даже частичный candidate не виден
читателю. Capacity/domain failure не маскируется успешным recovery; корректные bytes
нужно повторить явно, а конфликтующий stream исправляется новым согласованным replay.
Гарантии отката после VM/resource failures не даются.

## Adapter и границы модели

`ItchOrderBookAdapter(stockLocate, priceUnitsPerTick)` фильтрует один явно выбранный
Stock Locate текущей session. Directory lookup и автоматическая подписка не добавлены.
Только A/F добавляют orders; E/C уменьшают указанный ID. Для C execution price и
printable не меняют display price и не подавляют уменьшение остатка. X уменьшает
display size; при нулевом результате преобразуется в domain Delete. U использует
domain Replace: новый ID, **полный новый** объём, новая цена, прежняя сторона и новый
FIFO-приоритет. Последующие updates адресуют новый ID. D удаляет весь остаток.

Цена передаётся как целое число единиц Price(4). `priceUnitsPerTick` задаёт число
таких единиц в domain tick; округления нет, неделимая цена отклоняется. Fixtures
используют1unit/tick, это не утверждение о реальном tick size инструмента.
Decoder сохраняет uint64 refs без потери битов; адаптер явно отклоняет ID вне
`1..Long.MAX_VALUE`, поскольку таков текущий контракт доменного Order. Нет lossy cast
или скрытой перенумерации. MPID, execution metadata и symbol остаются в decoded
сообщениях, но не расширяют четыре поля domain Order. Валидация arbitrary constructed
records и всех полей administrative messages не является контрактом этого decoder.

## Детерминированные проверки

33 JUnit tests, без sockets и случайных рыночных данных:

- Literal hex fixtures независимо закрепляют offsets всех семи типов, uint32/uint64
  и упаковку нескольких messages. Все усечения, extra bytes, count/length mismatch,
  неверные поля, offset/limit, direct/read-only inputs и detached bytes проверены.
- P1(seq1,count2): B1 BUY100/60, A1 SELL101/30; P2(seq3,count2): B2 BUY100/40,
  E(A1,10); P3(seq5,count1): D(B1); heartbeat6.
- Подача P1/P3 оставляет книгу после P1, buffer содержит5, request=[3,4]. Mock
  Re-request Server разбирает20-byte request и возвращает P2 по **in-memory unicast
  response path**. После применения3,4,5 результат равен прямому replay.
- Потеря P3 обнаруживается heartbeat6 как request=[5,5]. Partial responses требуют
  следующих requests. Проверены несколько gaps, overlaps, stale/duplicate packets,
  session mismatch, unsigned exhaustion, buffer limits и atomic rejection.
- Сквозной replay всех семи book types с admin/foreign messages и out-of-order recovery
  совпадает с direct replay и literal expected state: BUY99 qty40/count2 FIFO7:10,8:30;
  SELL102 qty40/count1; ahead8=10, spread3.

Mock не доказывает сетевой unicast delivery/retransmission и не подменяет UDP тест.
Retry timeouts и replay server availability отложены. Явный session lifecycle — ниже.

## LLT-020.2 — late join, A/B arbitration и session lifecycle

`ItchSessionReceiver` — single-owner orchestration поверх существующих
`MoldUdp64Decoder`, `Itch50Decoder`, `SessionSequenceTracker`, `ItchFeedHandler`.
Новые decoder, transport, threads, зависимости и benchmarks не добавлены.
`SessionReceiverTest.MockSnapshotSource` строит snapshot полным replay префикса.
Это in-memory GLIMPSE-style bootstrap, не реализация GLIMPSE wire protocol.

`BootstrapSnapshot.nextLiveSequence` — первое **ещё не применённое** событие.
Receiver сначала находится в BOOTSTRAPPING и сохраняет distinct live messages
с лимитом по count/raw bytes. `installSnapshot` проверяет canonical session,
Stock Locate и units/tick, восстанавливает FIFO snapshot в candidate, отбрасывает
из replay sequence ниже nextLiveSequence и применяет оставшиеся в unsigned-порядке
через существующий recovery handler. Проверяется также heartbeat/EOS horizon.
Candidate публикуется один раз, только после полного закрытия известных gaps.
В этом mock загрузка snapshot — явная синхронная точка завершения bootstrap:
отсутствующий необходимый sequence означает FAILED, ожидание/retry не моделируется.
Snapshot, опережающий live horizon, допустим: его prefix считается достоверным.

Оба `onFeed(A|B, packet)` образуют один логический sequence stream. Overlaps
проверяются по каждому message, а не по packet start. Совпадающие bytes подавляются;
конфликт одинакового sequence в buffer или уже применённой истории переводит receiver
в FAILED до применения packet. Для точной проверки хранится вся полученная raw history
текущей session, включая covered-by-snapshot messages; она освобождается при новом epoch.
Это **не bounded history**: O(H) памяти по полученным session bytes, отдельно от bounded
bootstrap/recovery buffer. Snapshot prefix, который не поступал live, не имеет raw history
для сравнения: доверяем snapshot source. У bare `ItchFeedHandler` прежний контракт
trusted applied history сохраняется.

По умолчанию оба feeds требуют ровно один session ID. `Session.feedSessions` позволяет
явно объявить alias IDs эквивалентными canonical session: одинаковые payloads, sequence
и end horizon. Автоматического вывода эквивалентности нет. Foreign/retired session packet
отклоняется без изменения текущего epoch; malformed Mold framing тоже отклоняется до
его обработки. Accepted-session sequencing/domain/capacity/conflict errors — FAILED.

`view().tradingReady` истинен только в LIVE. BOOTSTRAPPING, RECOVERING, ENDED и FAILED
непригодны для торговли в контракте лабораторной; это не подключение к торговой системе.
EOS при открытом gap остаётся RECOVERING, существующий re-request закрывает gap и переводит
receiver сразу в ENDED. `beginSession` разрешён из ENDED/FAILED и всегда запускает новый
bootstrap с новым session ID и явно переданным instrument mapping. Старые aliases нельзя
использовать повторно. Старый immutable active snapshot остаётся доступен с прежним
`activeSession` для диагностики до успешного commit; флаг готовности при этом false.
Сброса книги или продолжения старого mapping по приходу нового ID нет. После FAILED
нужен новый epoch/bootstrap; автоматический restart той же session не реализован.

15 дополнительных deterministic tests:

- 1000 messages со всеми book mutations, общими ценовыми уровнями и FIFO: live401..1000,
  snapshot replay1..600/next601, exact L3/FIFO/L2 равны direct1..1000. Отдельно snapshot
  commits до прихода601..1000; поздний duplicate B не применяет исполнения повторно.
- A/B100..104 с lost101 на A и delayed103/104, overlapping multi-message packets,
  buffered/applied conflicts, duplicate capacity и default/explicit session equivalence.
- SESSION_A1..1000/EOS1001 → SESSION_B1..N: явный bootstrap, новый locate/tick mapping,
  поздние старые duplicates до/после нового commit, EOS с gap и EOS во время bootstrap.
- Count/byte overflow, missing601/missing tail, snapshot session/locate/tick mismatch,
  invalid candidate event: active не публикуется частично, tradingReady=false.

Arbitration lookup — expected O(M) на M messages плюс сравнение raw bytes;
bootstrap сортировка — O(B log B), raw storage O(H) после commit и bounded B до него.
Затем correctness baseline подаёт candidate сообщения по одному: каждый commit копирует
книгу, суммарно O(B × Nmax × log(Pmax+1)) плюс стоимость mutations/views, где Nmax/Pmax —
максимальные orders/levels на этом replay. Peak temporary allocations не ограничены
raw-byte budget. Это явно читаемый функциональный baseline, без latency утверждений.
Все методы, включая queries, требуют одного owner; внешним readers передаются только
immutable detached views. Гарантий rollback после VM/resource failure нет.

## Стоимость baseline

Декодирование O(D) времени/памяти по числу входных bytes. Для M messages в packet
и B buffered messages staging дерева стоит O((B+M)log(B+M)); retained память
ограничена B и raw-byte budget, decoded records имеют фиксированный размер по типу.
Временные allocations на входной packet и candidate этими лимитами не покрываются.
Candidate rebuild для N текущих orders и P уровней стоит O(Nlog(P+1)); затем каждое
book event использует существующий O(log(P+1)) baseline. View и L2 вычисляются
за O(P+N). Во время commit подготовки одновременно существуют active/candidate,
source snapshots и staged buffers. Это correctness baseline с явными allocations;
latency/throughput не измерялись. Все методы receiver/adapter/tracker требуют одного
потока; detached snapshots можно безопасно публиковать внешним читателям.
