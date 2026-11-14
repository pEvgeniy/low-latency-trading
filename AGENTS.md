# Правила работы с проектом

Source of truth — README.md (навигация) и docs/project-guide.md, особенно разделы 7 (LLT-001) и 9 («Как учимся с Codex»).
Перед изменениями прочитать README.md, релевантные разделы docs/project-guide.md, эти инструкции и текущий код; уточнить у пользователя
состояние реализации, если оно не ясно из текущего разговора и файлов.

## Формат обучения

- Codex — технический наставник и code reviewer. Пользователь пишет основную бизнес-логику.
- Теория с небольшим примером, который не решает текущую задачу, и 1–3 первоисточниками.
  Пользователь выбрал изучать теорию в отдельном чате; здесь фокус на практике и точечных объяснениях.
  Вопросы на понимание — по запросу, обязательного опроса нет. Если вопросы согласованы,
  дождаться ответов, если пользователь не попросил другой режим.
- Давать небольшую задачу с контрактом, тестами, критериями готовности и типичными ошибками.
- Можно создавать build scripts, шаблоны, фикстуры и тестовую инфраструктуру по запросу.
  Не реализовывать OrderBook или целый этап без прямого запроса на реализацию.
- Review: сначала correctness, затем сложность и allocations, затем стиль.
  Не переписывать решение пользователя целиком.
- После review — тестирование, краткое закрепление выводов; benchmark/profiling только по этапу.
- Записывать выводы в docs/learning-log.md. Переходить к следующему шагу только по согласию пользователя.
- Отвечать на русском с обычными английскими technical terms, без эмодзи.
  На запрос только о теории не выводить код.

## Текущий этап и контракты

- LLT-002 завершён по решению пользователя 17 октября 2026. HashMap — основной
  baseline, fastutil — сохранённый эксперимент. Не продолжать CPU profiling,
  hardware counters или capacity/load-factor матрицы без нового запроса.
- LLT-001: один инструмент, один поток, public L3 market-data book reconstruction.
- LLT-001.1 остаётся только самостоятельной реализацией Side и immutable Order и их unit tests.
  Ровно четыре компонента: long orderId, Side side, long priceTicks, long remainingQuantity.
  Локальные инварианты: orderId > 0, side != null, priceTicks > 0, remainingQuantity > 0.
  Для null — NullPointerException, для неположительных чисел — IllegalArgumentException.
  Никаких методов изменения количества, событий или книги в этом шаге.
- Контракт orderId > 0 реализован в конструкторе Order и проверен OrderTest.
  Текущее решение создано Codex по прямому запросу, не считать его самостоятельной работой учащегося.
- Внешние события изменяют публичный стакан. Matching и own-order management — отдельные задачи.
  Crossed/locked book не запускает самостоятельные исполнения.
- Следовать точной семантике ADD, EXECUTE, CANCEL_PARTIAL, DELETE, REPLACE из docs/project-guide.md.
- EXECUTE: 0 < quantity <= remainingQuantity; при нуле удалить. CANCEL_PARTIAL:
  0 < quantity < remainingQuantity; полное снятие — DELETE. REPLACE сохраняет сторону,
  получает новый FIFO-приоритет и свободный положительный ID, отличный от старого.
  Это учебные правила, не универсальные правила бирж.
- Для каждой фичи разбирать инварианты, edge cases, сложность и thread-safety контракт.
  Ошибки не должны оставлять частично изменённое состояние; REPLACE атомарен на уровне API.
- Не создавать пустые будущие модули, ненужные зависимости, enterprise-слои, потоки или сеть.
- Correctness before latency: не измерять и не оптимизировать до завершения correctness baseline.
- Не добавлять секреты, credentials и лицензированные рыночные данные.

## Pragmatic DDD и DOD

- Единственный начальный Bounded Context — Market Data Reconstruction. DDD задаёт границы,
  общий язык, ответственность и инварианты; DOD — внутреннее представление; Low-Latency
  Engineering — требования к производительности и проверку гипотез измерениями.
- OrderBook — Aggregate Root, единственная граница изменения состояния книги. PriceLevel,
  ID-индекс и FIFO принадлежат ему; не выдавать наружу mutable nodes/коллекции.
- Внешние изменения OrderBook выполняются только через public apply(BookEvent). Методы
  add/remove/execute/cancelPartial/replace приватные; публичные запросы не меняют состояние.
- Order — immutable snapshot заявки. Доменная identity — orderId, record equals() сравнивает
  все компоненты. Не подменять identity равенством snapshots и не менять equals() на ID-only.
- Разделять локальные проверки Order и контекстные проверки OrderBook: уникальность активных ID,
  допустимость события, согласованность индекса/уровней/агрегатов, FIFO и best prices.
