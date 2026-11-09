# Memory layout lab

Самостоятельные упражнения JOL и event storage. Класс `Order` здесь — specimen
для object layout, а не domain record книги.

- [`layout`](src/main/java/org/hft/experiments/layout): JOL specimens.
- [`eventstore`](src/main/java/org/hft/experiments/eventstore): object/SoA/packed/direct representations.
- [Результаты JOL](../docs/experiments/memory-layout/README.md).
- [Event-storage contracts и benchmarks](../docs/benchmarks/event-storage/README.md).

```powershell
.\gradlew.bat :memory-layout-lab:test
.\gradlew.bat :memory-layout-lab:run
.\gradlew.bat :memory-layout-lab:spscLayout
```

Layout baseline SPSC использует `trading-market-data`. Опциональные
`spscContendedLayout` / `spscContendedLayoutRestricted` используют bytecode
инструментированного варианта из `trading-labs`.
`eventStoreJmh` запускает измерения отдельно от сборки.
