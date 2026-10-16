# Java Low-Latency Trading Systems Lab

> Учебный проект для перехода из Senior Java Backend в **Java Low-Latency / Electronic Trading / Trading Infrastructure Engineering**.
>
> **Формат:** теория → самостоятельная реализация → тесты → измерения → профилирование → обоснованная оптимизация. **Codex — наставник и reviewer, а не автор всего проекта.**
>
> **Статус:** спецификация и учебный план; код не реализован. Дата пересмотра: **15 октября 2026**.

## 1. Цель и границы

Мы строим в Java **детерминированный симулятор обработки рыночных данных и торговых заявок**, а не бот для реальной торговли, не готовую биржу и не прибыльную стратегию. Результат — проверяемый GitHub-проект и практическое понимание архитектуры и производительности Java trading systems.

**Изучаем:**

- **Core Java/JVM:** JIT, escape analysis, object layout, GC, safepoints, allocation profiling;
- **Concurrency:** Java Memory Model (JMM), happens-before, release/acquire, `VarHandle`, CAS, SPSC ring buffer, false sharing, backpressure;
- **Linux/CPU:** cache locality, branch prediction, scheduling, CPU affinity, NUMA, `perf`, JFR, async-profiler;
- **Measurement:** JMH, throughput, service time, queueing delay, end-to-end latency, p50/p99/p99.9, HdrHistogram, coordinated omission;
- **Trading domain:** public order book / market-data feed, sequence numbers, gap recovery, own-order state machine, pre-trade risk checks, deterministic replay;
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

## 5. Структура репозитория — создавать по мере надобности

```text
low-latency-trading/
├── README.md
├── AGENTS.md                       # создаёт Codex по правилам из README
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── gradle/wrapper/                # включая wrapper JAR и properties
├── .gitignore
├── docs/
│   ├── learning-log.md
│   ├── decisions/
│   ├── benchmarks/
│   └── research/                  # исследования/ссылки/разбор протоколов
└── trading-orderbook/
    └── src/
        ├── main/java/...
        └── test/java/...
```

**Позже** (не создавать пустые модули заранее): `trading-benchmarks`, `trading-market-data`, `trading-engine`, `trading-transport`, `trading-app`, `trading-concurrency-tests` (если потребуется отдельная интеграция JCStress).

В `AGENTS.md` будут инструкции только для AI-агента; README описывает проект и программу обучения. Никаких настоящих API-ключей, торговых credentials и рыночных лицензированных данных в репозитории.

## 6. Roadmap: инженерные компетенции и exit criteria

### Этап 1. LLT-001 — Correct Order Book (ориентир: 1–2 недели)

**Теория:** биржевой стакан L3 vs агрегированный L2; bid/ask, price-time priority; структуры `TreeMap`, `HashMap`, двусвязные списки; инварианты и тестирование на примерах.

**Реализация:** однопоточный *public book reconstruction* из последовательности учебных feed events: `ADD`, `EXECUTE`, `CANCEL_PARTIAL`, `DELETE`, `REPLACE`, `bestBid`, `bestAsk`, объём уровня, snapshot.

**Exit:** детерминированные тесты, обработка ошибок без частичной мутации, модельный reference checker, объяснённая сложность операций и зафиксированная политика ID.

### Этап 2. LLT-002 — Baseline & JVM Measurements (1–2 недели)

**Теория:** warmup, JIT, dead-code elimination, allocation rate, GC, safepoints; JMH mode throughput / average time / sample time; проблемы microbenchmarking.

**Реализация:** независимые JMH тесты ADD/EXECUTE/CANCEL/REPLACE и смеси операций, **подготовка входных данных вне измеряемого участка**. Нагрузочные данные реалистичны и не превращаются в тест одного `TreeMap.firstKey()`.

**Exit:** зафиксированы окружение, CPU/JDK/JVM flags, forks, warmup, измерения и профили; нет сравнения «среднее с p99» из разных условий.

### Этап 3. LLT-003 — Single Producer / Single Consumer (2 недели)