- BookEvent — внешнее нормализованное exchange/feed event, не автоматически внутреннее Domain Event.
  Применять EXECUTE именно к указанному ID. Внутренний event bus сейчас не требуется.
- Domain-код не зависит от транспорта, сериализации, UI и адаптеров. ReconstructionEngine
  выделять только при необходимости application orchestration, без дублирования правил книги.
- Пакет org.hft.orderbook сохраняется. Не создавать пустые domain/application/infrastructure
  пакеты или Gradle-модули по слоям; ответственность модулей описана в docs/architecture/repository-layout.md.
- Не вводить обязательные interfaces/factories/repositories/services, CQRS/event-sourcing framework,
  DI, Spring, REST, БД или микросервисы ради DDD.
- Эволюция: читаемый immutable/object baseline → correctness tests → JMH и применимый E2E baseline →
  JFR/async-profiler → анализ allocations/GC/locality → сравнение mutable/preallocated/array-based
  версий. Сохранять доменную семантику, результаты replay и инварианты. Не считать records
  заранее медленными, а массивы быстрыми; оценивать aliasing, lifetime и стоимость snapshots.

## Измерения и последующие этапы

- Отделять документированные факты, гипотезы и локально измеренные результаты.
- Не выдумывать latency/throughput targets или ускорения; не менять JVM flags без гипотезы.
- При performance-изменениях задавать гипотезу, эксперимент, ожидаемые наблюдения и критерий отказа.
- Для concurrency объяснять happens-before; JCStress — свидетельство, не формальное доказательство.

## Сборка

- Gradle Kotlin DSL и Wrapper; основной Java-модуль торговой системы — trading-system.
  По прямому запросу создан отдельный memory-layout-lab: Java21, jol-core0.17,
  только object-layout specimens; его Order не является доменным Order record.
- Java toolchain 21, JUnit Jupiter; основной OrderBook использует HashMap, в trading-labs/main
  dependency Disruptor 4.0.0 используется прикладным pipeline `org.hft.marketdata`
  (LLT-010.1); domain/orderbook от него не зависит. Fastutil 8.5.18 — только отдельная experimentalBook configuration
  для сохранённого primitive-long ID-index.
  По прямому запросу Agrona 2.6.1 подключена в trading-labs/main для `org.hft.marketdata.agrona`:
  binary MPSC channel и service с одним consumer; Agrona lab/tests используют тот же канал.
  PriceLevel и ценовые TreeMap пока не менять; результаты — docs/benchmarks/2026-10-17-orderbook-fastutil.md.
- LLT-002.5: JMH по умолчанию использует основной boxed baseline. Эксперимент собирается
  отдельно (`compilePrimitiveBook`), те же тесты — `testPrimitiveBook`; выбор JMH —
  `-PjmhBookVariant=boxed|primitive`. `compileBoxedBook`/`testBoxedBook` сохранены для
  исторического snapshot. Production sources между A/B не переключать. Результаты —
  docs/benchmarks/2026-10-17-orderbook-investigation.md; CPU-причина регрессии не доказана.
- JMH 1.37 подключён только в benchmark source sets (jmh/sbeJmh). Задача :trading-labs:bookJmh запускается
  отдельно от test/build, с GC profiler и выводом в jmh.txt/results.json; параметры и единицы — docs/project-guide.md §8.
  Не запускать unit tests/другие нагрузки одновременно с benchmark; не выдавать array-sum за latency книги.
- Проверка: `./gradlew clean build` (Windows: `.\gradlew.bat clean build`).
- OrderTest, PriceLevelTest, OrderBookTest, OrderBookModelTest и BookSnapshotTest реализованы.
  OrderBook применяет пять типов BookEvent; snapshot(depth) возвращает неизменяемые уровни
  каждой стороны от лучшей цены с FIFO; checksum() — SHA-256 полного canonical state v1.
  См. docs/project-guide.md §7.7–7.8. Переход к следующему этапу только по согласию пользователя.

## Организация репозитория (12 ноября 2026)

- `trading-system`: самостоятельная runnable система со своими runtime components и
  system integration/scheduler tests. Domain остаётся JDK-only; Netty/Jackson в application runtime
  разрешены новым ТЗ LLT-025.1 от 14 ноября 2026. Imports org.hft.experiments запрещены.
  Здесь нет учебных demos/fixtures/component suites/JMH/A-B. Код системы не зависит от labs.
- `trading-labs`: все завершённые учебные implementations, unit/component suites,
  fixtures, demos, book A/B/JMH и concurrency/JVM/transport experiments.
  Учебные trading packages — org.hft.experiments.*, включая org.hft.experiments.orderbook.
  Labs не зависят от trading-system и не компилируют её sources/jar/tests.
