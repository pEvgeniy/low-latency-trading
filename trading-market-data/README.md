# Market-data components

| Package | Назначение |
|---|---|
| [`org.hft.concurrent`](src/main/java/org/hft/concurrent) | Bounded SPSC/MPSC очереди и контракты publication |
| [`org.hft.marketdata.disruptor`](src/main/java/org/hft/marketdata/disruptor) | Quote pipeline, journal, validation, observation |
| [`org.hft.marketdata.agrona`](src/main/java/org/hft/marketdata/agrona) | Binary MPSC channel и single-consumer service |

Публичные API и Java packages сохранены при выносе из trading-orderbook.
Здесь нет matching engine или own-order management. Зависимости:
Disruptor 4.0.0 и Agrona 2.6.1. Domain book от этого модуля не зависит.

```powershell
.\gradlew.bat :trading-market-data:test
.\gradlew.bat :trading-market-data:agronaQuotesDemo
```

[Tests](src/test/java/org/hft) проверяют исходные компоненты. Инструментированные
queue variants, сравнительные измерения и библиотечные labs находятся в
[`trading-labs/concurrency`](../trading-labs/concurrency).
