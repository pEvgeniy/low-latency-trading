> Полное руководство: контракты книги (§7), методика измерений (§8), формат обучения (§9).

Текущая структура проекта (12 ноября 2026): три модуля — trading-system,
trading-labs, memory-layout-lab. System и labs независимы: завершённые учебные sources/tests/demos/benchmarks находятся
в trading-labs, у trading-system собственные runtime components и E2E tests. [Актуальная карта](architecture/repository-layout.md)
имеет приоритет над историческими описаниями каталогов в записях пройденных labs.
> [Главная страница](../README.md) · [Карта документации](README.md) · [Структура](architecture/repository-layout.md)
> Команды в исторических отчётах отражают структуру на момент измерения. Актуальные владельцы задач — в карте структуры.

# Java Low-Latency Trading Systems Lab

> Учебный проект для перехода из Senior Java Backend в **Java Low-Latency / Electronic Trading / Trading Infrastructure Engineering**.
>
> **Формат:** теория → самостоятельная реализация → тесты → измерения → профилирование → обоснованная оптимизация. **Codex — наставник и reviewer, а не автор всего проекта.**
>
> **Статус:** LLT-001 и LLT-002 завершены в согласованном объёме. Реализованы книга, snapshot/checksum и correctness tests; сохранены JMH/JFR и A/B-исследование. **HashMap — основной baseline, fastutil — экспериментальный вариант.** Дата пересмотра: **17 октября 2026**. Дальнейшее профилирование и следующий этап отдельно согласуются.

## 1. Цель и границы

Мы строим в Java **детерминированный симулятор обработки рыночных данных и торговых заявок**, а не бот для реальной торговли, не готовую биржу и не прибыльную стратегию. Результат — проверяемый GitHub-проект и практическое понимание архитектуры и производительности Java trading systems.

**Изучаем:**

- **Core Java/JVM:** JIT, escape analysis, object layout, GC, safepoints, allocation profiling;
- **Concurrency:** Java Memory Model (JMM), happens-before, release/acquire, `VarHandle`, CAS, SPSC ring buffer, false sharing, backpressure;
- **Linux/CPU:** cache locality, branch prediction, scheduling, CPU affinity, NUMA, `perf`, JFR, async-profiler;
- **Measurement:** JMH, throughput, service time, queueing delay, end-to-end latency, p50/p99/p99.9, HdrHistogram, coordinated omission;
- **Trading domain:** public order book / market-data feed, sequence numbers, gap recovery, own-order state machine, pre-trade risk checks, deterministic replay;
- **Architecture:** Pragmatic DDD для доменных границ, языка и инвариантов; DOD для внутреннего представления данных; Low-Latency Engineering для измерения и проверки performance-гипотез;
- **Protocols/libraries (позже):** Agrona, SBE, Aeron, реальные спецификации Nasdaq TotalView-ITCH / OUCH и основы FIX.

**Не делаем:** реальную торговлю, подключение брокерского аккаунта, финансовые рекомендации, оптимизацию доходности стратегии, написание всех компонентов за один запрос.

**Корректное позиционирование:** Java распространена в low-latency trading / electronic trading и ряде HFT-систем. Не всякая HFT-фирма использует Java в самом быстром контуре: в некоторых командах применяют C++, FPGA и другой стек. Этот проект прежде всего готовит к **Java Trading Systems / Trading Infrastructure / Market Data Engineer**.

## 2. Архитектура: два разных типа заявок

**Принципиально важно не смешивать:**

1. **Public market-data book** — реконструированное состояние *чужих* видимых рыночных заявок по событиям feed. Здесь операции `ADD`, `CANCEL_PARTIAL`, `DELETE`, `EXECUTE`, `REPLACE` **только применяют внешние события**. Это **не matching engine**: сам стакан не решает, какие заявки исполняются.
2. **Own order management** — *собственные* заявки демонстрационной стратегии, которые отправляются в simulated order gateway, получают ACK/REJECT/PARTIAL_FILL/FILL/CANCEL_ACK и учитываются в риск-лимитах. Их состояние нельзя автоматически отождествлять с публичными `orderId` в рыночном стакане.

Архитектура разрабатывается постепенно:

```text
        Market Data Generator / Captured Replay
                       |
           Feed Framing / Sequence Check
                       |
                Decoder (later)
                       |
             SPSC Queue (later)
                       |
       SINGLE-WRITER TRADING EVENT LOOP
                       |
            Public L3 Order Book
                       |
        Simple Observation / Signal
                       |
        Own-order Pre-trade Risk
                       |
           Simulated Order Gateway
                       |
          ACK / REJECT / FILL events
                       |
       Own-order State + Position Updates

Side components: event journal / replay, profiler, benchmarks,
                 assertions, snapshots, diagnostics.
```

Это **логические блоки внутри приложения**, а не набор Spring-микросервисов. Сначала всё работает **однопоточно и синхронно**; ввод потоков, сети и бинарных протоколов — отдельные эксперименты, а не самоцель. Для первой версии используем **один инструмент** (одна книга заявок). Мультиинструментальность и реальный feed — поздние задачи.

### 2.1. Pragmatic DDD: границы и ответственность

**DDD определяет доменные границы, терминологию, ответственность и инварианты; DOD определяет эффективное внутреннее представление данных; Low-Latency Engineering определяет требования к производительности и способы её измерения.** Конкретные performance targets не выдумываем: сначала фиксируем workload и границы измерения.

Начальный и единственный Bounded Context — **Market Data Reconstruction**: реконструкция публичного L3 стакана одного инструмента из упорядоченных внешних событий. Это не matching engine, не OMS и не реальная стратегия. Own-order simulation на LLT-005 — будущее отдельное доменное расширение; оно не входит в текущий context. Архитектурная схема выше показывает перспективу roadmap, а не состав первого этапа.

Ubiquitous Language закрепляем в контрактах, коде и тестах: видимая заявка, остаток, сторона, цена в ticks, уровень, FIFO, исполнение, частичная отмена, удаление и замена. Слово «отмена» без уточнения не должно скрывать различие CANCEL_PARTIAL и DELETE.

| Понятие | Ответственность |
|---|---|
| `OrderBook` | Aggregate Root: единственная граница изменения состояния книги; контролирует события и инварианты всей книги |
| `Order` | Immutable snapshot состояния заявки с идентичностью по `orderId`; проверяет локальные инварианты |
| `Side` | `BUY` или `SELL` |
| `PriceLevel` | Внутреннее состояние уровня `(side, priceTicks)`, объём и FIFO; меняется под контролем книги |
| `BookEvent` | Нормализованное входное событие внешнего feed, описывающее уже произошедшее изменение |
| `ReconstructionEngine` | Application orchestration только при необходимости: связывает приём, применение и replay, не дублирует правила книги |

**Entity identity vs value equality:** два snapshot `Order` с одним `orderId` и разными остатками относятся к одной доменной заявке, но не равны через record `equals()`: он сравнивает все четыре компонента. Record не переопределяем ради равенства только по ID; индекс активных заявок строится по ID. Повторное использование ID после удаления — новый жизненный цикл, а не продолжение старого snapshot.

`BookEvent` не является автоматически внутренним Domain Event. Exchange event сообщает внешний факт, который нужно применить к указанному ID. Внутреннее Domain Event означало бы факт, опубликованный самой доменной моделью; отдельный event bus и такие события сейчас не нужны. Replay внешних событий также не означает необходимость внедрять event-sourcing framework или persistence.

Наружу не выдаём изменяемые nodes, списки или коллекции книги. Immutable `Order` может служить snapshot, а владение внутренним состоянием остаётся у Aggregate Root. На этапе LLT-001 все изменения выполняются последовательно одним потоком.

### 2.2. Эволюция представления: от объектного baseline к DOD

1. Читаемая объектная модель с immutable `Order`, явными контрактами и простыми структурами книги.
2. Детерминированные unit/model-based tests, инварианты и проверка отсутствия частичной мутации.
3. Измерение baseline: JMH на LLT-002; end-to-end latency с явными границами пути — по мере появления pipeline, полный контур на LLT-006. До оптимизации соответствующего пути нужен его baseline.
4. Профилирование JFR / async-profiler; исследование allocation rate, GC, CPU cache locality.
5. На LLT-004 сравнение объектной реализации с mutable, preallocated и array-based представлениями на одинаковом workload.
6. Замена внутренних структур только при сохранении наблюдаемой доменной семантики и подтверждении результата тестами и измерениями.

Immutable records не объявляем заранее медленными, массивы — быстрыми. Каждая версия проверяется на одном потоке событий и одинаковых snapshots/checksums. У mutable/preallocated решений отдельно оцениваем владение, aliasing, время жизни данных и стоимость получения immutable snapshots. DDD не требует отдельного Java-объекта для каждого понятия в hot path; DOD не отменяет инварианты Aggregate Root.

Используем общий язык, bounded context, identity и границу aggregate. **Сейчас исключены:** интерфейсы для каждого класса, обязательные factories/repositories/domain services, DI-контейнер, CQRS/event-sourcing framework, отдельные микросервисы и модули по слоям. Абстракцию добавляем для конкретной задачи и проверяем её стоимость в hot path.

## 3. Инженерные принципы

1. **Correctness before latency.** Нельзя ускорять некорректную реализацию.
2. **Baseline before optimization.** До первого обоснованного измерения не вводить off-heap, exotic GC flags или сложную lock-free архитектуру.
3. **Single writer first.** Внутри движка один поток владеет изменяемым состоянием. Сетевые потоки могут публиковать *сообщения*, но не изменяют стакан напрямую.
4. **Explicit message semantics.** Частичная отмена (`CANCEL_PARTIAL`), полное удаление (`DELETE`) и исполнение (`EXECUTE`) — разные события.
5. **Determinism.** Один и тот же упорядоченный поток событий и фиксированные параметры дают одинаковое финальное состояние и checksum. Виртуальное время не зависит от wall clock.
6. **Backpressure is a design decision.** Нельзя молча терять данные при заполнении очереди. Политика должна быть явной; для market data потеря/разрыв последовательности переводит книгу в `STALE` и требует recovery.
7. **Performance is a distribution, not one number.** Нужны throughput, percentiles, max и описание режима нагрузки.
8. **Comparability.** Сравнивать алгоритмы на одинаковых валидных входных событиях с одинаковыми результатами; учитывать стоимость генерации workload.
9. **No misleading claims.** Никаких «1 млн msg/s», «zero-GC» и «5 µs» без выполненных измерений, окружения и объяснения границ измеряемого участка.
10. **Production safety habits.** Проверки лимитов, отказоустойчивость, диагностируемость, восстановление и корректность важны не меньше скорости.
11. **No unnecessary framework overhead on the hot path.** Spring/ORM/JSON/Kafka — не запрещены во всей индустрии, но в этом учебном критическом контуре их нет.
12. **Measure both costs and trade-offs.** Busy spin может снизить latency, но увеличивает потребление CPU; off-heap может сократить GC-нагрузку, но усложняет владение памятью.
13. **Domain first.** Правила реконструкции не зависят от транспорта, сериализации, UI и внешней инфраструктуры; адаптеры преобразуют внешние данные в согласованный контракт книги.
14. **Explicit invariants.** Локальная валидность snapshot заявки отделена от уникальности ID, корректности переходов и согласованности состояния всей книги. Проверки выполняются до мутации.
15. **Minimal abstractions.** Пакеты и DDD-термины обозначают ответственность; интерфейсы, factories, services и слои появляются только при практической необходимости.

## 4. Технологический стек (не подключать сразу всё)

| Этап | Технологии | Причина |
|---|---|---|
| 1 | Java 21, Gradle Kotlin DSL, Gradle Wrapper, JUnit Jupiter | Простая воспроизводимая база |
| 2 | JMH (отдельный benchmark source set / module), JFR, async-profiler | Измерять и находить причины задержек |
| 3 | `VarHandle`, `Thread.onSpinWait()`, **JCStress** | Concurrency с проверкой JMM |
| 4 | Agrona, primitive arrays / reusable buffers | Изучить allocation/layout/caches |
| 5 | HdrHistogram, deterministic replay, checksums | Измерить реальный event-processing path |
| 6 | SBE, Aeron **при доказанной необходимости**, ITCH / OUCH / FIX — как спецификации | Binary messaging и exchange connectivity |