- Системная книга сохраняет org.hft.orderbook; учебная книга использует собственный lab namespace.
  Перенос результата lab в систему — отдельная согласованная задача, без shared source roots,
  symlinks, автоматической синхронизации, project dependencies или использования system jar из labs.
  Самостоятельные версии могут развиваться по-разному; изменения системы не переписывают историю labs.
- orders системы содержит OwnOrder/OrderCommand/OrderReport/OrderUpdate, lifecycle и journal;
  не зависит от orderentry. FIX/OUCH parsing/encoding — только в system orderentry.
  Учебные FIX simulator/mock exchange принадлежат labs, не system examples.
- Book benchmarks/A-B — trading-labs/gradle/book-benchmarks.gradle.kts, task bookJmh.
  Новые system run reports — docs/experiments/trading-system/<дата>-<run>.
- `memory-layout-lab`: JOL и event-storage упражнения; spscLayout читает учебную queue из labs.
- Gradle-модулей три. System/labs используют свои стандартные main/test roots.
  verifyIsolation включён в check обоих модулей и запрещает project dependencies,
  source roots/classpaths вне владельца. Пустые compatibility modules не добавлять.
- Конфиги удалённых из активной сборки trading-orderbook/trading-market-data сохранены
  в docs/archive/2026-11-12-project-structure; не подключать этот архив как Gradle project.
- Актуальные paths/commands — docs/architecture/repository-layout.md. Старые reports могут
  показывать историческую структуру. Изменения структуры выполнены по прямому запросу пользователя.
- Архивные run directories, raw results, source snapshots и checksum manifests не переписывать.
- SBE/Aeron source sets сохраняют Agrona 2.4.0, main quote channel — 2.6.1;
  verifySbeDependencies проверяет effective classpaths. Не объединять их без отдельной задачи.

## LLT-025.1 — новое ТЗ 14 ноября 2026

- Основной application runtime: один Netty NIO EventLoop для WSS/HTTPS, routing, L2 state и SHADOW strategy.
- Несколько инструментов — отдельные InstrumentContext, общий owner; не создавать queues/threads/JVM per symbol.
- FIXTURE_REPLAY по умолчанию; LIVE_READ_ONLY включается явно, только публичные Binance market-data endpoints.
- Никаких реальных orders/API keys/reservations/own fills в live. Переиспользовать InventoryAwareStrategy.
- Binance diff depth — L2 aggregate SET quantity, zero deletes; не создавать фиктивные L3 IDs.
- Metadata, snapshot bootstrap, U/u continuity, generation guards, bounded buffers/retries и freshness обязательны.
- Старый queued runtime и RuntimeSpsc/RuntimeMpsc сохранены только для explicit offline simulation/legacy replay tests.
- Main class: org.hft.engine.cli.TradingEngineMain; --mode=simulation выбирает прежний offline scenario.
- Netty4.2.20.Final/Jackson2.20.2 разрешены новым ТЗ; прежнее ограничение JDK-only main заменено для application runtime.
- Текущий контракт и результат LIVE validation: docs/experiments/trading-system/2026-11-14-netty-runtime/README.md.
- Roadmap v1.0 не менять; JMH/масштабная оптимизация в этой лабораторной не выполняются.

## LLT-025.2 — venue adapters и paper execution, 14 ноября 2026

- Текущее application: TradingApplication, default FIXTURE_PAPER; LIVE_PAPER/LIVE_SHADOW явно.
- Ровно одна venue в процессе: Coinbase Exchange L3, Binance Spot L2 или Bybit Spot L2; symbols из config.
- Один Netty owner для всех mutable market/trading/paper operations, без новых SPSC/MPSC.
- Paper orders/fills отделены от authoritative public books и помечены SIMULATED.
- Переиспользовать текущие QuoteManager/Risk/Gateway/tracker/accounting/MatchingEngine; их checks сохранять.
- Пользователь разрешил credentials исключительно для market data после реального Coinbase auth reject.
  Exchange key/secret/passphrase читать только из environment, не логировать и не хранить в repo.
  Real order-entry запрещён; ключа пока нет, successful authenticated LIVE не заявлять.
- Подробности/ограничения: docs/experiments/trading-system/2026-11-14-paper-runtime/README.md.

- По запросу «добавь ещё Bybit» добавлен public BYBIT_SPOT: full L2, exact REST/WS (seq,u)
  anchor, consecutive u, reset u=1 с fresh metadata; seq не обязан быть последовательным.
  API key Bybit не нужен. Не выдавать агрегированную книгу за L3 и не подключать order-entry.
  Контракт: docs/experiments/trading-system/2026-11-14-bybit-runtime/README.md.
