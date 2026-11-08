# Читаемый Aeron IPC пример

Реализация Codex по прямому запросу. Начать с `IpcExample.java`, затем открыть
`MarketDataCodec.java`. Этот source set не зависит от lab, JNA, метрик или domain.

```powershell
$env:JAVA_HOME='C:/Users/progg/.jdks/corretto-21.0.4'
.\gradlew.bat :trading-orderbook:aeronExample
.\gradlew.bat :trading-orderbook:aeronExample -PaeronMode=CLAIM
```

`MediaDriver.launchEmbedded()` создаёт локальный driver с уникальной директорией.
Клиент `Aeron` подключается к этой директории. Subscription и Publication используют
один channel `aeron:ipc` и stream ID 16. IPC не использует UDP socket.

Дальше два отдельных platform threads: subscriber вызывает `poll(handler, 32)`,
publisher ждёт подключения и публикует 10 000 сообщений. Publisher владеет одним
direct buffer и одним BufferClaim. Буфер subscriber заимствован только на время
handler; сохранять ссылку на него после callback нельзя.

В режиме OFFER готовые 40 байт копируются `offer()` в publication log. В режиме
CLAIM `tryClaim()` резервирует участок log, codec пишет по **claim.offset()**,
`commit()` делает запись доступной. При ошибке записи вызывается `abort()`.
Claim нельзя удерживать для ожиданий или внешних вызовов. Оба режима повторяют
попытку при backpressure/admin action, сохраняя sequence и timestamp. CLOSED и
MAX_POSITION_EXCEEDED завершают пример с ошибкой.

Handler проверяет полный unfragmented frame, sequence и все восемь полей
детерминированного генератора. `poll()` возвращает fragments; равенство одному
сообщению обеспечивается проверкой flags, длины и `maxPayloadLength()`.
Нормальное завершение ждёт получения всех отправленных сообщений, затем закрывает
publication/subscription/client/driver в обратном порядке. Общий deadline 20s
ограничивает ожидание подключения, публикацию и drain; ошибка worker видна peer
через AtomicReference, финальные результаты — после join.

Это учебная передача фиксированного конечного потока, без восстановления после
падения процесса и без интеграции с OrderBook. Режимы измерений описаны отдельно:
[LLT-016.1](../../../docs/experiments/aeron-ipc/README.md).