Для разработки пригодна IntelliJ IDEA на Windows; **Linux предпочтителен для итоговых замеров**. WSL2 допустим для разработки и начальных экспериментов, но microsecond-latency в виртуализованной среде не выдавать за характеристики выделенного bare-metal сервера. Используем совместимый с Java 21 Gradle Wrapper (Gradle **8.5+** поддерживает запуск на JDK 21); точную актуальную версию перед созданием проекта проверить по официальной compatibility matrix, зафиксировать wrapper и checksum.

Виртуальные потоки Java 21 полезны для других задач, но **не считаем их автоматически лучшим выбором** для busy-spin low-latency event loop. Это отдельная тема сравнительного исследования.

## 5. Структура репозитория

| Модуль | Ответственность |
|---|---|
| `trading-system` | Самостоятельная система, её runtime components и E2E/scheduler tests |
| `trading-labs` | Все учебные implementations, unit/component tests, demos, fixtures, JMH/A-B и experiments |
| `memory-layout-lab` | JOL specimens, event stores и их benchmarks |

[Карта исходников и сборки](architecture/repository-layout.md). System/labs не имеют
общих sources, project dependencies или пересекающихся class names. У каждого свои
main/test roots. System org.hft.orderbook и lab org.hft.experiments.orderbook — отдельные
версии. Перенос изученного решения в систему — отдельная согласованная задача.
verifyIsolation защищает эти границы в check. Memory layout использует только учебную queue.

JOL: `.\gradlew.bat :memory-layout-lab:run --console=plain`.
Layout SPSC: `.\gradlew.bat :memory-layout-lab:spscLayout`;
варианты: `spscContendedLayout` / `spscContendedLayoutRestricted` того же модуля.
[Существующие результаты JOL](experiments/memory-layout/README.md).

## 6. Roadmap: инженерные компетенции и exit criteria

Сохранённый план обучения: [Java Low-Latency / HFT Roadmap v1.0](Java_Low_Latency_HFT_Roadmap_v1.0.md).
Копия исходного документа от 24 октября 2026 года; статусы в нём сохранены без изменений.

### Этап 1. LLT-001 — Correct Order Book (ориентир: 1–2 недели)

**Теория:** биржевой стакан L3 vs агрегированный L2; bid/ask, price-time priority; структуры `TreeMap`, `HashMap`, двусвязные списки; инварианты и тестирование на примерах.

**DDD вместе с практикой:** Ubiquitous Language; identity vs record equality; OrderBook как Aggregate Root; разделение инвариантов заявки и книги; exchange events vs внутренние Domain Events; детерминированное восстановление. Первый шаг **LLT-001.1** — только самостоятельная реализация `Side` и immutable `Order` (контракт в §7.5), без книги и событий.

**Реализация:** однопоточный *public book reconstruction* из последовательности учебных feed events: `ADD`, `EXECUTE`, `CANCEL_PARTIAL`, `DELETE`, `REPLACE`, `bestBid`, `bestAsk`, объём уровня, snapshot.

**Exit:** детерминированные тесты, обработка ошибок без частичной мутации, модельный reference checker, объяснённая сложность операций и зафиксированная политика ID.

### Этап 2. LLT-002 — Baseline & JVM Measurements (1–2 недели)

**Теория:** warmup, JIT, dead-code elimination, allocation rate, GC, safepoints; JMH mode throughput / average time / sample time; проблемы microbenchmarking.

**Архитектурный фокус:** измерить стоимость объектного baseline, создания snapshots и нужных абстракций hot path без изменения доменной семантики; изучить профили JFR / async-profiler до выбора DOD-оптимизаций.

**Реализация:** независимые JMH тесты ADD/EXECUTE/CANCEL/REPLACE и смеси операций, **подготовка входных данных вне измеряемого участка**. Нагрузочные данные реалистичны и не превращаются в тест одного `TreeMap.firstKey()`.

**Exit:** зафиксированы окружение, CPU/JDK/JVM flags, forks, warmup, измерения и профили; нет сравнения «среднее с p99» из разных условий.

### Этап 3. LLT-003 — Single Producer / Single Consumer (2 недели)

**Теория:** JMM, happens-before, publication, `VarHandle` acquire/release, visibility, false sharing, cache lines, bounded queues, idle strategy.

**Архитектурный фокус:** граница передачи сообщений и владения состоянием; consumer остаётся единственным writer книги. Передача mutable buffers требует явного lifetime-контракта и не разрешает producer менять Aggregate Root.

**Реализация:** собственный bounded SPSC ring buffer c power-of-two capacity, отдельные producer/consumer, явная `FULL`/`EMPTY` и политика overload. Затем сравнение с готовыми механизмами.

**Exit:** проверки порядка и отсутствия потерь/дубликатов при допустимой нагрузке, тесты wrap-around, shutdown, burst, slow consumer; **JCStress** для коротких многопоточных litmus/queue tests. Stress test не доказывает корректность сам по себе — дополнить рассуждением по JMM.

### Этап 4. LLT-004 — Memory / CPU Optimization (1–2 недели)

**Теория:** object layout, GC, locality, false sharing, branch predictability, preallocation, heap vs direct/off-heap memory.

**DDD + DOD:** сравнить immutable/object-based baseline с mutable/preallocated/array-based представлениями. Изменяется внутренний layout, а идентичность заявки, FIFO, атомарность ошибок и наблюдаемые результаты сохраняются. Выводы об allocations, GC и locality подтверждаются измерениями; усложнение модели тоже учитывается как стоимость.

**Реализация:** альтернативное хранение уровней/заявок, фиксированные buffer structures, Agrona. У всех версий — одинаковая семантика и проверка final state.

**Exit:** результаты до/после на одинаковых наборах данных; отмечены расходы памяти, сложность и возможное ухудшение tail latency.

### Этап 5. LLT-005 — Trading & Risk Simulation (2 недели)

**Теория:** разница между market-data orders и our own orders; lifecycle, ACK/REJECT/CANCEL, partial fills, position, notional limits, kill switch, virtual time.

**Доменные границы:** это будущее расширение за пределами Market Data Reconstruction. У собственных заявок отдельные идентификаторы, состояния и инварианты; не объединять их с публичным OrderBook в один aggregate.

**Реализация:** простая **демонстрационная** стратегия, отдельная машина состояний собственных заявок, simulated gateway, лимиты, детерминированное исполнение по явно выбранным правилам (без претензии на реалистичную fill-модель).

**Exit:** нет превышения лимитов; повторение входа даёт тот же output и position; обработаны duplicate/out-of-order gateway events по согласованному контракту; fail-closed там, где состояние неопределено.

### Этап 6. LLT-006 — Feed Protocols / Recovery / E2E (2–3 недели)

**Теория:** TCP, UDP multicast, message framing, snapshots, sequence gaps, FIX/ITCH/OUCH, SBE schemas, transport vs serialization, Aeron IPC/UDP.

**Архитектурный фокус:** infrastructure-адаптер декодирует протокол; application orchestration координирует sequence checking, replay и recovery, если её выделение оправдано. Domain-код не зависит от SBE/Aeron или wire format; нормализованный BookEvent сохраняет смысл внешнего события. Восстановленная книга должна совпадать с результатом детерминированного replay.

**Реализация:** сначала собственный минимальный binary feed **с честной пометкой «не ITCH»**. Отдельный extension — декодер ограниченного подмножества Nasdaq ITCH по официальной спецификации; SBE — **другой формат**, не «официальный кодек ITCH». При gap переводить book в `STALE`, не продолжать молча торговать на неполных данных. Добавить controlled replay/recovery.

**Exit:** интеграционные fault-injection тесты (дубликаты, пропуск sequence, reorder если применимо, повреждённый пакет, snapshot recovery), E2E latency от приёма события до реакции engine, separate queueing/processing timestamps, задокументированные ограничения эмуляции.

### Опциональный этап 7. Production realism

Crash/restart, journal + snapshot, sessions, observability вне hot path, risk kill switch, deployment, workload replay, one-way clock synchronization and timestamp limitations, performance regression checks. **Не обязательный MVP**.

**Сроки ориентировочные.** Уровень компетенции и выполненные выходные критерии важнее календарных недель.

## 7. LLT-001 — точное техническое задание на первую задачу

### 7.1. Что именно создаём

Однопоточную **Order-by-Order (L3) Market Data Order Book Reconstruction** для **одного инструмента**. Внешний учебный feed передаёт изменения публичных заявок. Это не собственный trading order management и не движок сопоставления ордеров. Нет автоматической сделки при `bestBid >= bestAsk`: пересечённое состояние в потоке мы диагностируем, но не «чиним» исполнением от себя.

### 7.2. События

| Событие | Семантика |
|---|---|
| `ADD(id, side, priceTicks, quantity)` | Новая видимая заявка, `quantity > 0` |
| `EXECUTE(id, quantity)` | Уменьшить остаток на исполненный объём; при нуле удалить |
| `CANCEL_PARTIAL(id, quantity)` | Снять **часть** объёма без исполнения: `0 < quantity < remainingQuantity`; полное снятие выполняет `DELETE` |
| `DELETE(id)` | Полностью удалить видимую заявку |
| `REPLACE(oldId, newId, priceTicks, quantity)` | Удалить старую, добавить с новым идентификатором и новой ценой/объёмом; учебное правило FIFO: замена получает **новый приоритет в очереди** |

`REPLACE` сохраняет `side` старой заявки; `newId > 0`, отличается от `oldId` и свободен среди активных заявок. Same-ID replace сейчас отклоняется. `EXECUTE` применяется именно к ID из внешнего события: реконструктор не выбирает другую заявку по FIFO. Во всех операциях данные валидируются **до** мутации. Синхронизацию, вероятностное исполнение и работу с несколькими символами отложить. Это учебные правила, а не универсальный контракт всех бирж.

### 7.3. Состояние и методы запросов

- локальные инварианты `Order`: `orderId: long > 0`, `side != null` (`BUY | SELL`), `priceTicks: long > 0`, `remainingQuantity: long > 0`;
- `orderId` уникален среди **активных** заявок **в рамках одного инструмента**; проверяет OrderBook, не конструктор Order. Допускаем повторное использование после удаления (учебная политика, не универсальное правило бирж);
- для price level: общий положительный объём, FIFO-порядок оставшихся заявок;
- запросы `bestBid()` = максимальная цена BUY, `bestAsk()` = минимальная цена SELL, `levelQuantity(side, priceTicks)`, `snapshot(depth)` / эквивалент;
- пустая сторона возвращает **отсутствие значения**, а не `0` или `Long.MAX_VALUE`;
- переполнение `long` для суммарных объёмов отклоняется заранее; `EXECUTE`: `0 < quantity <= remainingQuantity`, `CANCEL_PARTIAL`: `0 < quantity < remainingQuantity`;
- политика ошибок: **явный exception или typed result**; после ошибки книга не меняется;
- при полном удалении заявки удаляются её индекс, связь со списком, пустой уровень;
- `REPLACE` атомарен на уровне однопоточного API: при невалидном новом состоянии старая заявка остаётся;
- допускаем crossed/locked book как наблюдаемые состояния feed; не считаем их автоматическим поводом для matching.

OrderBook контролирует согласованность всех представлений: каждая активная заявка есть в ID-индексе и ровно одном уровне соответствующих стороны и цены; агрегат равен сумме положительных остатков. При частичном EXECUTE/CANCEL_PARTIAL FIFO сохраняется, при REPLACE обновляется; best bid/ask соответствуют крайним ценам непустых сторон. Изменения внутренних структур обходить через публичные mutable-ссылки нельзя.

**Baseline data structures:** `NavigableMap<Long, PriceLevel>` для каждой стороны, `HashMap<Long, OrderNode>` для поиска по ID, двусвязный список в каждом ценовом уровне. Ожидаемая сложность: lookup по ID — O(1) *в среднем*; вставка/удаление уровня — O(log P), где `P` число активных ценовых уровней; удаление известного node из двусвязного списка — O(1); best price в TreeMap — O(log P) в общем случае. **Не утверждать O(1) для всей операции ADD/DELETE.**

### 7.4. Тесты и Definition of Done

Минимальные тесты:

