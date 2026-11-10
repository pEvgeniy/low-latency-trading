# LLT-018.2 — multicast smoke и deterministic application recovery

По прямому запросу пользователя реализованы только две correctness-части.
JMH, новые latency experiments и performance tuning не добавлялись.
Используются существующие SBE L3 schema 18/codecs, deterministic feed и OrderBook.

## A. Multicast smoke

[MulticastSmoke](../../../trading-labs/transport/book-pipeline/src/main/java/org/hft/experiments/pipeline/MulticastSmoke.java)
требует явный IPv4 выбранного локального интерфейса. Preflight проверяет Java
NetworkInterface.isUp/supportsMulticast и фактический DatagramChannel.join/drop.
Если флаг отсутствует либо join недоступен, печатается UNAVAILABLE с причиной;
успех multicast delivery в этом случае не заявляется. Сам preflight не доказывает
доставку: после него отдельно выполняется smoke. Ошибка доставки не превращается
в успешный skip.

Канал: `aeron:udp?endpoint=239.255.18.1:40182|interface=<IPv4>|ttl=1|reliable=true|fc=min`.
Data group имеет нечётный последний octet, control group — следующий чётный.
Это настоящий multicast endpoint, без подмены на IPC/MDC unicast.

Один publisher отправляет 10000 frames: 1250 циклов текущего DeterministicFeed.
У каждого из двух subscribers **свой MediaDriver, UDP socket, Aeron client,
Subscription, decoder, receiver thread и application book**. Это не два cursors
одного shared receiver image. Перед отправкой ожидаются обе connected subscriptions.

Каждый callback проверяет unfragmented frame, strict schema/template/version/length/
field contract, sequence=1..10000 и полное равенство decoded Event ожидаемому
source event. Проверяются не только sequence или число сообщений. Наружу выходит
immutable Event; borrowed buffer/flyweight не удерживаются. Publisher retries
сохраняют frame. В конце обе книги SYNCED/lastApplied=10000 и одинаковы.

[SbeReplaySmoke](../../../trading-labs/transport/book-pipeline/src/main/java/org/hft/experiments/pipeline/SbeReplaySmoke.java)
реализует конечную correctness-доставку. Mutable codec/subscription принадлежит
своему worker; main читает результаты после join. Общий deadline ограничивает
traffic/connect loops, failure публикуется AtomicReference. Workers прерываются
и join ограничен дополнительными 2s; resources закрываются в обратном порядке.
Multicast task опциональна и не входит в обычный build: доступность конкретного
интерфейса не должна становиться условием portable unit tests.

## B. Application recovery

[RecoveringBook](../../../trading-labs/transport/book-pipeline/src/main/java/org/hft/experiments/pipeline/RecoveringBook.java)
— single-thread application orchestration. Domain OrderBook и предыдущий строгий
BookReconstructor из LLT-018.1 не менялись. Состояния:

```text
SYNCED -- live gap/domain error/ordered missing-tail watermark --> DESYNCED
   \                                                           /
    \-------------- beginRecovery(full checkpoint, target) ----/
                              ↓
                         RECOVERING
                    continuous replay only
                     /                  \
             gap/error                 complete target
             остаётся                  completeRecovery()
           RECOVERING                       ↓
        нужен явный restart               SYNCED
```

API и правила:

- `onLive(Event)`: только SYNCED применяет ровно lastApplied+1. При gap книга
  замораживается. Уже применённые sequence игнорируются и не уменьшают quantity
  повторно. Во время DESYNCED/RECOVERING live events не применяются и не буферизуются;
  их sequence обновляет известный published horizon. Данные нужно получить replay.
- `Checkpoint(S, fullSnapshot)`: состояние **после включительно S**. Одна сторона,
  один инструмент и одна stream epoch; sequence 0 означает исходную пустую книгу.
  Snapshot должен быть полным и согласованным с S на стороне авторитетного источника.
- `beginRecovery(checkpoint, replayThrough)`: строит **новый** OrderBook через
  обычные BookEvent.Add из FIFO snapshot. Затем exact snapshot comparison проверяет
  side/price, totals, сортировку уровней, отсутствие пустых/повторных уровней и IDs.
  Domain validation проверяет IDs/quantity/aggregate overflow. Любая ошибка загрузки
  оставляет active book и предыдущую candidate неизменными.
- Effective target не меньше requested target, observed published horizon и уже
  применённого live prefix. Нельзя спрятать известный потерянный хвост снижением target.
