# LLT-021.2 — OUCH 5.0 Binary Codec & Own Order Lifecycle

Correctness lab на synthetic bytes, без sockets, SoupBinTCP или measurements.
Используются **существующие** `OwnOrder`, `OrderLifecycleTracker` (так tracker называется
в репозитории) и `ExecutionJournal` из LLT-021.1. Второго tracker нет.
Реализацию и tests создал Codex по прямому запросу, не учащийся самостоятельно.

```powershell
.\gradlew.bat :trading-labs:testOuch
.\gradlew.bat :trading-labs:testFix
.\gradlew.bat clean build
```

`ouchLab/ouchTest` — изолированные source sets; runtime JDK21 + existing fixLab output,
tests — JUnit Jupiter. `testOuch` входит в `check/build`. Domain OrderBook и его classpath
не используются; существующие Aeron/SBE/Agrona configurations не меняются.

## Wire contract

Первоисточник: [Nasdaq OUCH 5.0 Order Entry Specification](https://www.nasdaqtrader.com/content/technicalsupport/specifications/TradingProducts/OUCH5.0.pdf),
проверено 11 ноября 2026: header Updated October2025, revision1.05 от7октября2025.
Использованы §1.1–1.2, §2.1–2.3, §3.2–3.10 и reason/liquidity tables в appendices.
Будущие optional расширения не включены в выбранное подмножество.

Все offsets zero-based от type byte, все integers Big Endian. Encoder пишет
Appendage Length=0; decoder отклоняет **любые** nonzero appendages, включая корректные
TagValue. Они не игнорируются: UserRefIdx, например, изменяет область идентификаторов.
Truncated length, mismatched length и trailing bytes также отклоняются. Для сообщений,
у которых спецификация разрешает отсутствие самого Appendage Length, поддержаны обе формы.

| Направление/type | Размер без extensions | Основные offsets |
|---|---:|---|
| client O |47| ref1/4, side5/1, qty6/4, symbol10/8, price18/8, TIF26, display27, capacity28, sweep29, cross30, ClOrdID31/14, append45/2 |
| client X |11| current ref1/4, intended total5/4, append9/2; encoder всегда выдаёт эту допустимую форму |
| client U |40| oldRef1/4, newRef5/4, totalQty9/4, price13/8, TIF21, display22, sweep23, ClOrdID24/14, append38/2 |
| server A |64| timestamp1/8, ref9/4, side13, qty14/4, symbol18/8, price26/8, TIF34, display35, orderRef36/8, capacity44, sweep45, cross46, state47, ClOrdID48/14, append62/2 |
| server U |68| timestamp1/8, oldRef9/4, newRef13/4, side17, remaining18/4, symbol22/8, price30/8, TIF38, display39, orderRef40/8, capacity48, sweep49, cross50, state51, ClOrdID52/14, append66/2 |
| server E |36| timestamp1/8, ref9/4, incrementalQty13/4, price17/8, liquidity25, match26/8, append34/2 |
| server C |18 or20| timestamp1/8, ref9/4, decrement13/4, reason17, optional append18/2 |
| server J |29 or31| timestamp1/8, ref9/4, reason13/2, ClOrdID15/14, optional append29/2 |
| server P/I |13 or15| timestamp1/8, ref9/4, optional append13/2 |
| server B |36 or38| timestamp1/8, ref9/4, match13/8, reason21, ClOrdID22/14, optional append36/2 |

`Ouch50Decoder` выдаёт detached immutable records, сохраняет fixed alpha padding,
проверяет enums (включая documented reject/cancel/liquidity codes), ASCII и timestamp
внутри дня. uint32 расширяется в положительный `long`; uint64 price/orderRef/match
хранятся как исходные bits `long`, без signed cast потери данных. Для представления
используются unsigned conversions. Price(4) — целые единицы с четырьмя implied decimals.
Decoder сохраняет полный uint64 price; adapter допускает положительный limit price
до Nasdaq max199999.9900 и не округляет лишние decimals.

Decoder не меняет position/limit/order input; поддержаны read-only/direct buffers
и explicit region в пределах limit. Результат не ссылается на mutable input storage.
Encoder проверяет uint32 bounds/ref>0, size1..999999, enum/alpha width и создаёт новый
read-only buffer. GTT с обязательным ExpireTime не кодируется без appendages.
Symbol padded до8 bytes, ClOrdID до14; ClOrdID — letters/digits/spaces.

`Golden.java` содержит literal hex для всех требуемых сообщений. Эти bytes не получены
тестируемым encoder: O/X/U сравниваются с независимыми constants; server goldens
фиксируют все поля decoder. Дополнительно проверяются все truncations, extra bytes,
malformed appendages, enum errors, uint32/uint64 boundaries и buffer lifetime.

## Адаптация own-order state

`OuchOrderAdapter` регистрирует commands в прежнем tracker после полной wire validation.
Новые refs для O/U строго возрастают в одном account/day; refs остаются занятыми даже
после отказа (консервативная local allocation policy). X использует **существующий** ref,
а отдельный local client request ID нужен только tracker/journal.

Encoder более общий, а adapter profile — BUY/SELL, Day, principal, no sweep, visible
entry, positive limit price, один outstanding action на chain. CrossType по умолчанию N;
можно явно задать opening/closing/halt cross для проверки P/I. Short/short-exempt side
codec распознаёт, но adapter не подменяет их обычной SELL моделью.

Native `OrderUpdate` расширяет существующий journal/tracker без выдумывания FIX fields.
`Halt/Resume` — явные application decisions. FIX adapter продолжает использовать свои
logical reports; его исходные28 tests сохраняются.

- A подтверждает Enter, допускает price improvement; Order Dead означает automatic cancel.
- E задаёт incremental fill: CumQty растёт на quantity, LeavesQty уменьшается. Match key
  включает ref: обе собственные стороны одной сделки могут иметь общий match number.
- X.quantity задаёт **intended total**, ноль отменяет open balance. Отправка не означает CANCELED.
- C уменьшает LeavesQty на **decrement**. При полном снятии сохраняется текущий OrderQty,
  CumQty и финальный canceled remainder. При partial C working OrderQty уменьшается на
  decrement, order остаётся NEW/PARTIALLY_FILLED; это amendments текущей liability.
  `canceledRemainder()` — финальный remainder текущего размера, не lifetime-сумма всех reductions.
- U request задаёт total chain quantity; U response — remaining. Adapter/tracker проверяют
  `remaining = max(requestedTotal, CumQty) - CumQty`. CumQty не сбрасывается; до U Ack
  исполнения адресуют старую принятую версию. OUCH exchange orderRef может измениться.
  D в U означает accepted-then-canceled replacement.
- J для Enter отклоняет новую заявку; J для Replace очищает pending и сохраняет старую.
  P/I учитываются в их узкой семантике cross full/partial cancel, не как generic cancel ack.

Core O101/100 → A → E40/501 → X0 → E20/502 → C40 → duplicateE502 даёт полный
`OwnOrder`, равный FIX-сценарию: CANCELED, CumQty60, LeavesQty0, canceledRemainder40.
Replace101→102 total120 после E40 даёт remaining80. Economic state FIX/OUCH совпадает;
при сравнении replace отдельно учитывается protocol identity: в FIX lab OrderID стабилен,
OUCH назначает новый orderRef. Root и client version chain при этом совпадают.

## Replay и остановка обработки

`receive(deliverySequence, bytes)` требует **внешнюю гарантированную последовательность**
outbound stream, здесь synthetic1..N. Это metadata будущего transport, не поле OUCH
и не реализация SoupBinTCP. Replay того же sequence с тем же decoded payload подавляется;
конфликт или gap останавливает обработку. E дополнительно dedup по `(ref, match)` даже
при новой synthetic delivery position. Сам по себе timestamp не является event ID.
Для C одного сравнения bytes недостаточно: два разных decrement events могут иметь
одинаковые поля. Поэтому повтор C проверяется с исходной delivery position, а новый
sequence означает новый event. Без transport position обещать такую dedup нельзя.

`retransmit(clientRequestId)` возвращает **точные сохранённые bytes** outstanding command
без нового journal command, ref, pending или exposure. Это разрешено при connected,
не halted receiver даже до reconciliation потерянного Accepted. Повторный вызов Enter
с тем же ref либо с переиспользованным client ID отклоняется. Пока uncertain, новые
commands блокируются существующей risk policy. Local validation errors до отправки
не требуют reconciliation: состояние и allocation watermark не меняются.

Invalid inbound bytes, unknown refs, conflicting events, invalid accounting и B переводят
tracker в halted и помечают **все** orders для reconciliation, включая terminal orders.
Quantities остаются последними известными; дальнейшие reports/commands не применяются.
B распознаётся полностью, но trade bust не реализован и не вычитает shares автоматически.
Reconnect до A оставляет PENDING_NEW и uncertainty; получение A тоже не снимает её само.

Authority — доверенная ordered fixture из LLT-021.1. После Halt нужны snapshots для
всех orders, затем отдельный `resumeAfterReconciliation(nextDeliverySequence)` с authority
cutoff. Обычная authority не уменьшает известный CumQty и не оживляет FILLED. Для B
добавлен **явный** `executionCorrection=true`, допустимый только во время Halt:
это доверенная correction snapshot, не автоматическая реализация bust. Она может изменить
CumQty/status, очищает неизвестные LastQty/LastPx; новые trade details не выдумываются.
Снятие uncertainty само по себе Halt не снимает. Потерянный U Ack может быть разрешён
по известной pending version с новым exchange orderRef и подтверждённой price improvement.

ExecutionJournal replay восстанавливает business state, dedup indexes и Halt/reconciliation
decisions. Tests inject duplicate normalized updates и сравнивают полный view/journal.
Wire delivery cursor, ref allocation map и original resend bytes принадлежат adapter;
они не являются durable store и не восстанавливаются одним business journal после
process restart. Для такого restart нужен transport/command recovery store следующего этапа.
Account/day rollover, timers, silent-ignore timeout resolution и real reconciliation protocol
здесь не реализованы. После full fill pending Cancel/Replace может остаться unresolved,
потому что OUCH допускает silent ignore; adapter не выдумывает Cancel Reject.

## Стоимость и проверка

28 OUCH JUnit tests плюс существующие28 FIX tests. Проверены wire goldens, основной
сценарий, replace/fill race, partial/duplicate C, duplicate E, ref reuse/order, shared matches,
unknown refs/gaps, reconnect/resend, protocol Halt, Broken Trade и explicit authority/resume.
Полный build проверяет также остальные modules; JMH не запускается.

Codec O(D) по длине/alpha validation с detached allocations; decoder выбранного подмножества
имеет фиксированные размеры. Adapter lookup/dedup expected O(1), commands risk gate/Halt/
disconnect O(N); view копирует O(N), journal view O(J). Dictionaries, wire history и resend
cache удерживаются весь epoch, память O(N+requests+deliveries+fills+J), без bounded-memory
или persistence гарантий. Все методы требуют одного owner. Rollback после VM/resource
failures не обещается; performance не измерялся.
