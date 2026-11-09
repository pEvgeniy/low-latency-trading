# LLT-017.1 — SBE Market Data Codec

Код написал Codex по прямому запросу. Отдельные source sets `sbeLab`, `sbeTest` и
`sbeJmh`; существующие Aeron/NIO реализации не меняются. Начать с XML в
`trading-orderbook/src/sbe/schema`, затем `SbeMarketCodec`, tests и `SbeIpcSmoke`.

## Code generation и dependencies

| Component | Version / classpath |
|---|---|
| SBE generator | `uk.co.real-logic:sbe-tool:1.40.2`, отдельная resolvable configuration `sbeTool` |
| Generator Agrona | 2.6.1, только process генератора |
| Generated Java compilation/runtime | Agrona 2.4.0, Java 21 |
| Existing Aeron examples/lab/tests | Aeron 1.50.4, Agrona 2.4.0 |
| SBE IPC smoke | Aeron 1.50.4, Agrona 2.4.0 |
| SBE JMH | JMH 1.37, Agrona 2.4.0; без generator jar |

`generateSbe` — JavaExec с schema inputs, output directory и default Java codec
generation. `compileSbeLabJava` зависит от него, а correctness tests входят в
`check`/`build`. Output: `trading-orderbook/build/generated/sources/sbe`; generated
files не правятся вручную и не являются исходниками, поддерживаемыми в Git.
Оба schema XML генерируются в разные Java packages v0/v1.

`SbeTool` не добавлен к codec/runtime/production dependencies. SBE lab требует
Agrona 2.4.0 через `strictly`; interfaces нового generator не предполагаются
совместимыми автоматически. Доказательство для **этих schemas и generator settings**:
сгенерированные классы компилируются на 2.4.0, tests/IPC выполняются на 2.4.0.
Это не обещание совместимости любого будущего schema/codegen option.

`verifySbeDependencies` проверяет effective jar classpaths (включая FileCollection
dependencies существующих labs): generator 2.6.1, codec compile/runtime/tests/JMH
и существующие Aeron examples/lab/tests 2.4.0. Также запрещает sbe-tool jar за
пределами generator configuration. Отчёт — `build/reports/sbe/dependencies.txt`.
Runtime test дополнительно проверяет code source Agrona и отсутствие SbeTool class.
Production Agrona 2.6.1 и прежний общий JMH graph остаются самостоятельными;
SBE benchmark не использует этот общий JMH runtime.

## Binary contract v0

Весь message BIG_ENDIAN. Schema id 17, template id 1, schema version 0.

| Absolute offset | Field | Encoding |
|---:|---|---|
| 0 | blockLength | uint16 = 40 |
| 2 | templateId | uint16 = 1 |
| 4 | schemaId | uint16 = 17 |
| 6 | version | uint16 = 0 |
| 8 | sequence | int64, >0 |
| 16 | timestamp | int64, signed; Long.MIN_VALUE reserved as SBE null |
| 24 | orderId | int64, >0 |
| 32 | priceTicks | int64, >0 |
| 40 | quantity | int32, >0 |
| 44 | eventType | int8, ADD=1 |
| 45 | side | int8, BUY=1 / SELL=2 |
| 46 | reserved | int16, 0 |

**48 bytes = 8 header + 40 body**. Body сохраняет layout прежнего ручного codec.
Timestamp здесь raw signed value, не проверяется относительно clock; negative
значение допустимо. Не используется новый enum representation, который добавил бы
lookup к сравнению body getters. XML min/max документируют контракт, но generated
primitive accessors не заменяют validation входящих данных.

`SbeMarketCodec` — строгая v0 boundary, reusable instance на один thread. Encode
проверяет все значения и bounds до записи bytes. Decode сначала проверяет frame
bounds, schemaId/templateId/version/blockLength и точную длину, затем читает и
проверяет все поля, затем синхронно вызывает primitive Consumer. Invalid input не
достигает consumer. Schema/frame ошибки возвращаются как IllegalArgumentException;
null buffer/consumer — NullPointerException. Consumer exception передаётся caller.
Здесь один frame содержит одно сообщение, trailing bytes считаются ошибкой.

Tests сравнивают весь frame с независимо собранными ByteBuffer bytes, проверяют
nonzero offset, heap/direct buffers, обе стороны и граничные значения. Все длины
0..47 отвергаются даже при большом backing buffer: нельзя считать capacity
длиной полученного frame. Также проверяются отрицательные/out-of-range offsets,
overlong frame, wrong header и invalid values каждого из восьми полей.

## Schema evolution v0/v1