**Теория:** JMM, happens-before, publication, `VarHandle` acquire/release, visibility, false sharing, cache lines, bounded queues, idle strategy.

**Реализация:** собственный bounded SPSC ring buffer c power-of-two capacity, отдельные producer/consumer, явная `FULL`/`EMPTY` и политика overload. Затем сравнение с готовыми механизмами.

**Exit:** проверки порядка и отсутствия потерь/дубликатов при допустимой нагрузке, тесты wrap-around, shutdown, burst, slow consumer; **JCStress** для коротких многопоточных litmus/queue tests. Stress test не доказывает корректность сам по себе — дополнить рассуждением по JMM.

### Этап 4. LLT-004 — Memory / CPU Optimization (1–2 недели)

**Теория:** object layout, GC, locality, false sharing, branch predictability, preallocation, heap vs direct/off-heap memory.

**Реализация:** альтернативное хранение уровней/заявок, фиксированные buffer structures, Agrona. У всех версий — одинаковая семантика и проверка final state.

**Exit:** результаты до/после на одинаковых наборах данных; отмечены расходы памяти, сложность и возможное ухудшение tail latency.

### Этап 5. LLT-005 — Trading & Risk Simulation (2 недели)

**Теория:** разница между market-data orders и our own orders; lifecycle, ACK/REJECT/CANCEL, partial fills, position, notional limits, kill switch, virtual time.

**Реализация:** простая **демонстрационная** стратегия, отдельная машина состояний собственных заявок, simulated gateway, лимиты, детерминированное исполнение по явно выбранным правилам (без претензии на реалистичную fill-модель).

**Exit:** нет превышения лимитов; повторение входа даёт тот же output и position; обработаны duplicate/out-of-order gateway events по согласованному контракту; fail-closed там, где состояние неопределено.

### Этап 6. LLT-006 — Feed Protocols / Recovery / E2E (2–3 недели)

**Теория:** TCP, UDP multicast, message framing, snapshots, sequence gaps, FIX/ITCH/OUCH, SBE schemas, transport vs serialization, Aeron IPC/UDP.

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
| `CANCEL_PARTIAL(id, quantity)` | Снять **часть** объёма; при нуле удалить; факт отмены отличен от сделки |
| `DELETE(id)` | Полностью удалить видимую заявку |
| `REPLACE(oldId, newId, priceTicks, quantity)` | Удалить старую, добавить с новым идентификатором и новой ценой/объёмом; учебное правило FIFO: замена получает **новый приоритет в очереди** |

`REPLACE` сохраняет `side` старой заявки; `newId` должен быть свободен среди активных заявок (кроме случая явной будущей политики same-ID replace). Во всех операциях данные валидируются **до** мутации. Синхронизацию, вероятностное исполнение и работу с несколькими символами отложить.

### 7.3. Состояние и методы запросов

- `orderId: long` уникален среди **активных** заявок **в рамках одного инструмента**; допускаем повторное использование после удаления (учебная политика, не универсальное правило бирж);
- `side: BUY | SELL`, `priceTicks: long > 0`, `remainingQuantity: long > 0`;
- для price level: общий положительный объём, FIFO-порядок оставшихся заявок;
- запросы `bestBid()` = максимальная цена BUY, `bestAsk()` = минимальная цена SELL, `levelQuantity(side, priceTicks)`, `snapshot(depth)` / эквивалент;
- пустая сторона возвращает **отсутствие значения**, а не `0` или `Long.MAX_VALUE`;
- переполнение `long` для суммарных объёмов отклоняется заранее; `quantity <= remaining`;
- политика ошибок: **явный exception или typed result**; после ошибки книга не меняется;
- при полном удалении заявки удаляются её индекс, связь со списком, пустой уровень;
- `REPLACE` атомарен на уровне однопоточного API: при невалидном новом состоянии старая заявка остаётся;
- допускаем crossed/locked book как наблюдаемые состояния feed; не считаем их автоматическим поводом для matching.