- `onReplay(Event)`: начинает с S+1; sequence<=recoveryLastApplied игнорируется.
  Только непрерывная последовательность меняет candidate. Gap, out-of-target event
  или domain error фиксирует issue и блокирует текущую попытку; state остаётся
  RECOVERING, даже если позже пришло пропущенное событие. Новый beginRecovery
  явно перезапускает загрузку/replay.
- `completeRecovery()`: true только если непрерывный replay достиг effective target
  без issue. Тогда candidate атомарно на уровне однопоточного API становится active.
  До этого публичный view возвращает замороженный active snapshot; частичная candidate
  доступна только как отдельный immutable diagnostic snapshot.
- `onPublishedWatermark(lastPublished)`: внешний **упорядоченный** конец batch/stream,
  наблюдаемый после предшествующих callback. Может обнаружить пропущенный tail или
  увеличить recovery target. Старый watermark не откатывает horizon.

Обычный asynchronous heartbeat, обгоняющий ещё не обработанные события, нельзя
без дополнительного fencing использовать как доказательство loss. Здесь watermark
передаётся после завершения конечного callback stream. Без него пропуск последнего
события оставляет SYNCED на последнем известном sequence — новых данных о gap нет.

Политика duplicates предполагает immutable факт для каждого sequence в одной
trusted epoch. Это подавление повторного применения, а не поиск конфликтующих
payloads или криптографическая проверка источника. Checksum/структурная валидация
не могут доказать полноту snapshot или соответствие историческому S; это входной
контракт snapshot provider. Persistence, reconnect, replay server и live buffering
не добавлялись. Long.MAX_VALUE зарезервирован: sequence arithmetic не оборачивается.

Все обращения к RecoveringBook выполняются одним потоком. Active/candidate mutable
книги наружу не выдаются. Live/replay mutations — O(log P), sequence/duplicate checks
— O(1), загрузка N orders — O(N log P) с O(N+P) памятью. View/checksum и validation
полного snapshot — O(N+P) времени/памяти. Во время recovery временно хранятся две книги.
VM/resource failures не получают transactional guarantee.

## Deterministic recovery smoke

[RecoverySmoke](../../../trading-labs/transport/book-pipeline/src/main/java/org/hft/experiments/pipeline/RecoverySmoke.java)
получает 800 исходных SBE-событий через Aeron IPC. Callback проверяет каждое против
исходного stream **до** намеренного omission в application delivery:

| Сценарий | Проверка |
|---|---|
| Application не получает #403 | На #404 возникает DESYNCED, active остаётся на #402 |
| Авторитетный full snapshot S=397 | Candidate совпадает со snapshot, включая FIFO и remaining amounts |
| Replay снова пропускает #410 | RECOVERING на #409, последующие events игнорируются, complete=false |
| Явный restart и replay #398..800 | Каждое событие доставляется дважды, применяется один раз |
| Recovery completed | Full snapshot и checksum совпадают с direct replay всех 800 событий |
| Отдельная application не получает #800 | После конца callbacks всё ещё SYNCED на #799 |
| Ordered watermark=800 | DESYNCED; snapshot+replay восстанавливает точную итоговую книгу |

Этот smoke подтверждает **application recovery**, не реальную потерю UDP packet
и не transport retransmission. Multicast smoke части A тоже не инжектирует network loss.

## Команды и тесты

JDK21, из корня репозитория:

```powershell
.\gradlew.bat :trading-labs:testBookPipeline
.\gradlew.bat :trading-labs:recoverySmoke
.\gradlew.bat :trading-labs:multicastSmoke '-PmulticastInterface=192.168.0.102'
.\gradlew.bat clean build
```

Для multicast следует подставить актуальный IPv4 интерфейса, не loopback/VPN по умолчанию.
Linux network laboratory, firewall/system settings и новые зависимости не создавались.
RecoveryTest входит в check/build. Проверяются freeze, duplicates live/replay,
repeat gap/restart, incomplete replay, missing tail, watermark/horizon extension,
snapshot FIFO/quantities/side, damaged snapshots/overflow с atomic rejection,
нулевой snapshot и границы sequence, promotion и последующие live events,
IPC callback omission и cleanup при exception application handler.

## Источники

- [Aeron channel configuration](https://github.com/aeron-io/aeron/wiki/Channel-Configuration).
- [JDK21 NetworkInterface.supportsMulticast](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/NetworkInterface.html#supportsMulticast()).
- [JDK21 MulticastChannel.join](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/MulticastChannel.html#join(java.net.InetAddress,java.net.NetworkInterface)).

[Локальная проверка](verification.md).