Это версия **schema**, независимая от версии инструмента 1.40.2. Schema id/template
остаются 17/1; в v1 root block расширен с 40 до 44 bytes. В конце добавлен optional
uint32 `sourceId`, field id9, sinceVersion1, nullValue=4294967295. V1 frame =52 bytes.

Тесты используют generated APIs напрямую с полученными из header
**actingBlockLength / actingVersion**:

- v1 decoder читает все v0 поля из ровно48-byte buffer; sourceId возвращает nullValue,
  не читая отсутствующий tail;
- v0 decoder читает известные поля v1 и игнорирует appended field. Его limit=52,
  что позволяет правильно найти следующий48-byte frame. Нельзя жёстко прибавлять
  старые40 байт вместо wire blockLength.

Строгая boundary `SbeMarketCodec` намеренно принимает только v0: raw generated API
совместимость не означает автоматическое разрешение unknown version на application
boundary. Новые schema требуют явной политики dispatch/negotiation. Здесь нет groups
или var-data, их эволюция не исследовалась.

## Flyweight reuse и lifetime

Generated decoder хранит ссылку на buffer/offset/acting version, а не копию event.
Overwrite underlying buffer изменяет результаты getters уже сохранённой ссылки;
rewrap того же decoder переводит все aliases на новое сообщение. Тест фиксирует
оба эффекта и показывает, что ранее скопированный primitive остаётся прежним.
Автоматической защиты от stale flyweight reference нет.

Нельзя удерживать flyweight или borrowed Aeron buffer после callback/reuse.
`SbeMarketCodec` наружу отдаёт только primitives. Для долговременного хранения
нужно явно копировать необходимые значения/bytes в принадлежащую caller память.
Codec не thread-safe/reentrant: encoder/decoder/header flyweights mutable и
принадлежат одному worker. Decode/encode O(1), постоянное число reusable объектов.

## IPC smoke

`SbeIpcSmoke`: embedded driver + Aeron client + два workers; publisher переиспользует
direct48 и codec, subscriber — свой codec и один primitive callback. В handler
проверяются unfragmented frame, header, все поля и непрерывная sequence. Нет DTO на
каждый event и нет передачи mutable flyweight между threads. Отрицательный offer
повторяется с неизменным payload; count продвигается только после успеха.
Bounded startup/traffic/drain, failure через AtomicReference, visibility финального
received через join. Это correctness smoke на10000 events, без network benchmark.

## JMH

Три AverageTime benchmarks, ns/op, один event на op; 3 forks, 5x1s warmup и5x1s
measurement, GC profiler, 1 thread. Direct corpus содержит256 разных заранее
подготовленных events. Каждый body method читает те же40 bytes через UnsafeBuffer,
в том же BIG_ENDIAN порядке, включая все8 полей, и возвращает checksum. В обоих
нет header/field validation, генерации, encode, DTO или clock calls. SBE method
включает generated wrap + getters; manual method — absolute getters. Выбор rotating
offset/index и checksum входят в обе стоимости.

`sbeHeaderValidationOnly` измеряет отдельно frame bounds + schema/template/version/
blockLength/length checks на48-byte frames, без body getters. Это другой объём работы;
его нельзя представлять как body decoder или механически складывать timings для
предсказания E2E. Corpus hot в cache; это локальная стоимость, не transport latency
и не universal speed claim. Hypothesis: fixed-layout generated getters могут иметь
сопоставимую стоимость с ручными после JIT; overlapping uncertainty не подтверждает
ускорение, существенная воспроизводимая регрессия отвергает гипотезу равной стоимости.

## Воспроизведение

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4'
.\gradlew.bat clean build :trading-orderbook:sbeJmhClasses :trading-orderbook:sbeIpcSmoke
.\gradlew.bat :trading-orderbook:verifySbeDependencies
.\gradlew.bat :trading-orderbook:sbeJmh -PsbeJmhOutputDir=docs/experiments/sbe-codec/jmh-local-new
```

JMH output directory должна быть новой. Unit tests/build и прочие нагрузки не
запускаются одновременно с benchmark. [Фактические результаты](analysis.md).

## Первоисточники

- [Java Users Guide: header и acting versions](https://github.com/aeron-io/simple-binary-encoding/wiki/Java-Users-Guide)
- [Message Extension / Versioning](https://github.com/aeron-io/simple-binary-encoding/wiki/Message-Versioning)
- [SBE changelog: 1.40.2 / Agrona 2.6.1](https://github.com/aeron-io/simple-binary-encoding/blob/master/CHANGELOG.adoc)