**Baseline data structures:** `NavigableMap<Long, PriceLevel>` для каждой стороны, `HashMap<Long, OrderNode>` для поиска по ID, двусвязный список в каждом ценовом уровне. Ожидаемая сложность: lookup по ID — O(1) *в среднем*; вставка/удаление уровня — O(log P), где `P` число активных ценовых уровней; удаление известного node из двусвязного списка — O(1); best price в TreeMap — O(log P) в общем случае. **Не утверждать O(1) для всей операции ADD/DELETE.**

### 7.4. Тесты и Definition of Done

Минимальные тесты:

- пустой стакан; best bid/ask; уровень из 1 и нескольких заявок;
- множество уровней с двух сторон; корректный aggregate quantity;
- FIFO после ADD / частичного EXECUTE / CANCEL_PARTIAL;
- DELETE первого/среднего/последнего узла; удаление пустого уровня;
- частичное и полное EXECUTE, частичная и полная отмена;
- REPLACE с изменением цены/объёма, нового ID и FIFO position;
- неизвестный ID, повторный active ID, zero/negative quantities/prices;
- исполнение/отмена больше оставшегося объёма; переполнение агрегации;
- невалидная замена не оставляет книгу изменённой;
- серии событий с фиксированным seed и сопоставление со **второй простой независимой reference-моделью**, даже если она медленная;
- snapshot и стабильный checksum для deterministic replay.

**Definition of Done:** Gradle Wrapper собирает проект; unit + model-based tests проходят; контракты публичного API описаны; нет Spring/БД/сети/потоков; инварианты задокументированы; Codex сделал review; результаты и вопросы — в `docs/learning-log.md`. **Не измерять и не оптимизировать до завершения correctness baseline.**

**Ограничения модели:** настоящий ITCH содержит дополнительные поля и события, а правила order priority зависят от venue. Наш учебный контракт намеренно упрощён и не называется полной реализацией биржевого протокола. При переходе на ITCH читать конкретную спецификацию, а не подгонять её под учебные enum.

## 8. Performance: что и как измерять

### 8.1. Три разных уровня измерений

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

1. Codex объясняет **теорию** 5–15 минут чтения: определения, практический пример, что может пойти не так, 1–3 ссылки на первоисточники.
2. Задаёт **2–4 вопроса** на понимание (не экзамен ради экзамена); ждёт моих ответов, если я не попросил иной режим.
3. Предлагает **микрозадачу** с контрактом, тестами, критериями готовности и возможными ошибками.
4. **Я пишу основную бизнес-логику сам**. Codex может создавать build scripts, шаблоны, фикстуры и тестовую инфраструктуру по моему запросу.
5. После изменений делает **code review**: сначала correctness, затем сложность/allocations, потом стиль; не переписывает всё вместо меня.
6. При performance-изменении предлагает гипотезу, эксперимент, ожидаемые наблюдения и критерии отказа от оптимизации.
7. Фиксируем выводы в `docs/learning-log.md`; переходим к следующему шагу **только по моему согласию**.

### Правила для Codex

- Не писать целиком этапы или несколько слоёв системы за один запрос.
- Перед изменением спросить, что уже реализовано, прочитать README/AGENTS и текущий код; не придумывать состояние проекта.
- Не добавлять зависимости, которые ещё не нужны, и не создавать пустые модули заранее.
- Не вводить сложные абстракции, DI/ORM/HTTP endpoint ради привычной enterprise-архитектуры.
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
6) Задай мне 2–4 вопроса и дай первую небольшую задачу для самостоятельной реализации.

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

Для анализа того, насколько наш план совпадает с реальными инженерными вакансиями, см. [исследование `docs/research/hft-java-low-latency-2026.md`](docs/research/hft-java-low-latency-2026.md) (если файл скопирован в репозиторий).

---

**Первая реальная задача: LLT-001.** Сначала корректная реконструкция L3 стакана с тестами, затем (LLT-002) воспроизводимые benchmarks. **Не оптимизировать некорректное поведение и не считать синтетический симулятор промышленным HFT-движком.**
