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

- Gradle Kotlin DSL и Wrapper; основной предметный Java-модуль — trading-orderbook.
  По прямому запросу создан отдельный memory-layout-lab: Java21, jol-core0.17,
  только object-layout specimens; его Order не является доменным Order record.
- Java toolchain 21, JUnit Jupiter; основной OrderBook использует HashMap, в trading-market-data production
  dependency Disruptor 4.0.0 используется прикладным pipeline `org.hft.marketdata`
  (LLT-010.1); domain/orderbook от него не зависит. Fastutil 8.5.18 — только отдельная experimentalBook configuration
  для сохранённого primitive-long ID-index.
  По прямому запросу Agrona 2.6.1 подключена в trading-market-data/main для `org.hft.marketdata.agrona`:
  binary MPSC channel и service с одним consumer; Agrona lab/tests используют тот же канал.
  PriceLevel и ценовые TreeMap пока не менять; результаты — docs/benchmarks/2026-10-17-orderbook-fastutil.md.
- LLT-002.5: JMH по умолчанию использует основной boxed baseline. Эксперимент собирается
  отдельно (`compilePrimitiveBook`), те же тесты — `testPrimitiveBook`; выбор JMH —
  `-PjmhBookVariant=boxed|primitive`. `compileBoxedBook`/`testBoxedBook` сохранены для
  исторического snapshot. Production sources между A/B не переключать. Результаты —
  docs/benchmarks/2026-10-17-orderbook-investigation.md; CPU-причина регрессии не доказана.
- JMH 1.37 подключён только в benchmark source sets (jmh/sbeJmh). Задача :trading-orderbook:jmh запускается
  отдельно от test/build, с GC profiler и выводом в jmh.txt/results.json; параметры и единицы — docs/project-guide.md §8.
  Не запускать unit tests/другие нагрузки одновременно с benchmark; не выдавать array-sum за latency книги.
- Проверка: `./gradlew clean build` (Windows: `.\gradlew.bat clean build`).
- OrderTest, PriceLevelTest, OrderBookTest, OrderBookModelTest и BookSnapshotTest реализованы.
  OrderBook применяет пять типов BookEvent; snapshot(depth) возвращает неизменяемые уровни
  каждой стороны от лучшей цены с FIFO; checksum() — SHA-256 полного canonical state v1.
  См. docs/project-guide.md §7.7–7.8. Переход к следующему этапу только по согласию пользователя.

## Организация репозитория (9 ноября 2026)

- `trading-orderbook`: только книга, её tests/JMH и сохранённые book A/B варианты.
- `trading-market-data`: очереди `org.hft.concurrent`, Disruptor/Agrona pipelines и tests.
- `trading-labs`: темы `concurrency`, `jvm`, `transport`; build scripts разделены в `gradle/`.
- `memory-layout-lab`: JOL и event-storage упражнения; layout очереди использует trading-market-data.
- Основные модули не зависят от labs. Пакеты и бизнес-семантику при переносе не менять.
- В docs/architecture/repository-layout.md — владельцы задач и совместимость старых команд.
- Архивные run directories, raw results, source snapshots и checksum manifests не переписывать.
- SBE/Aeron source sets сохраняют Agrona 2.4.0, main quote channel — 2.6.1;
  verifySbeDependencies проверяет effective classpaths. Не объединять их без отдельной задачи.
