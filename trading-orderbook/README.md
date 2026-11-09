# Order book

Однопоточная L3 market-data reconstruction: шесть domain classes в
[`src/main/java/org/hft/orderbook`](src/main/java/org/hft/orderbook).
Внешние события меняют книгу через `apply(BookEvent)`; snapshot immutable,
checksum описывает полный canonical state. Runtime dependencies — только JDK.

- [Контракт и инварианты](../docs/project-guide.md#7-llt-001--точное-техническое-задание-на-первую-задачу).
- [Correctness tests](src/test/java/org/hft/orderbook).
- [Book JMH](src/jmh/java/org/hft/benchmarks).
- [Общая карта проекта](../docs/architecture/repository-layout.md).

```powershell
.\gradlew.bat :trading-orderbook:test
.\gradlew.bat :trading-orderbook:testPrimitiveBook :trading-orderbook:testBoxedBook
.\gradlew.bat :trading-orderbook:jmhClasses
```

JMH запускается отдельно: `:trading-orderbook:jmh -PjmhInclude=OrderBook`.
Сохранённый эксперимент выбирается через `-PjmhBookVariant=primitive`;
production sources не переключаются. Для JVM/decoding benchmarks используйте
`trading-labs`; старые lab task paths поддерживаются переходными aliases.
