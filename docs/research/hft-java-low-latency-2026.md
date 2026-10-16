# HFT / Java Low-Latency: обзор индустрии и технический аудит проекта

*Проверено: 15 октября 2026 года. Это обзор публичных источников, не внутренняя информация HFT-компаний. Состояние вакансий со временем меняется.*

## 1. Что реально представляет собой индустрия

Важно разделять четыре понятия:

1. **HFT** — узкий класс алгоритмических стратегий, для которых быстрый отклик и инфраструктурное преимущество особенно существенны.
2. **Electronic trading / eTrading** — более широкая экосистема торговых систем: ценообразование, OMS, risk, market data, execution, gateway, analytics; **не вся электронная торговля является HFT**.
3. **Low-latency engineering** — инженерная специализация, применимая как в HFT, так и в биржах, маркет-мейкерах, инвестиционных банках и провайдерах инфраструктуры.
4. **Quant research/development** — разработка/реализация математических моделей и стратегий; другая специализация, пересекающаяся с low-latency.

### Где Java точно имеет место

- **LMAX Group**, описание Software Developer (Java): собственная биржа на Core Java, микроcекундные задержки, большой акцент на acceptance / resilience / performance тестирование. [Первоисточник — LMAX Careers](https://careers.lmax.com/offers/?id=266F653A92).
- **Teza Technologies**, Trading Platform Developer: Core Java/C++, market data, order management, connectivity, Unix/Linux, binary protocols, multithreading/lock-free. [Teza Careers](https://jobs.ashbyhq.com/teza-technologies/28cde40f-178f-45f8-82ca-a913ef8b0812).
- **Goldman Sachs Electronic Trading**, Low-Latency Java/C++: zero-GC/event-based architecture, position management, trading platform, FIX, market data. [Goldman Sachs Careers](https://higher.gs.com/roles/180698).
- **Société Générale**, Senior Java Engineer – Low Latency: Core Java, CPU/memory/threading/GC, JMH, Linux, traders **и business analysts**, production support. [Société Générale Careers](https://careers.societegenerale.com/en/job-offers/senior-java-engineer-low-latency-trading-systems-m-f-d-26000G31-en) (публикация 3 июля 2026).
- **Jane Street** — полезный *контрпример* «все HFT пишут на Java»: Low-Latency Engineer работает преимущественно с OCaml и небольшим количеством C/C++, важны CPU/cache/kernel bypass; Java рассматривается как полезный опыт managed-runtime optimization. [Jane Street Careers](https://www.janestreet.com/join-jane-street/position/6254435002/).

**Вывод:** Java — совершенно реальный путь в low-latency trading, но не универсальный язык для всех компаний и самого быстрого sub-microsecond execution path. Подбирать позиции по **задачам и стекам**, не только по надписи «HFT».

### Близкие к твоему опыту вакансии

Искать по названиям **Java Low-Latency Engineer, Electronic Trading Software Engineer, Trading Systems Engineer, Market Data Engineer, Exchange Connectivity Engineer, Execution Platform Engineer**. Полезны также **Core Java Engineer (Trading)** и **High-Performance Java Engineer**. Готовность к работе в офисе/на trading floor часто важна. **Наличие онлайн-объявления не гарантирует, что вакансия сейчас открыта.**

## 2. Что инженеры действительно делают

По описаниям вакансий и спецификаций протоколов:

- реализуют обработчики real-time market data, order-book reconstruction, reference data и протоколы бирж;
- разрабатывают/order flow, OMS, gateway, ACK/reject/cancel/fill reconciliation;
- пишут pre-trade risk checks и интеграции с risk/position services;
- оптимизируют задержки через профилирование CPU/JVM/GC/сети и понимание cache hierarchy;
- поддерживают симуляторы/replay/backtesting и performance regression testing;
- расследуют production incidents, sequence gaps, проблемы очередей и деградацию latency;
- общаются с трейдерами, quant engineers, операционными и compliance-командами.

**Системные/бизнес-аналитики бывают.** Например, вакансия Société Générale явно говорит о сотрудничестве с business analysts. Но в командах около торгового ядра постановки чаще обсуждаются непосредственно с traders/quants/engineering leads. Не стоит считать HFT миром «совсем без аналитиков».

**Математика:** для infrastructure engineer — чаще дискретная математика, корректная арифметика денег/размеров, элементарная статистика измерений. Для quant/strategy и pricing нужны более глубокие quantitative skills. В отдельных low-latency интервью могут проверять вероятность и общую математическую сообразительность.

## 3. Главные уроки для архитектуры учебного проекта

### 3.1. Market data ≠ Matching engine ≠ Our orders

Это три разных контекста:

| Подсистема | Кто порождает изменения | Задача |
|---|---|---|
| Market-data book | Биржевой feed | Отразить публичные заявки/уровни как пришли |
| Matching engine | Собственная биржа | Принять и сопоставить поступившие заявки по правилам venue |
| Own order lifecycle | Собственная стратегия + биржевой gateway | Отслеживать отправку, подтверждения, исполнение, отмены и позиции |

В первом учебном модуле реализуется **только реконструкция книги L3 из внешних событий**. Эта постановка ближе к типичной задаче Java market data engineer. Стадия own order simulation будет позже.

### 3.2. События не сводятся к ADD/CANCEL/EXECUTE

Nasdaq TotalView-ITCH 5.0 определяет Add, Executed, Executed With Price, Cancel (частичное уменьшение), Delete (полное), Replace. Наш учебный API должен хотя бы сохранять эти различия. [Nasdaq ITCH 5.0](https://nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/NQTVITCHSpecification.pdf); также [Nordic TotalView ITCH — Appendix A](https://www.nasdaq.com/docs/2025/11/13/Nordic-Equity-TotalView-ITCH-3.04.5.pdf).

**Не надо сразу делать парсер ITCH.** Сначала валидный доменный event stream. Из реального протокола позже можно реализовать ограниченное подмножество и явно документировать несовпадения (IDs, timestamps, symbol mapping, replace semantics, gap recovery).

### 3.3. ITCH, OUCH, FIX и SBE — разные сущности

- **ITCH:** market data protocol/feed, биржа сообщает обновления публичного стакана.
- **OUCH:** order-entry specification; отправка собственных заявок/управление ими (venue-specific). [Nasdaq OUCH 5.0](https://www.nasdaqtrader.com/content/technicalsupport/specifications/TradingProducts/OUCH5.0.pdf).
- **FIX:** протокол обмена бизнес-сообщениями, в том числе ордерами, execution reports и market data; его не нужно путать с транспортом или одним конкретным wire format. [FIX Trading Community](https://fixtrading.org/standards/fix-protocol/).
- **SBE:** отдельный бинарный способ encoding/decoding; не является автоматически кодеком для ITCH. [SBE project](https://github.com/aeron-io/simple-binary-encoding).
- **Aeron:** transport (UDP/unicast/multicast/IPC), Archive и Cluster — отдельные компоненты, не обязательная часть каждой HFT системы. [Aeron Overview](https://aeron.io/docs/aeron/overview/).

### 3.4. Риски и корректность сильнее красивых бенчмарков

В production-контуре критично не только время доставки сигнала, но и то, **насколько система знает, что её состояние корректно**: sequence gaps, обрыв, duplicated messages, recovery, риск-лимиты, kill switch, order acknowledgements и reconciliation.

**Стакан со сломанной последовательностью событий нельзя считать достоверным.** Учебное поведение: `STALE` → остановка стратегии → recovery snapshot/replay → `LIVE` после валидации.

## 4. Методика измерений: что добавили после проверки

1. **JMH** — для сравнений изолированных методов/структур данных. Сам JMH подчёркивает важность корректного setup/annotation processing/isolated harness. [OpenJDK JMH](https://github.com/openjdk/jmh).
2. **JCStress** — проверка Java concurrency outcomes и JMM litmus; случайная нагрузка не доказывает отсутствие race conditions. [OpenJDK JCStress](https://github.com/openjdk/jcstress).
3. **JFR / async-profiler / Linux perf** — понять, почему benchmark показывает соответствующие задержки; профилирование само может влиять на latency. [JDK 21 JFR / jcmd](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jcmd.html), [async-profiler](https://github.com/async-profiler/async-profiler).
4. **HdrHistogram** — для end-to-end и tail-latency, с продуманным потоком записи данных и возможной корректировкой coordinated omission, если модель нагрузки требует этого. [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram).
5. **Раздельные определения latency**: обработка операции в памяти ≠ задержка в очереди ≠ event-to-action в процессе ≠ сетевой round-trip ≠ время исполнения на бирже.
6. **Нагрузки**: steady, burst, overload. Если система не успевает — фиксировать потерянные/отклонённые события, а не сообщать красивый p99 только для успешно обработанных.

Цель обучения — не выдать якобы промышленное «p99=2 µs» на Windows/WSL, а воспроизводимо объяснить измеренное поведение Java 21 при контролируемой нагрузке.

## 5. Зачем single-writer и зачем библиотеки

- **LMAX Disruptor** вырос из потребности передавать события между потоками с низкой задержкой; User Guide описывает preallocation, sequencer и wait strategies. [LMAX Disruptor](https://lmax-exchange.github.io/disruptor/user-guide/).
- **Agrona** полезна для высокопроизводительных буферов и данных; изучать после собственной очереди/базовых структур, а не подменять ей понимание JMM. [Agrona](https://github.com/aeron-io/agrona).
- **SBE** предпочитает компактные binary layouts, copy-free/streaming access; misuse flyweight encoders/decoders может приводить к некорректной обработке. [SBE](https://github.com/aeron-io/simple-binary-encoding/wiki/Java-Users-Guide).
- **Aeron** пригодится, когда появляется реальная граница между потоками/процессами/хостами; для первого single-process order book его добавление — преждевременно. [Aeron](https://aeron.io/docs/aeron/overview/).

Нельзя утверждать, что `CAS` всегда быстрее locks, `off-heap` всегда быстрее heap или `busy-spin` всегда оптимален: это **гипотезы**, проверяемые под конкретным workload/железом.

## 6. Итог аудита первоначального README

| Компонент | Аудит | Изменения |
|---|---|---|
| Старт с Java 21 + Order Book | Верно | Уточнили реконструкцию L3, не matching |
| TreeMap + HashMap + nodes | Подходит как baseline | Добавили aggregate quantity, FIFO и сложность операций |
| LLT-001 с тремя событиями | Слишком упрощено | `CANCEL_PARTIAL`, `DELETE`, `REPLACE` |
| «Рыночные заявки» и simulated gateway в одной схеме | Семантически неявно | Разделили market state / our orders |
| Performance через JMH | Не хватает | 3 уровня измерений, reproducibility, open-loop/closed-loop |
| Стресс-тесты очереди | Не хватает | JCStress + теоретические JMM аргументы |
| ITCH и SBE | Нужна строгая разница | ITCH — протокол market data, SBE — иной codec |
| Recovery/sequence integrity | Не хватало | `STALE`, gap detection, snapshot/replay |
| CPU/GC/JFR/async-profiler | Верно | Сохранили и добавили caveats профилировщика |
| Aeron | Полезно, но не всем нужно | Отложили до реальной transport-задачи |
| Codex teacher mode | Верно | Более чёткие маленькие задачи, запрет самовольной реализации |

## 7. Что остаётся за рамками текущего ресерча

- Закрытые детали production-архитектур и реальные latency distributions конкретных фирм; маркетинговые цифры не равны твоим будущим benchmarks.
- Лицензии и доступность реальных исторических market-data feeds; для MVP использовать синтетический поток.
- Региональные разрешения на работу/релокацию и состояние конкретных вакансий на момент подачи.
- Универсальная «лучшая» настройка GC, очереди, NUMA или network stack — её нет вне конкретных измерений.

**Рекомендация:** начинать с LLT-001, но планировать карьерную специализацию как **Java Low-Latency Trading Infrastructure**, не считать разработку прибыльной стратегии необходимым условием. Самый убедительный результат для интервью — корректный движок, воспроизводимый harness, реальные профили и технический отчёт по trade-offs.
