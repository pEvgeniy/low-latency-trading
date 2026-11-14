# Order book

Однопоточная L3 market-data reconstruction и аналитическая L2 projection в
[`org.hft.experiments.orderbook`](../src/main/java/org/hft/experiments/orderbook).
Внешние события меняют книгу через `apply(BookEvent)`; snapshot immutable,
checksum описывает полный canonical state. Runtime dependencies — только JDK.

LLT-019.1: `new L2Projection(book.snapshot(Integer.MAX_VALUE))` вычисляет detached
L2 из L3 orders. `snapshot()` содержит best-first bids/asks: priceTicks,
totalQuantity и orderCount. `bestBid()`, `bestAsk()`, `spreadTicks()` доступны
на L2 snapshot; `quantityAhead(orderId)` — на проекции. Контракт и пример итогового
состояния: [руководство §7.11](../../docs/project-guide.md#711-llt-0191--l3--l2-projection-и-queue-priority).

- [Контракт и инварианты](../../docs/project-guide.md#7-llt-001--точное-техническое-задание-на-первую-задачу).
- [Correctness tests](../src/test/java/org/hft/experiments/orderbook).
- [Book JMH](../src/jmh/java/org/hft/benchmarks).
- [Общая карта проекта](../../docs/architecture/repository-layout.md).

```powershell
.\gradlew.bat :trading-labs:testBook
.\gradlew.bat :trading-labs:testBookPrimitiveBook :trading-labs:testBookBoxedBook
.\gradlew.bat :trading-labs:bookJmhClasses
```

JMH запускается отдельно: `:trading-labs:bookJmh -PjmhInclude=OrderBook`.
Сохранённый эксперимент выбирается через `-PjmhBookVariant=primitive`;
production sources не переключаются. Для JVM/decoding benchmarks используйте
`trading-labs`; старые lab task paths поддерживаются переходными aliases.