- пустой стакан; best bid/ask; уровень из 1 и нескольких заявок;
- множество уровней с двух сторон; корректный aggregate quantity;
- FIFO после ADD / частичного EXECUTE / CANCEL_PARTIAL;
- DELETE первого/среднего/последнего узла; удаление пустого уровня;
- частичное и полное EXECUTE; CANCEL_PARTIAL строго меньше остатка; полная отмена через DELETE;
- REPLACE с изменением цены/объёма, нового ID и FIFO position;
- неизвестный ID, повторный active ID, zero/negative IDs/quantities/prices;
- EXECUTE больше остатка; CANCEL_PARTIAL равный остатку или больше него; переполнение агрегации;
- невалидная замена не оставляет книгу изменённой;
- серии событий с фиксированным seed и сопоставление со **второй простой независимой reference-моделью**, даже если она медленная;
- snapshot и стабильный checksum для deterministic replay.

**Definition of Done:** Gradle Wrapper собирает проект; unit + model-based tests проходят; контракты публичного API описаны; нет Spring/БД/сети/потоков; инварианты задокументированы; Codex сделал review; результаты и вопросы — в `docs/learning-log.md`. **Не измерять и не оптимизировать до завершения correctness baseline.**

**Ограничения модели:** настоящий ITCH содержит дополнительные поля и события, а правила order priority зависят от venue. Наш учебный контракт намеренно упрощён и не называется полной реализацией биржевого протокола. При переходе на ITCH читать конкретную спецификацию, а не подгонять её под учебные enum.

### 7.5. LLT-001.1 — Side и immutable Order

**Задача учащегося:** самостоятельно реализовать только enum `Side` (`BUY`, `SELL`) и immutable Java record `Order` с ровно четырьмя компонентами: `long orderId`, `Side side`, `long priceTicks`, `long remainingQuantity`. Проверки local invariants — в конструкторе: ID, цена и остаток строго положительны, side не null. Для null side — `NullPointerException`, для неположительных чисел — `IllegalArgumentException`.

В рамках шага — unit tests валидных данных, обеих сторон, null, нуля, отрицательных значений и границ `long`; понимание того, что record equality сравнивает все компоненты, а identity задаёт ID. Конструирование — O(1); неизменяемые primitive/enum компоненты не требуют синхронизации собственного состояния. Нет setters, методов изменения количества, OrderBook, PriceLevel, событий, Spring, Lombok и новых библиотек. Уникальность активных ID и суммирование объёмов этому шагу не принадлежат.

**Состояние реализации и изменение контракта 16 октября 2026:** по прямому запросу Codex создал Side, Order и OrderTest. Старый контракт разрешал любой long ID, а CANCEL_PARTIAL допускал уменьшение до нуля. Новый план требует `orderId > 0` и строго частичную отмену. По последующему прямому запросу ограничение ID реализовано в конструкторе Order, тесты приведены к контракту. Обработка CANCEL_PARTIAL реализована в OrderBook. LLT-001.1 остаётся узкой задачей самостоятельной реализации Side/Order и их проверки; наличие решения Codex не означает, что учащийся выполнил её самостоятельно.

### 7.6. PriceLevel — первая реализация на Collections

По прямому запросу реализован package-private `PriceLevel` в `org.hft.orderbook`: состояние уровня фиксированных side/priceTicks. Это внутренняя часть будущей книги; доступ к мутациям извне пакета закрыт. Реализация использует insertion-order `LinkedHashMap<Long, Order>` для FIFO и локального поиска по ID. Предложенные выше собственные nodes/двусвязные списки остаются вариантом для последующего сравнения, а не обязательной частью первого уровня.

- `add(Order)` добавляет в хвост; проверяет null, сторону, цену, дубликат и переполнение суммы до изменения состояния. Положительный ID гарантирует конструктор Order.
- `find(id)` возвращает `Optional<Order>`; отсутствующий ID — пустое значение.
- `reduce(id, quantity)` принимает величину уменьшения, `0 < quantity <= remainingQuantity`. При полном уменьшении удаляет заявку, при частичном сохраняет FIFO. Различие EXECUTE/CANCEL_PARTIAL проверяет будущий OrderBook: уровень не маршрутизирует события.
- `remove(id)` удаляет и возвращает заявку, сохраняя порядок остальных.
- `orders()` возвращает detached unmodifiable FIFO snapshot; `totalQuantity()` и `isEmpty()` — состояние уровня. Пустой уровень допустим, удаление его из книги — ответственность OrderBook.
- Неизвестный ID в reduce/remove — `NoSuchElementException`; недопустимые аргументы — `IllegalArgumentException`, null — `NullPointerException`, переполнение агрегата — `ArithmeticException`. Ошибки валидации не меняют состояние.

Lookup/add/reduce/remove — O(1) в среднем (add амортизированно); snapshot — O(n) по времени и дополнительной памяти. `totalQuantity`/`isEmpty` — O(1). Уровень не thread-safe: один writer, все обращения в однопоточном контуре. Partial reduce создаёт новый immutable Order, add использует boxed ID/map entry; это читаемый baseline без performance-утверждений.

### 7.7. OrderBook — первая итерация A/B/C

По прямому запросу реализован public `OrderBook` в существующем пакете. Aggregate Root владеет двумя `TreeMap<Long, PriceLevel>` с естественным порядком цен и глобальным `HashMap<Long, PriceLevel>` (ID → содержащий уровень). Поиск возвращает актуальный immutable Order из уровня, без второго хранилища snapshots.

- Этап A: управление добавлением и удалением заявок через события Add/Delete; публичные запросы `find(id)`, `bestBid()`, `bestAsk()`, `levelQuantity(side, priceTicks)`. Уникальность ID проверяется во всей книге; пустые уровни удаляются; удалённые ID можно использовать повторно. Пустая сторона возвращает OptionalLong.empty(), неизвестный ID в find — Optional.empty().
- Этап B: `apply(BookEvent)` — единственная публичная точка изменения состояния, маршрутизирующая sealed-набор внешних records Add, Execute, CancelPartial, Delete и Replace. Методы add/remove/execute/cancelPartial/replace приватные. Events — входные данные; валидация выполняется при apply по текущему состоянию. Это не внутренний event bus и не matching. Тесты изменяют книгу только через apply.
- REPLACE валидирует поля, свободный новый ID и итоговый агрегат до удаления старой заявки. При той же цене сначала вычитается старый остаток из расчётной суммы, затем проверяется добавление нового; фактическая новая заявка всегда получает хвост очереди. При ошибке поля, ID или переполнения старая заявка, FIFO и индекс сохраняются.
- `orders(side, priceTicks)` — detached immutable FIFO snapshot одного уровня для наблюдения и проверок. Общий snapshot(depth) и checksum добавлены по результатам финального review, см. §7.8.
- Этап C: тесты сторон/уровней, best prices, глобальных ID, FIFO, частичных/полных исполнений, строгой отмены, REPLACE на той же/другой цене, overflow и неизменности состояния при ошибках. Независимая list-модель и повторный replay проверяются после каждого события для трёх фиксированных seed.

Контракт ошибок: null — NullPointerException; невалидные значения и активные дубликаты ID — IllegalArgumentException; неизвестный ID при мутации — NoSuchElementException; переполнение суммы — ArithmeticException. Ошибки валидации не оставляют частичной мутации; гарантии отката после VM/resource failures не даются. Все обращения выполняются одним потоком, класс не thread-safe. Locked/crossed book сохраняется без matching.

Ожидаемый поиск по ID O(1); мутации с обращениями к дереву уровней O(log P), best bid/ask O(log P), FIFO snapshot уровня O(log P + n). Здесь P — число уровней стороны, n — число заявок запрошенного уровня. Immutable snapshots, boxed IDs и map entries — часть читаемого baseline, performance пока не измеряется. Новых Gradle-модулей, infrastructure-слоёв и зависимостей нет.

### 7.8. Snapshot, checksum и исправления финального review

`snapshot(int depth)` возвращает immutable `BookSnapshot`: списки bids и asks с максимум depth уровней **на каждой стороне**. BUY отсортирован по убыванию цены, SELL — по возрастанию; уровень содержит priceTicks, totalQuantity и все Order snapshots в FIFO. Depth=0 возвращает пустые списки, depth<0 — IllegalArgumentException. Integer.MAX_VALUE позволяет получить всю книгу. Все списки копируются и не изменяются вместе с книгой; изменяемые PriceLevel наружу не выдаются. Стоимость O(log P + L + N) времени и O(L + N) памяти для выбранных L уровней и N заявок; depth=0 — O(1).

`checksum()` возвращает SHA-256 полного состояния в виде 64 lowercase hex символов и не зависит от глубины ранее запрошенных snapshots. Канонический формат **v1** — последовательность 64-bit big-endian чисел: версия 1, затем сторона BUY (tag=1), затем SELL (tag=2). Для каждой стороны: tag и число уровней; для каждого уровня от лучшей цены: цена, агрегат, число заявок; для каждой заявки в FIFO: ID, side tag, цена и остаток. Нет enum ordinal/hashCode, wall clock или обхода HashMap в вычислении checksum. Одинаковое состояние с одинаковым FIFO даёт одинаковый checksum независимо от истории. Формат закреплён golden tests; менять его следует явно с версией. Hash equality не заменяет точного сравнения snapshots: коллизии теоретически возможны.

Checksum — диагностическая операция через полный snapshot с O(P + N) временем и памятью, не заявляется как hot-path оптимизация. Она использует только стандартную JDK и не меняет книгу.

Reference checker больше не использует Long.MAX_VALUE как отсутствие ask: ожидаемые цены вычисляются как OptionalLong min/max. Добавлены граничные тесты обеих сторон; генератор включает цены 1 и Long.MAX_VALUE. После каждого шага model-based replay сравниваются полные snapshots с независимой list-моделью и checksum двух книг. Негативные события дополнительно проверяют сохранение полного snapshot и checksum. Проверены depth, сортировка, FIFO, изоляция вложенных списков, поля заявок в checksum и независимость checksum от истории.

### 7.9. LLT-018.1 — интеграция сети и книги (correctness)

По прямому запросу Codex реализовал только часть A: synthetic SBE L3 feed →
Aeron IPC / UDP loopback → decoder/adapter → sequence validation → существующий
OrderBook. Single-thread вариант выполняет приём и книгу в одном receiver thread;
SPSC вариант передаёт immutable payload через адаптер текущей очереди в book thread.
Gap/duplicate/invalid event переводит реконструктор в DESYNCED без изменения книги
ошибочным событием; восстановления без согласованного snapshot/replay нет.
Реализованы finite drain, lifecycle deadlines и exact snapshot/checksum replay tests.
Отдельный schema 18 содержит все пять событий и newOrderId; старый schema 17 сохранён.

[Чистый код, wire contract, ownership и команды](../trading-labs/transport/book-pipeline/README.md).
Проверка: `:trading-labs:testBookPipeline`, demo: `:trading-labs:bookPipelineDemo`.
По следующему запросу пользователя части B/C вынесены в отдельный measurement
source set; [методика, runner и анализ](experiments/book-pipeline/README.md).
Читаемый correctness pipeline остаётся без instrumentation.
Локальная Windows серия: 80 fresh JVM, 8млн measured events, missing/unapplied=0,
exact snapshot/checksum equality. Clean build — 380 tests PASS.

### 7.10. LLT-018.2 — multicast и application recovery

По прямому запросу реализованы две correctness-части без новых benchmarks.
Multicast smoke предварительно проверяет выбранный IPv4-интерфейс и join группы,
затем один publisher отправляет10000 SBE frames двум независимым subscribers
с отдельными MediaDrivers/sockets. На текущем Windows Ethernet проверка PASS:
оба получили10000/10000 с sequence/full-field validation.

RecoveringBook использует текущий OrderBook: live gap замораживает active book,
full snapshot на S загружается в отдельную candidate через apply(Add), затем
применяется только непрерывный replay после S. Duplicates не применяются дважды;
repeat gap оставляет RECOVERING и требует явного restart. Promotion только после
достижения известного target без ошибок. Пропуск tail без внешнего watermark
не обнаруживается. Snapshot provider гарантирует full state/sequence/epoch;
application omission не имитирует UDP packet loss или transport retransmission.

[Код, контракты и команды](experiments/multicast-recovery/README.md),
[результаты](experiments/multicast-recovery/verification.md).
Clean build —392tests PASS; recovery full snapshot/FIFO/remaining amounts совпали
с direct replay. Последующие этапы не запускались.

### 7.11. LLT-019.1 — L3 → L2 projection и queue priority

По прямому запросу Codex добавил `L2Projection` в `trading-orderbook`, без новой книги
или matching engine. Создание: `new L2Projection(book.snapshot(Integer.MAX_VALUE))`.
Вход — валидный immutable `BookSnapshot` текущей книги; произвольные внешние snapshots
этот компонент не валидирует. Depth-limited вход ограничивает и область проекции.
Последующие события не меняют ранее созданную проекцию; для актуальных данных
нужно получить новый L3 snapshot и создать новую проекцию.

- `snapshot()` возвращает immutable L2: bids по убыванию цены, asks по возрастанию,
  поля уровня `priceTicks`, `totalQuantity`, `orderCount`. Объём пересчитывается
  суммированием remainingQuantity заявок с `Math.addExact`, не копируется из L3 aggregate.
- `snapshot().bestBid()/bestAsk()` возвращают OptionalLong, пустая сторона — absence.
  `spreadTicks()` = ask − bid; при отсутствии любой стороны — absence, locked = 0,
  crossed < 0. Положительные long цены гарантируют отсутствие overflow разности.
- `quantityAhead(orderId)` суммирует остатки строго перед ID в FIFO только его уровня
  и стороны. Голова — OptionalLong.of(0); отсутствующий ID — OptionalLong.empty().
  Более выгодные цены не входят в этот показатель. Это видимая очередь учебной
  модели, без оценки скрытого объёма или вероятности исполнения.
- FIFO сохраняется при partial EXECUTE/CANCEL_PARTIAL; REPLACE получает хвост.
  EXECUTE по-прежнему изменяет указанный feed ID, даже если он не голова очереди.

Детерминированный сценарий: B1/B2/B3 = IDs 1/2/3, A1/A2/A3 = 4/5/6,
BID = BUY, ASK = SELL. После 10 событий задания L2 best-first:
BUY 100: qty90/count2; SELL 101: qty50/count1, 102: qty40/count1.
Best bid100, ask101, spread1; quantity ahead B2 = 50, A2 = 0.

Создание проекции O(P + N) по времени и O(P) дополнительной памяти; сохранён
immutable L3 source O(P + N). Захват полного snapshot дополнительно стоит
O(P + N) времени/памяти. Запрос L2 snapshot/best/spread — O(1), quantityAhead —
O(P + N) времени и O(1) памяти. Все обращения к живой книге выполняет её один
владелец; готовая immutable проекция пригодна для безопасной публикации читателям.
Новых потоков, зависимостей и JMH нет.

Тесты: exact L2/L3 сценарий; независимые incremental deltas уровней сравниваются
с full L3 projection после каждого события; FIFO/REPLACE, приоритет цен, удаление
пустого уровня, invalid-event atomicity, empty/one-sided/locked/crossed и long bounds,
detached snapshots. Production incremental cache пока не реализован: сравнение
incremental/full относится к независимому test oracle. В `testBookPipeline`
проверяется неизменность L2/queue после gap и invalid event, состояния DESYNCED
и последующих событий. Sequence policy остаётся в существующем BookReconstructor.

Команды: `:trading-system:test`, `:trading-labs:testBookPipeline`, `clean build`.

### 7.12. LLT-020.1 — MoldUDP64 + ITCH 5.0 decoder/replay

По прямому запросу Codex реализовал byte-fixture лабораторную в изолированных
`itchLab/itchTest` source sets `trading-labs/transport/itch`. Runtime — только JDK
и существующий OrderBook; новые зависимости, сокеты, потоки и benchmarks не добавлены.

MoldUdp64Decoder проверяет весь20-byte header и все length-prefixed blocks;
Itch50Decoder декодирует A/F/E/C/X/D/U по официальным Nasdaq offsets/lengths.
Известные administrative/non-book messages учитываются с проверкой длины/header.
SessionSequenceTracker отделяет observed horizon от успешно применённого expected
sequence; uint64 сравнение и запрет wrap явные. Heartbeat/EOS несут next expected.
Session заранее задаётся, несовпадение отклоняется без автоматического reset книги.

ItchOrderBookAdapter фильтрует Stock Locate и преобразует события в существующий
apply API: U сохраняет сторону, меняет ID, задаёт полный новый остаток и новый FIFO;
C уменьшает display quantity независимо от printable/execution price; X при нулевом
остатке переводится в Delete. Price(4) units per domain tick задаются явно.
Unsigned refs декодируются без потери битов, но domain adapter принимает только
положительные signed-long IDs согласно текущему контракту Order.

ItchFeedHandler сохраняет будущие сообщения в ограниченном count/byte buffer.
Packet целиком проверяется до active mutation. Непрерывная серия применяется
к temporary candidate через тот же OrderBook; active/sequence/buffer commit только
после полного успеха. Ошибка или capacity overflow оставляет полный view прежним.
Gap создаёт re-request первого missing run; mock server возвращает downstream bytes
по in-memory unicast response path. Никаких заявлений о реальном UDP delivery нет.

33 детерминированных tests: literal hex, truncations/bounds, unsigned fields,
session/sequence/overlap/duplicates, gap P1/P3→request3..4→P2→apply3,4,5,
heartbeat6→missing5, partial responses, admin/filter sequencing, buffer limits,
atomic rejection и полный replay всех семи типов с exact L3/L2/FIFO comparison.

Контракты, ограничения, complexity и команды — [README лабораторной](../trading-system/docs/itch.md).
Проверка: `:trading-labs:testItch`; входит в `check/build`. Следующий сетевой шаг
только после отдельного согласования; performance пока не измеряется.

### 7.13. LLT-020.2 — late join, A/B arbitration и session lifecycle

По прямому запросу Codex добавил функциональную лабораторную поверх LLT-020.1,
без новых decoder/transport/JMH. `ItchSessionReceiver` использует существующий
sequence tracker и transactional recovery handler. Mock snapshot — replay первых600
из1000 сообщений; live начинается с401, snapshot nextLiveSequence=601 означает
первое неприменённое событие. Commit только после полной проверки candidate и
закрытия известных gaps; exact L3/FIFO/L2 сравниваются с direct replay.

A/B объединяются по message sequence с exact raw-payload conflict detection,
включая уже применённую полученную историю. History хранится весь session epoch
и не имеет bounded-memory гарантии; live bootstrap/recovery buffer ограничен отдельно.
Session IDs по умолчанию должны совпадать; equivalence aliases задаются явно.
EOS с gap остаётся RECOVERING до закрытия gap, затем ENDED. Новая session требует
явного bootstrap и нового session-dependent Stock Locate/tick mapping.
Foreign/retired packets отклоняются без смены epoch. Recovery failure оставляет
прежний active snapshot, но receiver не считается tradingReady. Только LIVE готов.

15 дополнительных tests и ограничения baseline — в
[README лабораторной](../trading-system/docs/itch.md#llt-0202--late-join-ab-arbitration-и-session-lifecycle).
Реализация Codex не считается самостоятельной работой учащегося. Следующий этап
требует отдельного согласования; performance не измеряется.

### 7.14. LLT-021.1 — FIX 4.4 own-order lifecycle simulator

По прямому запросу Codex реализовал отдельную функциональную lab в
`trading-labs/transport/fix`: independent immutable OwnOrder, New/Cancel/Replace,
logical tag-value adapter, scripted Mock Exchange, lifecycle tracker и in-memory
execution journal. Это не самостоятельная реализация учащегося. Own-order state
не зависит от public market-data Order/OrderBook; новые production modules и layers
не создаются. Оба context теперь представлены в проекте отдельно, без связи IDs.

Status и pending action разделены. FIX4.4 Trade имеет ExecType=F; Replaced — ExecType=5,
рабочий статус после него NEW/PARTIALLY_FILLED/FILLED. Pending Cancel/Replace допускает
fills на прежних параметрах; CumQty сохраняется по chain, replacement qty — общий
OrderQty. Canceled сохраняет executions при LeavesQty=0 и отдельном canceled remainder.
Cancel/Replace rejection — CancelReject35=9, не отказ working order. Client request IDs
уникальны, OrigClOrdID следует последней принятой версии. ExecID dedup защищает replay;
CancelReject dedup использует уникальный request ID без выдуманного ExecID.

Disconnect не означает отмену: quantities/pending сохраняются и требуют reconciliation.
Reconnect не снимает uncertainty; все commands заблокированы до explicit authoritative
application snapshot для всех неизвестных orders. Authority проверяется относительно
известных версий и accounting; это доверенная fixture, не реализованный FIX status/session
protocol. Полноценные TCP session, durable store, resend и reconnect engine отложены.

28 deterministic tests и runnable demo проверяют основной итог60executed/0leaves/40canceled,
cancel/fill, replace/fill, duplicates/conflicts, inconsistent transitions/accounting и journal
replay. Runtime JDK21; testFix входит в check/build, JMH отсутствует. Точные ограничения
профиля (включая один pending action и New Ack перед модификацией), первоисточники,
complexity и команды — [README FIX lab](../trading-system/docs/orders-and-fix.md).
OUCH codec — отдельная LLT-021.2 ниже, не часть LLT-021.1.

### 7.15. LLT-021.2 — OUCH 5.0 binary codec и own-order lifecycle

По прямому запросу Codex реализовал `transport/ouch` с encoder O/X/U, decoder
A/E/C/U/J/P/I и распознаванием B по Nasdaq specification revision1.05. Проверены
fixed offsets/lengths, Big Endian, enums/ASCII, unsigned values и Appendage Length=0.
Nonzero appendages fail closed; optional omitted-length формы C/J/P/I/B поддержаны.
Независимые literal golden bytes не генерируются тестируемым encoder.

Используются прежние OwnOrder, OrderLifecycleTracker и ExecutionJournal из FIX lab.
Native OrderUpdate представляет incremental fill/decrement и remaining в Replace Ack,
не создавая фиктивные FIX reports. O/U refs возрастают по account/day; X использует
current ref. Total quantity в U request включает CumQty; U response задаёт remaining.
C может быть partial: working liability уменьшается, заявка остаётся активной.
Main scenario совпадает полным OwnOrder с FIX: CANCELED/CumQty60/LeavesQty0/remainder40.

Adapter требует внешний delivery sequence (synthetic metadata, не OUCH field), чтобы
не путать duplicate C с двумя отдельными decrements. E дополнительно dedup по ref/match.
Exact command retransmission возвращает исходные bytes/ID без новой exposure.
Protocol failure/B останавливает обработку и commands до trusted reconciliation и
explicit stream cutoff/resume. B не меняет исполненное количество автоматически.
Execution correction snapshot допустим только явно во время Halt; обычная authority
не уменьшает известный CumQty. Reconnect до Accepted сохраняет uncertainty.

28 новых tests + прежние FIX tests проверяют wire/domain/recovery correctness.
Business journal replay сохраняет native updates и Halt/authority decisions; adapter
wire cursor/resend cache не является durable recovery store. Сокеты, SoupBinTCP,
timeouts и benchmarks не добавлены. Полный профиль, ограничения, complexity и команды —
[README OUCH lab](../trading-system/docs/ouch.md).

### 7.16. LLT-022.1 — pre-trade risk и atomic exposure reservation

По прямому запросу Codex создал functional `trading-labs/risk`, используя прежние
OwnOrder/OrderLifecycleTracker/ExecutionJournal; не считать самостоятельной реализацией
учащегося. OrderGateway ранее отсутствовал: добавлен минимальный guarded mock contract,
FIX/OUCH codecs не переписываются. `testRisk` входит в check/build, JMH не нужен.

MaxOrderQty/Notional, MaxPosition и MaxOutstandingNotional проверяются на instrument,
account и global scopes. Money — fixed-point long(scale10000), checked arithmetic.
BUY/SELL unfilled quantities не netting: worstLong=P+B, worstShort=P−S. Для независимых
account/symbol cells aggregates — conservative gross worst magnitude. Position выводится
из cumulative state, pending New уже резервируется, Cancel Request резерв не освобождает.
Pending replace резервирует max(oldLeaves,proposedTotal−CumQty); notional — max двух
возможных обязательств. Raced fills пересчитывают обе альтернативы без double accounting.

Один monitor владеет tracker, budget, check+reserve и synchronous mock dispatch. Gateway
проверяет issued capability перед отправкой. Send-time gates повторно проверяют readiness,
freshness/collar и kill switch. Known local not-sent записывается LocalNotSent; неопределённый
send не считается reject, сохраняет резерв и требует reconciliation. Unknown state/mismatch
блокирует commands, atomic authority batch восстанавливает согласованное состояние.
Duplicate execution/state notifications ничего повторно не учитывают.

36 новых tests включают основной итогPosition60/outstanding0, все limits, replace/fill,
scope hierarchy, native SELL/partial C, overflow, send outcomes и два потока на shared budget
с не более чем одним approval. Happens-before/linearization argument, profile, complexity
и команды — [README risk lab](../trading-system/docs/risk.md). Durable risk recovery и real
transport остаются за границами этой lab.

### 7.17. LLT-022.2 — gateway control и fail-closed operations

По прямому запросу Codex создал отдельную `trading-labs/gateway`, сохранив LLT-022.1
accounting, FIX/OUCH и own-order tracker/journal. Не считать самостоятельной реализацией
учащегося. Risk получил только safe local release/readonly bridges/one-time dispatch guard.

GatewayControl реализует ACTIVE/HALTED/CANCELLING/RECONCILING и explicit authorized reset.
Выбрана корректная синхронизация на прежнем risk monitor: kill, queue admission и actual
dispatch сериализованы. Final guard проверяет private permit/state/deadline; raw risk submit
и advisory evaluate не обходят контроль. Уже начатый dispatch линеаризуется до kill.

Token Bucket5tokens/10tokens/s на monotonic fake clock общий для ordinary/emergency
messages, без неограниченного cancel bypass. Queue bounded, deadlines проверяются также
после risk preflight. Incident targets по root не создают новые отмены при повторном kill;
pending New/Replace/Cancel продолжают наблюдаться. Full/partial fills корректируют прежний
risk accounting. Unknown outcomes сохраняют reserve и требуют authority.

Reconnect, successful cancel и timeout не возвращают ACTIVE. Trusted reconciliation
привязана к текущему epoch, использует atomic risk batch, затем требуется authorized reset.
Mismatch/stale result сохраняет блокировку. Успешный result тоже не снимает risk kill сам.
29 новых deterministic tests покрывают burst/refill, kill/New race, queued expiry,
pending/mass cancel/fill, partial failure, unknown send, полный mixed-state reconciliation
и запрет автоматического resume. JMH/load tests не добавлены. Подробности safety/accounting/
recovery proof, retry policy, complexity и команды — [README gateway lab](../trading-system/docs/gateway.md).

### 7.18. LLT-023.1 — single-threaded FIFO matching engine

По прямому запросу Codex создал `trading-labs/matching`; не считать самостоятельной
реализацией учащегося. Matching book отделена от неизменённой public L3 reconstruction.
Один symbol/owner, BUY/SELL limit DAY, resting-price fills, New/Cancel/Replace.
Индекс ведёт прямо к linked FIFO node; цена имеет приоритет перед временем.

Partial fill и same-price reduction сохраняют FIFO; quantity increase/price change
теряют priority, replacement может сразу пересечь рынок. Replace total включает CumQty,
стабильный order ID сохраняется; request ID новый. Validation/overflow атомарны через
candidate commit, counters не расходуются при ошибке; после операции BestBid < BestAsk.

Ordered immutable batches питают независимые adapters в прежние OrderBook и
OrderLifecycleTracker/ExecutionJournal. Exact L3/FIFO/L2 сравниваются после каждого шага.
Bounded in-memory outbox сохраняет batch при partial fan-out failure, блокирует новые
команды до успешной доставки; adapters проверяют порядок/конфликты и дедуплицируют retry.
Это не durable transport и не новая FIX/OUCH session.

24 tests включают replay 2753 команд дважды с exact events/trades/IDs/journals,
quantity conservation и independent list-model oracle, плюс 1500 seeded команд.
Копирование candidate/history — correctness baseline, public Cancel не O(1),
несмотря на direct node unlink. Команда `:trading-labs:testMatching` входит в build.
Подробности, ограничения и первоисточники — [matching README](../trading-system/docs/matching.md).
JMH и нагрузочные серии не добавлялись.

### 7.19. LLT-023.2 — Pro-Rata и pluggable allocation policies

По прямому запросу Codex расширил matching lab; не считать самостоятельной реализацией
учащегося. Прежний engine выбирает лучшую цену и изменяет книгу, AllocationPolicy
планирует исполнения только внутри одного immutable Level snapshot. FIFO остаётся default;
Pro-Rata задаётся constructor на весь epoch. Existing L3 reconstruction/own-order tracker
и adapters не менялись. Plan membership/order/caps/sum проверяются до применения fills.

Pro-Rata фиксирует source remaining quantities, match=min(incoming,levelTotal), floor долей,
потом по одному контракту FIFO residual. Пример 30/50/20, incoming37 → 12/18/7, FIFO →30/7/0.
Ценовые уровни обрабатываются последовательно, каждый отдельным step. Partial products
используют Math.multiplyExact, overflow отклоняет всю команду без частичной mutation,
включая ранее обработанные цены и crossing Replace. Full-level match не требует умножения.

22 новых tests: 3000 seeded уровней с independent BigInteger oracle, edge cases, multiple
partial fills и journal dedup; один stream1204 команд дважды под каждой policy с exact
state/trades/IDs/journals и L3/FIFO/L2 reconstruction. Между policies L3 может отличаться
при одинаковом L2; orderCount существующей L2 projection учитывается отдельно.
QuantityAhead не задаёт Pro-Rata probability; policy необходимо знать отдельно.
Complexity, supported ranges, API и limitations — [matching README](../trading-system/docs/matching.md).
JMH, thresholds/TOP/LMM и новые transport/session implementations не добавлены.

### 7.20. LLT-023.3 — inventory-aware market making strategy

По прямому запросу Codex создал strategy lab; не считать самостоятельной реализацией
учащегося. Pure MarketMakingStrategy.evaluate использует integer half-tick midpoint,
floorDiv inventory skew и outward tick rounding. Defaults0/100/10/2/40/2; quotes пассивны
относительно observed market, capacity учитывает gross outstanding и managed slot отдельно.
Все arithmetic checked, нового risk accounting внутри strategy нет.

Quote Manager разделяет desired и actual own-order state, pending/unknown занимает слот.
Cancel→Ack→New; opposite pending quote также не может быть пересечена новым quote.
Existing atomic risk + GatewayControl дают admission, message budget, kill, stale protection,
reconciliation и explicit authorized reset. Callback в submit под risk lock отсутствует.

MatchingExchange подаёт New/Cancel и external aggressors в прежний FIFO/Pro-Rata engine.
Только реальные matching executions меняют cash/position; observed touch ничего не исполняет.
StrategySnapshot хранит cash/MTM в half-tick×share и mid в half-ticks; execution ID dedup
исключает double accounting. Missing executions требуют priced journal вместе с authority,
status-only CumQty не даёт восстановить cash. Reconciliation сама не разрешает котирование.

25 tests проверяют quotes, races, capacity95+5, throttle/kill/stale, unknown sends,
priced recovery, overflow и S1/S2/S3 replay под обеими policies. Stable synthetic fixture
даёт position0/MTM+200 tick×share, falling market ограничивает position100, adverse BUY
даёт MTM−180 tick×share и negative markout. Это результаты fixtures, не заявление доходности.
Exact book/trades/execution reports/accounting повторяются; L3/FIFO/L2 совпадают с reconstruction.
Контракты, markout horizon, units и ограничения — [strategy README](../trading-system/docs/strategy.md).
Новые JMH/network/profitability targets не добавлены.

### 7.21. LLT-024.1 — deterministic end-to-end simulation

По прямому запросу Codex добавил [trading-system](../trading-system/README.md):
одна JVM, один logical event loop, независимые exchange и client state.
Runtime системы находится в `trading-system/src/main/java/org/hft`, собственные
E2E tests — в src/test/java. Учебные implementations и исторические component tests
сохранены отдельно в trading-labs; system/labs не зависят друг от друга.
OrderBook сохраняет package org.hft.orderbook и JDK-only domain contract внутри
единого trading module. Актуальные команды заменяют прежние module/source-set names;
archived runs сохранены.

Scheduler упорядочивает immutable event payloads по logical nanoseconds/enqueue sequence,
проверяет past scheduling, time/sequence overflow, queue capacity и processing budget.
Успешный matching сохраняется прежним transactional engine/outbox до fault injection.
Market data проходит synthetic ITCH/MoldUDP64 через прежние decoding/recovery/A-B/session API;
own reports идут отдельным sequenced stream в прежние tracker/risk/QuoteManager/accounting.
Pricing исключает свои подтверждённые public IDs из client L3 согласно exogenous
MarketSnapshot contract; authoritative engine для решений стратегии недоступен.

Oracle сравнивают exact L3/FIFO/L2 и lifecycle/risk commitments. Независимый BigInteger
ledger получает уникальные authoritative trades и immutable observed market input,
не использует accounting position/cash/mid для вычисления ожидаемых значений.
Shared tracker сохраняет доказательство LocalNotSent New через account-wide Halt;
SENT/UNKNOWN остаются unresolved до authority. Есть отдельные regression tests.

S1–S3 и same-price FIFO/Pro-Rata competition, duplicate/gap/delay, cancel/fill и
replace/fill races, unknown accepted send/idempotent retransmission, kill/queued New,
failed/successful reconciliation, authorized reset, rollover и overflow проверяются
отдельно. R1–R4: 10 000 исходных шагов, два чистых run на config,
exact structural equality, canonical v1 и SHA-256. Heartbeats подтверждают feed freshness
при неизменном рынке. Generated events не засчитываются в исходные steps.

Контракт, source navigation, команды и ограничения — [README](../trading-system/README.md),
фактическая проверка и checksums — [verification](../trading-system/verification.md).
LLT-024.2 начат по прямому запросу 12 ноября 2026: отдельные system performance
source sets, DIRECT/SPSC/Aeron IPC, W1/W2/W3, deterministic scheduled traces,
capacity/operational profiles, HdrHistogram и post-drain correctness.
[Контракт и воспроизведение](experiments/trading-system/performance/README.md),
[измерения и ограничения](experiments/trading-system/performance/analysis.md).
Статус завершения Stage6 определяется отчётом, не наличием harness.

### 7.22. LLT-025.1 — Netty Multi-Instrument Trading Engine Runtime

Новое ТЗ пользователя от 14 ноября 2026 заменяет основной runtime: одна JVM, один Netty
NIO EventLoop для сети, per-symbol L2 synchronization и существующей SHADOW strategy.
FIXTURE_REPLAY по умолчанию; LIVE_READ_ONLY — явное подключение к публичным Binance WSS/REST.
Нет live order-entry, risk reservations или own fills из агрегированных market data.
Fixed-point metadata, snapshot/U-u recovery, generation guards, bounded retries/buffers и freshness
проверяются offline tests. Новых modules нет; Netty/Jackson разрешены новым ТЗ для application main.
[Текущая архитектура, CLI, inspection и verification](experiments/trading-system/2026-11-14-netty-runtime/README.md).
Прежний queue runtime сохранён отдельным offline simulation scenario вместе с regression tests;
[исторический отчёт](experiments/trading-system/2026-11-13-engine-runtime/README.md) не переписывается.
Roadmap v1.0 не менялся. JMH/масштабной оптимизации и перехода к следующему этапу нет.

### 7.23. LLT-025.2 — live market data и paper execution

По прямому запросу пользователя добавлены Coinbase Exchange L3 и venue-neutral application
boundary при сохранении Binance L2. В процессе — ровно одна выбранная venue, несколько symbols,
один owner Netty EventLoop. Default FIXTURE_PAPER; explicit LIVE_PAPER и LIVE_SHADOW.
Paper state отделён от public book. Переиспользуются OrderBook/L2Projection, QuoteManager,
PreTradeRiskManager, GatewayControl, OrderLifecycleTracker/ExecutionJournal/StrategyLedger,
MatchingEngine FIFO/Pro-Rata. Domain semantics прежней simulation не меняется.

Уточнение пользователя заменяет исходный запрет API keys: разрешён key только для market data,
поскольку настоящий Coinbase FULL/L3 feed требует authentication. Real order-entry по-прежнему
отсутствует. Без Coinbase Exchange key/secret/passphrase authenticated live не считается проверенным.
[Контракт, конфиги, архитектура и результаты](experiments/trading-system/2026-11-14-paper-runtime/README.md).
Roadmap и benchmarks этим шагом не изменяются.

### 7.24. Bybit Spot adapter

По прямому запросу пользователя добавлен третий configurable adapter: BYBIT_SPOT.
Public full L2 с REST/WS exact (seq,u) anchor, bounded bootstrap/replay, recovery и heartbeat.
Одна venue/один owner EventLoop, real orders запрещены. Binance/Coinbase сохранены.
[Протокол, конфиг, tests и реальная live-проверка](experiments/trading-system/2026-11-14-bybit-runtime/README.md).


## 8. Performance: что и как измерять

Для чтения сетевого кода отдельно от метрик есть
[минимальные NIO-примеры UDP/TCP](../trading-labs/transport/nio/src/examples/README.md):
Selector, управление buffer, TCP framing, decoder и callback; простой sender
для запуска в двух терминалах. Они не зависят от measurement harness.

Рядом есть [минимальный Netty UDP-пример](../trading-labs/transport/netty/src/examples/README.md):
Bootstrap, EventLoop, ByteBuf decoder, primitive callback и Netty sender.

**LLT-015.1 — 40-byte event decoding**: heap/direct primitive fields и direct reusable
flyweight, JMH с заранее подготовленными сообщениями и одинаковыми framing checks,
без domain validation. Отдельный smoke test существующего UDP receiver передаёт
`BookEvent.Add` в callback без изменения книги. Новый 40-byte layout согласован отдельно;
исторический UDP/TCP формат остаётся 24-byte.
[Контракт, команды и результаты](benchmarks/event-decoding/README.md).

**LLT-015.2 — Netty UDP receiver**: Java21/Netty4.2.20.Final, pooled ByteBuf,
один EventLoop, 40-byte decode/sequence checks и synchronous primitive consumer.
EmbeddedChannel lifetime tests и общий E2E harness для Netty/NIO SELECTOR на
10K/s и100K/s, без BookEvent на пакет и без новой JMH-матрицы.
[Контракт, команды и результаты](experiments/netty-udp/README.md).

**Heap vs Off-Heap Event Storage**: отдельная лабораторная в `memory-layout-lab`,
четыре layout (preallocated objects / SoA / heap packed / direct packed),
три размера и четыре однопоточных JMH workload. Проверки входят в build;
измерения запускаются отдельно через `:memory-layout-lab:eventStoreJmh`.
[Контракт, команды, raw и таблицы результатов](benchmarks/event-storage/README.md).
Номер Stage 3 относится к заданию пользователя, не меняет exit criteria roadmap LLT-003.

Учебный вводный benchmark LLT-002: `trading-labs/jvm/benchmarks/src/jmh/java/org/hft/benchmarks/ArraySumBenchmark.java`.
Отдельный source set `jmh`, зависимости JMH 1.37 и annotation processor изолированы от main/test.
`gradlew.bat test` запускает только unit tests, `gradlew.bat build` не выполняет benchmarks.
Сборка учебного harness: `gradlew.bat :trading-labs:jmhClasses`.
Запуск: `gradlew.bat :trading-labs:jmh` — два способа суммирования int[10_000], оба режима,
GC profiler; вывод по умолчанию в `trading-labs/build/reports/jmh/{jmh.txt,results.json}`.
Для сохранения вне build: `gradlew.bat :trading-labs:jmh -PjmhOutputDir=docs/benchmarks/2026-10-17-array-sum`.
Диагностика JIT в измеряемых forks: добавить `-PjmhJvmArgs=-XX:+PrintCompilation` и выбрать
новую папку jmhOutputDir. Property передаётся через JMH `-jvmArgsAppend`, обычный запуск остаётся
без диагностических флагов. [Разбор warmup и JIT](benchmarks/2026-10-17-array-sum-print-compilation.md).
Пути в jmhOutputDir считаются от корня проекта; повторный запуск перезаписывает файлы выбранной папки.
Каждый режим: 5×1 s warmup, 5×1 s measurement, 3 forks, 1 thread. Op — полный проход массива,
Throughput в ops/us, AverageTime в us/op. Массив 0..9999 подготовлен в Setup(Level.Trial),
оба метода возвращают long сумму 49_995_000. Это упражнение по методике JMH, не benchmark OrderBook
и не результат end-to-end latency. Отчёт: [for vs for-each](benchmarks/2026-10-17-array-sum.md).

OrderBook baseline: отдельный `OrderBookBenchmark`, 10 000 исходных заявок и 1 000 заранее
подготовленных событий с seed 20261017. Запуск только этого класса:
`gradlew.bat :trading-labs:bookJmh -PjmhInclude=org.hft.benchmarks.OrderBookBenchmark.* -PjmhOutputDir=docs/benchmarks/2026-10-17-orderbook-baseline`.
Опциональный jmhInclude выбирает regex benchmark; без него по-прежнему запускается ArraySumBenchmark.
Batch состоит из 200 замкнутых цепочек ADD→EXECUTE→CANCEL_PARTIAL→REPLACE→DELETE временной заявки,
каждая восстанавливает исходные заявки и FIFO. Пересоздания книги между invocation нет; повторяемость
snapshot/checksum и ID-индекса проверяется в Setup(Level.Trial). 20% событий каждого типа,
исходные уровни не создаются/удаляются; это синтетический balanced churn, не универсальный market workload.
`OperationsPerInvocation(1000)` означает, что ops/s и B/op нормализованы **на событие**;
один вызов метода обрабатывает 1 000 событий. Внутри измерения нет Random, генерации событий,
snapshot/checksum или reset; считаются только dispatch/apply и loop. Подробности и ограничения:
[OrderBook baseline](benchmarks/2026-10-17-orderbook-baseline.md).

Завершён эксперимент с глобальным ID-index: `Long2ObjectOpenHashMap` из
fastutil 8.5.18 вместо `HashMap<Long, PriceLevel>`. Остальные коллекции и доменные
правила сохранены. Изменение allocations и throughput оцениваются отдельно:
[сравнение fastutil](benchmarks/2026-10-17-orderbook-fastutil.md).

LLT-002.5: добавлены `OrderBookScenarioBenchmark.lookupHeavy/churnHeavy` и
`-PjmhBookVariant=boxed|primitive` для сравнения без переключения production sources.
По завершении LLT-002 основной OrderBook и JMH по умолчанию используют HashMap (`boxed`).
`primitive` отдельно компилирует сохранённый fastutil source snapshot; fastutil подключён
только к эксперименту, production dependencies отсутствуют. `testPrimitiveBook`
запускает те же correctness tests против эксперимента; `testBoxedBook` сохранён для
проверки исторического boxed snapshot.
[A/B/A/B и диагностика lookup/churn](benchmarks/2026-10-17-orderbook-investigation.md).

LLT-002 завершён по решению пользователя: baseline, эксперимент и все отчёты сохраняются.
CPU profiling, hardware counters и новые capacity/load-factor матрицы сейчас не выполняем.

Отдельное упражнение `MemoryLocalityBenchmark`: последовательный и случайный обход
одного `int[] data` через два массива индексов. Fisher–Yates с seed20261017 в Trial setup
создаёт перестановку без повторов; оба метода возвращают long-сумму, потребляемую JMH.
`@Param size`: 262144 / 4194304 / 16777216 (data: 1 / 16 / 64 МиБ). Все три массива вместе
занимают примерно 3 / 48 / 192 МиБ; каждый обход читает data и один indices, то есть
активные массивы примерно 2 / 32 / 128 МиБ, без учёта object headers и прочего состояния JVM.
AverageTime в **ms/op полного обхода**, 3forks, 5×1s warmup/measurement, один поток.
В timed methods нет создания объектов, Random, boxing или коллекций. Это не гарантирует
нулевые служебные allocations/GC всей JVM; существующий GC profiler позволит проверить их.

```powershell
.\gradlew.bat :trading-labs:bookJmh `
  '-PjmhInclude=org.hft.benchmarks.MemoryLocalityBenchmark.*' `
  '-PjmhOutputDir=docs/benchmarks/NEW-memory-locality' --console=plain
```

Один op — полный проход, без OperationsPerInvocation(size). Для среднего ns/element:
`score_ms × 1_000_000 / size`; это стоимость обхода на элемент, не изолированная load latency.
Гипотеза — последовательный доступ эффективнее случайного при большом working set;
до измерений ускорение не заявляется. Результат включает indices reads, summation,
prefetch/cache/TLB и JIT effects; по одним timing нельзя точно определить границы L2/L3.

Отдельный `FalseSharingBenchmark` сравнивает соседние volatile counters и counters
с padding. Две group-scoped state, `@GroupThreads(1)` для каждого writer, всего два
потока. Throughput,3forks,5×1s warmup/measurement. [Layout, контракт и команда запуска](experiments/false-sharing/README.md).
Полный прогон18октября2026: adjacent73,18±5,14млн increments/s,
padded369,01±6,59млн increments/s (около5,04×), measurement GC0.
[Результаты и ограничения](benchmarks/false-sharing/analysis.md).

### 8.1. Три разных уровня измерений

Отдельное упражнение по запросу пользователя: **LLT-004.1 — Message Passing**.
Три варианта публикации между двумя Thread, по 10 000 независимых итераций;
plain-вариант изолирован в JVM с внешним timeout. Запуск:
`./gradlew.bat :trading-labs:messagePassing` (JAVA_HOME — JDK 21).
[Исходы, методика и гарантии JMM](experiments/message-passing/README.md).
Это concurrency experiment, не latency benchmark и не завершение roadmap LLT-004.

Отдельное упражнение **Store Buffering**: по два долгоживущих потока и 1 000 000
итераций для plain и volatile x/y. Запуск: `./gradlew.bat :trading-labs:storeBuffering`.
[Контракт, изоляция итераций и результаты](experiments/store-buffering/README.md).

**LLT-004.3 — Safe Publication**: MarketDataSnapshotExperiment сравнивает отдельные
volatile bid/ask и immutable Quote через volatile-ссылку, 1 000 000 updates на вариант,
два долгоживущих потока без синхронизации на каждом update.
Запуск: `./gradlew.bat :trading-labs:marketDataSnapshot`.
[Контракт, результаты и final vs volatile](experiments/market-data-snapshot/README.md).

**LLT-004.4 — Zero-Allocation Message Passing**: один reusable MessageSlot,
два долгоживущих потока и handshake published/consumed через Plain, Opaque,
Release/Acquire и Volatile VarHandle accesses. По 1 000 000 сообщений на режим;
сначала correctness, затем отдельные timed runs; каждый worker JVM ограничен timeout.
Запуск: `./gradlew.bat :trading-labs:messageSlot`.
[Контракт, happens-before, результаты и ограничения](experiments/message-slot/README.md).

**LLT-005.1 — SPSC Ring Buffer** (номер из отдельного практического задания):
`org.hft.concurrent.SpscRingBuffer`, primitive bid/ask array, capacity 1024,
release/acquire cursors, `offer`/`poll` без allocations и блокировок на штатном пути.
Correctness: `./gradlew.bat :trading-labs:spscRingBufferCorrectness`.
Correctness и warmed throughput (3 JVM forks, 3 warmup + 5 measurement trials по 10 млн):
`./gradlew.bat :trading-labs:spscRingBuffer`.
[API, JMM, результаты и ограничения](experiments/spsc-ring-buffer/README.md).
Это упражнение относится к SPSC из roadmap LLT-003, а не к Trading & Risk Simulation;
остальные exit criteria roadmap автоматически завершёнными не считаются.

**LLT-005.3 — SPSC Latency**: отдельный timestamp-вариант той же очереди,
capacity1024,10 млн сообщений, каждый восьмой sampled,5 warmup и10 measurement runs
на конфигурацию. Разные physical cores/SMT/no-affinity × high/low load.
Проверка: `./gradlew.bat :trading-labs:testSpscLatency`.
Один no-affinity high run suite: `./gradlew.bat :trading-labs:spscLatencyBenchmark`.
[Полный запуск, sampled latency boundaries, percentiles и результаты](experiments/spsc-latency/README.md).

**LLT-006.1 — CAS Contention** (номер из отдельного практического задания):
`CasCounter` / `AtomicCounter` / `AdderCounter`, 1/2/4/8 writers,
2 млн increments на writer; общий start gate, exact final value после join.
По 3 независимые JVM на конфигурацию, в каждой 3 warmup + 5 measurement trials.
Запуск: `./gradlew.bat :trading-labs:casContention` (новый output directory).
Проверка: `./gradlew.bat :trading-labs:testCasContention`, также входит в build.
[Методика, результаты и ограничения](experiments/cas-contention/README.md).
Упражнение не означает завершения roadmap LLT-006 Feed Protocols / Recovery / E2E.

**LLT-006.2 — ABA**: два actors, `AtomicInteger` и `AtomicStampedReference`,
порядок read → A/B/A → stale CAS задан двумя `CountDownLatch`, без sleep.
Запуск: `./gradlew.bat :trading-labs:aba`.
Проверка: `./gradlew.bat :trading-labs:testAba`, также входит в build.
[Результаты, контракт и happens-before](experiments/aba/README.md).

**LLT-006.3 — Treiber Stack ABA**: `UnsafeTreiberStack` и `StampedTreiberStack`,
повторное использование того же node A, stale CAS после A/B/A и retry stamped pop.
Запуск: `./gradlew.bat :trading-labs:treiberAba`.
Проверки входят в `:trading-labs:testAba` и обычный build; benchmarks нет.
[Сценарий, ownership, JMM и результат](experiments/treiber-aba/README.md).

**Bounded MPSC Ring Buffer**: CAS reservations, publication tickets через release/acquire,
`SUCCESS`/`EMPTY`/`PENDING`, capacity 1024, четыре producers и один consumer.
Проверка: `./gradlew.bat :trading-system:test --tests 'org.hft.concurrent.MpscRingBuffer*'`;
также входит в build. Deterministic delayed publication, 10 млн сообщений и allocation counters:
[контракт, happens-before, результаты и ограничения](experiments/mpsc-ring-buffer/README.md).

**LLT-007.2 — MPSC Contention**: capacity1024,1/2/4/8 producers, один consumer,
10млн сообщений за trial,5 warmup +10 measurement trials в отдельной JVM на конфигурацию.
Запуск: `./gradlew.bat :trading-labs:mpscContention` (новый output directory);
проверка runner и counted variant: `./gradlew.bat :trading-labs:testMpscContention`.
Median throughput:11.990 /9.541 /6.984 /2.899 M msg/s; measured allocations workers0bytes.
[Методика, локальные CAS/FULL/PENDING counters, raw и ограничения](experiments/mpsc-contention/README.md).

**LLT-008.1 — Linearizability Checker**: bounded DFS/backtracking, последовательная
stack model, завершённые истории до10 операций и внешний recorder существующего
StampedTreiberStack. Проверка: `./gradlew.bat :trading-labs:testLinearizability`,
также входит в build. Приняты10 valid и отклонены7 invalid synthetic histories;
1000 реальных историй по6 операций на3 потоках прошли проверку.
[Контракт, алгоритм, запуск и ограничения](experiments/linearizability/README.md).

**LLT-009.1 — Backpressure Policies**: внешняя оболочка SPIN/YIELD/PARK/REJECT вокруг
неизменённого MPSC. Correctness: `./gradlew.bat :trading-labs:testBackpressure`,
также входит в build. Измерения отдельно: `./gradlew.bat :trading-labs:backpressure`
с новым `-PbackpressureOutputDir=...`. Closed/scheduled load,1/4P +1C, отдельно
throughput и latency;5warmup+10measurement на каждую конфигурацию/pass.
[Методика, результаты и ограничения](experiments/backpressure/README.md).

**LLT-010.1 — LMAX Disruptor**: отдельный multicast experiment,2P/3C,
capacity1024,MULTI,BusySpin; Journal и Validation → Strategy.
Correctness: `./gradlew.bat :trading-labs:testDisruptor` (также в build).
Отдельно allocations: `./gradlew.bat :trading-labs:disruptorAllocation`.
Пять trials по2млн measured events после1млн warmup: allocation deltas всех пяти
workers0bytes; slow Journal/Validation/Strategy сохраняют gating и slot payload.
[Контракт, JMM, тесты, границы измерений и raw](experiments/disruptor/README.md).
Throughput и сравнение с MPSC не измерялись.
Прикладная версия: `src/main/java/org/hft/marketdata`, бинарный Journal,
Validation и observation Strategy. Demo: `./gradlew.bat :trading-labs:quotePipelineDemo`.
Результаты allocations выше относятся к лабораторному pipeline, не к файловому Journal.

**LLT-010.2 A — Agrona ManyToOneRingBuffer**: изолированный binary MPSC channel,
Agrona2.6.1,4P/1C,32KiB data capacity,direct ByteBuffer,payload16bytes,type1.
Correctness: `./gradlew.bat :trading-labs:testAgrona` (также в build).
Отдельно A-008: `./gradlew.bat :trading-labs:agronaAllocation`.
400000сообщений доставлены с сохранением per-producer order; delayed commit/abort,
capacity boundary и wrap-around проверены. В5warmed trials allocation deltas5workers0bytes.
[API, JMM, capacity в bytes, тесты и raw](experiments/agrona/README.md).
Production queues/Disruptor не менялись; часть B JCTools описана отдельно ниже.
Прикладной канал и сервис: `src/main/java/org/hft/marketdata/agrona`;
demo4источника→1consumer: `./gradlew.bat :trading-labs:agronaQuotesDemo`.
Лабораторные тесты используют тот же канал из main;сервис обрабатывает обычные цены,
имеет backpressure,drain и immutable summary после close.

**LLT-010.2 B — JCTools MpscArrayQueue**: отдельный object-reference channel,
JCTools4.0.7,4P/1C,capacity1024,immutable Quote(bid,ask),retry offer при FULL.
Correctness: `./gradlew.bat :trading-labs:testJctools` (также в build).
J-007 отдельно: `./gradlew.bat :trading-labs:jctoolsAllocation`.
poll и relaxedPoll доставили по400000сообщений без нарушений;в5warmed trials
Producer allocation3200000bytes/100000quotes(32B/message),Consumer0bytes.
[Ownership,poll contracts,тесты,raw и предложение pooling](experiments/jctools/README.md).
Pooling только описан,не реализован;production очереди/Agrona/Disruptor не менялись.

**LLT-010.3 — Comparative MPSC benchmark**: отдельный harness Custom/Agrona/
JCTools allocating/Disruptor MULTI,1/2/4/8P→1C;32JVM×15trials×10млн сообщений,
плюс отдельный Agrona batching experiment. Correctness:
`./gradlew.bat :trading-labs:transportPreflight` (JUnit harness также в build).
Запуск: `./gradlew.bat :trading-labs:transportBenchmark -PtransportOutputDir=docs/experiments/transport-comparison/run-001`;
повторение требует нового output directory. [Методика, raw и отчёт](experiments/transport-comparison/README.md).

**LLT-011.1 — JIT Compilation Lab**: отдельный `jitLab` source set, две
`PricingRule`, горячий цикл и переход monomorphic → bimorphic profile.
Запуск: `./gradlew.bat :trading-labs:jitCompilationLab`;
проверка: `./gradlew.bat :trading-labs:testJitLab` (также в build).
Сбор javap, compilation/inlining logs и трёх JVM на каждый режим — через
`docs/experiments/jvm-jit/run.ps1 -JdkHome <JDK21>` после `jitLabClasses`.
[Отчёт, ответы на шесть вопросов и ограничения](experiments/jvm-jit/analysis.md).
Видны OSR и inlining обоих типов; фактическая runtime deoptimization не подтверждена.

**LLT-012.1 — Scheduler Jitter & CPU Affinity**: Java 21 spin/park,
100 μs independent intervals, 10 000 warmup + 50 000 samples; по пять JVM
без affinity, с affinity и с конкурирующей нагрузкой на том же guest CPU.
Проверка: `./gradlew :trading-labs:testSchedulerLab`; измерения выполняются
отдельно от build внутри Linux VM. [Runner, raw, perf stat и ограничения VM](experiments/scheduler-jitter/README.md).

**LLT-012.2 — CPU Placement & SMT Contention**: зависимый integer workload в
`schedulerLab`, пять отдельных JVM на сценарий, фиксированный MAIN и меняющийся
порядок сценариев. В текущей VM сравниваются baseline / same-vCPU / other-vCPU;
физические SMT и P/E cores недоступны для проверенного размещения.
[Контракт, Linux runner, raw и результаты](experiments/cpu-placement/README.md).

**LLT-012.3 — Page Faults & TLB Pressure**: file-backed mmap first/second touch
и зависимая случайная цепочка по 256/4096/16384 страницам. По пять отдельных JVM
на конфигурацию, process-wide fault counters, THP и smaps; все запуски в Linux VM.
[Контракт, runner и результаты](experiments/virtual-memory/README.md).

**LLT-012.4 — Syscall Pressure & Kernel Noise**: compute и NIO `/dev/null`
competitors для существующего SchedulerJitterLab spin, baseline/same/other-vCPU,
пять fresh JVM на сценарий. Perf и strace выполняются отдельно от latency suite;
сохраняются guest interrupts/softirqs. Все запуски в Linux VM.
[Контракт, runner и результаты](experiments/kernel-noise/README.md).

**LLT-013.1 — UDP Market Data Receiver**: два platform threads, DatagramChannel,
24-byte binary messages, sequence/gap/late/duplicate validation и bounded drain.
В Linux VM прошли14 schedulerLab tests и17 fresh JVM: по5 A/B/C после warmup,
плюс skip50000 и skip последнего номера. CSV содержит фактические throughput,
p50/p90/p99/p99.9/max, missing и CPU; recovery отсутствует.
[Контракт, runner, raw и результаты](experiments/udp-market-data/README.md).

**LLT-013.2 — TCP Market Data Stream Decoder**: blocking ServerSocketChannel/
SocketChannel, length-prefixed frames4+24bytes, reusable streaming decoder,
strict sequence validation, partial writes и различение clean/truncated EOF.
Детерминированные fragmentation/coalescing tests; сравнение UDP и TCP с обоими
TCP_NODELAY settings при10K/100K msg/s, по5fresh JVM на сценарий.
[Контракт, timestamp boundaries и runner](experiments/tcp-market-data/README.md).
Linux23tests PASS;30JVM завершены, TCP missing0, UDP100K missing5305/500000.
[Результаты и ограничения](experiments/tcp-market-data/analysis.md).

**LLT-014.1 — Где теряются UDP datagrams**: существующий UDP lab расширен
requested SO_RCVBUF, external measurement gates и per-thread affinity.
Linux: 30 fresh JVM для 64 KiB..4 MiB / 100K / unpaced и 10 для same/different vCPU,
по 5 на конфигурацию; nstat/softnet/mpstat/socket drops до/после measurement.
Во всех 40 runs missing точно совпал с UdpRcvbufErrors и drops receiver socket;
sysctl не менялись. Same vCPU при 256 KiB / 100K дал 244844 missing / 500000,
different vCPU — 0. Linux: 25 JUnit + 4 Python tests PASS; Windows clean build: 319 tests PASS.
[Контракт и воспроизведение](experiments/udp-loss/README.md),
[таблицы, raw и ограничения](experiments/udp-loss/analysis.md).

**LLT-014.2 — Blocking vs Selector vs Application Busy Polling**: три режима
connected DatagramChannel.read() в существующем UDP lab. Sender vCPU0,
receiver vCPU2, Java receive buffer 256 KiB; 30 fresh JVM при 10K/100K msg/s,
по 5 на mode/rate. Все 3 млн сообщений доставлены, kernel/socket drops: 0.
SPIN снизил p50/p99 при receiver CPU около 100% vCPU; BLOCKING/SELECTOR дали
меньший CPU cost. Отдельно выполнены 3 JVM с pidstat/perf по receiver TID.
Linux latest: 27 JUnit + 2 Python tests PASS; Windows clean build: 321 tests PASS.
Два исходных Linux deadline failures сохранены; причина пока не установлена.
[Методика и воспроизведение](experiments/udp-wait/README.md),
[таблицы CPU/latency/context switches и raw](experiments/udp-wait/analysis.md).

**LLT-016.1 — Aeron IPC**: по прямому запросу реализованы `Publication.offer()` и
`tryClaim()` с reusable BufferClaim, прежним 40-byte format, strict sequence/full-field
validation, bounded lifecycle и тестом заполнения publication window при остановке
polling. [Читаемый пример без метрик](../trading-labs/transport/aeron/src/examples/README.md),
[E2E методика и запуск](experiments/aeron-ipc/README.md),
[локальные результаты](experiments/aeron-ipc/analysis.md).
Изолированные source sets; domain и production dependency graph не меняются.

**LLT-016.2 — Aeron UDP Reliability & Recovery**: те же workers/40-byte codec и
latency boundaries с UDP reliable и `offer()`. U1 100K и U2 unpaced, по 5 fresh JVM,
27,5 млн сообщений без gaps; driver errors/NAK/retransmits/loss reports = 0.
Application-gap test обнаруживает пропуск business sequence при непрерывном
transport log. Controlled transport loss/reliable=false не выполнены: готового
isolated Linux/veth/netns окружения нет, новый стенд не создавался.
[Контракт и воспроизведение](experiments/aeron-udp/README.md),
[результаты, raw и ограничения](experiments/aeron-udp/analysis.md).

**LLT-017.1 — SBE Market Data Codec**: XML → generated Java codecs при build;
v0 frame 48 bytes (8-byte header + прежний 40-byte BIG_ENDIAN body), strict
header/value validation, v0/v1 compatibility и flyweight lifetime tests, IPC smoke.
Generator SBE 1.40.2 / Agrona 2.6.1 изолирован в `sbeTool`; codec compile/runtime,
отдельный SBE JMH и существующий Aeron сохраняют Agrona 2.4.0, effective classpaths
проверяются сборкой. [Контракт и команды](experiments/sbe-codec/README.md),
[JMH body/header отдельно и verification](experiments/sbe-codec/analysis.md).

| Уровень | Инструмент | Что именно измеряем |
|---|---|---|
| Microbenchmarks | **JMH** | Стоимость отдельной операции/секции при контролируемом состоянии |
| Component throughput | Специальный load/replay runner | Обработанные валидные события/с, рост очереди и ошибки |
| End-to-end latency | Time-stamped workload + **HdrHistogram** | От поступления события до измеримого результата/ответа с учётом ожидания |

**Не выводить p99.9 end-to-end из throughput JMH.** JMH SampleTime измеряет конкретный микробенчмарк, а не автоматически весь рабочий путь. Не путать **service time** (время вычислений) с **response time** (включает очередь). Указывать границы каждого интервала.

### 8.2. Надёжность методики

- JMH: отдельные forked JVM, достаточный warmup, `Blackhole`/наблюдаемые результаты, верная область `@State`, корректная подготовка данных; steady state и deterministic valid workload;
- не включать создание и подготовку новых объектов в измеряемый метод, если специально не проверяем именно стоимость аллокации;
- одиночные оптимизации тестировать поочерёдно; фиксировать commit, JDK, CPU, OS, flags;
- не проводить конкурентные нагрузочные тесты одновременно с JMH; performance profiling **может влиять** на измеряемую latency;
- HdrHistogram: заранее задать диапазон и точность, потокобезопасную схему обновления (например, per-thread recorder), не логировать каждое событие синхронно;
- для моделирования открытого входящего потока использовать scheduled arrival timestamps и анализировать **coordinated omission**; нельзя применять correction вслепую, если нет известного ожидаемого интервала;
- нагрузочные режимы: steady, burst, overload, slow consumer; при overload честно фиксировать dropped/rejected/missing events и latency для обработанных/необработанных запросов;
- сравнения запускать на одинаковой машине, с прогретым процессом и контролируемой нагрузкой; описывать шум среды (WSL/VM, frequency scaling, thermal throttling).

### 8.3. Шаблон результата

Файлы в `docs/benchmarks/YYYY-MM-DD-topic.md`:

```text
Date / git commit / baseline or candidate:
Hardware: CPU model, cores, memory, OS/kernel:
JDK vendor/version; Gradle version; JVM flags; GC:
Benchmark type and exact measured boundaries:
Workload: event ratios, book size, seed, duration, rate:
Warmup / iterations / forks; scheduled-vs-closed-loop arrivals:
Metrics WITH UNITS: throughput, p50/p95/p99/p99.9/max, errors:
Allocations/op and/or allocation rate (if measured):
Profiler evidence and overhead caveat:
Correctness: final state / checksum equality:
Raw results/reproduction command:
Conclusion (fact), explanation (hypothesis), remaining questions:
```

## 9. Как учимся с Codex

### Сценарий каждой итерации

1. Необходимая **теория**, небольшой пример, не являющийся готовым решением текущей задачи, и 1–3 первоисточника. По выбранному режиму теорию можно изучать в отдельном чате; здесь обсуждать её точечно при практической необходимости. DDD вводится вместе с задачами, без отдельного большого теоретического блока.
2. Вопросы на понимание — по запросу учащегося; обязательного опроса перед практикой нет. Если вопросы согласованы, Codex ждёт ответов, если не запрошен иной режим.
3. Предлагает **микрозадачу** с контрактом, тестами, критериями готовности и возможными ошибками.
4. **Я пишу основную бизнес-логику сам**. Codex может создавать build scripts, шаблоны, фикстуры и тестовую инфраструктуру по моему запросу.
5. После изменений делает **code review**: сначала correctness, затем сложность/allocations, потом стиль; не переписывает всё вместо меня.
6. После review — тестирование и разбор ошибок; benchmark и profiling только когда релевантны этапу и завершён correctness baseline. При performance-изменении Codex предлагает гипотезу, эксперимент, ожидаемые наблюдения и критерии отказа от оптимизации.
7. Кратко закрепляем изученное, фиксируем выводы в `docs/learning-log.md`; переходим к следующему шагу **только по моему согласию**. Самостоятельную работу и реализацию Codex отмечаем раздельно.

### Правила для Codex

- Не писать целиком этапы или несколько слоёв системы за один запрос.
- Перед изменением спросить, что уже реализовано, прочитать README/AGENTS и текущий код; не придумывать состояние проекта.
- Не добавлять зависимости, которые ещё не нужны, и не создавать пустые модули заранее.
- Не вводить сложные абстракции, DI/ORM/HTTP endpoint ради привычной enterprise-архитектуры.
- Применять DDD для общего языка, границ ответственности и инвариантов; DOD — для проверяемой измерениями эволюции представления. Не генерировать слои, классы и модули из архитектурной схемы заранее.
- При каждой фиче проверять инварианты/edge cases, дать complexity и thread-safety контракт.
- Отделять факт из документации, гипотезу и **локально измеренный** результат.
- Для concurrency объяснять happens-before и рассматривать результат JCStress как свидетельство, а не формальное доказательство.
- Не выдумывать latency targets, throughput и «выигрыш в N раз»; не менять JVM flags без исследовательской причины.
- Не выводить код, если запрос был только про теорию; **по умолчанию сначала дать мне попробовать**.
- Если я прямо прошу написать реализацию, написать её и объяснить компромиссы.
- Ответы на русском с обычными английскими technical terms; **без эмодзи**.
- Не переходить на следующий этап без явного согласования.

При первой инициализации перенести эти инструкции в корневой `AGENTS.md` (без дублирования длинных разделов целиком; со ссылкой на README как source of truth).

## 10. Первый запрос к Codex CLI

Это стартовый сценарий для пустого репозитория; текущий каркас уже создан. Не повторять инициализацию и не считать этот пример командой перейти к следующему шагу. Режим обучения из §9 имеет приоритет.

Скопируй этот текст после помещения README в пустой репозиторий:

```text
Прочитай README.md полностью. Это учебный проект Java Low-Latency Trading Systems Lab,
текущий этап — подготовка к LLT-001 (однопоточная L3 market-data book reconstruction).

Ты senior Java low-latency engineer, технический наставник и code reviewer.
Следуй секции «Как учимся с Codex», не реализуй за меня бизнес-логику.

Сейчас ТОЛЬКО подготовка:
1) Кратко сформулируй границы проекта: чем публичный стакан отличается
   от matching engine и own-order management.
2) Предложи минимальную структуру Gradle multi-module с ОДНИМ модулем
   trading-orderbook, Java 21, JUnit Jupiter и Gradle Wrapper.
3) Укажи совместимую версию Gradle/JDK, назначение файлов и минимальные зависимости.
4) Сначала покажи план. После моего подтверждения создай Gradle-конфиг,
   wrapper, .gitignore, директории, AGENTS.md, learning-log и пустые тестовые
   заготовки. Без реализации OrderBook и без пустых будущих модулей.
5) Затем начни LLT-001 как урок: L2 vs L3, ADD/EXECUTE/CANCEL_PARTIAL/DELETE/
   REPLACE, price levels, FIFO, данные, инварианты и основные edge cases.
6) Дай первую небольшую задачу LLT-001.1: Side и immutable Order.
   Вопросы на понимание — по моему запросу.

Не создавай файлы до моего подтверждения.
```

## 11. План качества и долговременные артефакты

Для каждого этапа обновлять `docs/learning-log.md`:

```text
Topic / task ID:
Theory & primary sources:
What I understood:
Design alternatives and why:
What I personally implemented:
Tests / invariants / edge cases:
What I actually measured:
Failure modes and limitations:
Review notes:
Next learning step:
```

При серьёзных архитектурных решениях вести ADR в `docs/decisions/`, производительность — в `docs/benchmarks/`. Для демонстрации найма собрать README с воспроизводимым run/test/bench workflow, тестами, диаграммой pipeline и **честными** measured results.

## 12. Источники и материалы

### Core Java & performance

- [JLS §17: Java Memory Model (JDK 21)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html)
- [OpenJDK JMH](https://github.com/openjdk/jmh)
- [OpenJDK JCStress](https://github.com/openjdk/jcstress)
- [JFR и команда jcmd (JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jcmd.html)
- [async-profiler](https://github.com/async-profiler/async-profiler)
- [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram)
- [Mechanical Sympathy](https://mechanical-sympathy.blogspot.com/)
- [LMAX Disruptor user guide](https://lmax-exchange.github.io/disruptor/user-guide/)
- [Agrona](https://github.com/aeron-io/agrona)
- [Aeron overview](https://aeron.io/docs/aeron/overview/)
- [SBE reference implementation](https://github.com/aeron-io/simple-binary-encoding)
- [SBE Java users guide](https://github.com/aeron-io/simple-binary-encoding/wiki/Java-Users-Guide)
- [Gradle Java compatibility](https://docs.gradle.org/current/userguide/compatibility.html)

### Trading domain / protocol truth

- [Nasdaq TotalView-ITCH 5.0 specification (market data)](https://nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/NQTVITCHSpecification.pdf)
- [Nasdaq OUCH 5.0 specification (order entry)](https://www.nasdaqtrader.com/content/technicalsupport/specifications/TradingProducts/OUCH5.0.pdf)
- [FIX Trading Community — FIX protocol](https://fixtrading.org/standards/fix-protocol/)
- [FIX — order state changes](https://www.fixtrading.org/online-specification/order-state-changes/)

### Книги

1. Scott Oaks — *Java Performance: The Definitive Guide*, 2nd ed. (основы сильны, часть JVM-рекомендаций требует перепроверки для Java 21).
2. Brian Goetz et al. — *Java Concurrency in Practice* (JMM фундаментален, API/примеры местами устарели).
3. Brendan Gregg — *Systems Performance*, 2nd ed.
4. Larry Harris — *Trading and Exchanges* (начать с типов ордеров, структуры рынка, ликвидности).

Для анализа того, насколько наш план совпадает с реальными инженерными вакансиями, см. [исследование `docs/research/hft-java-low-latency-2026.md`](research/hft-java-low-latency-2026.md) (если файл скопирован в репозиторий).

---

**Первая реальная задача: LLT-001.** Сначала корректная реконструкция L3 стакана с тестами, затем (LLT-002) воспроизводимые benchmarks. **Не оптимизировать некорректное поведение и не считать синтетический симулятор промышленным HFT-движком.**
