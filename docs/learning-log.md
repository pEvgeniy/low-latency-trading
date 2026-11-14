# Learning log

Записи ниже сохраняют историю решений и выполненных проверок. Текущий контракт задаёт README.md:
с 16 октября 2026 `orderId > 0`, CANCEL_PARTIAL строго меньше остатка; старые записи про любой long ID
и результаты тестов относятся к предыдущему контракту. Теория по предпочтению учащегося изучается
в отдельном чате, здесь практика и точечные объяснения; обязательный опрос отменён.

## 2026-10-16 — Подготовка к LLT-001

- Topic / task ID: LLT-001, инфраструктура проекта.
- Theory & primary sources: README.md, разделы 2, 7 и 9; [Gradle Java compatibility](https://docs.gradle.org/current/userguide/compatibility.html); [JUnit 6.0](https://docs.junit.org/6.0.0/overview.html).
- What I understood: заполняет учащийся после обсуждения.
- Design alternatives and why: Gradle multi-project с одним Java-модулем trading-orderbook; Kotlin DSL; Java 21; JUnit Jupiter 6.0.0. Сохраняем выбранный Gradle 9.6.0.
- What I personally implemented: бизнес-логика ещё не реализована; Codex подготовил инфраструктуру по запросу.
- Tests / invariants / edge cases: пустые OrderBookTest и OrderBookModelTest с TODO; корректность стакана ещё не проверяется.
- What I actually measured: performance-измерений нет.
- Failure modes and limitations: заготовки тестов не содержат assertions; успешная сборка не означает готовность LLT-001.
- Review notes: `gradlew.bat clean build --console=plain` завершился BUILD SUCCESSFUL на Amazon Corretto 21.0.4 / Gradle 9.6.0. Заготовки тестов компилируются, исполняемых тестов пока нет. Wrapper обновлён задачей wrapper; SHA-256 его JAR совпадает с официальным значением, distributionSha256Sum закреплён по [официальному списку](https://gradle.org/release-checksums/). Уже распакованный кеш дистрибутива не означает повторную проверку ZIP при этой сборке.
- Next learning step: согласованный урок LLT-001, вопросы на понимание и первая самостоятельная микрозадача.

## 2026-10-16 — LLT-001: модель публичного L3 стакана

- Topic / task ID: LLT-001, вводный урок.
- Theory & primary sources: README.md §7; [Nasdaq TotalView-ITCH 5.0, §1.3–1.4](https://nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/NQTVITCHSpecification.pdf); [TreeMap, Java 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeMap.html); [HashMap, Java 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html).
- What I understood: ожидаются ответы учащегося на вопросы по L2/L3, FIFO, atomic REPLACE и crossed book.
- Design alternatives and why: обсуждаем baseline из индекса ID, упорядоченных price levels и FIFO-списков; это учебный контракт, а не полная модель ITCH.
- What I personally implemented: пока ничего; первая микрозадача — Side и immutable Order с валидацией и unit tests, после обсуждения вопросов.
- Tests / invariants / edge cases: положительные priceTicks и remainingQuantity, ненулевой side; уникальность активных ID проверяется будущей книгой.
- What I actually measured: измерений нет.
- Failure modes and limitations: вопросы ещё не разобраны, модель данных учащимся ещё не реализована и не прошла review.
- Review notes: ожидается самостоятельное решение.
- Next learning step: ответы на вопросы, затем первая микрозадача и review; дальнейшие шаги только по согласию учащегося.

## 2026-10-16 — LLT-001: Side и immutable Order

- Topic / task ID: LLT-001, минимальная модель отдельной заявки.
- Theory & primary sources: README.md §7.3; ранее согласованный контракт Side и Order.
- What I understood: выводы учащегося пока не зафиксированы.
- Design alternatives and why: record с четырьмя компонентами и compact constructor; side не null, priceTicks и remainingQuantity строго положительны. orderId допускает любой long; уникальность активных ID относится к будущей книге.
- What I personally implemented: по прямому запросу пользователя Codex реализовал Side, Order и OrderTest; это не самостоятельная реализация учащегося.
- Tests / invariants / edge cases: 15 проверок, включая обе стороны, null, ноль, отрицательные значения, Long.MIN_VALUE и Long.MAX_VALUE. Убрано разрешение Gradle на отсутствие обнаруженных тестов.
- What I actually measured: performance-измерений нет; конструирование и проверки O(1).
- Failure modes and limitations: NullPointerException для null side, IllegalArgumentException для неположительных цены и остатка. Immutable состояние не требует синхронизации собственных полей; контракт будущей книги остаётся однопоточным.
- Review notes: `gradlew.bat build --console=plain` на JDK 21 завершился BUILD SUCCESSFUL; 15 tests, 0 failures, 0 errors, 0 skipped. OrderBook, события и методы изменения количества не реализованы.
- Next learning step: обсуждение реализации по запросу; следующая задача только по согласованию.

## 2026-10-16 — Pragmatic DDD + DOD: обновление плана

- Topic / task ID: архитектурное уточнение существующего roadmap; нумерация LLT-001–LLT-006 сохранена, первый шаг явно обозначен LLT-001.1.
- Theory & primary sources: README.md §2.1–2.2, §5–7 и §9; требования пользователя к Pragmatic DDD/DOD. Исследование docs/research/hft-java-low-latency-2026.md сохранено без изменений.
- What I understood: выводы учащегося не подменяются внесением документации; требуется закрепление на практике.
- Design alternatives and why: один Bounded Context Market Data Reconstruction; OrderBook — Aggregate Root, Order — immutable snapshot с identity по ID и value-based record equality. Domain-код независим от infrastructure. Логические пакеты — ориентир, перенос существующего кода не требуется.
- What I personally implemented: Codex обновил только README.md, AGENTS.md и этот журнал. Книга, уровни, события и orchestration не реализованы; production-код, тесты и Gradle не менялись.
- Tests / invariants / edge cases: новый контракт требует orderId > 0 и 0 < cancelQuantity < remainingQuantity; полное снятие — DELETE. Сохраняются atomic REPLACE, FIFO, переполнение агрегатов, отсутствие частичной мутации и детерминизм.
- What I actually measured: новых измерений и запусков тестов нет; изменение документационное. Baseline/профилирование и DOD-эксперименты запланированы на соответствующие этапы.
- Failure modes and limitations: текущие Order и OrderTest допускают неположительные ID. Это известное несоответствие новой спецификации, оставленное для отдельной практической задачи. Старый успешный build его не проверял; обработчиков CANCEL_PARTIAL ещё нет. В исходных документах обозначения LLT-001.1 не было, теперь оно явно закреплено без перенумерации этапов.
- Review notes: исключены обязательные слои/интерфейсы/factories/repositories, CQRS/event-sourcing framework и новые Gradle-модули. Сохранены JVM/JIT/GC/JMM, concurrency, Linux/networking, Agrona/SBE/Aeron, JMH/JCStress и market microstructure. LLT-002 уточнён для измерений объектной модели, LLT-003 — ownership, LLT-004 — DOD, LLT-005 — отдельные доменные границы, LLT-006 — адаптеры/recovery/E2E.
- Next learning step: LLT-001.1 по-прежнему только самостоятельные Side и immutable Order с unit tests. Существующая реализация Codex не считается выполнением учащимся. Следующая задача не начата.

## 2026-10-16 — PriceLevel на Java Collections

- Topic / task ID: LLT-001, PriceLevel по прямому запросу пользователя.
- Theory & primary sources: README.md §7.6 и функциональный контракт пользователя.
- What I understood: выводы учащегося пока не зафиксированы.
- Design alternatives and why: insertion-order LinkedHashMap объединяет локальный ID-индекс и FIFO без собственного списка nodes. Package-private класс, single-writer, наружу только immutable Order и detached unmodifiable List snapshot. Не добавлены новые зависимости или маршрутизация событий.
- What I personally implemented: Codex реализовал PriceLevel и PriceLevelTest по прямому запросу; это не самостоятельная работа учащегося. Order, OrderTest и Gradle не менялись в этой задаче.
- Tests / invariants / edge cases: 29 проверок PriceLevel, включая обе стороны, несовпадение уровня, дубликат/неположительный ID, null, неизвестные ID, invalid reduce, FIFO, удаление первого/среднего/последнего, полное уменьшение, Long.MAX_VALUE, overflow до мутации, повторное использование ID и изоляцию snapshots. 500 операций с seed 101 сверены с независимой ArrayList-моделью.
- What I actually measured: performance-измерений нет. Lookup/reduce/remove O(1) в среднем, add амортизированно O(1) в среднем; snapshot O(n) времени/памяти; aggregate/isEmpty O(1). Partial reduce создаёт новый Order; boxed ID и map entries — часть baseline.
- Failure modes and limitations: reduce — техническое уменьшение вплоть до нуля, не обработчик CANCEL_PARTIAL; event-specific ограничения проверит будущий OrderBook. Неизвестный ID в мутациях — NoSuchElementException; недопустимые аргументы — IllegalArgumentException, null — NullPointerException, overflow — ArithmeticException. Пустой уровень допустим. Глобальная уникальность ID и удаление уровня из книги пока вне scope. Legacy Order ещё разрешает неположительные ID, add уровня их отклоняет.
- Review notes: `gradlew.bat build --console=plain` на JDK 21 завершился BUILD SUCCESSFUL; 44 теста (15 Order + 29 PriceLevel), 0 failures/errors/skipped. Проверен git diff --check. OrderBook и события не реализованы.
- Next learning step: обсуждение/review по запросу; следующий компонент автоматически не начинаем.

## 2026-10-16 — Order: положительный orderId

- Topic / task ID: LLT-001.1, приведение ID к актуальному контракту по прямому запросу.
- What I personally implemented: Codex добавил orderId > 0 в compact constructor Order; ноль и отрицательные значения вызывают IllegalArgumentException. Остальные компоненты и immutable контракт сохранены.
- Tests / invariants / edge cases: OrderTest проверяет отклонение Long.MIN_VALUE, -1, 0 и допустимость 1, Long.MAX_VALUE. Из PriceLevel удалены дублирующая проверка ID и legacy-тест, который после изменения мог бы проходить за счёт исключения из конструктора Order вместо вызова add.
- Review notes: gradlew.bat build --console=plain — BUILD SUCCESSFUL на JDK 21; README и AGENTS синхронизированы. Исторические записи выше описывают прежний контракт, расхождение orderId устранено.
- What I actually measured: performance-измерений нет; проверка остаётся O(1).
- Next learning step: продолжение самостоятельной практики и review по запросу; следующие компоненты не реализованы.

## 2026-10-16 — OrderBook: первая итерация A/B/C

- Topic / task ID: LLT-001, управление заявками и применение внешних событий.
- Theory & primary sources: README.md §7.2–7.4 и §7.7; прямой запрос пользователя реализовать этапы A/B/C.
- What I understood: выводы учащегося не подменяются готовой реализацией.
- Design alternatives and why: две TreeMap сторон и глобальный HashMap ID → PriceLevel. Индекс не дублирует immutable Order snapshots, find читает актуальную заявку из уровня. OrderBook — Aggregate Root, PriceLevel остаётся внутренним; BookEvent — sealed-набор records внешних фактов, проверяемых при apply. Нет matching или application/infrastructure-слоёв.
- What I personally implemented: Codex по прямому запросу реализовал OrderBook, BookEvent, OrderBookTest и OrderBookModelTest. Это не самостоятельная реализация учащегося. Gradle, Order и PriceLevel в этой задаче не менялись.
- Tests / invariants / edge cases: глобальные дубликаты ID, ID reuse, обе стороны, несколько уровней, удаление последнего уровня, точный ID исполнения, FIFO при уменьшении, полное исполнение, строгая частичная отмена, REPLACE на другую/ту же цену и новый приоритет. Проверены ошибки полей/ID/null, overflow ADD/REPLACE и сохранение очередей, агрегатов, лучших цен и глобального индекса после отклонения. Same-price REPLACE проверяет итоговую сумму с вычетом старого остатка, в том числе у Long.MAX_VALUE. Crossed/locked book не инициирует сделок.
- What I actually measured: performance-измерений нет. Поиск по ID O(1) в среднем; мутации с деревом и лучшие цены O(log P); FIFO snapshot уровня O(log P + n) времени и O(n) памяти.
- Failure modes and limitations: отклонение domain validation атомарно, откат после VM/resource failures не обещается. Книга не thread-safe, все обращения однопоточные. Есть snapshot одного уровня, но полный snapshot(depth), checksum и завершение всего DoD LLT-001 остаются дальнейшей работой.
- Review notes: gradlew.bat build --console=plain — BUILD SUCCESSFUL на JDK 21. 57 tests, 0 failures/errors/skipped (16 Order, 26 PriceLevel, 12 OrderBook, 3 model/replay seeds). Для каждого seed 1000 событий сравниваются после каждого шага с независимой list-моделью и повторным replay. git diff --check прошёл.
- Next learning step: разбор реализации по запросу; к benchmarks и следующим задачам автоматически не переходим.

## 2026-10-16 — OrderBook: одна публичная точка мутации

- Topic / task ID: LLT-001, сужение API агрегата по запросу пользователя.
- Design alternatives and why: apply(BookEvent) — единственная публичная точка изменения состояния; add/remove/execute/cancelPartial/replace приватные. Публичные read-only запросы сохранены.
- What I personally implemented: Codex изменил видимость методов, перевёл OrderBookTest на apply и синхронизировал README/AGENTS. Model-based тесты уже использовали apply.
- Tests / invariants / edge cases: прежние сценарии FIFO, глобальных ID, overflow, atomic REPLACE и ошибок выполняются через публичный событийный контракт; проверка возврата из remove заменена проверкой отсутствия удалённого ID.
- Review notes: gradlew.bat build --console=plain — BUILD SUCCESSFUL на JDK 21; бизнес-семантика и сложность операций сохранены.
- What I actually measured: performance-измерений нет.
- Next learning step: разбор и самостоятельная практика по запросу.

## 2026-10-16 — Параметризованные негативные тесты

- Topic / task ID: LLT-001, ограниченный рефакторинг unit tests по запросу.
- What I personally implemented: Codex перевёл две группы повторяющихся проверок на ParameterizedTest/MethodSource: невалидные BookEvent и невалидные добавления PriceLevel. Каждый набор явно задаёт название, вход и ожидаемый exception; switch, вычисляющий ожидаемое исключение из события, удалён.
- Design alternatives and why: каждый сценарий запускается со свежей книгой/уровнем и отдельно отображается в отчёте. Последовательные lifecycle/model-based сценарии и уже подходящие EnumSource/ValueSource сохранены, общей тестовой абстракции не добавлено.
- Tests / invariants / edge cases: прежние проверки состояния и сценарии сохранены; production-код и Gradle не менялись.
- Review notes: gradlew.bat build --console=plain — BUILD SUCCESSFUL на JDK 21. 82 тестовых запуска: 34 OrderBook, 29 PriceLevel, 16 Order, 3 model/replay; failures/errors — 0. Увеличение числа запусков связано с выделением существующих случаев в отдельные параметризованные тесты. git diff --check прошёл.
- What I actually measured: performance-измерений нет.
- Next learning step: самостоятельная практика и review по запросу.

## 2026-10-16 — Исправления финального review LLT-001

- Topic / task ID: LLT-001, исправление reference checker и реализация snapshot/checksum по прямому запросу.
- Design alternatives and why: OptionalLong min/max вместо sentinel для expected best prices; BookSnapshot с immutable nested Level и защитными копиями списков. Depth — количество уровней на каждой стороне. Checksum — SHA-256 полного canonical L3 state v1, все числа big-endian long, цены best-first и заявки FIFO. Без ordinal/hashCode/clock; независим от истории и depth.
- What I personally implemented: Codex исправил checker, добавил BookSnapshot, OrderBook.snapshot/checksum и тесты; это не самостоятельная реализация учащегося. DDD-граница агрегата сохранена, изменяемые уровни не выдаются. Gradle и зависимости не менялись.
- Tests / invariants / edge cases: максимальная цена BUY/SELL, генератор с ценами 1/Long.MAX_VALUE, depth 0/1/2/MAX/negative, сортировка сторон, FIFO и суммы, защитные копии и неизменяемые вложенные списки. Golden SHA-256 для пустой книги и одной BUY-заявки независимо рассчитаны через .NET SHA256 по документированным числам. Проверены поля, FIFO, глубокие уровни и независимость checksum от истории. Отклонённые события сохраняют полный snapshot/checksum. 3000 model-based событий сравниваются после каждого шага с независимой моделью и replay.
- What I actually measured: performance-измерений нет; snapshot O(log P + L + N) времени/O(L + N) памяти, checksum O(P + N) времени/памяти через полный snapshot. Это диагностический baseline.
- Review notes: gradlew.bat build --console=plain — BUILD SUCCESSFUL на JDK 21; 96 запусков, 0 failures/errors/skipped (12 BookSnapshot, 5 model, 34 OrderBook, 16 Order, 29 PriceLevel). Два замечания review устранены. Исторические записи об отсутствии snapshot/checksum описывают прежнее состояние.
- Failure modes and limitations: hash equality не доказывает точное равенство, поэтому model-based tests сравнивают и snapshots. API однопоточный; формат checksum v1 закреплён тестами. Переход к измерениям без отдельного согласования не выполнялся.
- Next learning step: разбор изменений и согласование завершения этапа; LLT-002 автоматически не начинается.

## 2026-10-17 — LLT-002: первый JMH, indexed for vs enhanced for

- Topic / task ID: вводное упражнение по JMH, по прямому запросу пользователя.
- Theory & primary sources: [отчёт](benchmarks/2026-10-17-array-sum.md); JLS 21 §14.14.2, OpenJDK JMH samples и GCProfiler.
- What I personally implemented: Codex добавил отдельный source set jmh, JMH 1.37 + annotation processor и JavaExec task, два benchmark с int[10_000] и подготовкой в Setup(Level.Trial). Новых production dependencies/модулей нет, OrderBook не менялся.
- Tests / invariants / edge cases: перед trial оба метода проверяют сумму 49_995_000; возвращается primitive long. Unit tests запускаются независимо; build успешен, 96 запусков прошли до замера; dry-run задачи test не содержит jmh.
- What I actually measured: 2 метода × Throughput/AverageTime, 5×1 s warmup, 5×1 s measurement, 3 forks, 1 thread, -prof gc. Raw stdout/JSON и окружение сохранены. Throughput: indexed 0,887091 ± 0,028165, enhanced 0,901070 ± 0,074772 ops/us. AverageTime: indexed 1,073010 ± 0,165682, enhanced 1,122251 ± 0,031568 us/op. gc.alloc.rate.norm около 0,007–0,008 B/op, GC count 0.
- Design alternatives and why: source set вместо нового модуля/внешнего Gradle plugin; JMH изолирован от test/main. Один op — полное суммирование массива. Через javap подтверждён индексный bytecode обоих вариантов, без Iterator.
- Failure modes and limitations: CI пересекаются, разные режимы ранжируют средние по-разному; уверенного победителя нет. Неоднородность измерений и outlier не скрыты, причины не установлены. Windows/HypervisorPresent, affinity/frequency/термальный режим не контролировались. Profiler overhead отдельно не измерен; это не benchmark книги, не E2E/p99 и не утверждение zero-GC.
- Review notes: полный JMH завершился BUILD SUCCESSFUL, 12 fork-запусков. Результаты не обосновывают замену одного синтаксиса другим; подробности и команды в отчёте.
- Next learning step: обсуждение измерений; новые benchmarks и оптимизации без согласования не начинаем.

## 2026-10-17 — PrintCompilation: проверка падения warmup throughput

- Topic / task ID: LLT-002, диагностический повтор по прямому запросу пользователя.
- What I personally implemented: Codex добавил opt-in property jmhJvmArgs → JMH -jvmArgsAppend, запустил те же 2 benchmark/2 режима с 5×1 s warmup, 5×1 s measurement, 3 forks, 1 thread, GC profiler и PrintCompilation. Benchmark source не менялся, SHA-256 совпадает с исходным замером.
- What I actually measured: полный прогон завершился BUILD SUCCESSFUL. В enhancedFor/thrpt/fork 1 warmup: 1,939 → 1,975 → 1,767 → 0,885 → 0,891 ops/us. Level 4 метода зарегистрирован на 174–175 ms, повторная level 4 компиляция JMH stub — 1215–1219 ms; последняя запись этих методов — 1223 ms. Во всех 12 forks последние распознаваемые записи benchmark/stub находятся на 1211–1272 ms, раньше обычного падения warmup 3–4.
- Design alternatives and why: диагностика включена именно в forks, в новую папку, исходный baseline сохранён. Raw output, JSON, выделенные JIT-строки, timeline и отчёт сохранены в docs/benchmarks.
- Failure modes and limitations: прямого совпадения новой benchmark/stub-компиляции с резким падением не обнаружено; другая служебная JIT-активность есть. Это не исключает влияние JIT и не доказывает scheduling/frequency-причину. Общий stdout частично перемешан, неоднозначные warmup поля timeline оставлены null. PrintCompilation сам влияет на эксперимент, deoptimization и частоты не трассировались.
- Review notes: [разбор](benchmarks/2026-10-17-array-sum-print-compilation.md). Production-код и параметры benchmark не менялись, только опциональное forwarding JVM diagnostics и документация. Unit tests во время нагрузки не запускались.
- Next learning step: возможное сравнение с P-core affinity и наблюдением effective frequency либо отдельная deoptimization/JFR-трасса; автоматически не запускать.

## 2026-10-17 — LLT-002: OrderBook baseline

- Topic / task ID: отдельный OrderBookBenchmark по прямому запросу пользователя; production-код неизменён.
- What I personally implemented: Codex добавил benchmark с 10 000 исходных активных заявок, BookEvent[1000] и seed 20261017; подключил main output к JMH source set и опциональный jmhInclude. Никаких новых модулей и production dependencies.
- Design alternatives and why: batch из 200 циклов ADD→EXECUTE→CANCEL_PARTIAL→REPLACE→DELETE временных заявок восстанавливает baseline/FIFO сам, без per-invocation reset. Измеряется фиксированная смесь 20% каждого события. Random/генерация в Setup(Level.Trial), OperationsPerInvocation(1000) нормализует ops/s и B/op на событие.
- Tests / invariants / edge cases: в каждом trial два preflight replay сравниваются с полным baseline snapshot/checksum, проверяются исходные ID-индекс и отсутствие временных ID. Все три forks прошли; checksum ece2743988bba9757a7017554c8df21c9fb8f82bb8bc52be706fe3080f06df13. Подготовительная build/jmhClasses успешна, unit tests UP-TO-DATE; во время benchmark тестов не было.
- What I actually measured: Throughput 25 267 673 ± 531 478 events/s (99,9% CI), gc.alloc.rate.norm 214,400272 B/event; 3 forks, 5×1 s warmup, 5×1 s measurement, 1 thread, -prof gc. Batch=1000 events. GC count 245 и GC time 128 ms суммарно за measurement iterations; это не latency percentiles.
- Failure modes and limitations: постоянные исходные уровни и 10 000 заявок не меняются, изменяются только временные IDs; никакого level churn, decode, сети или E2E. Синтетический повторяющийся workload, не универсальное «25 млн market-data msg/s». G1/default heap, Windows/i5-13600KF/HypervisorPresent, affinity/frequency не контролировались. Profiler overhead и атрибуция allocations отдельно не исследованы.
- Review notes: [отчёт](benchmarks/2026-10-17-orderbook-baseline.md), JSON, stdout, source snapshots, commit 1fffe78f193e37bc83a0a4110412623f0ec38c51, hashes и environment сохранены. Measured tree dirty с benchmark/config поверх commit; production src/main/java соответствует commit. Полный прогон BUILD SUCCESSFUL.
- Next learning step: обсуждение baseline; менять production-код или запускать следующий эксперимент без согласования не начинаем.

## 2026-10-17 — LLT-002: JFR allocation investigation

- Topic / task ID: объяснение 214,4 B/event по прямому запросу; production-код не менялся.
- Theory & primary sources: [отчёт](benchmarks/2026-10-17-orderbook-jfr.md), OpenJDK JMH JFR profiler и JDK21 ObjectAllocationSample implementation.
- What I personally implemented: Codex добавил opt-in jmhJfrConfig, JMH-only postprocessor для сохранения каждого fork, JFC и read-only анализатор JFR. Записаны три forks, 5×1 s warmup/measurement, один поток, GC + JFR. Portable JMC 9.1.2 запущен с записью, native UI визуально не проверен; есть OSGi startup error, успешное открытие редактора не подтверждено. Числа проверены через JFR consumer API.
- What I actually measured: диагностический прогон 15 287 556 ± 6 473 216 events/s, 214,822440 B/event; это не новый performance baseline. После исключения первого chronological sample каждого потока: Long 80,22%, Order 9,97%, LinkedHashMap.Entry 5,08%, HashMap.Node 4,73% weighted bytes. Основные стеки внутри production applyBatch; steady-state TreeMap.Entry samples отсутствуют при существующих уровнях.
- What I understood: sampling weights не равны размерам объектов. Первые worker samples включают 20–26 GB warmup carry-in, поэтому raw 91,57% Long искажены. Raw и sensitivity tables сохранены отдельно. Get/containsKey/remove с long в Map<Long,...> тоже могут создавать Long.
- Design alternatives and why: отдельная diagnostic JVM с Instrumentation измерила shallow sizes Long24 / Order40 / HashMap.Node32 / LinkedHashMap.Entry40. Модель цикла 32 Long + 4 Order + 2 узла каждой map даёт (768+160+80+64)/5 = 214,4 B/event, совпадая с GC-only baseline; JIT elimination и sampling limits оговорены.
- Tests / invariants / edge cases: preflight snapshot/checksum обоих replay совпали во всех forks; исходные активные ID/FIFO восстановлены. Production diff пуст. Смена представления/оптимизации не выполнялась.
- Failure modes and limitations: profiling overhead, неоднородность forks, неконтролируемые affinity/frequency; sampling не даёт точного разбиения B/event. Overhead JMH/JFR и setup разделены по стеку/времени, его точный процент не доказан.
- Next learning step: согласовать один эксперимент из трёх гипотез — boxing, mutable internal state или map-node churn; автоматически не реализовывать.

## 2026-10-17 — LLT-002: primitive global ID-index experiment

- Topic / task ID: чек-лист fastutil по прямому запросу, все 6 пунктов выполнены; остальные коллекции не менялись.
- Theory & primary sources: [отчёт](benchmarks/2026-10-17-orderbook-fastutil.md), fastutil type-specific API и JMH GCProfiler.
- Hypothesis / experiment: заменить только глобальный Map<Long,PriceLevel> на Long2ObjectMap/Long2ObjectOpenHashMap 8.5.18; ожидание убрать 12 Long и 2 HashMap.Node на цикл из пяти событий, то есть 70,4 B/event. Primitive overloads подтверждены javap. Default capacity/load factor/null return; single-writer и DDD-граница прежние.
- What I personally implemented: Codex заменил поле/импорты OrderBook, добавил fastutil implementation и наследование main dependencies в JMH source set. Исходники benchmark, PriceLevel, TreeMap, Order и BookEvent не менялись. Сохранены before/after, commit/hashes, production.patch, JSON/stdout/JFR и machine/JVM metadata. Нового git commit не создавалось; parent 51fb15b, исторический production baseline 1fffe78.
- Tests / invariants / edge cases: clean build реально запустил 96 тестов — 0 failures/errors/skipped. Пять событий, FIFO, уникальность активных ID, best prices и atomic rejection покрыты существующими unit/model tests. Шесть benchmark forks прошли preflight exact snapshot/checksum и ID checks с прежним checksum.
- What I actually measured: GC-only throughput 20,104 ± 1,519 против 25,268 ± 0,531 млн events/s (−20,44%); B/event 144,000345 против 214,400272 (−32,84%). Allocation rate 2760,353 против 5165,488 JMH MB/sec, GC count 138 против 245, суммарный GC time74 против128ms. Seed/workload, JDK/JVM args, CPU и JMH settings прежние; 3 forks, 5×1s warmup/measurement, один поток.
- Review notes: отдельный JFR run подтвердил отсутствие целевых Long sites глобального ID-index (requireLevel/requireFreeId/add index put/remove index remove) и production HashMap.Node samples. Остался boxing PriceLevel/price keys. Sampling percentages не переводились в точные B/event; boundary carry-in исключён только в sensitivity tables.
- Failure modes and limitations: allocations-гипотеза подтверждена, throughput gain отсутствует. Причина регрессии не установлена; baseline исторический, частоты/affinity/питание не контролировались, без чередующегося A/B причинность не доказана. Эффективный heap совпал между JFR forks до/после; historical GC-only heap отдельно не записан. Вариант оставлен экспериментальным в рабочем дереве, не объявлен успешным ускорением.
- Next learning step: обсудить результат; отдельный A/B или CPU-profile только по согласованию. Другие структуры не оптимизировать автоматически.

## 2026-10-17 — LLT-002.5: A/B/A/B, lookup против churn

- Topic / task ID: первый конкретный regression investigation по запросу — воспроизводимость и два сценария; production-код неизменён.
- Theory & primary sources: [отчёт](benchmarks/2026-10-17-orderbook-investigation.md), JMH и точный fastutil8.5.18 sources.jar; shiftKeys вызов не равен факту перемещения большого числа ключей.
- What I personally implemented: Codex добавил OrderBookScenarioBenchmark (500hits/500misses lookup, 500 пар ADD/DELETE), boxed classpath overlay и те же test suite для A, alternating script, summary и standalone structural diagnostic. Primitive commit03c3b6e уже создан пользователем; дополнительно сохранена ветка codex/primitive-id-index-03c3b6e. Обе реализации сохранены, отката production не было.
- Tests / invariants / edge cases: clean build запустил96 тестов для B и96 для A; 0failures/errors/skipped. Preflight и trial-final snapshots/checksum/FIFO/index checks всех новых forks прошли, checksum прежний. Отражением вне timed methods проверен фактический index class/CodeSource. JMH settings/JVM arguments совпали во всех12 results.
- What I actually measured: 36fork JVM в последовательности A1/B1/A2/B2. Primitive lookup быстрее на15,75%/14,63%, churn медленнее на9,65%/11,69%, исходный mixed медленнее на12,10%/13,19%. CI соседних пар не пересекаются. B/op: lookup43,67→19,83; churn176,01→112,01; mixed214,4→144. Абсолютный boxed throughput12,24–12,37млн событий/s ниже исторического25,27; причина смены условий не установлена.
- Design alternatives and why: один harness/dependency set, A заменяет только compiled OrderBook через первый classpath entry. Нет runtime strategy branch/DI в production; исходный mixed benchmark не менялся. Каждая churn-пара восстанавливает размер10000 и FIFO, без reset allocations в timed method.
- Review notes: standalone диагностика после JMH — обе таблицы16384slots, occupancy0,61035, factor0,75, threshold12288; backing-array changes0. Fastutil hit probesmean1,926/max26; miss3,556/max49. Delete successor scanmean2,518/max31, но после каждой пары массив ключей совпадает с pre-ADD: фактических перемещений существующих ключей нет. HashMap initial max chain1. Это structural observations, не CPU cycles/counters.
- Failure modes and limitations: lookup/churn измеряют публичный API книги, не одну map; ADD/DELETE пока вместе. Нет capacity/load-factor matrix, random book-ID dataset, CPU/JFR/hardware-counter замера. Снижение allocations не равно ускорению, scan cost не объявлен установленной причиной. Частоты/affinity/thermal не контролировались. Нельзя принимать variant как универсальное ускорение для mixed.
- Next learning step: отдельно согласовать CPU-profile mutation path/раздельные ADD и DELETE, затем при необходимости ID-distribution/capacity experiments. Order/PriceLevel пока не оптимизировать.

## 2026-10-17 — Завершение LLT-002

- Decision: пользователь завершил LLT-002 на текущем объёме. HashMap оставляем baseline; fastutil сохраняем как эксперимент, JMH/JFR/отрицательные результаты — как результаты исследования.
- What I personally implemented: Codex вернул только тип глобального ID-index основного OrderBook к HashMap. Fastutil source snapshot сохранён отдельно и компилируется для opt-in primitive JMH/testPrimitiveBook; зависимость перенесена из production implementation в experimentalBook. По умолчанию JMH использует boxed baseline. Исторические source snapshots, commits/ветка, JSON/JFR и числа отчётов сохранены.
- What I understood: уменьшение B/event не гарантирует ускорение; эффект зависит от workload. Точная CPU-причина регрессии остаётся неизвестной и не является обязательным условием завершения этого учебного этапа.
- Scope: CPU profiling, hardware counters, новые load-factor/capacity матрицы и оптимизации Order/PriceLevel сейчас не выполняются. Новых performance-замеров при закрытии нет.
- Verification: clean build и testPrimitiveBook успешны — по96 тестов baseline/experiment, 0failures/errors/skipped. Основной OrderBook точно совпадает с сохранённым HashMap source после нормализации переводов строк; production runtimeClasspath без зависимостей. Логи закрытия сохранены рядом с отчётом исследования.
- Next learning step: только после отдельного согласования пользователя; LLT-003 автоматически не начинается.

## 2026-10-17 — MemoryLocalityBenchmark

- Topic / task ID: отдельное упражнение по локальности памяти по прямому запросу; завершённое исследование OrderBook не возобновлялось.
- What I personally implemented: Codex добавил MemoryLocalityBenchmark в существующий JMH source set. Три int[] (data/sequentialIndices/randomIndices), размеры262144/4194304/16777216, Fisher–Yates с seed20261017 в Setup(Level.Trial). Одинаковые циклы читают один indices и data, возвращают primitive long, потребляемый JMH Blackhole.
- Measurement contract: AverageTime в ms/op полного прохода, 3forks, 5×1s warmup и5×1s measurement, один поток; без OperationsPerInvocation(size). В measured methods нет Random, создания объектов, boxing, Collections/Streams. Нулевой GC всей JVM заранее не утверждается.
- Verification: jmhClasses успешно скомпилирован на Java21. Standalone sanity check вне JMH проверил каждый элемент data, последовательность индексов, диапазон/уникальность всей перестановки и равенство сумм на всех трёх размерах:34359607296 /8796090925056 /140737479966720. Generated harness явно вызывает Blackhole.consume(long) для обоих методов. Unit tests не менялись; production-код/Gradle без изменений.
- Hypothesis / limitations: ожидаем преимущество последовательного доступа на больших working sets, пока без measured speedup. Data занимает1/16/64МиБ, но каждый проход читает два массива (примерно2/32/128МиБ), все три live arrays занимают3/48/192МиБ плюс headers. Timing включает indices/sum/prefetch/TLB/JIT, не является изолированной latency загрузки и не определяет точные L2/L3 boundaries.
- What I actually measured: performance-прогон не запускался, результатов времени/allocations нет. Команда запуска и интерпретация единиц добавлены в README.
- Next learning step: запуск/обсуждение результатов по запросу пользователя.

## 2026-10-17 — Анализ пользовательского MemoryLocality прогона

- Topic / task ID: разбор сохранённых пользователем results.json/jmh.txt; повторного запуска нет.
- What I actually measured: пользователь выполнил6cases/18fork JVM на OpenJDK21 build21+35-2513,3forks/5×1s warmup/5×1s measurement/1thread. Sequential→random ms/полный проход:1МиБ0,06691→0,09550;16МиБ1,74590→12,07212;64МиБ7,77079→107,79524. Random медленнее примерно1,43×/6,91×/13,87×. Во всех cases measurement GC count0.
- What I understood: рост working set усиливает разницу порядка чтения; одинаковый O(N)/число accesses не гарантируют одинаковую скорость. Средние ns/element не являются latency одного load; L2/L3 boundaries/hardware misses не измерены.
- Review notes: [отчёт](benchmarks/memory-locality/analysis.md), derived JSON, source/result hashes сохранены; source/сырые результаты не менялись. У sequential64МиБ последний measurement третьего fork16,4759ms вместо~7ms, выброс сохранён; error±2,5863ms. Аллокации~6–7КиБ/s почти постоянны, рост B/op согласуется со служебными allocations, нормализованными на меньшее число полных обходов; точная атрибуция не делалась.
- Failure modes and limitations: этот JDK отличается от прежнего Corretto21.0.4; metadata CPU/affinity/power данного запуска отсутствуют. Source hash снят после запуска, не является run-time manifest. Нет заявлений о точных cache boundaries, load latency или причине выброса.
- Next learning step: обсуждение результатов по запросу; новый profiling/benchmark автоматически не запускать.

## 2026-10-17 — JOL: размер объекта и порядок полей

- Topic / task ID: отдельный экспериментальный модуль по прямому запросу, не продолжение performance investigation книги.
- What I personally implemented: Codex создал memory-layout-lab с Java21/application и jol-core0.17; отдельные обычные Order/ReorderedOrder с long,long,int,boolean и другим порядком деклараций. Доменный record и trading-orderbook не менялись.
- What I actually measured: OpenJDK21+35-2513,64bit/compressed class pointers/object alignment8B. Оба ClassLayout.parseClass(...).toPrintable() дали40B: header12+fields21+external padding7. Int оказалсяoffset12, long16/24, boolean32. Перестановка поменяла offsets двух long, но размер не уменьшился.
- Failure modes and limitations: обычный JOL run сообщил Instrumentation dynamic attach failed; вывод не скрыт. Layout получен без подключённого Instrumentation agent; getObjectSize отдельно не проверялся. Результат зависит от JVM/флагов; N/A — parseClass без экземпляра, не ошибка.
- Review notes: [вывод и расчёт](experiments/memory-layout/README.md), raw stdout сохранён. Новых benchmark/profiling запусков и оптимизаций книги нет.
- Next learning step: разбор headers/alignment/layout по запросу, без автоматических новых экспериментов.

## 2026-10-18 — JOL: Long, long[] и Long[]

- Topic / task ID: три parseInstance в существующем memory-layout-lab по прямому запросу.
- What I personally implemented: Codex добавил только вызовы для Long.valueOf(1000L), new long[10], new Long[10]. Production/benchmark код не менялся.
- What I actually measured: OpenJDK21+35-2513,64bit, compressed references4B, alignment8B: Long24B, long[10]96B, Long[10]56B. Run BUILD SUCCESSFUL; raw output — docs/experiments/memory-layout/jol-arrays-java21.txt. Предупреждение об Instrumentation сохранилось, JVM flags не менялись.
- What I understood: Long[] хранит ссылки, свежий массив содержит null. Его shallow56B не включает объекты по ссылкам. long[] хранит восемь байт каждого значения inline. Array header в данном запуске16B, включая length; у Long padding4 перед value.
- Next learning step: обсуждение вывода по запросу; GraphLayout и другие эксперименты автоматически не запускать.

## 2026-10-18 — FalseSharingBenchmark

- Topic / task ID: отдельное JMH упражнение с двумя volatile writers по прямому запросу, без изменения OrderBook/production.
- What I personally implemented: Codex добавил adjacent/padded @Group, @GroupThreads(1) на каждый метод, @Threads(2); отдельные @State(Scope.Group) wrappers с payload внутри. CounterA и counterB принадлежат разным writers; padded payload использует inheritance с16long padding между полями. Unsafe/@Contended/locks/новых dependencies нет.
- Theory & primary sources: [контракт, источники и запуск](experiments/false-sharing/README.md), JMH FalseSharing/Asymmetric samples, JLS17.4.5. Volatile ++ не атомарен, но каждый counter имеет одного writer; shared cache line может влиять на CPU даже без общего logical counter.
- Verification: jmhClasses успешен. Standalone JOL на OpenJDK21+35 показал adjacent offsets16/24 (8B), padded16/152 (136B); shallow32/160B. JOL warning Instrumentation сохранён. Короткий smoke-check1fork/1×100ms warmup/measurement подтвердил2threads,1group,1worker каждого метода; оба scenarios завершились. Production diff пуст.
- What I actually measured: полный performance-run не выполнялся; smoke scores не считаются результатами производительности. Проверены только layout и group harness.
- Hypothesis / limitations: ожидается выигрыш padding при physical-core cache-line contention, но не гарантируется. Adjacent relative offsets не доказывают общую physical line при любом object alignment;136B separation исключает общую64/128B line. Нет affinity, результат зависит от scheduler/CPU topology; objects становятся больше. Проверять layout при смене JVM.
- Next learning step: полный запуск/разбор результатов по запросу; production concurrency/lock-free алгоритмы не начинать автоматически.

## 2026-10-18 — False sharing: полный запуск и анализ

- Topic / task ID: полный JMH run по прямому запросу пользователя; source/production не менялись.
- What I actually measured: OpenJDK21+35-2513/JMH1.37,3forks,5×1s warmup/measurement,2threads(1group,1writer каждого поля), Throughput+GC profiler. Adjacent73,182±5,136млн increments/s, padded369,010±6,593млн/s, ratio5,042×. CI99,9% не пересекаются; все forks показывают большой разрыв.
- Review notes: group scores — сумма workers; A/B37,012/36,170млн/s у adjacent и184,466/184,544млн/s у padded. Measurement GC0 в обоих случаях. Alloc rate~8,1КиБ/s почти одинаков; B/op~0,000114/~0,000023 согласуется со служебными allocations, нормализованными на разное количество increments. [Отчёт/JSON/окружение](benchmarks/false-sharing/analysis.md) сохранены, build successful.
- What I understood: независимые logical variables могут конкурировать за cache-line coherence; padding дал крупный эффект в этом run. Ранее JOL проверил расстояния8/136B, payload32/160B. Volatile++ корректен здесь благодаря single writer каждого поля, а не multi-writer atomicity.
- Failure modes and limitations: source untracked/dirtyHEADc003d9b, source hash/snapshot сохранены. CPUi5-13600KF14/20/Windows11/HypervisorPresent; affinity/cores/frequency не фиксировались, hardware coherence events не измерялись. Размер эффекта не универсален, exact shared-line membership adjacent не доказано по relative offsets. Причина согласуется с false sharing, не является прямым hardware-counter наблюдением.
- Next learning step: обсуждение результатов по запросу; дополнительных profiling/concurrency алгоритмов автоматически не начинать.

## 2026-10-20 — LLT-004.1 Message Passing

- Topic / task ID: упражнение LLT-004.1 из прямого задания пользователя; реализация Codex,
  не самостоятельная работа учащегося. Roadmap LLT-004 целиком не завершён.
- Theory & primary sources: JLS21 §17.4.5 и Thread.onSpinWait API;
  [отчёт и ссылки](experiments/message-passing/README.md).
- What I understood: A публикует предшествующую запись data через volatile ready;
  B имеет data races; в C запись data после ready не защищена этой публикацией.
- Design alternatives and why: отдельный source set, без production dependencies и новых модулей;
  отдельные JVM workers, timed join снаружи spin-loop, daemon actors и внешний process watchdog.
  После thread timeout новая JVM продолжает оставшиеся итерации; частичные результаты сохраняются.
- What I personally implemented: самостоятельная реализация учащегося в этом запросе не выполнялась.
- Tests / invariants / edge cases: clean build успешен, 96 JUnit tests без failures/errors;
  каждый вариант — 10 000 новых сообщений/пар Thread; сумма исходов проверяется harness.
  Внешний timeout проверен с лимитом 1 мс: worker остановлен, получена ожидаемая ошибка.
- What I actually measured: JDK21+35-2513/Oracle/Windows11/amd64;
  A=10000/0/0, B=10000/0/0, C=9634/366/0 (Success/Invalid/Timeouts).
  Сохранены raw progress, results и environment в docs/experiments/message-passing.
- Failure modes and limitations: B без ошибок не доказывает correctness; C допускает 0 без
  аппаратного переупорядочивания. Timeout не доказывает вечное зависание; внешний process timeout
  — ошибка запуска с partial results, а не исход неизвестной итерации. Scheduling/JIT влияют на частоты.
- Review notes: producer → consumer happens-before в A; join consumer публикует его результат
  supervisor, но не исправляет B/C. onSpinWait не синхронизирует память. O(N) threads/results,
  O(1) состояния активной пары; performance-гипотез и новых JVM flags нет.
- Next learning step: только по согласию пользователя.

## 2026-10-21 — Store Buffering

- Topic / task ID: Store Buffering, два долгоживущих actors, 1 000 000 trials на вариант.
- What I personally implemented: Codex реализовал отдельный experiment по запросу пользователя;
  самостоятельная реализация учащегося в этом запросе не выполнялась.
- Theory & primary sources: JLS21 §17.4.4–17.4.7 и Phaser memory consistency;
  [контракт, happens-before и отчёт](experiments/store-buffering/README.md).
- Design alternatives and why: существующий source set experiments, отдельные plain/volatile
  state, Phaser(3) start/finish, coordinator владеет counters; без новых dependencies.
- Tests / invariants / edge cases: clean build, 96 JUnit tests без failures/errors;
  полный прогон, суммы = 1000000, результаты только 0/1, volatile (0,0) отсутствует;
  smoke с одной итерацией, ноль отклонён. Timeout — ошибка harness, не исход litmus.
- What I actually measured: OpenJDK21+35-2513/Oracle/Windows11/amd64;
  plain (00/01/10/11)=153314/416555/430124/7;
  volatile=0/494093/496334/9573. Raw results/environment сохранены в docs/experiments/store-buffering.
- What I understood: reset публикуется start-фазой, results — finish-фазой; фазовая
  изоляция не упорядочивает store/load разных actors внутри trial. Для volatile 00
  противоречит общему synchronization order. Plain 00 допустим, но не обязан встретиться.
- Failure modes and limitations: частоты зависят от harness/JIT/CPU/scheduler; этот прогон
  не устанавливает конкретную аппаратную причину и не измеряет latency. O(N) протокол,
  O(1) live state; служебные allocations Phaser возможны. Watchdog/error cleanup проверены
  чтением кода, принудительный timeout этого harness отдельно не инъецировался.
- Next learning step: обсуждение по запросу, автоматического перехода нет.

## 2026-10-21 — LLT-004.3 Safe Publication

- Topic / task ID: MarketDataSnapshotExperiment, separate volatile fields vs immutable volatile Quote.
- What I personally implemented: Codex реализовал упражнение по прямому запросу пользователя;
  это не самостоятельная работа учащегося. Production OrderBook не менялся.
- Theory & primary sources: JLS21 §17.4.5, §17.5, §17.7;
  [контракт, результаты и источники](experiments/market-data-snapshot/README.md).
- Design alternatives and why: существующий experiments source set, два platform threads на вариант,
  один startup latch и terminal volatile done; нет handshake на update. Quote — immutable record,
  Consumer читает current один раз. Counters локальны Consumer, результат публикуется через join.
- Tests / invariants / edge cases: clean build и 96 JUnit tests прошли; каждый Producer завершил
  1000000 updates; конечный state согласован; immutable violations=0. Один update прошёл,
  updates=0 отклонён. Timeout ограничен, но отдельной инъекцией не проверен.
- What I actually measured: OpenJDK21+35-2513/Oracle/Windows11/amd64;
  separate Reads=3210018, inconsistent=19328; immutable Reads=16145122, inconsistent=0.
  Raw results/environment сохранены в docs/experiments/market-data-snapshot.
- What I understood: volatile не объединяет два поля в atomic snapshot. Final сохраняет значения
  корректно сконструированного Quote даже при racy reference publication, но не гарантирует
  наблюдение новых ссылок current. Ноль нарушений с plain current не доказывает freshness.
- Failure modes and limitations: повторные/пропущенные котировки допустимы; scheduler не гарантирует
  overlap каждого update/read. Reads нельзя сравнивать как throughput. Snapshot создаёт новый Quote
  на update; allocations/GC не измерялись. O(U+R) операций, история котировок не сохраняется.
- Next learning step: обсуждение по запросу; следующие упражнения автоматически не начинать.

## 2026-10-22 — LLT-004.4 Zero-Allocation Message Passing

- Topic / task ID: reusable MessageSlot, Plain/Opaque/Release-Acquire/Volatile VarHandle modes.
- What I personally implemented: Codex реализовал упражнение по прямому запросу;
  это не самостоятельная работа учащегося. Использован существующий experiments source set.
- Theory & primary sources: Java21 VarHandle API и JLS21 §17.4.5;
  [контракт, источники и raw results](experiments/message-slot/README.md).
- Design alternatives and why: отдельная JVM на режим и фазу, внешнее ограничение времени
  без дополнительной синхронизации в transfer loop. Два долгоживущих platform threads,
  один slot; startup latches, counters через join; payload/counters primitive.
- Tests / invariants / edge cases: clean build и 96 JUnit tests прошли; experiment sources
  собраны отдельно. По 1000000 сообщений во всех режимах обеих фаз; RA/Volatile Invalid=0.
  Один message прошёл; ноль отклонён; N=Integer.MAX_VALUE и timeout=500ms дали четыре
  timeout, ошибочный exit code и пропуск timed phase. Нагрузки выполнялись последовательно.
- What I actually measured: Windows11/amd64/OpenJDK21+35-2513, correctness Plain Invalid=859941,
  остальные=0. В отдельной timed phase Plain Invalid=74394, остальные=0;
  duration Plain/Opaque/RA/Volatile=141.995/73.810/132.225/77.098ms.
- What I understood: release/acquire published публикует payload, обратный consumed
  упорядочивает завершение чтения до повторной записи; оба направления необходимы.
  Opaque coherence одного флага не публикует payload. Ноль наблюдаемых ошибок не доказательство.
- Failure modes and limitations: unknown counters при timeout; предел включает JVM startup;
  timed forks холодные, без warmup/повторов, время включает wakeup/checks/join, не benchmark.
  Transfer loop не создаёт объектов в исходном коде; JVM allocations/GC не измерялись.
  Shared state O(1), payload work O(N), spin count/time не ограничены протоколом.
- Review notes: подтверждение после чтений и проверок; flags только через выбранный режим
  в цикле; long sequence исключает overflow при разрешённом int N; logs и результаты вне hot path.
- Next learning step: обсуждение по запросу, автоматического перехода к Ring Buffer нет.

## 2026-10-22 — LLT-005.1 SPSC Ring Buffer

- Topic / task ID: LLT-005.1 по номеру практического задания; тема SPSC из roadmap LLT-003,
  не Trading & Risk Simulation.
- What I personally implemented: Codex создал SpscRingBuffer, correctness tests и component
  throughput runner по прямому запросу. Это не самостоятельная работа учащегося.
- Theory & primary sources: Java21 VarHandle, JLS21 §17.4.5, ThreadMXBean allocation counters;
  [контракт, источники и raw results](experiments/spsc-ring-buffer/README.md).
- Design alternatives and why: primitive interleaved long[], полные 1024 ячейки,
  один writer на cursor, peer cursor через acquire, публикация/освобождение через release.
  poll копирует в consumer-owned reusable Message до освобождения ячейки.
  Без CAS/AtomicLong/locks, padding и cached cursors. Retry/backpressure — у caller.
- Tests / invariants / edge cases: clean build, 112 JUnit tests (16 новых), исходный EMPTY,
  FULL без overwrite, все 1024 slots, null target без удаления, сохранение target при EMPTY,
  крайние payload long, независимая FIFO-модель и bursts, capacity=1/2/1024,
  signed overflow и -1→0 cursors; два потока со skew и bounded cleanup.
  Отдельно 10000000 сообщений без потерь/дубликатов/Invalid; N=1 прошёл, N=0 отклонён.
  Принудительный process timeout=1ms дал ошибку и пропуск throughput.
- What I actually measured: Windows11/amd64, i5-13600KF, OpenJDK21+35-2513.
  Три JVM forks: по три warmup, одна allocation diagnostic и пять timed trials,
  в каждой серии N=10000000 и Invalid=0. Throughput min/median/max по 15 trial rates:
  58.501 / 82.386 / 132.129 млн messages/s. Diagnostic loop allocations=0 bytes
  у Producer и Consumer во всех трёх forks по приблизительным ThreadMXBean counters.
- What I understood: publication защищает чтение payload, обратный release/acquire
  защищает reuse. Копирование в target позволяет освободить ячейку до дальнейшей обработки.
  Modular subtraction/masking сохраняют ограниченное расстояние cursors при overflow.
- Failure modes and limitations: SPSC ownership обязателен; нет MPSC/MPMC/shutdown API.
  Thread.start/join и startup latches только на границах серий. Transfer O(N) плюс spin,
  offer/poll O(1), память O(capacity). Trials включают payload generation/validation,
  retry, wakeup и join; setup исключён. Три warmup серии не доказывают steady state.
  Большой разброс без affinity/CPU frequency control: предварительный локальный baseline,
  не message latency и не production target. Zero-GC всей JVM не заявлен; JCStress не запускался.
- Review notes: штатный hot path без создания объектов; false offer/poll не меняют payload/target;
  release consumer cursor после чтения обоих полей, переполнение sequence учтено.
- Next learning step: только по согласованию пользователя; следующие roadmap шаги не начаты.

## 2026-10-22 — SPSC: cached peer sequence

- Topic / task ID: уточнение LLT-005.1, оптимизация acquire peer cursor по прямому запросу.
- What I personally implemented: Codex добавил cachedConsumerSequence (Producer-owned)
  и cachedProducerSequence (Consumer-owned). Release на каждом сообщении сохранён.
- Design alternatives and why: acquire при исчерпании известного префикса, повторная
  проверка FULL/EMPTY после refresh; conservative caches без padding/batching.
  Предыдущее acquire упорядочивает доступ ко всему известному префиксу.
- Theory & primary sources: Java21 VarHandle;
  [гипотеза, критерии отказа, before/after sources и результаты](experiments/spsc-ring-buffer/sequence-cache/README.md).
- Tests / invariants / edge cases: clean build, 115 JUnit tests; три новых refresh-case
  при initial0/Long.MAX_VALUE-1/-2, overflow fixtures инициализируют все четыре cursor/cache.
  Все model/full/skew tests сохранены; 10 млн сообщений в каждой серии без Invalid.
- What I actually measured: новый baseline before change и candidate, по 3 forks,
  3 warmup/1 allocation/5 measurement trials, N=10 млн, тот же runner/flags.
  Min/median/max throughput before=52.223/82.754/98.138, after=85.598/141.529/179.889
  млн messages/s. Diagnostic allocations=0/0 bytes у actors обоих вариантов.
- Failure modes and limitations: одно before→after сравнение без affinity/контроля CPU,
  большой разброс; устойчивое ускорение не установлено. Acquire counts/cache misses
  не измерялись. O(1) offer/poll, две дополнительные long, zero-GC всей JVM не заявлен.
- Review notes: кеши не открывают неопубликованные/неосвобождённые ячейки; малая modular
  разность сохраняет overflow correctness; Consumer проверяет равенство cached boundary.
- Next learning step: только по согласованию пользователя.

## 2026-10-22 — SPSC: JOL перед false-sharing экспериментом

- Topic / task ID: layout текущего SpscRingBuffer с cached sequences; padding пока исключён
  по прямому указанию пользователя.
- What I personally implemented: Codex добавил отдельную spscLayout task/source set
  в существующий memory-layout-lab; используется настоящий production class,
  JOL не добавлен в production dependencies.
- Theory & primary sources: OpenJDK JOL/ClassLayout.parseClass;
  [полный layout, условия и ограничения](experiments/spsc-ring-buffer/layout/README.md).
- What I actually measured: Oracle OpenJDK21+35-2513, Windows11/amd64, alignment8B,
  compressed references4B. producer/consumer offsets16/24, cached consumer/producer32/40,
  instance56B, padding losses0B. Payload array не входит в shallow size.
- What I understood: соседние offsets поддерживают гипотезу false sharing, но
  без object address modulo cache-line size не доказывают общую физическую линию.
  Для будущего разнесения учитывать оба cached поля; true sharing публикаций останется.
- Tests / invariants / edge cases: task и build прошли; код очереди не менялся,
  новые unit tests для диагностической печати не добавлены.
- Failure modes and limitations: JOL Dynamic Attach/Instrumentation недоступен,
  warning сохранён в описании; agent/flags не добавлялись. Layout не измеряет
  invalidations/coherence traffic. Размер cache line64B использован как пример,
  не измерен JOL. Throughput before/after padding не запускался.
- Next learning step: разнесение и сравнение после отдельного согласования;
  текущий запрос «пока не добавлять padding» соблюдён.

## 2026-10-22 — SPSC: экспериментальные @Contended owner groups

- Topic / task ID: последующее разнесение по прямому запросу; producerSequence/
  cachedConsumerSequence в producer group, consumerSequence/cachedProducerSequence в consumer.
- What I personally implemented: Codex создал generated same-FQN вариант из baseline,
  отдельные compile/test/layout/throughput tasks. Production source и --release21 не менялись.
- Design alternatives and why: internal API и --add-exports только у экспериментальной
  компиляции; source/target21 со строго JDK21, потому что --release конфликтует с export.
  RestrictContended отключён только для экспериментальных JVM; worker flags переданы явно.
- Theory & primary sources: OpenJDK21 Contended и JOL0.17 CurrentLayouter;
  [sources, layout controls, raw performance и ограничения](experiments/spsc-ring-buffer/contended/README.md).
- Tests / invariants / edge cases: те же115 JUnit tests прошли на варианте, обычный build
  прошёл. JOL restricted-control=offsets16/24/32/40; enabled producer152/160,
  consumer296/304, gap между группами128B. Все серии обоих вариантов N=10 млн, Invalid=0.
- What I actually measured: fresh cached baseline→candidate,3 forks по3 warmup,
  1 allocation diagnostic и5 timed trials. Min/median/max baseline69.342/109.963/148.258,
  contended137.486/204.987/347.061 млн messages/s. Actors allocations0/0 bytes.
- What I understood: owner groups объединяют поля одного writer и разделяют группы;
  annotation не заменяет acquire/release. True sharing опубликованных cursors остаётся.
- Failure modes and limitations: JOL print size312B не подтверждает полный shallow size:
  CurrentLayouter0.17 имеет известное ограничение trailing @Contended padding.
  Instrumentation недоступен. Offsets подтверждают разнесение независимо от size.
  Один A/B без affinity, большой разброс; устойчивое ускорение и CPU-причина не доказаны.
- Next learning step: по запросу; internal API остаётся экспериментальным вариантом.

## 2026-10-22 — SPSC padding: подтверждение на независимых JVM и affinity

- Topic / task ID: проверка результата без изменения offer/poll, по прямому запросу.
- What I personally implemented: Codex добавил reproducible Python stdlib controller,
  отдельный Windows/x64 FFM-preview affinity helper и setup hooks runner до start latch.
  Production алгоритм не менялся; flags/helper изолированы от обычных tasks.
- Design alternatives and why: один annotated bytecode у обеих версий, отличается только
  RestrictContended+/−. Проверено, что generated source после удаления annotations/import
  равен baseline. JOL повторён: groups152/160 и296/304 с gap128B; restricted16/24/32/40.
- Theory & primary sources: Microsoft topology/SetThreadAffinityMask, Java21 FFM Linker;
  [полный протокол, таблицы, график и raw](experiments/spsc-ring-buffer/validation/README.md).
- Tests / invariants / edge cases: обычный build, те же115 JUnit tests restricted/enabled.
  Native smoke всех размещений, каждый pinned actor подтвердил mask и фактический CPU
  перед каждой серией. OS topology:14 cores/20 LP,1 package, line64B;
  CPU0/2 разные cores,0/1 SMT,0/0 один LP. Сохранены topology/masks/logs.
- What I actually measured:6 JVM на версию в каждом из4 размещений,48 workers,
  порядок A/B и B/A, по3 warmup/1 allocation/5 measurement. N=10 млн,
  для same-LP diagnostic N=10000 у обеих версий. Всего3241080000 сообщений,
  по1620540000 на версию;432 фазы,240 timed trials,Invalid=0,48 diagnostic allocations0/0.
  Median fork rates off→on (млн/s): unpinned131.677→244.894,
  different cores124.510→211.233, SMT135.779→390.784, same-LP0.156366→0.064293.
  Wins paired6/6,5/6,6/6,3/6 соответственно; min/max/SD/IQR и все fork medians сохранены.
- What I understood: вывод зависит от размещения. Локальное улучшение при одновременно
  исполняющихся actors укрепилось; общего выигрыша для всех размещений нет.
  Affinity не означает выделенные ядра, true sharing/OS interrupts остаются.
- Failure modes and limitations: same-LP уменьшен N и warmup, scheduler-bound diagnostic
  нельзя напрямую сравнивать с10M workload. Разброс на разных cores велик; hardware
  counters/частоты/температура не измерены,6 forks не доказывают универсальный speedup.
  JOL trailing-padding size limitation остаётся. График показывает throughput, не latency.
- Next learning step: только по запросу; алгоритм не оптимизировался дальше.

## 2026-10-22 — LLT-005.3 Sampled SPSC Latency

- Topic / task ID: sampled timestamp-instrumented SpscLatencyBenchmark,3 placements×2 loads.
- What I personally implemented: Codex реализовал по прямому запросу. Generated вариант
  той же cached+Contended очереди: третий long timestampNanos, offer3 и target getter;
  основной двухполейный throughput baseline сохранён.
- Theory & primary sources: Java21 nanoTime и VarHandle;
  [контракт, raw results, plot и воспроизведение](experiments/spsc-latency/README.md).
- Design alternatives and why: sample sequence8/16/..., timestamp перед первой offer
  attempt сохраняется при FULL retries. Receive clock сразу после poll. Граница включает
  FULL ожидание/очередь/copy/clock overhead, не isolated operation latency.
  Preallocated long[1250000] переиспользуется, sorting/nearest-rank stats после join.
- Tests / invariants / edge cases: build прошёл;120 tests на instrumented variant,
  включая115 прежних и5 новых timestamp/concurrency/overflow/percentile tests.
  Все96 workload серий N=10 млн,S=1250000,Invalid=0. Первый слишком короткий smoke8K
  отклонён из-за ненулевых allocation counters; в итоговую статистику не включён.
- What I actually measured:6 JVM, каждая correctness+5warmup+10measurement,
  60 measured runs,75 млн measured samples; всего960 млн сообщений/120 млн samples.
  Windows11/i5-13600KF/OpenJDK21+35-2513. CPU0/2 разные cores,0/1 SMT,OS unpinned;
  per-trial affinity проверена. High maximal,low burst8/800ns без catch-up.
  Median per-run p50/p99/p99.9 (ns), худший max: different-high3350/15150/105350,max1128100;
  different-low100/60450/198100,max11361700; SMT-high3250/5950/11200,max1950400;
  SMT-low100/400/180450,max11497000; OS-high10850/16300/45900,max170900;
  OS-low100/6750/64950,max854300. p90/p99.99 и все runs сохранены.
- What I understood: low чаще видит EMPTY и снижает p50, но не гарантирует улучшение
  tails; Windows/clock/JIT/GC/scheduling и backlog могут влиять, конкретная причина
  выбросов не доказана. Systematic1/8 sampling не покрывает все messages.
- Failure modes and limitations: measured allocations0/0 во всех60 runs — approximate
  actor counters; whole JVM не zero-GC. Два GC counter increments в окнах до start/после join.
  One fork на condition,10 measurements внутри, не10 независимых JVM. Summary — median
  per-run percentiles, не pooled distribution; максимум — worst observed. Low timer pacing
  добавляет clocks на границах batches. Closed-loop backpressure сохраняет Coordinated
  Omission для непроизведённых будущих событий; correction/open-loop пока не добавлены.
- Next learning step: по запросу; Coordinated Omission оставлен для отдельного разбора.

## 2026-10-22 — LLT-006.1 CAS Counter Under Contention

- Topic / task ID: отдельное практическое задание пользователя, не завершение roadmap LLT-006.
- What I personally implemented: Codex по прямому запросу реализовал CasCounter через
  VarHandle strong CAS loop, AtomicCounter через getAndIncrement, AdderCounter через
  LongAdder, forked fixed-work runner и8 JUnit cases. Самостоятельной работой учащегося
  эта реализация не считается. Domain/production code не менялся.
- Theory & primary sources: Java21 VarHandle, LongAdder и JLS17.4.5;
  [контракт, JMM reasoning, результаты и ссылки](experiments/cas-contention/README.md).
- Design alternatives and why: retry count возвращается из increment и суммируется
  worker-local, один publish после цикла; дополнительного shared atomic нет.
  Общий ready/start/done gate, точная проверка после join; все объекты runner вне таймера.
  Fresh counters на каждый trial, включая cold LongAdder cells; forks последовательны,
  порядок конфигураций перемешан seed20261022. Throughput содержит gate/scheduling costs.
- Tests / invariants / edge cases: clean build прошёл;8 новых cases проверяют initial0,
  последовательный count, lost updates при1/2/4/8 writers, ошибку worker и invalid workload.
  У single-writer strong CAS failures0. LongAdder sum читается после join, concurrent
  atomic snapshot не обещается. Start/join и latch обеспечивают happens-before.
- What I actually measured:3 независимые JVM на каждую из12 конфигураций,
  3 warmup+5 measured trials на JVM,2 млн increments на writer.36 forks,
  108 warmup+180 measured=288 trials, все final values точны2/4/8/16 млн.
  Median fork throughput (млн ops/s),threads1/2/4/8:
  CAS156.293/62.771/54.906/49.417, Atomic278.420/80.511/66.993/70.116,
  Adder156.866/309.475/614.661/1050.634. Failed CAS totals за15 measured trials:
  0/15346046/30823268/105406514. Raw CSV, fork environment и summary сохранены.
- What I understood: shared CAS location не масштабируется в этом workload;
  Adder распределяет updates, exact sum допустим после остановки writers. Подсчёт
  retries сам добавляет стоимость CAS-loop; это не чистое сравнение CPU instructions.
- Failure modes and limitations: OS-unpinned Windows11/OpenJDK21/G1,20 logical processors;
  Atomic2 fork medians70.071–125.989 млн/s, результаты не универсальны.
  Fresh cells могут выделяться внутри LongAdder; allocation/GC profiler не запускался,
  zero-allocation не заявлено. Fixed-work warmup не доказывает steady state.
- Review notes: correctness перед измерениями; ошибки workers не скрываются;
  нет per-operation logging/new/boxing и shared stats counter. Runtime failures/timeouts
  не создают успешный summary; output directory обязан быть новым.
- Next learning step: только по запросу пользователя; profiling/оптимизации не добавлены.

## 2026-10-22 — LLT-006.2 ABA

- Topic / task ID: детерминированная демонстрация ABA на AtomicInteger и AtomicStampedReference.
- What I personally implemented: Codex по прямому запросу написал AbaExperiment,
  Gradle tasks aba/testAba и два сценарных tests по10 повторений. Самостоятельной работой
  учащегося не считается; domain code не менялся, новых dependencies нет.
- Theory & primary sources: Java21 AtomicStampedReference, CountDownLatch, JLS17.4.5;
  [контракт, результаты и первоисточники](experiments/aba/README.md).
- Design alternatives and why: два latch фиксируют read→ABA→stale CAS без sleep.
  AtomicInteger:1→2→1, CAS со старым1 на3 успешен. Stamped enum reference:
  (A,0)→(B,1)→(A,2), CAS со старой парой(A,0) на(C,1) отклонён.
  Чтение reference+stamp совместно через get(int[]); identity A сохранена.
- Tests / invariants / edge cases: clean build и main прошли,143 JUnit executions,
  включая20 ABA repetitions. Tests проверяют initial/before-CAS/final state и success;
  stamped rejection сохраняет(A,2). Ошибки actors передаются coordinator, ожидания
  ограничены timeout. Latch edges задают happens-before, join публикует результаты.
- What I understood: CAS сравнивает текущее значение, не историю; для scalar это
  не обязательно ошибка. Версию увеличивает наш код на каждом переходе, автоматически
  класс её не ведёт. Stamp reuse/wraparound ограничивают защиту.
- What I actually measured: performance не измерялась; воспроизведены два точных outcomes.
- Failure modes and limitations: только фиксированный scalar/reference сценарий,
  без linked structures и memory reclamation. Повторы не заменяют JMM reasoning;
  wraparound/version-reset и изменение внутренних links здесь не моделируются.
- Review notes: O(1) операций/памяти; scheduling влияет на длительность, но не успешный
  outcome. Stale expected stamp не перечитывается перед CAS, identity не зависит от boxing.
- Next learning step: ABA в связных структурах после отдельного согласования.

## 2026-10-22 — LLT-006.3 Treiber Stack ABA

- Topic / task ID: два intrusive Treiber stack variants и controlled node reuse.
- What I personally implemented: Codex по прямому запросу создал UnsafeTreiberStack,
  StampedTreiberStack, общий Node, package-private PopProbe и deterministic runner.
  Tests в существующем abaTest source set, запуск treiberAba. Самостоятельной работой
  учащегося не считается; production/domain не менялся, dependencies не добавлены.
- Theory & primary sources: Java21 AtomicStampedReference, CountDownLatch, JLS17.4.5;
  [сценарий, контракт, JMM и результаты](experiments/treiber-aba/README.md).
- Design alternatives and why: initial A→B→C, actor1 сохраняет A/B внутри pop,
  actor2 popA/popB/push той же A, теперь A→C. Latch фиксирует порядок без sleep.
  Unsafe stale CAS(A,B) resurrects удалённый B. Stamped ожидает(A,3), видит(A,6),
  rejects и перечитывает pair/next, retry успешно оставляет C со stamp7.
- Tests / invariants / edge cases: clean build и main прошли,165 JUnit executions,
  включая22 новых:10 unsafe и10 stamped reproductions,2 sequential tests.
  Проверены identity цепочки, removed-node resurrection, result A, attempts[true]
  против[false,true], stamps[3,6], LIFO/empty/null, detached reuse и increment stamp
  на каждой successful head change. Empty pop/null push stamp не меняют.
- What I understood: сохранённый successor устаревает даже при возврате head к той же
  ссылке; CAS по reference этого не видит. Stamped retry должен перечитывать также next.
  Volatile link нужен при reuse, но не решает ABA. Node ownership запрещает double push.
- What I actually measured: performance не измерялась; воспроизведены ожидаемые YAML outcomes.
- Failure modes and limitations: int stamp wraparound ограничивает защиту; failed CAS
  не универсальный ABA detector. Managed-Java references не моделируют manual reclamation.
  Repeated tests не доказывают correctness всех interleavings. Stamped int[1]/internal
  pairs могут аллоцироваться; zero-allocation не заявляется.
- Review notes: head/stamp читаются только вместе get(int[]); failed CAS не меняет stamp.
  Next volatile, не очищается после pop; diagnostic chain только при отсутствии writers.
  Errors/timeouts не скрываются; latch и join задают happens-before.
- Next learning step: по запросу; benchmarks не запускались.

## 2026-10-24 — Bounded MPSC Ring Buffer

- Topic / task ID: bounded bid/ask MPSC, capacity1024,4producers/1consumer,10млн сообщений.
- What I personally implemented: Codex по прямому запросу создал MpscRingBuffer,
  deterministic/model/stress tests. Самостоятельной работой учащегося не считается;
  SPSC и OrderBook не менялись, новых dependencies/build tasks нет.
- Theory & primary sources: Java21 VarHandle, JLS17.4.5, ThreadMXBean;
  [контракт, happens-before и результаты](experiments/mpsc-ring-buffer/README.md).
- Design alternatives and why: CAS выдаёт уникальный ticket; release/acquire published[slot]
  публикует payload отдельно от reservation. Ticket поколения предотвращает чтение старого
  payload после оборота кольца; consumer освобождает слот release cursor после копирования.
- Tests / invariants / edge cases: targeted run прошёл19 JUnit executions;
  полный clean build успешен,184 JUnit executions, включая19 MPSC. Проверены full/empty/null,
  крайние long payloads, independent FIFO model, capacity1/2/1024, signed long overflow,
  PENDING без пропуска ticket и unchanged target. Latch задерживает первый producer после
  claim; второй публикуется раньше, consumer читает строго tickets0→1 после resume.
  Stress проверяет ask=bid+1, bitmap потерь/дубликатов и per-producer sequence.
- What I actually measured: после800тыс. warmup сообщений на отдельном кольце каждый
  stress workload дал ThreadMXBean deltas[0,0,0,0,0]bytes для четырёх producers и consumer.
  Measured messages:100тыс./100тыс./10млн для capacity1/2/1024; OpenJDK21+35,Windows amd64.
  Это локальные приблизительные heap allocation counters, не zero-GC всей JVM;
  throughput/latency не измерялись.
- Failure modes and limitations: producer, остановленный после claim, удерживает FIFO;
  алгоритм без synchronized/Lock, но не lock-free. CAS retry не ограничен, poll O(1),
  память O(capacity). Только один consumer; safely publish buffer и владеть target обязательно.
  Test hook только package-private, в production constructors null; throwing hook оставит hole.
- Review notes: успешный CAS не означает готовности payload; pending reservations занимают
  capacity. Stress не заменяет JMM reasoning; JCStress не запускался.
- Next learning step: только по новому запросу пользователя.

## 2026-10-24 — LLT-007.2 MPSC Contention

- Topic / task ID: scaling1/2/4/8producers +1consumer, capacity1024,
  по10млн сообщений на trial,5warmup+10measurement на конфигурацию.
- What I personally implemented: Codex по прямому запросу создал отдельный source set,
  guarded generation counted MPSC, runner, testMpscContention и benchmark task.
  Самостоятельной работой учащегося не считается. LLT-007.1 принят пользователем как baseline;
  production MPSC не менялся. LLT-008 автоматически не начат.
- Theory & primary sources: Java21 VarHandle/ThreadMXBean;
  [методика, sources, raw и анализ](experiments/mpsc-contention/README.md).
- Design alternatives and why: failed CAS — primitive local counter внутри offerCounted,
  success/FULL и число failures возвращаются одним long; failures перед FULL не теряются.
  FULL/PENDING/EMPTY и totals локальны workers, shared results записываются после hot loops.
  КаждыйP-count в отдельной JVM; порядок1→2→8→4, без одновременных benchmarks/tests.
- Tests / invariants / edge cases: clean build успешен,207 JUnit executions;
  counted variant прошёл16 baseline tests, runner/API —7 tests. В60 полных trials
  проверены bid/ask, bitmap полноты/duplicates, per-producer sequence и final EMPTY.
  Lost/duplicates/order violations0; worker failures/timeouts запрещают successful summary.
- What I actually measured: median10 trials11.990 /9.541 /6.984 /2.899 M msg/s для1/2/4/8P.
  Failed CAS totals по100млн measured messages:0 /49 552 007 /116 966 134 /314 721 060.
  FULL totals6 629 044 /18 293 532 /150 640 353 /3 304 728 940;
  PENDING8 229 899 /8 984 881 /17 956 046 /109 804 162.
  Все measured worker allocation deltas0bytes (ThreadMXBean); throughput includes verification.
- What I understood: один producer тоже может дать PENDING между claim/publication.
  РостP не обеспечил рост throughput; CAS failures/message0 /0.496 /1.170 /3.147.
  Результат согласуется с contention, но CAS, cache traffic, consumer и scheduling не разделены.
- Failure modes and limitations: i5-13600KF,20 logical processors,Windows11,OpenJDK21+35,G1,
  без affinity/JVM args; один fork/P-count.4P range5.530–13.912 M msg/s; нет доказанного
  steady state и универсального ускорения/замедления. Instrumentation и checks влияют на timing;
  нулевые worker deltas не означают zero-GC всей JVM. Linearizability этим не доказана.
- Review notes: исходники и SHA-256 сохранены; warmups/counters единицы явно разделены.
  Любой measured allocation или correctness error прерывает suite; старый output не затирается.
- Next learning step: LLT-008 Linearizability по Roadmap v1.0, после согласия пользователя.

## 2026-10-25 — LLT-008.1 Linearizability Checker

- Topic / task ID: ограниченный linearizability checker для Treiber Stack, части A–E.
- What I personally implemented: Codex по прямому запросу написал HistoryOperation,
  SequentialStackModel, DFS/backtracking, внешний recorder и отдельный test source set.
  Самостоятельной работой учащегося не считается; реализации стеков не менялись.
- Theory & primary sources: [контракт, алгоритм и Java21 API sources](experiments/linearizability/README.md).
- What I understood: real-time precedence задаётся response(A)<invocation(B);
  overlap допускает перестановку. У пустого pop точка линеаризации — чтение null,
  а не успешный CAS. Незавершённые операции в этом упражнении не моделируются.
- Design alternatives and why: copy модели на каждую ветку вместо mutable undo;
  boolean used восстанавливается при возврате. До10 операций, без memoization/Lincheck.
  PUSH null result означает нормальный void completion; POP null означает empty.
- Tests / invariants / edge cases: targeted suite прошёл22 JUnit executions; полный
  clean build успешен. JUnit XML с summary сохранён в отчёте.
  10 valid/7 invalid histories, reverse input order, forced backtracking, LIFO,
  empty, duplicate payloads, long extremes, copy isolation, malformed intervals/IDs,
  same-thread overlap и limit10/11. Дополнительно20 реальных историй по10 операций/2threads.
- What I actually measured: correctness run — 1000/1000 linearizable histories,
  3threads ×2operations, non-linearizable0. Latency/throughput не измерялись.
- Failure modes and limitations: fresh nodes в StampedTreiberStack, empty initial state;
  recorder AtomicLong меняет scheduling, seed не фиксирует interleavings.
  Нет доказательства всех executions, ABA reuse/stamp overflow/progress/JMM coverage.
- Review notes: полная история при ошибке, worker timeout не считается успехом;
  thread-local histories публикуются через Future.get; factorial search, O(N²) live memory.
- Next learning step: только по новому согласованию; Lincheck/JCStress не запускались.

## 2026-10-25 — LLT-008.2 MPSC contract и linearization points

- Topic / task ID: формализация offer/poll, reservation capacity, EMPTY/PENDING/FULL
  и разделение public linearizability и внутреннего claim/publish protocol.
- What I personally implemented: Codex по запросу пользователя подготовил
  [разбор и три histories](experiments/linearizability/mpsc-contract.md).
  Production queue, тесты и build scripts не менялись.
- Theory & primary sources: Herlihy–Wing1990, Java21 VarHandle, JLS17.4.5 — ссылки в разборе.
- What I understood: CAS задаёт FIFO ticket и reservation; release публикует payload.
  Ни одно не является автоматически LP всего offer относительно обычной FIFO.
  Отсутствие одной удобной LP само по себе не опровергает linearizability.
- Design alternatives and why: обычная FIFO отвергает PENDING после завершения более
  позднего offer; слабая sequential spec может разрешить PENDING на непустой очереди,
  но тогда она не проверяет точную семантику publication hole.
- Tests / invariants / edge cases: логически разобраны reverse publication,
  completed offer→PENDING и overlapping FULL/dequeue. Последний случай совместим
  с обычной bounded FIFO. Учтены publication между чтениями poll и incomplete offers.
- What I actually measured: ничего; новые tests/benchmarks не запускались,
  прочитан существующий deterministic delayed-publication test.
- Failure modes and limitations: отрицательный результат для обычной FIFO следует
  из public history; полное JMM-доказательство слабой спецификации не выполнено.
  Acquire/release не даёт атомарного snapshot всех полей или автоматической freshness.
- Review notes: точная модель требует RESERVED/PUBLISHED и observations;
  проверка стадий не заменяет проверку атомарных public methods.
- Next learning step: только по отдельному согласованию пользователя.

## 2026-10-25 — LLT-009.1 Backpressure Policies

- Topic / task ID: SPIN/YIELD/PARK/REJECT wrapper вокруг исходного MPSC offer,
  closed и scheduled overload; throughput отдельно от latency diagnostics.
- What I personally implemented: Codex по прямому запросу написал policies,
  cancellation-aware sender, runner, read-only occupancy sampler, tests и CSV analyzer.
  Production queue не менялась и не подменялась generated variant.
- Theory & primary sources: Java21 LockSupport, ThreadMXBean, VarHandle;
  [методика](experiments/backpressure/README.md), [таблицы](experiments/backpressure/results.md),
  [анализ](experiments/backpressure/analysis.md).
- What I understood: FULL attempts не равны rejected unique messages; retries создают
  generator lag и нарушают независимость от consumer. Низкий p99 может скрыть редкие
  долгие waits; для PARK1P около0.096% сообщений встретили FULL.
- Design alternatives and why: separate32sequential JVMs,1/4P×4policies×2loads×2passes;
  65536messages/trial,5warmup+10measurement. Consumer2048 dependent CPU iterations/message;
  target1M arrivals/s, PARK producer10µs requested. Пилот с consumer park100µs/batch64
  остановлен: около15.8s/trial; partial rows помечены ABORTED и исключены.
- Tests / invariants / edge cases: final clean build успешен,243JUnit executions,
  включая14новых. Deterministic REJECT1024accepted/1024rejected, drain1024;
  retry policies доставили2048. Cancellation по interrupt/consumer failure, injected
  worker failure, config matrix, percentile и CSV checks прошли.
- What I actually measured:480trials(160warmup+320measurement), accepted=consumed,
  lost accepted/duplicates/per-producer ordering violations0; rejected IDs не доставлялись.
  CLOSED4P median msg/s268596/270187/67495/253740(SPIN/YIELD/PARK/REJECT).
  FULL totals398968333/114862096/2369/638019; rejected0/0/0/638019.
  Send p99µs95.95/71.70/1.60/0.40; p99.9 PARK15529.8µs.
  Max observed occupancy1024во всех configs, включая reservations.
- Failure modes and limitations: i5-13600KF,Windows11,OpenJDK21+35,G1,без affinity/flags;
  один fork/config/pass, заметный min–max, CPU counter даёт грубые кванты.
  PARK producer CPU ниже, но consumer spin CPU вырос; full-process savings не универсальны.
  SCHEDULED4P retry generation270k/272k/68k вместо1M; lagp99~177/176/889ms.
  REJECT держал среднюю1M с jitter и~71.5%отказов. E2E от actual creation исключает lag.
  Percentiles — медианы trial percentiles; global ticket order отдельно не измерен.
- Review notes: raw CSV/environment,source snapshots/SHA-256,JUnit XML сохранены;
  success marker только после32forks. Tests/benchmarks не запускались одновременно.
  SPIN latency advantage и специфическая нестабильность YIELD не подтверждены.
- Next learning step: только по отдельному запросу пользователя.

## 2026-10-25 — LLT-010.1 LMAX Disruptor

- Topic / task ID: 2Producer / Journal + Validation → Strategy,1024slots,MULTI,BusySpin.
- What I personally implemented: Codex реализовал experiment по заданию пользователя;
  самостоятельной работой учащегося не считается. Изолированные source sets,
  Disruptor4.0.0, production code книги/очередей не менялся.
- Theory & primary sources: LMAX user guide и sources4.0.0,Java21 ThreadMXBean;
  [контракт и методика](experiments/disruptor/README.md).
- What I understood: multicast отличается от распределения сообщений между workers;
  barrier Strategy зависит от обоих predecessors, producer gating по terminal Strategy
  защищает весь граф. Consumer sequence подтверждает batch после возврата callback.
- Design alternatives and why: tryNext/retry позволяет остановить Producer по ошибке
  Consumer/interruption; plain single-writer completion stamps передаются через barriers.
  Test-only latch/AtomicLong не включены в allocation replay.
- Tests / invariants / edge cases: 5JUnit executions;220000events на каждый Handler
  в конкурентном replay; stalled Journal/Validation/Strategy, capacity boundary1024,
  100failed claims, сохранение payload, recovery и повторное использование всех slots.
  Отдельно invalid payload, propagation и cleanup workers.
- What I actually measured: 5trials в одной JVM, каждый1млн warmup +2млн measured events;
  по3млн events на Handler с warmup, violations0, producer bytes[0,0],consumer bytes[0,0,0].
  [Raw](experiments/disruptor/allocation-run.txt). Throughput/latency не измерялись.
- Failure modes and limitations: Windows11/OpenJDK21+35,без affinity; worker intervals
  исключают initialization/shutdown/reporting, consumer interval заканчивается внутри
  последнего callback. Это локальное наблюдение allocations, не гарантия всей JVM.
- Review notes: строгий per-producer expected sequence + exact totals выявляют loss/duplicates;
  expected bid дополнительно проверяет reuse corruption; после join читаются plain results.
  Финальный clean build успешен:248JUnit executions,failures0; новый XML сохранён в отчёте.
- Next learning step: Agrona/JCTools и сравнения только по следующему согласованию.

## 2026-10-25 — LLT-010.1 прикладной pipeline в main

- Topic / task ID: по прямому дополнительному запросу пользователя реализованы
  отдельные классы `org.hft.marketdata` в src/main/java, без тестовой instrumentation.
- What I personally implemented: реализация Codex; QuotePublisher,QuoteEvent,
  QuotePipeline,JournalHandler,ValidationHandler,StrategyHandler, runnable demo.
- Theory & primary sources: Disruptor4.0.0 dependency barriers,Java21 FileChannel;
  [описание реализации](experiments/disruptor/README.md).
- Design alternatives and why: отдельный single-writer binary journal,force(false)
  до batch acknowledgement; validation decisions в sidecar array через barrier;
  Strategy копирует только primitive values. Invalid prices журналируются/отвергаются,
  sequence gap и I/O error завершают pipeline. Atomic in-flight counter защищает close.
- Tests / invariants / edge cases: binary replay с двумя Producer,отвергнутая котировка,
  существующий journal не затирается,empty/idempotent shutdown,active publisher close,gap.
- What I actually measured: demo20000событий,journaled=processed=20000,rejected=0;
  throughput/allocations прикладной версии не измерялись.
- Review notes: финальный clean build успешен,254JUnit executions,failures0,
  включая6новых прикладных тестов;XML сохранён в отчёте.
- Failure modes and limitations: синтетические источники,один инструмент,два источника;
  нет journal checksums/rotation/crash recovery,нет source staleness timeout.
  Crossed observations не являются исполнениями или доказательством арбитража.
- Next learning step: по согласованию пользователя.

## 2026-10-26 — Читаемость QuotePipeline

- Topic / task ID: рефакторинг прикладного pipeline по запросу пользователя.
- What I personally implemented: Codex разделил close на drain/stopConsumers,
  выделил общий joinConsumers и сбор suppressed exceptions без дублирования циклов.
  Claim slot отделён от заполнения/publish; настройка processor threads и exception
  handler вынесена из конструктора в именованные элементы того же класса.
- Design alternatives and why: небольшие private methods без новых services/interfaces;
  публичный API, admission counter, barriers и правила владения не менялись.
- Tests / invariants / edge cases: существующие6прикладных тестов прошли, включая
  concurrent close,drain,binary journal replay,rejection и idempotent shutdown.
  Финальный clean build успешен.
- What I actually measured: performance measurements не запускались.
- Failure modes and limitations: сохранены общий shutdown timeout и1s cleanup grace;
  исходная ошибка сохраняется, ошибки cleanup добавляются как suppressed.
- Next learning step: по согласованию пользователя.

## 2026-10-28 — LLT-010.2 A Agrona ManyToOneRingBuffer

- Topic / task ID: binary MPSC,4Producer×100000messages,1Consumer,32KiB data,
  direct ByteBuffer,type1,payload bid/ask16bytes,SPIN retry.
- What I personally implemented: Codex реализовал AgronaQuoteChannel в отдельном
  agronaLab source set и tests в agronaTest; версия2.6.1,Java21 opens только на этих tasks.
  Production SPSC/MPSC и Disruptor не менялись; JCTools не подключён.
- Theory & primary sources: Aeron Agrona DirectBuffer documentation и официальный
  sources JAR2.6.1 из Maven Central; [методика](experiments/agrona/README.md).
- What I understood: tryClaim возвращает payload offset; отрицательная record length
  удерживает Consumer,commit публикует payload,abort превращает запись в padding.
  abort не освобождает место до чтения Consumer;poll0не обязательно означает empty.
- Design alternatives and why: один заранее созданный MessageHandler,явный LITTLE_ENDIAN;
  offer возвращаетfalse при full,SPIN/cancellation у вызывающего Producer.
  Package-private claim protocol для deterministic fixtures,без test hooks в hot path.
- Tests / invariants / edge cases: A-001–A-007 покрыты6JUnit executions;
  A-002/A-003 один4P replay,A-005/A-006 две latch-controlled completion ветки.
  B committed за незавершённой A:read0;после abort A доставлена толькоB.
  Свежая capacity1365records×24bytes;10000messages и7+wraps без corruption.
  Финальный clean build успешен:260JUnit executions,failures0;XML сохранён в отчёте.
- What I actually measured: correctness400000consumed,lost/duplicate/order/payload0;
  A-008 пятьtrials по400000warmup+400000measured,каждый worker delta0bytes.
  [Raw](experiments/agrona/allocation-run.txt). Throughput/latency не измерялись.
- Failure modes and limitations: Windows11/OpenJDK21+35,одна JVM,без affinity;
  измерены только warmed heap allocation deltas workers,initialization/direct memory
  исключены. Незавершённый claim требует commit/abort владельца,автоматического recovery нет.
- Next learning step: JCTools — только по следующему согласованию пользователя.

## 2026-10-28 — Прикладной Agrona канал и сервис в main

- Topic / task ID: дополнительный прямой запрос показать практическое использование Agrona.
- What I personally implemented: Codex перенёс единственный AgronaQuoteChannel в
  `org.hft.marketdata.agrona` main,прежние lab/tests переиспользуют его;
  добавлены AgronaQuoteService,LatestQuoteHandler,AgronaQuotesDemo.
- Design alternatives and why: один Consumer владеет состоянием одного инструмента,
  несколько adapters вызывают publish;SPIN/backpressure и in-flight admission отделены
  от обработки котировки. Payload остаётся bid/ask16bytes,без скрытого encoding metadata.
- Tests / invariants / edge cases: прежние6channel executions прошли после переноса;
  5новых прикладных tests покрывают4P/1C,drain,invalid prices,active producer close,
  interrupted publish,empty/idempotent close. poll0не используется как доказательство empty.
  Финальный clean build успешен:265JUnit executions,failures0;XML сохранён в отчёте.
- What I actually measured: demo40000received,rejected0;performance сервиса не измерялся.
- Failure modes and limitations: synthetic adapters,один инструмент,нет source IDs,
  feed sequences/timestamps,recovery и live query API. Summary только после successful close.
  Shutdown timeout +1s abort grace;direct memory освобождается JVM,не явным close.
- Next learning step: по следующему согласованию пользователя,JCTools не начат.

## 2026-10-28 — LLT-010.2 B JCTools MpscArrayQueue

- Topic / task ID: 4P×100000,1Consumer,capacity1024,reference transfer,SPIN retry.
- What I personally implemented: Codex создал отдельные jctoolsLab/jctoolsTest,
  JCTools4.0.7,JctoolsQuoteChannel,immutable Quote(long bid,long ask),runner/tests.
  Production очереди,Agrona и Disruptor не менялись.
- Theory & primary sources: исходники MpscArrayQueue и UnsafeRefArrayAccess tagv4.0.7,
  ThreadMXBean; [разбор](experiments/jctools/README.md).
- What I understood: очередь передаёт ту же ссылку;при FULL retry того же Quote.
  poll ждёт публикацию reservation head,relaxedPoll может вернутьnull,не обходя head;
  null relaxedPoll не доказывает empty. Immutable Quote исключает producer mutation.
- Tests / invariants / edge cases: 7JUnit executions покрывают J-001–J-006/J-008;
  strict и relaxed4P replay по400000,assertSame,FULL/retry,10000wrap transfers,
  completed-offer FIFO. Internal CAS/publication pause не инжектировалась.
  Финальный clean build успешен:272JUnit executions,failures0,XML сохранён.
  Пакет существующего Disruptor-теста согласован с текущим production package
  org.hft.marketdata.disruptor,без изменения production кода.
- Design alternatives and why: strict concurrent tests и allocation run в child JVM
  с60s watchdog:внутренний spin poll не отменяется interruption.
- What I actually measured:5trials400000warmup+400000measured;
  Producer bytes[3200000,3200000,3200000,3200000],Consumer0;32B/message локально.
  Источник new Quote до retry loop,один объект на сообщение;ненулевой delta сохранён.
  [Raw](experiments/jctools/allocation-run.txt). Throughput/latency не измерялись.
- Failure modes and limitations: Windows11/OpenJDK21+35,worker args[],без affinity;
  delta не является универсальным object size,нет отдельного preallocated control.
- Review notes: будущий pool — Producer-owned free list→MPSC→Consumer→per-producer
  SPSC return queue;reuse только после явного acknowledgement конца обработки,
  а не освобождения slot. Pooling не реализован,immutable Quote не менялся.
- Next learning step: по следующему согласованию пользователя.

## 2026-10-30 — LLT-010.3 Comparative MPSC Transport Benchmark

- Topic / task ID: Custom MPSC / Agrona / JCTools allocating / Disruptor MULTI,
  1/2/4/8P→1C, closed-loop SPIN, без batching в основном сравнении.
- What I personally implemented: по прямому запросу Codex создал весь harness,
  source sets, Gradle tasks,6JUnit tests, fork supervisor, CSV и отчёты.
  Это реализация Codex, не самостоятельная работа учащегося. Production-код не менялся.
- Theory & primary sources: существующий MpscRingBuffer; pinned Agrona2.6.1,
  JCTools4.0.7, Disruptor4.0.0; локальные исходники BatchEventProcessor,
  ProcessingSequenceBarrier и MultiProducerSequencer сохранены с checksums
  в [run-001](experiments/transport-comparison/run-001/raw/disruptor-source-inspection).
- What I understood: одинаковые два long не дают одинаковую стоимость передачи
  при разных layout/ownership; byte capacity не равна slots. FULL retries не
  измеряют internal CAS contention. Throughput не доказывает причинность.
- Design alternatives and why: отдельные последовательные JVM, shuffled seed20261030;
  свежие queues/platform threads каждый trial; start gate, thread-confined metrics,
  fail-fast validation, bounded shutdown и внешний fork deadline для internal poll spin.
  Disruptor maxBatchSize1 обязателен для отключения batching; barrier при этом
  может повторно проверять availability перекрывающихся диапазонов backlog.
- Tests / invariants / edge cases: clean build PASS,278tests,0failures/errors/skipped;
  отдельный preflight PASS; capacity/FULL/drain,1P/4P по100000messages,wrap-around,
  payload/ID/per-producer order/count,отрицательные validator cases,timeout/shutdown.
  Независимо проверены все CSV:480+60trials,2280+300worker rows,worker sums,
  timing/throughput/GC,полнота матрицы и source hashes. JUnit XML сохранён в raw/verification.
- What I actually measured:32main JVM×15trials +4batching JVM×15trials,
  каждый по10млн сообщений,5warmup+10measurement. Всего5.4млрд валидных сообщений.
  Main median M/s для1/2/4/8P: Custom19.088/13.292/10.416/7.343;
  Agrona24.267/18.968/15.937/19.491; JCTools21.949/18.916/20.217/25.318;
  Disruptor1.518/1.598/1.485/1.460. JCTools32B/msg,consumer0; Custom/Agrona
  все measurement worker deltas0; Disruptor median0,но один consumer delta776bytes.
  Agrona batch1/32:13.969/16.776M/s,CPU350.781/285.938ms на1Mmsg.
  [Все CPU/FULL/GC/fork metrics и min/max](experiments/transport-comparison/run-001/results.txt).
- Failure modes and limitations: i5-13600KF,Windows11,Corretto21.0.4,G1 default,
  без affinity/P/E placement/frequency/scheduler controls,только2forks. Agrona32KiB
  и1024slots не эквивалентны; JCTools allocating control не изолирует allocation cost.
  Disruptor scan hypothesis не доказана profiling. Consumer validation входит в timing;
  CPU/allocation boundaries чуть шире таймера,GC counters JVM-wide. Данные не latency.
- Review notes: ни один невалидный/timeout trial не выдаётся за успешный;
  CSV проверены самостоятельно после полного запуска. Не объявлять весь Disruptor run
  zero-allocation; ненулевой delta776bytes не исключался. Основной Agrona4P и batching
  batch1 control имеют разные медианы,видна вариативность окружения.
- Next learning step: остановиться после отчёта; LLT-011/Advanced JVM не начинать
  без следующего запроса пользователя.

## 2026-10-30 — LLT-010.3 Disruptor batch control и review аномалии

- Topic / task ID: по запросу проверить медленный Disruptor,4P/1C,лимиты1/32/1024.
- What I personally implemented: Codex параметризовал benchmark adapter,
  добавил DisruptorBatchControl,Gradle task и4JUnit tests. Production не менялся.
- Theory & primary sources: BatchEventProcessor4.0.0 сначала вызывает barrier,
  затем ограничивает batch;MultiProducerSequencer проверяет publication range.
  [Исходники,методика и анализ](experiments/transport-comparison/disruptor-control-001/analysis.md).
- What I understood: maxBatchSize1 может повторно сканировать перекрывающиеся
  диапазоны при backlog. «Batching off» функционально корректен,но сравнение
  характеризует именно этот режим,не библиотеку вообще и не чистую стоимость CAS.
- Tests / invariants / edge cases: clean build и финальный build PASS;
  финальный набор282JUnit executions,0failures/errors/skipped. Concurrent4P
  по100000messages для каждого лимита;deterministic prepublished1024events
  дали1024/32/1barrier calls и524800/16896/1024sum returned ranges.
  Тестовый decorator не участвует в performance. CSV/source hashes проверены
  независимо;JUnit XML сохранён. Review не выявил correctness-дефекта claim,
  publish,gating,event ownership,counting или timing setup.
- What I actually measured:6последовательных JVM,90trials по10млн,
  5warmup+10measurement,2forks каждого batch. Median M/s1.471/18.088/18.330;
  consumer CPU677.344/54.688/53.906ms на1Mmsg;
  FULL/msg22.278/0.053/0.007. Рост кbatch1:12.293×/12.458×.
  32vs1024 всего1.34% при большом разбросе:превосходство1024 не установлено.
  Медиана bytes/msg0,но один producer delta712bytes при1024 сохранён.
- Design alternatives and why: переиспользован прежний transfer/timing/metrics,
  изменён только batch limit и разрешён endOfBatch=false приbatch>1;
  отдельный output directory,старые результаты не перезаписаны.
- Failure modes and limitations: CPU placement/affinity/frequency не контролировались;
  2forks,без profiling/marker-load instrumentation/latency/batch occupancy.
  Эффект batch limit подтверждён,раздельные доли scan/barrier/sequence updates
  и scheduling не измерены.8P контроль не выполнялся.
- Review notes: исправлен независимый metadata pipe deadlock risk:stdout
  теперь во временный файл,bounded wait;100000-character regression test PASS.
  Этот helper вне timing и не объясняет низкий throughput.
- Next learning step: остановиться после отчёта;дополнительные опыты по запросу.

## 2026-10-30 — LLT-011.1 JIT Compilation Lab

- Topic / task ID: Tiered Compilation, OSR, method inlining и receiver profile.
- Theory & primary sources: OpenJDK compilationPolicy.hpp, nmethod.cpp и
  deoptimization.cpp; ссылки и ответы на шесть вопросов в
  [отчёте](experiments/jvm-jit/analysis.md).
- What I understood: наблюдения эксперимента не являются проверкой знаний
  учащегося. OSR entry отличается от обычного entry; invokeinterface допускает
  последующее inlining; not entrant не доказывает deoptimization активного frame.
- Design alternatives and why: отдельный jitLab source set без dependencies;
  оба класса загружены заранее, меняется receiver profile одного call site.
  Timing workers без diagnostics; только inlining worker использует -Xbatch,
  чтобы C2 успел завершить monomorphic compilation перед WideRule.
- What I personally implemented: по прямому запросу всё реализовал Codex:
  JitCompilationLab, Gradle tasks, tests, PowerShell runner, raw files и отчёт.
  OrderBook/Ring Buffer не менялись; это не самостоятельная работа учащегося.
- Tests / invariants / edge cases: clean build PASS, 284 JUnit executions,
  0 failures/errors/skipped, включая 2 новых tests с границами циклов/seed,
  нулём итераций и invalid inputs. Все 11 JVM workers сверены с арифметическим
  oracle; checksum 3418482048. XML и build log сохранены.
- What I actually measured: 3 forks каждого режима -Xint / C1 level1 / Tiered;
  четыре фазы по 4M / 3.072M / 3.072M / 3.072M операций.
  OSR hotLoop @37 на levels3/4; сначала TightRule-only inlining,
  затем bimorphic inlining TightRule+WideRule. Время фаз и min/median/max в отчёте.
- Failure modes and limitations: cold/transitional timings без JMH и контроля
  CPU placement; профиль общий между фазами. Diagnostic logs interleave;
  -Xbatch меняет scheduling. Runtime deoptimization не подтверждена;
  not-entrant transitions и новый type profile не заменяют прямой runtime trace.
- Review notes: correctness oracle вне таймера; наблюдаемый checksum;
  в цикле нет явных allocations; source hash сохранён. Ускорение production
  или точная стоимость dispatch/deoptimization не заявляются.
- Next learning step: остановиться после LLT-011.1; продолжение по согласию.

## 2026-11-03 — Heap vs Off-Heap Event Storage

- Topic / task ID: отдельная практическая лабораторная Stage 3 из задания;
  не завершение roadmap LLT-003 и не замена domain storage.
- Theory & primary sources: Java 21 ByteBuffer API, OpenJDK JMH samples и JOL;
  ссылки в [отчёте](benchmarks/event-storage/README.md).
- What I understood: это измерения Codex, не проверка знаний учащегося;
  direct memory сама по себе не гарантирует более быстрый CPU access.
- Design alternatives and why: preallocated mutable MarketEvent[], SoA из трёх
  long[] и byte[], heap/direct ByteBuffer с одинаковым 32-byte LITTLE_ENDIAN layout.
  Фиксированная capacity, raw primitive values, single-thread confinement.
- What I personally implemented: по прямому запросу всё реализовал Codex:
  четыре stores, contract tests, JMH, диагностику памяти/allocations и отчёт.
  Самостоятельная реализация учащегося этим не подразумевается.
- Tests / invariants / edge cases: clean build PASS; финальные tests — 294 executions,
  0 failures/errors/skipped, включая 10 event-store executions. Нулевые исходные поля,
  overwrite, random reference values, long/byte boundaries, invalid indices без
  мутации, empty/negative capacity, packed size overflow до allocation, exact offsets,
  byte order и padding. JMH проверяет все записи после каждой iteration.
- What I actually measured: 48 configurations × 2 JVM forks, 3×500ms warmup +
  5×500ms measurement, JMH throughput + GC profiler. Windows 11 / i5-13600KF /
  Corretto21.0.4. SoA имеет наибольшие средние во всех 12 workload/size pairs;
  на 1M sequential 3938 M events/s против object376 / heapPacked630 / direct686.
  Large random: object117 / SoA496 / heapPacked154 / direct154 M events/s.
  Полные uncertainties/raw/B-per-scan и B-per-event сохранены в отчёте.
- Memory/allocations: оценки storage на 1M — object44MiB, SoA25MiB,
  packed32MiB; direct native payload отдельно, cleaner/allocator metadata исключены.
  ThreadMXBean: все60 warmed trials по1M put+all getters дали0bytes.
  JMH residual0.00000234–0.00011576B/event; measurement GC count0.
- Failure modes and limitations: высокие confidence intervals, короткие windows,
  2forks, no affinity/frequency/background control. Цена scan amortized,
  update включает read-modify-put всех полей; random читает фиксированную permutation.
  Native I/O, allocation/free cost, tail latency и долгий GC pressure не измерялись.
- Review notes: bounds до offset multiplication, одинаковый packed access code,
  objects не создаются в put; данные/Random вне timing; observable checksums и
  проверка final update state. Cache/TLB/JIT explanations остаются гипотезами;
  устойчивое преимущество direct над heap packed не установлено.
- Next learning step: остановиться после отчёта; дальнейшие работы по согласию.

## 2026-11-04 — Linux VM для экспериментов

- Topic / task ID: настройка отдельной Linux-среды по прямому запросу пользователя.
- Theory & primary sources: Ubuntu Desktop 24.04 LTS; https://learn.chatgpt.com/docs/codex/cli;
  https://browsec.com/en/linux-vpn.
- What I personally implemented: Codex установил VirtualBox 7.2.22 и Ubuntu 24.04.5 LTS
  в VM LLT-Linux (4 vCPU, 8 GiB RAM, динамический диск 80 GiB на D:), Guest Additions,
  OpenJDK/Javac 21.0.12.1, Git, Codex CLI 0.166.0 и Browsec Desktop 1.5.3.
  Настроены JAVA_HOME и SSH по ключу через 127.0.0.1:2222; credentials хранятся вне проекта.
- Tests / invariants / edge cases: SHA-256 Ubuntu ISO совпал с официальным manifest;
  SHA-256 всех перенесённых файлов проекта совпали с Windows-источником.
  Сохранены Git HEAD, история и незакоммиченные изменения. Проверены java, javac,
  Codex CLI и perf --version; shared-library dependencies Browsec разрешаются.
- Failure modes and limitations: первый Linux clean build скомпилировал оба модуля,
  но в trading-orderbook прошли 144 из 145 tests: тест
  QuotePipelineTest.closeStopsAnActivePublisherAndDrainsItsAdmittedEvents завершился
  с Processor shutdown timeout. Отдельный повтор этого теста прошёл. Повторный полный
  clean build завис на tests одновременно с задержками VM; Codex остановил test worker
  (SIGTERM, exit 143). Полный Linux build не подтверждён. Логи находятся в ~/setup
  внутри VM; первый XML-отчёт сохранён в ~/setup/initial-trading-test-results.
- What I actually measured: performance-измерения не выполнялись; причины задержек
  и timeout не установлены. Результаты VM не считаются bare-metal baseline.
- Review notes: бизнес-логика и tests не изменены. В Windows активен гипервизор;
  его настройки не менялись. Вход в Codex и Browsec остаётся пользователю;
  Linux-клиент Browsec требует Premium. Графический вход и VPN-соединение ещё не проверены.
- Next learning step: по согласию пользователя; отдельно разобраться со стабильностью
  concurrency tests в этой VM перед performance-экспериментами.

## 2026-11-04 — LLT-012.1 Scheduler Jitter & CPU Affinity

- Topic / task ID: независимые интервалы 100 μs, spin/park, affinity и CPU contention.
- Theory & primary sources: Java 21 Thread.onSpinWait/LockSupport, Linux taskset;
  ссылки, контракт и команды в [лабораторной](experiments/scheduler-jitter/README.md).
- What I personally implemented: по прямому запросу реализацию, tests, Linux runner
  и отчёт выполнил Codex. Самостоятельная работа и понимание учащегося не проверялись.
  Отдельный schedulerLab source set, production/OrderBook не менялись.
- Tests / invariants / edge cases: 3 JUnit tests PASS в VM; CLI validation,
  nearest-rank boundaries и known distribution. Исправлена floating-point ошибка
  p99.9 в формуле задания (rank 49 951 вместо 49 950). Full Linux clean build FAILED:
  один producer timeout в существующем SpscRingBufferTest, 145 main test executions.
  Исходники этого test/queue не менялись; логи сохранены.
- What I actually measured: LLT-Linux, Ubuntu kernel 7.0.0-42-generic,
  OpenJDK21.0.12.1, 4vCPU/8GiB, CPU2 из allowed0–3. 25 последовательных JVM,
  каждая10k warmup+50k samples. Медианы p99.9, μs: spin/no-affinity412.882,
  park/no-affinity18898.164, spin/affinity446.958, park/affinity25393.823,
  spin/affinity/contention10721.855. Все25 JVM exit0, медианы пересчитаны из CSV.
- Perf: два отдельных spin/affinity runs, без/с contention: context switches582/1799,
  migrations1/1, task-clock6557.10/6560.78ms, elapsed6.6026/13.1190s.
  Perf collector через sudo, JVM под progg; sysctl не менялись. Нагрузка остановлена.
- Failure modes and limitations: второй park/affinity прерван после180s;
  незавершённая попытка сохранена отдельно, suite возобновлён с timeout600s,
  прежним Java source hash/CPU mask и16 полными сохранёнными runs.
  Перерыв/повтор, fixed block order, GUI и неконтролируемый host load ограничивают
  сравнение. Topology гостя не устанавливает P/E/SMT/NUMA placement хоста.
  Измерены independent intervals с nanoTime overhead, не book latency/global cadence.
  VM pauses, timer/scheduler/JVM contributions не разделены, bare-metal выводов нет.
- Review notes: spin contention ухудшил tail во всех5 runs; affinity сама по себе
  не улучшила p99.9 в этой VM. Максимум не является latency bound.
  [Медианы, анализ, raw и perf](experiments/scheduler-jitter/analysis.md).
- Next learning step: остановиться после LLT-012.1; продолжение по согласию.

## 2026-11-05 — LLT-012.2 CPU Placement & SMT Contention

- Topic / task ID: зависимый арифметический workload, CPU placement в Linux VM.
- Theory & primary sources: Linux sysfs topology и taskset; ссылки и контракт
  в [лабораторной](experiments/cpu-placement/README.md).
- What I personally implemented: по прямому запросу код, CLI test, Linux runner,
  перенос и измерения выполнил Codex. Самостоятельная работа учащегося не проверялась.
  Workload добавлен в schedulerLab основного проекта; domain-код не менялся.
- Tests / invariants / edge cases: 4 schedulerLab JUnit tests PASS в Linux,
  включая новую CLI validation до warmup. Полный clean build остановлен внешним
  timeout240s, exit124; до остановки gate timeout в MpscRingBufferStressTest и
  TimeoutException в QuotePipelineTest. SSH временно не отвечал. Причина не установлена.
  Повторная узкая сборка PASS, Gradle/test workers завершены до timing suite.
- What I actually measured: LLT-Linux,4vCPU/8GiB,OpenJDK21.0.12.1,CPU2 fixed MAIN,
  конкурент на CPU2 либо CPU0. 15fresh JVM,5на сценарий,2s warmup+5s measurement,
  rotating/reversed order. Медианы Mops/s: baseline579.464509,
  same-vcpu288.086670(−50.28%),other-vcpu586.416568(+1.20%).
  Все15 measured JVM exit0; конкуренты остановлены после каждого измерения.
- Failure modes and limitations: guest siblings singleton; mapping на физические
  P/E/SMT хоста неизвестен. Same-vcpu — time-sharing experiment, не SMT.
  Физическая матрица задания недоступна. Диапазоны baseline/other-vcpu пересекаются;
  +1.20% не доказанное ускорение. Host load/frequency/temperature не контролировались.
  Perf/jitter не запускались; memory bandwidth, NUMA и OrderBook latency не измерялись.
- Review notes: source/test/runner SHA-256 совпали после переноса; raw/CSV/summary
  возвращены в Windows-проект. Проверены ops/batch/duration/units и readiness/liveness
  конкурента; workload без явных allocations в timed loop, O(1) memory, main-thread state.
  [Результаты, verification и raw](experiments/cpu-placement/analysis.md).
- Next learning step: остановиться после доступных VM experiments и отчёта;
  физический SMT/P/E эксперимент требует среды с проверяемым physical placement.

## 2026-11-05 — LLT-012.3 Page Faults & TLB Pressure

- Topic / task ID: file-backed mapping first/second touch и dependent page chain.
- Theory & primary sources: Linux proc и Transparent Hugepage Support;
  ссылки и контракт в [лабораторной](experiments/virtual-memory/README.md).
- Design alternatives and why: существующий schedulerLab; mmap отделяет создание
  mapping от первого touch; seed42 и один цикл всех страниц, 2млн warmup +20млн steps.
- What I personally implemented: код, tests и Linux runner реализованы Codex
  по прямому запросу; не самостоятельная работа учащегося.
- Tests / invariants / edge cases: invalid CLI до работы, proc stat comm с пробелами
  и скобками, long counters, полный детерминированный цикл для1/2/17/256/4096/16384pages.
  Linux testSchedulerLab: 7 tests, failures/errors/skipped0, включая3новых tests;
  успешный run до suite и финальный повтор после suite для сохранения reports.
- What I actually measured: 20 последовательных fresh JVM в Linux, по5на каждый
  режим/размер, меняющийся порядок; first/second touch64MiB: median27.103/0.656ms,
  minor3276–3437/5–6, major1/0. Chase256/4096/16384pages: median8.87/30.12/101.53ns,
  minor94–104/98–104/100–102, major0; checksum140/250/5484стабилен.
  PAGESIZE4096, /tmp наext4, THP madvise; после faults FilePmdMapped22528kB,
  после chase0; AnonHugePages/ShmemPmdMapped0во всех20снимках. Настройки не менялись.
- Failure modes and limitations: общий clean build дважды сопровождался потерей
  отклика VM; два разрешённых пользователем reset. Полный build не подтверждён,
  причина зависаний не установлена. Лабораторные tests и timing suite прошли отдельно.
  Fault counters process-wide, JIT двух touch passes не выровнен; sparse chain
  смешивает cache/translation effects, без hardware counters TLB cost не выделяется.
- Review notes: все compilation/tests/эксперименты выполнены только в Linux;
  source/test/runner hashes совпали. Raw/CSV/summary/smaps/JUnit возвращены в проект;
  [результаты и ограничения](experiments/virtual-memory/analysis.md).
- Next learning step: остановиться после отчёта LLT-012.3;
  к следующему этапу не переходить без согласования.

## 2026-11-05 — LLT-012.4 Syscall Pressure & Kernel Noise

- Topic / task ID: compute/syscall competitors и SchedulerJitterLab spin.
- Theory & primary sources: Linux proc, Java 21 FileChannel, perf stat;
  [контракт и ссылки](experiments/kernel-noise/README.md).
- Design alternatives and why: существующий schedulerLab, direct buffer 256 B
  и заранее открытый /dev/null; пять fresh JVM на сценарий, tracing отдельно.
- What I personally implemented: реализация, tests, runner и измерения выполнены
  Codex по прямому запросу; не самостоятельная работа учащегося.
- Tests / invariants / edge cases: Linux testSchedulerLab PASS дважды, финальные
  9 tests, failures/errors/skipped 0. Invalid CLI до workload, оба режима,
  positive int duration; smoke compute/syscall по 5 s. Source/test hashes совпали.
- What I actually measured: 20 latency JVM exit 0, guest CPU2 MAIN, CPU2/CPU0 load.
  Медианы p99 μs: baseline 189.766, compute-same 4599.467,
  syscall-same 4663.268, syscall-other 161.955. Медианы p99.9 μs:
  480.402 / 10616.892 / 10669.424 / 455.956. Perf diagnostics отдельно:
  elapsed около 6.6 / 13.2 / 13.2 / 6.6 s при task-clock около 6.5 s.
  Первые CSV perf не содержали elapsed: runner дополнен wall timer, повторены
  только четыре diagnostics, обе серии и версии runner сохранены.
  Strace -f: 2229 write calls, errors 0. Softirq snapshots/deltas собраны;
  idle CPU2 тоже увеличивает TIMER/SCHED/RCU counters без Java workload.
- Failure modes and limitations: общий clean build сопровождался потерей отклика
  VM, один разрешённый reset, build не подтверждён. Узкие tests после reset PASS.
  Same-vCPU подтверждает tail effect time sharing; compute/syscall ranges
  пересекаются, исключительная роль kernel/IRQ не доказана. Guest counters
  system-wide, окна разной длительности; physical placement и host IRQ неизвестны.
- Review notes: partial writes/progress guard, O(1) workload memory, main-thread
  ownership, elapsed через nanoTime difference. Конкурент ready/affinity/liveness
  проверены; все workloads остановлены. Raw/CSV/summary/JUnit возвращены в проект.
  [Таблицы A/B, strace, softirqs и ограничения](experiments/kernel-noise/analysis.md).
- Next learning step: остановиться после отчёта LLT-012.4;
  следующий этап только по отдельному согласию.

## 2026-11-05 — LLT-013.1 UDP Market Data Receiver

- Topic / task ID: UDP unicast loopback, binary decode, sequence tracking и latency.
- Theory & primary sources: Java21 DatagramChannel и System.nanoTime;
  [контракт и ссылки](experiments/udp-market-data/README.md).
- Design alternatives and why: существующий schedulerLab, два platform workers,
  direct buffers24/25bytes; long sequence/timestamp +int price/quantity, big-endian.
  Exact samples/boolean seen O(N), без новой dependency и recovery.
- What I personally implemented: реализация, tests, Linux runner и измерения —
  Codex по прямому запросу; самостоятельная работа учащегося не проверялась.
- Tests / invariants / edge cases: Linux testSchedulerLab PASS:14tests, failures/
  errors/skipped0, включая5UDP tests. Wire offsets/length/ranges, negative nanoTime,
  late-vs-duplicate, nearest rank, bounded loopback при пропуске последнего номера,
  invalid CLI. Source/test/runner hashes совпали после переноса.
- What I actually measured:17fresh JVM в LLT-Linux,4vCPU/8GiB, JDK21.0.12.1,
  kernel7.0.0-42-generic, whole-JVM affinity0,2. По5 A/B/C +gap/tail после warmup.
  Median send msg/s10000.099/100000.861/718773.701; median p99 ns73533/9651006/
  4250148. A missing0, B total4144/500000, C39260/500000. Все17exit0.
  Skip50000:sent/received99999,gaps1,missing1. Skip100000:gaps0,missing1,
  receiver завершился через bounded drain. Duplicates/out-of-order/invalid0.
- Failure modes and limitations: broad B/C tails, missing не доказывает сетевую
  потерю; sampling только delivered uniques. CPU включает drain; no per-thread
  pinning, VM/host placement не контролируется. Steady-state JIT не доказан,
  allocations/GC и kernel drops не профилировались. Полный clean build не запускался.
- Review notes: validation до state mutation, oversize detection, single-owner
  buffers, start/latch/volatile/join publication, hard deadline и bounded joins.
  Raw/CSV/metadata/JUnit возвращены в Windows, после suite Java workloads отсутствуют.
  [Таблицы, методика и ограничения](experiments/udp-market-data/analysis.md).
- Next learning step: остановиться после LLT-013.1; следующий этап по согласию.

## 2026-11-06 — LLT-013.2 TCP Market Data Stream Decoder

- Topic / task ID: blocking NIO TCP loopback, framing4+24bytes, streaming decode.
- Theory & primary sources: Java21 SocketChannel/TCP_NODELAY/System.nanoTime;
  [контракт и методика](experiments/tcp-market-data/README.md).
- What I personally implemented: реализация, deterministic tests и Linux runner —
  Codex по прямому запросу; самостоятельная работа учащегося не проверялась.
- Design alternatives and why: фиксированный accumulator28bytes с проверкой prefix
  до body, primitive callback, strict next sequence, single-owner buffers; без
  dependency/Selector/event bus. O(bytes) decode/O(1) state; metrics O(N).
- Tests / invariants / edge cases: Windows clean build PASS317tests (307основной
  модуль+10memory lab), failures/errors/skips0; schedulerLab23, из них9TCP.
  Linux testSchedulerLab PASS23tests, failures/errors/skips0, XML/log сохранены.
  Chunks1/2/3/7/28/29/8192/seeded arbitrary, все поля и порядок257frames,
  EOF offsets0..56, invalid lengths, sequence/count/payload/timestamps,
  terminal callback failure, forced partial/zero writes и оба NODELAY loopback.
- What I actually measured:30fresh JVM в LLT-Linux,4vCPU/8GiB, OpenJDK21.0.12.1,
  taskset0,2: UDP/TCPtrue/TCPfalse ×10K/100K,5JVM каждый, всеexit0.
  TCP received2000000/2000000; UDP10K missing0/500000, UDP100K missing5305/500000.
  Median p99 ms при10K: UDP0,280/TCPtrue1,329/TCPfalse0,961; при100K:
  UDP8,837/TCPtrue1,077/TCPfalse2,015. Диапазоны TCP100K сильно пересекаются.
  Windows timing не используется как benchmark; source/test/runner verification
  и raw/CSV/JUnit возвращены. [Разбор](experiments/tcp-market-data/analysis.md).
- Failure modes and limitations: LLT-Linux найдена через VirtualBox registry,
  NAT SSH127.0.0.1:2222; при старте Ubuntu долго не отвечает на SSH, ACPI request
  не восстановил доступность. Автоматическая проверка отклонила hard reset;
  пользователь запустил VM самостоятельно. Reset не выполнен. После запуска
  Linux tests и benchmark завершены. UDP source имеет только formatting/import
  differences с Windows, normalized source совпал; точный snapshot сохранён.
  CPU busy UDP vs blocking TCP, timestamp boundaries и frame24vs28 различаются;
  причина tails/Nagle/ACK не доказана, kernel drops/allocations не профилировались.
- Review notes: malformed length не управляет allocation; EOF framing отдельно
  от completeness known count; write loop сохраняет position; failure/timeout
  закрывают channels и join workers. start/join публикуют state; AtomicReference
  передаёт failures. Timestamp sender до encode frame, receiver после primitive
  decode, до validation; включает ожидание полной сборки frame.
- Next learning step: остановиться после LLT-013.2;
  следующий этап только по отдельному согласию.

## 2026-11-06 — LLT-014.1 Где теряются UDP datagrams

- Topic / task ID: receive buffer size, kernel diagnostics и worker CPU placement.
- Theory & primary sources: Linux UDP error path/softnet export и OpenJDK21
  SO_RCVBUF normalization; [контракт и ссылки](experiments/udp-loss/README.md).
- What I personally implemented: расширение прежнего UDP lab, tests, external
  wrapper, Linux measurements и analysis — Codex по прямому запросу;
  самостоятельная реализация учащегося не проверялась.
- Design alternatives and why: старые encode/receive/sequence/pacing остаются;
  overload задаёт buffer и READY/GO/DONE/ACK gates вне hot path. Внешний Python
  собирает absolute nstat, raw softnet, mpstat с интервалом 1 s, receiver
  port/inode/drops/rx_queue и ss rb. Per-thread sched_setaffinity перед каждым
  W1/W2/M, masks проверяются. Wrapper/JVM housekeeping: 1,3; workers: 0/2 либо 0/0.
  Sysctl не менялись.
- Tests / invariants / edge cases: Windows clean build — 319 tests PASS; Linux
  schedulerLab — 25 tests (7 UDP / 9 TCP) PASS, failures/errors/skips: 0. Python: 4 tests
  PASS: zero/missing nstat, additional softnet columns, uint32 wrap/hotplug,
  socket identity/drop/queue. Observer failure не оставляет workers; config
  rejects nonpositive requested buffer. Pilot отдельно от основных 40 runs.
- What I actually measured: 40 fresh JVM, по 5 для S1..S6 и C1/C2, count: 100000,
  прежние 2 warmup. Все exit: 0, пять SHA-256 source/test/runner совпали. Все buffers
  достигнуты: Java 64/256/1024/4096 KiB, kernel rb вдвое больше. При 100K/s:
  missing для 64 KiB — 1258/500000; для 256 KiB / 1 MiB / 4 MiB — 0.
  Unpaced: 256 KiB — 679 missing, 4 MiB — 0; median p99: 0,080→0,361 ms,
  ranges пересекаются. При фиксированных actual 256 KiB / 100K: same vCPU —
  244844 missing / 500000, median p99: 10,849 ms; different vCPU — missing: 0,
  p99: 0,225 ms. Проверены 120 affinity stages.
- Failure modes and limitations: в каждом run missing = ΔUdpRcvbufErrors =
  ΔUdpInErrors = receiver Δdrops. Zero sends/invalid/duplicate/out-of-order,
  final rx_queue и softnet dropped: 0. Time_squeeze растёт и без потерь; сам по себе
  не объясняет missing. Counters общие для guest/namespace, socket drops
  дополнительно локализуют место потерь. Reports mpstat перекрывают границы,
  короткий unpaced включает idle padding; точное окно сохранено. Для исторических
  LLT-013 runs причины задним числом не доказаны: прежних kernel counters нет,
  а placement сменился с whole-JVM 0,2 на per-worker. Host placement неизвестен,
  latency учитывает только delivered messages, unpaced rates различаются, JIT/GC
  не профилировались. Единственная причина изменения latency не установлена.
- Review notes: worker-owned state, latch/start/join publication, volatile
  done/doneAt и AtomicReference failure. Diagnostics вне per-message path,
  traffic помещён между snapshots; socket остаётся открытым до after snapshot.
  Measurement CPU/wall исключают gates/snapshots/sorting. Sysctl before/after
  равны, после suite Java/mpstat processes отсутствуют. Raw/CSV/JUnit/plot возвращены.
  [Полные таблицы и выводы](experiments/udp-loss/analysis.md).
- Next learning step: остановиться после LLT-014.1, следующий этап по согласию.

## 2026-11-06 — LLT-014.2 Blocking / Selector / Application Busy Polling

- Topic / task ID: цена ожидания UDP в receiver CPU, context switches и latency.
- Theory & primary sources: Java 21 DatagramChannel.read, Selector.select/wakeup,
  Linux perf security; [контракт и ссылки](experiments/udp-wait/README.md).
- What I personally implemented: расширение существующего UDP receiver, regression
  tests, wrapper, Linux measurements и analysis — Codex по прямому запросу.
  Самостоятельная реализация учащегося не проверялась.
- Design alternatives and why: общий connected read path для BLOCKING/SELECTOR/
  SPIN; sender/protocol/metrics прежние. SELECTOR читает до read0, затем select,
  очищает selected keys; SPIN считает empty reads. Старый receive CLI сохранён.
  Supervisor выдерживает drain, quiesces SPIN/SELECTOR, держит receiver TID живым,
  фиксирует CPU/wall и даёт before-close hook для task/socket snapshots.
  Channel close после snapshots разблокирует BLOCKING без sentinel packets.
- Tests / invariants / edge cases: Windows clean build — 321 tests PASS, final
  schedulerLab rerun PASS. Linux latest full schedulerLab — 27 tests (9 UDP / 9 TCP)
  PASS; Python — 2 parsing tests PASS. Проверены пропуск финального datagram во
  всех modes, counters, живой receiver перед close и отсутствие workers после.
  Два первоначальных Linux full-suite запуска дали receiver hard deadline;
  повтор с diagnostic message указал SPIN skip=0. Standalone probe всех шести
  mode/skip cases, UDP-only, full-suite и cold-daemon rerun прошли. Причина
  первых failures не установлена; логи сохранены, исправление причины не заявляется.
- What I actually measured: 30 baseline JVM (3 modes × 10K/100K, по 5), прежние
  2 warmup по 20000, measurement 100000, drain 300 ms. Sender0 / receiver2,
  housekeeping1,3, Java buffer256KiB / kernel512KiB во всех runs. Все exit0,
  received=sent=attempted=100000; missing/duplicates/invalid/out-of-order/zero_sends,
  UdpRcvbufErrors и socket drops: 0. Median p99 ms при 10K: BLOCKING1,256 /
  SELECTOR1,376 / SPIN0,165; при 100K: 0,574 / 0,874 / 0,217.
  Receiver CPU % при 10K: 28,975 / 31,109 / 99,993; при 100K: 11,924 / 14,394 /
  99,613. Context-switch deltas прочитаны по одному TID до GO и после DONE.
  SPIN median empty reads: 29043997 / 3740196; SELECTOR select calls: 33024 / 7774.
- Separate diagnostics: ещё 3 JVM при 100K с pidstat и sudo perf stat, без
  изменения perf_event_paranoid4. Perf receiver context switches: 6224 / 6675 / 33,
  task-clock: 207,56 / 193,33 / 1392,19 ms. Все events counted, missing0.
  Credentials переданы через stdin, в repo/metadata не сохранялись.
- Failure modes and limitations: latencies/CPU — medians пяти JVM, не pooled
  samples. Task status включает небольшой boundary contribution финальной
  парковки; perf/pidstat имеют более широкое окно и не входят в baseline.
  Requested drain может продлеваться scheduling supervisor; actual wall сохранён.
  Spin max при 100K не улучшился относительно BLOCKING; p99 ranges SPIN/BLOCKING
  немного пересекаются. VM physical placement, JIT/GC и точная причина отдельных
  tails не измерены. Два initial deadline failures остаются необъяснёнными.
- Review notes: receiver-owned buffers/metrics; volatile stop/done, latch/ready/
  quiesce/release/join publication и AtomicReference failure. Kernel drops снимаются
  до channel close, CPU freezes до diagnostics, sender timestamp до encode/send,
  receiver timestamp сразу после read. Проверены 33 runs, 99 affinity stages,
  task identities/deltas, sysctl equality и source/test/runner SHA-256. Все Java/
  perf/pidstat processes завершены. Raw/CSV/JUnit/perf/plots возвращены.
  [Результаты и ограничения](experiments/udp-wait/analysis.md).
- Next learning step: остановиться после LLT-014.2; следующий этап по согласию.

## 2026-11-06 — LLT-015.1: 40-byte event decoding

- Topic / task ID: heap/direct primitive fields и direct reusable flyweight;
  один decode-only JMH и отдельный UDP callback smoke test.
- Theory & primary sources: Java 21 ByteBuffer и OpenJDK JMH Blackholes;
  [контракт и источники](benchmarks/event-decoding/README.md).
- What I personally implemented: decoder, fixtures/tests, JMH, UDP extension и
  measurement/report — Codex по прямому запросу. Самостоятельная реализация
  учащегося не проверялась. Пользователь согласовал новый 40-byte BIG_ENDIAN layout,
  поскольку существующие UDP/TCP используют 24 байта.
- Design alternatives and why: A/B — один reusable PrimitiveEventDecoder на heap/
  direct; C — wrap(buffer, offset) и lazy getters без нового wrapper. Общие framing
  checks, без domain validation; все восемь полей потребляются Blackhole.
  1024 заранее подготовленных сообщений, seed20261106, 3forks,5×1s warmup/measurement.
- Tests / invariants / edge cases: clean build+jmhClasses PASS; 326 tests,
  failures/errors/skips0. Heap/direct fields, signed boundaries, unaligned offsets,
  limit/offset/null/order, failed-wrap state и aliasing. Existing UDP receiver
  доставил два detached BookEvent.Add обеих сторон в Consumer<BookEvent>, без книги;
  invalid length/fields не достигают handler. Setup проверяет все A/B/C поля.
- What I actually measured: Windows/i5-13600KF/Corretto21.0.4, JMH1.37 GC profiler.
  A139,084±3,760 / B154,178±3,300 / C295,777±5,667 млн events/s;
  gc.alloc.rate.norm: 0,00004954 / 0,00004464 / 0,00002326 B/event, measurement GC0.
  [Raw, окружение и анализ](benchmarks/event-decoding/analysis.md).
- Failure modes and limitations: reusable primitive fields копируют значения,
  flyweight заимствует buffer до reuse. Single-thread ownership, O(1), не thread-safe;
  UDP callback синхронный, join публикует результаты. Callback allocation вне JMH.
  Общий consumption/loop входит в timing; direct allocation/cleaner исключены.
  Desktop, небольшой cached workload, один suite, фиксированный порядок A/B/C,
  без affinity. Причина throughput-разницы на уровне JIT/CPU не доказана.
- Review notes: сравниваются одинаковые поля и validation semantics; C/B не доказывает
  преимущества direct над heap, все варианты уже reusable. Исторический 24-byte CLI
  сохранён. Полная L3-семантика/recovery не добавлялись; это smoke, не UDP benchmarking.
- Next learning step: остановиться после LLT-015.1; следующий шаг по согласию.

## 2026-11-06 — Читаемые NIO-примеры отдельно от экспериментов

- Topic / task ID: по запросу пользователя выделен самостоятельный учебный пример
  приёма UDP/TCP, без metric collectors, warmup, pacing и orchestration.
- What I personally implemented: Codex реализовал `src/nioExamples`: UdpReceiver,
  TcpReceiver, TcpFrames, MarketDataCodec и ExampleSender; пользователь запросил
  готовый код для чтения. [Порядок чтения, команды и источники](../trading-orderbook/src/nioExamples/README.md).
- Design alternatives and why: отдельный source set без связи с experiments;
  общий 40-byte ADD body, TCP prefix4, readable relative getters, detached records.
  UDP Selector+drain; TCP blocking accept одного клиента, затем Selector+nonblocking
  read. TCP framing через flip/mark/reset/compact. Ошибки завершают пример.
- Tests / invariants / edge cases: clean build PASS; 7 новых tests проверяют поля,
  invalid values/length, все split positions двух frames, побайтовый ввод,
  coalescing, truncated/clean EOF, UDP oversized/truncated datagram и callback.
  Отдельно main sender/receiver на UDP и TCP доставили по3 события; TCP завершился
  по EOF, запущенные smoke processes остановлены. Sandbox блокировал Selector
  loopback, smoke успешно повторён с разрешением доступа к локальной сети.
- What I actually measured: performance не измерялся. Метрики прошлых lab не менялись.
- Review notes: single-thread buffer ownership, synchronous callback, immutable
  detached events; O(1) decode, allocation2records/event. Некорректный input не
  вызывает handler для соответствующего события; failure терминален. Полная L3
  интеграция, sequencing/recovery и многоклиентный server остаются вне примера.
- Next learning step: читать UdpReceiver → MarketDataCodec → TcpReceiver → TcpFrames;
  следующий учебный этап только по согласию.

## 2026-11-07 — LLT-015.2: Netty UDP transport

- Topic / task ID: Netty4.2.20.Final NIO против собственного NIO SELECTOR,
  общий40-byte E2E path; без новой JMH-матрицы и без OrderBook integration.
- Theory & primary sources: Netty autoRelease/PooledByteBufAllocator и JDK21
  ThreadMXBean; [контракт, команды и источники](experiments/netty-udp/README.md).
- What I personally implemented: Codex по прямому запросу написал receiver,
  primitive decoder/consumer, tests, paired harness/runner и отчёт. Самостоятельная
  реализация учащегося здесь не проверялась.
- Design alternatives and why: Bootstrap/NioEventLoopGroup(1)/NioDatagramChannel,
  pooled allocator, fixed rx41 для oversized detection. Decode/sequence checks и
  callback на одном EventLoop. Duplicate suppressed, late unique delivered;
  bounded seen[] считает missing включая tail. В callback только primitive fields.
- Tests / invariants / edge cases: clean build PASS,338 tests, failures/errors/
  skips0;5 новых tests: refCnt0 normal/invalid/exception, invalid fields/lengths,
  nonzero readerIndex, sequence policy, NIO equivalence, actual UDP truncation и
  EventLoop ownership. JDK write(empty) не послал пакет в initial fixture; ожидание
  исправлено, empty input проверяется EmbeddedChannel. Consumer failure терминален.
- What I actually measured: Windows/Corretto21.0.4, mask15 одинаков для всех JVM;
  3forks/configuration,2×1s warmup,5s traffic+300ms drain,10K/s и100K/s.
  12JVM,3300000 measured received, missing/invalid/duplicates/out-of-order0,
  checksum совпал. Median p99 NIO/Netty:53.8/43.2µs на10K и38.2/32.5µs на100K;
  ranges пересекаются. Receiver heap allocation estimate NIO/Netty:
  47.949/54.687 и46.928/52.710B/received. CPU/time/rates/tails сохранены в
  [raw и отчёте](experiments/netty-udp/analysis.md).
- Failure modes and limitations: CPU counters дают15.625ms steps, у двух NIO10K
  runs zero delta; причина не установлена, нулевой cost не следует. CPU ranges
  широкие, overhead ratio не доказан. Desktop без per-role affinity; receiver
  пересоздаётся после JIT warmups, local pool cache начинает cold. Allocation
  accounting включает весь receiver heap path, не direct memory и не decoder JMH.
- Review notes: O(1) decode/sequence lookup, O(count) diagnostics memory;
  buffers thread-confined, autoRelease на всех ветках; AtomicReference failure,
  NIO latch/join и Netty Future barriers публикуют counters. Исторический24-byte
  benchmark сохранён. Netty предоставляет lifecycle/EventLoop/pipeline/buffer
  ownership, но наблюдения не доказывают обязательного выигрыша по скорости.
- Next learning step: остановиться после LLT-015.2; следующий шаг по согласию.

## 2026-11-07 — Читаемый Netty UDP-пример отдельно от лабораторной

- Topic / task ID: по прямому запросу добавлен самостоятельный `src/nettyExamples`,
  аналог учебных NIO-примеров для текущего UDP transport.
- What I personally implemented: Codex написал UdpReceiver, MarketDataCodec,
  AddConsumer и ExampleSender; [порядок чтения и запуск](../trading-orderbook/src/nettyExamples/README.md).
- Design alternatives and why: один файл показывает Bootstrap, EventLoop и handler;
  отдельный decoder читает relative ByteBuf getters и вызывает primitive consumer.
  Нет связи с domain, benchmark decoders и метриками. Sender также использует Netty.
- Tests / invariants / edge cases: clean build PASS, 341 tests, failures/errors0;
  три новых EmbeddedChannel tests проверяют поля обеих сторон, readerIndex=3,
  invalid lengths/fields, release и channel close при ошибке decoder/consumer.
  Два main на UDP9003 доставили три ADD; invalid datagram корректно закрыл receiver,
  запущенные smoke processes завершены. Логи находятся в build/reports/netty-examples.
- What I actually measured: performance не измерялся; результаты LLT-015.2 не менялись.
- Review notes: O(1) decode, один EventLoop владеет callback; наружу только primitives.
  Inbound autoRelease освобождает packet/content; outbound ownership передаётся
  Netty при writeAndFlush. Main ожидает futures, shutdown hook завершает EventLoop.
  Sequence только положительный, без gap recovery/deduplication; timestamp не timing.
- Next learning step: читать UdpReceiver → MarketDataCodec → AddConsumer → ExampleSender;
  следующий этап только по согласию пользователя.

## 2026-11-08 — LLT-016.1 Aeron IPC

- Topic / task ID: offer и tryClaim с прежним 40-byte wire format; отдельный
  читаемый пример API без метрик. Код написал Codex по прямому запросу, это
  не самостоятельная реализация учащегося.
- Theory & primary sources: [Publications/Subscriptions](https://aeron.io/docs/aeron/publications-subscriptions/),
  [BufferClaim](https://aeron.io/docs/cookbook-content/aeron-try-claim/),
  [flow control](https://github.com/aeron-io/aeron/wiki/Flow-and-Congestion-Control).
- Design alternatives and why: source sets aeronExamples/aeronLab/aeronTest;
  Aeron client/driver 1.50.4 (transitive Agrona 2.4.0), JNA 5.17.0 только для
  lab thread affinity. Production dependencies и domain не менялись.
- What I personally implemented: Codex создал codec, два worker threads,
  embedded driver, retry/counting всех пяти negative results, reusable buffer и
  BufferClaim с commit/abort, bounded startup/traffic/drain, tests и runner.
  [Порядок чтения примера](../trading-orderbook/src/aeronExamples/README.md).
- Tests / invariants / edge cases: clean build PASS, 339 tests, failures/errors 0;
  8 новых Aeron tests. Оба API: subscriber прекращает polling до реального
  BACK_PRESSURED; position/limit подтверждают исчерпание окна, затем все 100000
  сообщений проходят strict sequence/full-field validation. Тесты проверяют
  corruption восьми полей, endian/offset, длину, startup failure и deadline.
  Оба standalone example modes доставили по 10000 сообщений.
- What I actually measured: 20 fresh JVM, 100K и unpaced, по 5 на API/rate;
  publisher logical CPU0, subscriber CPU2, affinity проверена Windows API.
  55 млн измеренных сообщений без gaps, fragments=messages, maxPayload=1376,
  каждый callback unfragmented. Unpaced median throughput offer 673074 msg/s,
  claim 1155470 msg/s; ranges пересекаются. Записаны p50/p99/p99.9/max, CPU и
  heap allocations каждого worker, BACK_PRESSURED/ADMIN_ACTION и остальные коды.
  [Таблицы, raw и методика](experiments/aeron-ipc/analysis.md).
- Failure modes and limitations: Windows desktop; topology P/E/SMT не установлена,
  driver/conductor unpinned. Term64KiB, default MTU/window; warmup 2x200K unpaced
  с новыми workers перед measurement. Не доказан steady state. Timestamp до
  первой попытки, одинаков при retry; scheduling lateness до timestamp не входит.
  Allocation accounting исключает driver/direct/mapped memory. CPU resolution
  Windows и шум среды ограничивают выводы; универсальное преимущество API не доказано.
  Два предварительных сбоя PowerShell runner сохранены и описаны в analysis.
- Review notes: O(1) encode/validation, O(count) samples; mutable buffers и counters
  thread-confined. CountDownLatch/AtomicReference и join задают visibility.
  poll считает fragments, проверка flags/length не позволяет принять fragment
  за сообщение. Backpressure исчерпывает publication window, не обязательно
  всю физическую ёмкость трёх term buffers. Нет per-message DTO.
- Next learning step: читать IpcExample → MarketDataCodec, затем lab и raw;
  следующий этап только по согласованию пользователя.

## 2026-11-08 — LLT-016.2 Aeron UDP Reliability & Recovery

- Topic / task ID: UDP reliable baseline U1/U2, application gap и доступность
  isolated transport-loss experiment. Реализация Codex по прямому запросу.
- Theory & primary sources: [delivery assurances](https://github.com/aeron-io/aeron/wiki/Message-Delivery-Assurances),
  [transport protocol](https://github.com/aeron-io/aeron/wiki/Transport-Protocol-Specification),
  [loss report](https://aeron.io/docs/cookbook-content/aeron-loss-stat/).
- Design alternatives and why: `runUdp` переиспользует workers, timing, codec,
  retry и lifecycle LLT-016.1. Только offer; subscription reliable=true, IPv4
  loopback с OS-selected port; один embedded SHARED driver, term 64 KiB.
  Driver counters/loss report снимаются вне worker measurement. Новых зависимостей нет.
- What I personally implemented: Codex написал AeronUdpLab, BusinessSequenceValidator,
  DriverCounters, пять tests, runner и отчёт. Domain и production graph не менялись.
- Tests / invariants / edge cases: clean build PASS, 344 tests, skipped/failures/errors = 0.
  UDP unpaced и 100K drain/full-field/sequence validation; реальные UDP bytes > 0.
  Publisher пропускает sequence 50: 99 messages, gap expected 50/observed 51, missing 1,
  NAK/retransmits/loss report/errors = 0. Strict validator fail-fast без мутации;
  diagnostic mode считает gap, отвергает corruption/duplicates/out-of-order.
  Diagnostic continuation — наблюдение tail, не business recovery.
- What I actually measured: 10 fresh JVM, по 5 U1/U2, 27,5 млн measured messages,
  received=fragments=count, maxPayload 1376, callbacks unfragmented.
  Publisher CPU 0/subscriber CPU 2 affinity verified, driver/conductor unpinned.
  U1 median throughput 99999,812 msg/s; p50 = 17,3 µs, p99 = 9773,8 µs,
  p99.9 = 15212,7 µs. U2 throughput 1647296,329 msg/s; p50 = 164,3 µs,
  p99 = 397,5 µs, p99.9 = 1233,8 µs.
  Записаны max, CPU ns/%, worker heap B/s, все negative offer results,
  driver before/after/delta и loss report. Во всей серии NAK/retransmits/
  loss observations/ERRORS/INVALID_PACKETS = 0. [Raw и таблицы](experiments/aeron-udp/analysis.md).
- Failure modes and limitations: Windows desktop loopback, не физическая сеть;
  worker CPU не включает UDP sender/receiver driver work. Tails нельзя приписывать
  recovery без transport-loss evidence. Snapshot counters не общий atomic snapshot.
  Готового isolated Linux/veth/netns нет: только registered docker-desktop при
  недоступном Docker Linux engine. По условию новый сложный стенд не создавался;
  transport loss injection и reliable=false comparison не выполнены, причинных
  выводов о recovery tails/control-packet loss нет. [Проверка среды](experiments/aeron-udp/environment-probe.md).
- Review notes: application sequence внутри payload независим от transport positions;
  Aeron не восстанавливает непубликованное сообщение. Поля проверяются до изменения
  validator state. Mutable state thread-confined, gates/AtomicReference/join задают
  visibility; O(1) validation, O(count) latency storage, sort вне measurement.
  Исторический IPC отчёт сохранён, concurrent A/B с ним не проводился.
- Next learning step: изучить application vs transport gap по тесту и driver CSV;
  следующий этап только по согласованию пользователя.

## 2026-11-08 — LLT-017.1 SBE Market Data Codec

- Topic / task ID: отдельный SBE codec, code generation, version compatibility,
  lifetime и decode-only JMH. Код написал Codex по прямому запросу.
- Theory & primary sources: [Java guide](https://github.com/aeron-io/simple-binary-encoding/wiki/Java-Users-Guide),
  [versioning](https://github.com/aeron-io/simple-binary-encoding/wiki/Message-Versioning),
  [changelog](https://github.com/aeron-io/simple-binary-encoding/blob/master/CHANGELOG.adoc).
- Design alternatives and why: SBE 1.40.2 generator с Agrona 2.6.1 в отдельной
  configuration/JavaExec. Generated Java компилируется и выполняется с Agrona 2.4.0;
  отдельные sbeLab/sbeTest/sbeJmh не наследуют production Agrona 2.6.1.
  verifySbeDependencies проверяет effective jars, включая прежние Aeron runtimes;
  SbeTool отсутствует вне generator classpath. Совместимость доказана для текущих
  schema/settings compile/tests/smoke, не для всех возможных generator options.
- What I personally implemented: Codex написал XML v0/v1, Gradle tasks, strict
  SbeMarketCodec boundary с primitive consumer, IPC smoke, 11 tests и JMH.
  Generated sources находятся только в build, вручную не меняются. Aeron/NIO код сохранён.
- Tests / invariants / edge cases: clean build PASS, 355 tests, skipped/failures/errors = 0.
  Frame v0 = 48 bytes, независимо проверены все bytes и восемь decoded fields;
  body BIG_ENDIAN сохраняет прежние 40 bytes. Wrong schema/template/version/block
  length, все truncated lengths, bounds и invalid values отвергаются до callback.
  Invalid encode не меняет bytes. Timestamp signed, Long.MIN_VALUE — SBE null.
  V1 appended optional uint32 sourceId sinceVersion1: root44/frame52; v1 decoder
  читает v0 с null tail, v0 decoder читает v1 и находит next frame через actingBlockLength.
  Strict boundary принимает только v0; generated compatibility тестируется отдельно.
  Flyweight overwrite/rewrap меняет старые aliases; copied primitive стабилен.
  IPC smoke доставил 10000 events без per-event DTO с header/sequence/full-field checks.
- What I actually measured: JMH 1.37, AverageTime, 3 forks на метод, 5x1s warmup и
  5x1s measurement, GC profiler. Manual body 4,157 ±0,308 ns/op; SBE body
  4,840 ±0,275 ns/op; header validation separately 3,429 ±0,268 ns/op (JMH 99.9%).
  Одинаковый direct40 corpus, 256 различных events, восемь reads/checksum, без
  header/value validation в обоих body methods. В этой серии body intervals не
  пересекаются, SBE дороже; причина без assembly/profiling не установлена.
  [Raw, dependency report и build evidence](experiments/sbe-codec/analysis.md).
- Failure modes and limitations: Windows desktop без affinity/frequency control;
  горячий corpus, ns-level sensitivity к JIT/index/checksum. Это не E2E или p99,
  header score нельзя автоматически прибавлять к body для прогноза transport latency.
  Tiny residual B/op не доказывает per-event allocation, его источник не профилировался.
  XML min/max не заменяют application validation; raw generated flyweight не хранит
  snapshot и не защищает от reuse. Groups/var-data/evolution transport не исследованы.
- Review notes: O(1) fixed codec, reusable mutable flyweights thread-confined;
  наружу только primitives. Код не зависит от domain; SBE header и transport framing
  имеют разные границы. IPC worker failure AtomicReference и join публикуют результат.
  При первой проверке dependencies проверка metadata не учитывала FileCollection
  jars существующих labs; исправлена на effective classpath inspection до clean build.
- Next learning step: XML → SbeMarketCodec → versioning/lifetime tests → body JMH;
  следующий этап только по согласованию пользователя.

## 9 ноября 2026 — организация репозитория

- Topic / task ID: реорганизация существующего кода по прямому запросу пользователя.
- Design alternatives and why: выделены trading-market-data и trading-labs; внутри
  labs — темы concurrency/JVM/transport. Сохранены source sets для dependency isolation,
  Java packages и существующие API. Модули по DDD-слоям и по каждой библиотеке не вводились.
- What I personally implemented: пользователь согласовал реорганизацию; перенос,
  Gradle scripts, aliases и документацию выполнил Codex. Новая бизнес-логика не добавлялась.
- Tests / invariants / edge cases: clean build до и после переноса PASS; в обоих
  случаях те же 365 tests, одинаковые suite names/counts, failures/errors/skipped = 0.
  Дополнительно PASS: book boxed/primitive tests; contended SPSC с включённым и
  restricted padding; timestamp SPSC tests; компиляция JMH обоих модулей и SBE JMH;
  optional affinity helper; подготовка Aeron/Netty classpaths; verifySbeDependencies.
- Review notes: все исходные Java files найдены после переноса; bytes сохранены,
  кроме обновления путей source capture в TransportBenchmark. JFR helper используется
  двумя независимыми JMH source sets. Проверены 150 legacy lab aliases и отсутствие
  library dependencies у orderbook/main. Python/PowerShell runners проверены на syntax.
- What I actually measured: новых performance-измерений нет. Benchmark harness
  компилировались, измерительные запуски не выполнялись.
- Failure modes and limitations: build outputs теперь у владельцев модулей; старые
  task paths поддерживаются aliases, task-specific CLI options передаются новым tasks.
  Архивные runs, raw results, source snapshots и manifests оставлены без изменений.
  Gradle 9.6 продолжает сообщать о deprecations, уже присутствовавших до переноса.
- Next learning step: возвращаться к согласованной учебной задаче по запросу пользователя.
  [Карта проекта](architecture/repository-layout.md), [ADR](decisions/0001-repository-layout.md).

## 9 ноября 2026 — LLT-018.1: Network-to-Order-Book, до метрик

- Topic / task ID: LLT-018.1, только часть A (correctness), по прямому запросу
  «реализуй это и остановись перед метриками, чтобы я видел чистый код».
- Theory & primary sources: действующие контракты §7 project-guide, исходники
  OrderBook и SpscRingBuffer, существующие SBE schemas/generated codecs и Aeron smoke.
  [Wire contract, ownership и порядок чтения](../trading-labs/transport/book-pipeline/README.md).
- Design alternatives and why: отдельный schema 18, поскольку schema 17 имеет
  только ADD, int quantity и не содержит newOrderId. Старые codec/JMH и архивы
  сохранены. Generated codec/runtime остаются в текущем изолированном SBE graph.
  Pipeline — отдельные source sets в trading-labs, без нового Gradle-модуля.
- What I personally implemented: реализацию и тесты написал Codex по запросу;
  это не самостоятельная работа учащегося. Использованы текущие domain OrderBook,
  BookEvent и primitive SpscRingBuffer без изменения их семантики и кода.
- Tests / invariants / edge cases: 11 новых JUnit tests; точные размеры/header,
  границы буфера и полей, detached decoded payload, пять типов событий, FIFO,
  same/different-price replacement, long quantities, ID reuse, full execution,
  строгая частичная отмена, duplicate active ID, unknown ID, overflow.
  Gap/duplicate/malformed/contextual-invalid events фиксируют DESYNCED и корректный
  префикс; дальнейшие события не применяются. Sequence exhaustion отвергается до apply.
  Четыре IPC/UDP × single/SPSC конфигурации сравнивают exact snapshot и checksum
  с direct replay; capacity=1 вынуждает handoff backpressure/reuse. Проверены drain
  после отказов, deadline и interrupt активного replay без оставшихся workers.
- Review notes: domain validation и apply принадлежат одному book writer.
  Decoder не передаёт flyweight/buffer другому потоку. Исходная очередь передаёт
  только два long, поэтому ready публикует индекс payload slot, а вторая free-очередь
  возвращает ownership после применения события. Release/acquire публикуют payload
  и упорядочивают его reuse. AtomicBoolean завершения и повторный poll исключают
  гонку пустой очереди с последним offer; join публикует финальный immutable Result.
  Cleanup сохраняет interrupt и ограничивает ожидание workers двумя секундами.
- Verification: `clean build` PASS, **376 tests**, failures/errors/skipped=0;
  `verifySbeDependencies` PASS, в pipeline Agrona 2.4.0 и нет SBE tool.
  `bookPipelineDemo` PASS во всех четырёх вариантах, одинаковый checksum
  `410c73604023c19df7889ba1a1640cc154ac0683b72bdb2f1780dea4da5def78`.
- What I actually measured: performance не измерялась. Timestamp fields, segment
  instrumentation, histograms, performance runner и profiler не добавлены;
  nanoTime используется только для lifecycle deadlines.
- Failure modes and limitations: конечный synthetic single-instrument replay
  внутри одной JVM, без reconnect/resync или реального feed protocol. При ошибке
  возвращается корректный prefix, а не восстановленная книга. Immutable envelopes,
  BookEvents и baseline книга могут создавать объекты; оптимизаций до измерений нет.
  Подготовленный workload занимает O(events), handoff — O(capacity); decode/queue
  operations O(1), мутации книги O(log P). JVM/resource failures не транзакционны.
- Next learning step: пользователь читает чистый код. Части B (метрики) и C (анализ)
  не начаты; переход только по новому согласованию.

## 9 ноября 2026 — LLT-018.1: отдельные metrics и локальная серия

- Topic / task ID: части B/C Network-to-Order-Book после запроса «ладно продолжай».
  [Методика](experiments/book-pipeline/README.md), [анализ](experiments/book-pipeline/analysis.md).
- Design alternatives and why: читаемый correctness pipeline оставлен без clocks
  и counters. Отдельный bookPipelineMetrics использует текущие L3Codec,
  OrderBook.apply и SpscRingBuffer. Instrumented sequence policy проверяется
  на совпадение с BookReconstructor. Существующий Windows WorkerAffinity
  компилируется повторно для metrics без копии native bindings; JNA не проникает
  в чистый pipeline. Generated SBE/runtime Agrona 2.4.0 остаются изолированными.
- What I personally implemented: harness, tests, Python runner/summarizer и анализ
  реализовал Codex по прямому запросу. Пользователь изучал маршрут чистого pipeline;
  самостоятельная реализация этой части учащимся не заявляется.
- Tests / invariants / edge cases: clean build PASS, **380 tests**, skipped/errors/
  failures=0. Четыре новых measurement tests проверяют IPC/UDP × single/SPSC ×
  E2E/SEGMENTS, exact replay, неотрицательные intervals, per-message telescoping
  segment sum=E2E, parity freeze при gap/duplicate/malformed/domain error,
  bounded cleanup при startup failure и nearest-rank quantiles. CPU/latency
  thresholds в unit tests не задавались. verifySbeDependencies PASS.
- What I actually measured: 80 последовательных fresh JVM по100000 measured events
  (4 pipelines ×2rates ×2instrumentation ×5forks); каждая JVM имеет2unpaced warmups.
  Sender/receiver/book закреплены CPU0/2/4 разных physical cores одного package
  и efficiency class. Topology получена актуальным Windows API; native affinity
  проверяется в worker до traffic. Correctness tests завершены до серии.
  Во всех8млн measured events sent=received=applied, missing/unapplied=0,
  exact snapshots совпали с reference, один checksum во всех80JVM.
  Source snapshots/runtime hashes/raw stdout/stderr/commands сохранены в
  experiments/book-pipeline/run-001; live/archive source hashes проверены.
- Results: E2E unpaced IPC median throughput single5.32млн/SPSC3.11млн msg/s,
  p50 latency5.59/14.89ms; UDP263K/256K msg/s, p50около188/190ms.
  Worker allocations194.5/218.5B/event. Diagnostic apply median p50около0.1μs;
  это clock-instrumented интервал, не intrinsic operation cost. При100K IPC
  E2E p50 0.4/0.6μs; p99 существенно меняется между JVM. SPSC выигрыша
  для этого workload не подтвердил. Decoder A/B не выполнялся: сравнивается
  один strict generated decoder; старый manual benchmark имеет другой контракт.
- Review notes: timestamps — sidecar arrays в одной JVM с release/acquire дляt0,
  wire остаётся50bytes. t0до первогоoffer сохраняется через retries; t4сразу после
  apply. Подробные boundary clocks отключены в E2E mode. Добавлен scheduled E2E
  для paced lateness, без correction. Samples сортируются после traffic, histograms
  в hot path нет. SPSC сохраняет Delivery allocations и ready/free ownership,
  дополнительно фиксирует enqueue/consume, failed offers и handoff wait.
- Failure modes and limitations: Windows desktop, unpinned driver/JIT/GC,
  без CPU isolation/frequency control. Finite growing book, около1сек paced phase,
  2warmup не доказывают JIT steady state. Under-load transport включает backlog;
  сегментные quantiles не складываются. Короткие Windows CPU-time windows
  квантованы: отдельные CPU/wall ratios >100% не интерпретируются как utilisation.
  Allocation — per-worker traffic window; source preparation/samples/final checks
  исключены, process CPU/GC сохранены отдельно. В12/80windows был GC, max6ms,
  конкретные tail outliers без timeline не атрибутируются. Performance tuning,
  recovery и новые decoder optimizations после результатов не добавлялись.
- Next learning step: прочитать результаты и обсудить причины/ограничения;
  следующий модуль или новая оптимизация только по запросу пользователя.

## 9 ноября 2026 — LLT-018.2: multicast smoke и application recovery

- Topic / task ID: финальная практика Stage5 по прямому запросу, ровно части A/B,
  correctness без новых JMH/latency experiments.
  [Контракт и источники](experiments/multicast-recovery/README.md),
  [фактическая проверка](experiments/multicast-recovery/verification.md).
- What I personally implemented: реализацию, tests и documentation написал Codex
  по запросу пользователя. Самостоятельная реализация учащимся не заявляется.
- Design alternatives and why: текущие OrderBook, BookEvent, SBE schema/codec и
  DeterministicFeed переиспользованы без изменения. Предыдущий BookReconstructor
  сохраняет строгий freeze контракт LLT-018.1; отдельный RecoveringBook вводит
  явную application recovery orchestration и suppression уже применённых sequence.
  Candidate строится из полного snapshot через apply(Add), проверяется exact state,
  непрерывный replay применяется отдельно от замороженной active book. Promotion
  выполняется только при достижении effective target; rollback после ошибок
  snapshot loading не требуется, поскольку старые книги не менялись.
- Tests / invariants / edge cases: 12 новых JUnit tests в существующем testBookPipeline;
  clean build392tests PASS, failures/errors/skipped=0, verifySbeDependencies PASS.
  Gap freeze, duplicates live/replay без двойного EXECUTE, FIFO/remaining amounts,
  partial candidate isolation, corrupted snapshot sides/prices/totals/IDs/sorting/
  empty levels/overflow с atomic rejection, repeat recovery gap и explicit restart,
  incomplete replay, live horizon extension, missing tail с/без ordered watermark,
  zero snapshot, sequence bounds, promotion и дальнейшие live events.
  Проверены IPC full-field callback delivery и cleanup после handler exception.
- What I actually ran: Windows Ethernet/Realtek192.168.0.102 сообщает multicast
  support; Java flag/up и реальный DatagramChannel.join подтверждены. Aeron UDP
  multicast239.255.18.1:40182 explicit interface/TTL1, publisher и2subscribers с
  тремя независимыми MediaDrivers/sockets. Получено10000/10000 каждым subscriber,
  sequence1..10000 и full-field equality. Полный clean build + оба smokes PASS;
  фактический stdout/command, interface inventory, JUnit XML и source hashes
  сохранены в новом experiments/multicast-recovery/run-001. Архивы не переписывались.
- Recovery smoke: IPC доставил800/800 frames до verified callback; application
  пропускает403 и, в отдельном сценарии,800. После внутреннего gap active остаётся
  на402; snapshot397 + replay с пропуском410 оставляет RECOVERING на409.
  После restart полный replay398..800 с duplicates каждого события восстанавливает
  exact full snapshot и checksum direct replay. Пропущенный800 без watermark
  оставляет SYNCED799; ordered watermark800 обнаруживает tail и инициирует recovery.
- Review notes: один application writer; mutable books и flyweights не выдаются
  наружу. Дубликат определяется sequence в trusted immutable epoch, конфликтующие
  payloads с тем же sequence не отслеживаются. Snapshot provider гарантирует
  полноту/соответствие S; структурная validation и checksum не доказывают историю.
  Live events в recovery не буферизуются, но расширяют known horizon и должны
  поступить повторно в replay. Повторный gap блокирует попытку до beginRecovery.
  Thread.start/join публикуют callbacks/results, AtomicReference публикует failure,
  cleanup workers bounded; книги single-threaded, VM/resource rollback не обещается.
  Event apply O(logP), duplicates O(1), snapshot load O(NlogP)/O(N+P) memory;
  recovery одновременно хранит active/candidate. Новых dependencies/modules нет.
- Failure modes and limitations: multicast проверен локально на одном Windows host,
  не cross-host routing. Без flag/join support task фиксирует UNAVAILABLE, но actual
  delivery failure не маскируется skip. Проверка multicast не входит в build.
  Application omission после callback не является controlled UDP loss и не
  подтверждает retransmission. Для tail detection нужен внешний упорядоченный
  сигнал; asynchronous heartbeat без fencing может обогнать ожидаемые события.
  Linux laboratory, firewall changes, persistence/reconnect/replay server не нужны
  для этого задания и не добавлялись. Performance не измерялась.
- Next learning step: обсудить recovery state machine и доверие snapshot provider
  по запросу; следующий модуль только с согласия пользователя.

## 10 ноября 2026 — LLT-019.1: L3 → L2 projection и queue priority

- Topic / task ID: LLT-019.1, correctness analytics над существующим LLT-001.
- What I personally implemented: production component, tests и documentation написал
  Codex по прямому запросу. Самостоятельная работа учащегося не заявляется.
- Design alternatives and why: immutable `L2Projection` принимает готовый L3 snapshot,
  пересчитывает объёмы из remaining quantities и считает active orders на уровне.
  Существующие OrderBook/PriceLevel, apply и sequence state machine не менялись.
  Production incremental cache отложен согласно разрешённому baseline задания;
  независимые incremental level deltas в тесте сравниваются с full projection
  после каждого из 10 событий. Это test oracle, не второй OrderBook.
- Tests / invariants / edge cases: 8 новых domain tests и 1 pipeline test (gap и
  invalid-event варианты). Exact L2/L3, best prices, spread, локальный quantity ahead,
  FIFO после partial execute/cancel и REPLACE, удаление пустого уровня, invalid-event
  atomicity и DESYNCED freeze с последующими событиями; empty/one-sided/locked/crossed,
  long bounds, unknown IDs, depth и immutable/detached snapshots.
- What I understood: BID/ASK отображаются в существующие BUY/SELL. Лучшие цены
  сортируют уровни; FIFO определяет порядок только внутри уровня. EXECUTE использует
  feed ID, не выбирает голову. Quantity ahead исключает собственный остаток и
  более выгодные уровни. После сценария bid100 qty90/count2, ask101 qty50/count1,
  ask102 qty40/count1; spread1, ahead B2=50, A2=0.
- Review notes: переполнение агрегата проверяет Math.addExact; ask−bid безопасен
  для положительных long цен. Пустая сторона/неизвестный ID возвращают absence.
  Создание O(P+N), дополнительная память O(P) плюс удержание L3 source O(P+N);
  quantityAhead O(P+N)/O(1), L2 snapshot/best/spread O(1). Book snapshot снимает
  один владелец; detached immutable projection допускает безопасную публикацию.
- Failure modes and limitations: вход должен быть валидным OrderBook snapshot;
  произвольные внешние snapshots не валидируются. Depth ограничивает область
  проекции, старый snapshot не обновляется. Видимая FIFO-модель не оценивает скрытую
  ликвидность и вероятность исполнения. Benchmarks/profiling не запускались.
- Validation: targeted `:trading-simulation:test :trading-labs:testBookPipeline` PASS.
  Полный `clean build` PASS: 401 tests, failures/errors/skipped=0;
  `verifySbeDependencies` PASS, `git diff --check` без ошибок whitespace.
  Использован установленный Corretto21 через JAVA_HOME текущего процесса;
  постоянные настройки JVM/проекта не менялись.
- Next learning step: обсудить код/инварианты по запросу; следующий этап и
  production incremental aggregates только по согласию пользователя.

## 10 ноября 2026 — LLT-020.1: MoldUDP64 + ITCH decoder и byte replay

- Topic / task ID: LLT-020.1, correctness лабораторная без sockets/performance runs.
- Theory & primary sources: официальные Nasdaq
  [MoldUDP64 v1.00](https://www.nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/moldudp64.pdf)
  и [TotalView-ITCH 5.0](https://www.nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/NQTVITCHspecification.pdf),
  проверены offsets/lengths A/F/E/C/X/D/U, heartbeat/EOS и Request Packet.
- What I personally implemented: decoder, tracker, adapter, pipeline, synthetic fixtures,
  tests и documentation написал Codex по прямому запросу. Самостоятельная реализация
  учащимся не заявляется.
- What I understood: transport sequence относится ко всем messages, а не только
  к изменениям целевого инструмента. Packet count задаёт число последовательных
  messages; heartbeat сообщает next expected и выявляет missing tail. Re-request
  response имеет обычный downstream format. U задаёт новый ID/полный displayed
  остаток/цену и сохраняет сторону; C уменьшает исходный display level независимо
  от printable и execution price. X при нулевом displayed size удаляет order.
- Design alternatives and why: отдельные itchLab/itchTest в trading-labs/transport/itch,
  runtime только JDK и существующий trading-orderbook. Decoder сначала проверяет
  весь packet и копирует blocks, затем pipeline проверяет session/sequence/capacity.
  Будущие messages хранятся в unsigned-sorted bounded count/byte buffer. Непрерывная
  серия применяется к temporary candidate через существующий OrderBook; active book,
  expected и buffer публикуются только после полного успеха. Новая реализация книги
  не создавалась; copy-on-commit выбран ради явной atomicity в correctness baseline.
- Tests / invariants / edge cases: 33 новых tests. Literal hex independently фиксирует
  offsets, uint32/uint64, timestamp и multiple blocks; все truncations/extra bytes,
  неправильные lengths/counts/regions/flags, direct/read-only buffers и detached bytes.
  P1/P3→gap3..4→20-byte request→mock unicast P2→apply3,4,5; heartbeat6 выявляет
  missing5. Partial responses, re-packetized overlap, duplicates, stale heartbeat,
  out-of-order, admin/filter sequence, wrong session, count/byte buffer overflow,
  buffered conflicts, invalid last event и invalid recovery candidate сохраняют view.
  Signed boundary пересекается unsigned sequence корректно, uint64 wrap отклоняется.
  EOS разрешает recovery, затем завершает session. Полный replay всех7book types
  с admin/foreign messages совпал exact L3/L2 с direct и literal expected state:
  BUY99 qty40/count2 FIFO7:10,8:30; SELL102 qty40/count1; ahead8=10, spread3.
- Validation: `:trading-simulation:testItch` PASS; полный `clean build` PASS,434tests,
  failures/errors/skipped=0; `verifySbeDependencies` PASS, `git diff --check` без
  whitespace ошибок. Использован JAVA_HOME текущего процесса Corretto21.0.4;
  постоянные настройки JVM и существующие source-set dependencies не менялись.
- Review notes: uint64 wire refs сохраняются без truncation, domain adapter принимает
  только1..Long.MAX_VALUE по текущему Order контракту. Price(4) units per domain tick
  заданы явно, неделимые цены отклоняются. Неизвестные ITCH types fail closed;
  известные non-book types получают проверку длины/header без полной semantic decode.
  Decoder O(D), staging O((B+M)log(B+M)), candidate rebuild O(Nlog(P+1)), view O(P+N).
  Buffer bounds относятся к retained count/raw bytes, а не temporary packet/candidate
  allocations. Один application owner; наружу только detached immutable snapshots.
- Failure modes and limitations: mock использует in-memory unicast response path,
  сетевой delivery/retransmission не проверялся. Session/locate/start должны быть
  известны; mid-session replay требует предшествующее состояние. Уже применённые
  duplicate payloads не сохраняются для conflict detection: trusted immutable history
  является предпосылкой. Retry timers, server availability, directory discovery,
  реальные tick tables и automatic session rollover отложены. Ошибки бросают exception
  без изменения view; explicit retry/new agreed replay остаётся обязанностью caller.
  Нет VM/resource-failure rollback гарантий. Benchmarks/profiling не запускались.
- Next learning step: review protocol state machine и binary fixtures по запросу;
  UDP/network layer только по отдельному согласию пользователя.

## 10 ноября 2026 — LLT-020.1: имя обработчика feed

- По запросу пользователя обработчик переименован в `ItchFeedHandler`: класс
  обрабатывает packet bytes независимо от источника, а replay обозначает сценарий
  воспроизведения записанных или подготовленных packets.
- Обновлены имя файла, class/constructor, test references и текущая documentation.
  `ReplayTest` сохраняет имя по своему сценарию. Поведение и контракты не менялись.
- Validation: `:trading-simulation:testItch` PASS, 33 tests; новых tests для rename не добавлено.

## 11 ноября 2026 — LLT-020.2: late join, A/B arbitration и session lifecycle

- What I personally implemented: по прямому запросу реализацию и tests создал Codex;
  это не самостоятельная работа учащегося. Новый `ItchSessionReceiver` оркестрирует
  существующие Mold/ITCH decoders, sequence tracker и transactional recovery handler.
- Contract: GLIMPSE-style nextLiveSequence — первое неприменённое событие. Mock source
  строит snapshot полным prefix replay. Live401..1000 + snapshot1..600/next601 совпадает
  exact L3/FIFO/L2 с direct1..1000; отдельно проверен commit до поступления601..1000.
- Design alternatives and why: snapshot/catch-up остаются private candidate до единого
  commit; один application owner, immutable views. Для точного A/B conflict detection
  сохранена вся полученная raw history session, включая applied sequence. Это O(H)
  памяти, а не bounded history; count/bytes limits отдельно ограничивают live bootstrap
  и gap recovery. Префикс snapshot, который не получали live, доверенный.
- Tests / invariants / edge cases: 15 новых tests. A/B100..104 с loss/delay, overlapping
  packets, duplicates, buffered/applied conflicts, default mismatch и explicit aliases.
  SESSION_A1..1000/EOS→SESSION_B с новым locate/tick mapping, late old packets,
  EOS с gap и EOS при bootstrap. Count/byte overflow, missing601/missing tail,
  snapshot session/locate/tick mismatch, inconsistent aggregate и invalid candidate event.
  При recovery failure active snapshot не заменяется частичным, tradingReady=false.
- Review notes: raw conflicts проверяются для всего packet до передачи handler.
  Foreign/retired session отклоняется без переключения epoch. EOS не закрывает gap:
  до полного replay состояние RECOVERING, после — ENDED. Новая session возможна
  только через явный bootstrap с новым ID; mapping не наследуется автоматически.
- Complexity / limitations: arbitration expected O(M) плюс сравнение payload bytes;
  bootstrap sorting O(B log B), затем отдельные copy-on-commit для B messages:
  O(B × Nmax × log(Pmax+1)) плюс mutations/views. Temporary allocations не ограничены
  raw-byte budget. Нет сети, async snapshot loader, timers или same-session restart
  после FAILED; на точке installSnapshot известный missing sequence означает отказ.
  VM/resource failure rollback не гарантируется. Performance не измерялся.
- Validation: `clean build` PASS (448 tests на момент полной сборки), включая
  `verifySbeDependencies`. После добавления последнего snapshot aggregate test —
  `:trading-simulation:testItch` PASS,48 tests/15 новых. Совокупные актуальные XML reports:
  449 tests, failures/errors/skipped=0. `git diff --check` без whitespace ошибок.
  Использован JAVA_HOME процесса Corretto21.0.4; постоянные JVM settings не менялись.
- Next learning step: review лабораторной по запросу; следующий этап не начат.

## 11 ноября 2026 — LLT-021.1: FIX 4.4 own-order lifecycle

- What I personally implemented: по прямому запросу Codex создал реализацию, fixtures,
  tests и demo; это не самостоятельная работа учащегося. Отдельная `transport/fix` lab
  с JDK-only runtime, без зависимости от L3 OrderBook и без FIX session engine.
- Theory & primary sources: QuickFIX/J FIX44.xml (теги/codes, без подключения библиотеки),
  FIX Trading Community Order State Changes EP284 B.1/C.1/C.3 и Trade specification.
  Ссылки и границы выбранного logical application subset — в README FIX lab.
- Contract: own-order chain identity, globally unique request IDs на lab epoch;
  acceptedClOrdID обновляется только по Replace Ack. Pending отдельно от working status,
  fills до Replace Ack используют прежние terms, replacement quantity — полный OrderQty,
  CumQty не сбрасывается. Canceled не теряет исполнения: итог основного сценария
  status=CANCELED, CumQty60, LeavesQty0, canceledRemainder40.
- Design alternatives and why: immutable candidate перед commit tracker/index/journal;
  независимое состояние mock exchange и literal FIX fixtures. BigDecimal prices,
  whole shares, один outstanding request на chain. In-memory journal хранит commands,
  unique reports, connection и explicit authority decisions; replay не зависит от часов.
  Exact duplicate ExecID не применяется повторно, conflict отклоняется. CancelReject
  без ExecID dedup по уникальному client request ID; PossDupFlag не определяет accounting.
- Tests / invariants / edge cases: 28 tests. Cancel/replace fills до/после pending ack,
  complete fill перед modification ack, rejected New/Cancel/Replace, replace ниже raced
  CumQty, old/new ClOrdID, invalid fields/codes/quantities/side/instrument/price/status,
  conflicts после применения и между orders, literal core scenario, injected replay duplicates.
  Atomic rejection сохраняет view/journal и не резервирует ошибочный ExecID.
- Reconciliation: потеря соединения не переводит pending Cancel в CANCELED. Reconnect
  не снимает uncertainty; входящие reports могут обновить quantities, но не очистить
  reconciliationRequired. Пока хотя бы одна order неизвестна, все commands заблокированы.
  Только явно доверенный ordered authority snapshot разрешает pending и accounting;
  проверяются version/OrderID/terms, monotonic CumQty, запрет resurrect known full fill.
  Unknown Order Cancel Reject сохраняет рабочую order и требует reconciliation.
- Complexity / limitations: expected O(1) report lookup/dedup плюс decimal/string work,
  O(N) command risk gate/disconnect; parser O(D), snapshots/journal copy O(N)/O(J).
  Вся history/IDs хранятся весь epoch, не bounded/durable. Один owner; no threads/network.
  Pending before New Ack, concurrent modification chains, fractional shares, trade
  corrections/restatements и полный FIX wire/session protocol не поддержаны.
  Authority — fixture/trust boundary; реальный reconciliation protocol не реализован.
  VM/resource rollback не обещается. JMH/profiling не запускались.
- Validation: `:trading-simulation:testOrders` PASS,28 tests. `fixLifecycleDemo` PASS:
  CANCELED/CumQty60/LeavesQty0/canceledRemainder40/duplicateApplied=false,
  deterministicReplayMatches=true. Полный `clean build` PASS:477 tests,
  failures/errors/skipped=0, включая `verifySbeDependencies`. `git diff --check`
  без whitespace ошибок. JAVA_HOME только текущего процесса — Corretto21.0.4;
  постоянные JVM settings и существующие dependency versions не менялись.
- Next learning step: review по запросу; OUCH codec не начат без нового согласования.

## 11 ноября 2026 — LLT-021.2: OUCH 5.0 binary codec и own-order lifecycle

- What I personally implemented: по прямому запросу реализацию/tests/docs создал Codex;
  не считать самостоятельной реализацией учащегося. Новый ouchLab зависит только от
  JDK21 и existing fixLab output. OwnOrder и OrderLifecycleTracker повторно используются.
- Primary source: Nasdaq OUCH5.0 specification, header October2025/revision1.05;
  ссылка и exact wire offsets — в README OUCH lab. Binary O/X/U и server A/E/C/U/J/P/I/B;
  Big Endian, strict lengths/enums/alpha, uint32 widening, uint64 bits preserved.
  Appendage Length=0, optional omitted length где разрешено; nonzero extensions отвергаются.
- What I understood: U request — total chain liability, U response — remaining; E/C —
  incremental quantities. X использует текущий ref и intended total, ноль снимает balance.
  C может оставить working order. P/I — cross-specific, не универсальный ack/reject отмены.
  Match number общий у сторон сделки; dedup key включает ref. Для duplicate C нужна
  delivery position, timestamp/bytes сами по себе не являются уникальным event ID.
- Design: native OrderUpdate в прежнем tracker/journal без фиктивных FIX CumQty/ExecID.
  Root постоянен; accepted client version и exchange orderRef меняются по U Ack.
  Partial C уменьшает working OrderQty, full C сохраняет final canceled remainder.
  Новый O/U ref строго возрастает; X не расходует новый ref. Exact resend использует
  сохранённые bytes outstanding command, не регистрирует второй command/exposure.
- Tests / invariants: 28 новых tests. Независимые literal hex goldens O/X/U/A/E/C/U/J/P/I/B,
  все truncations/extra bytes, malformed appendage, enums/ASCII, uint32/uint64 boundaries,
  caller buffer state/detached records. Main scenario CANCELED/60/0/40 равен полному FIX
  OwnOrder. U120 после E40→remaining80, fill во время pending replace, duplicates E/C,
  partial/unsolicited/dead-state C/A, accepted improvement, J New/Replace, cross P/I,
  same match у обеих собственных сторон, ref reuse/monotonicity, unknown reference/gap,
  lost Accepted/exact resend, lost U Ack/new orderRef, protocol Halt/B и authority resume.
- Recovery: invalid inbound/unsupported B останавливает reports/new commands и помечает
  все orders, включая terminal, для reconciliation. Last known accounting не меняется.
  Ordinary authority сохраняет monotonic CumQty; explicit executionCorrection только
  в Halt допускает trusted correction и очищает неизвестные LastQty/LastPx. Auto bust
  не реализован. После authority требуется отдельный Resume с trusted stream cutoff.
  Reconnect до A остаётся uncertain; сам A не снимает флаг.
- Limitations / complexity: codec O(D), lookups expected O(1), risk gate/Halt O(N),
  snapshot/journal O(N)/O(J). Все indexes/history/resend bytes in-memory на epoch,
  не bounded/durable. Business journal восстанавливает model и dedup; adapter wire
  cursor/ref allocation/resend cache требует отдельного recovery store для process restart.
  Один owner, no sockets/SoupBinTCP/threads/JMH. VM/resource rollback не обещается.
- Validation: `:trading-simulation:testOuch` PASS,28 новых tests; `:trading-simulation:testOrders`
  PASS,28 существующих tests. Полный `clean build` PASS:505 tests,
  failures/errors/skipped=0; `verifySbeDependencies` PASS. `git diff --check`
  без whitespace ошибок. JAVA_HOME текущего процесса — Corretto21.0.4;
  постоянные JVM settings и dependency versions не менялись.
- Next learning step: review по запросу; следующий transport/session этап не начат.

## 11 ноября 2026 — LLT-022.1: pre-trade risk и atomic exposure reservation

- What I personally implemented: по прямому запросу из pasted attachment Codex создал
  risk manager, capability gateway, tests и docs. Не самостоятельная работа учащегося.
  Использованы прежние OwnOrder/OrderLifecycleTracker/ExecutionJournal; codecs не менялись.
  OrderGateway ранее отсутствовал, добавлен минимальный synchronous mock contract.
- Contract: maxOrderQty/Notional, maxPosition, maxOutstandingNotional на global/account/
  instrument scopes. Price/money fixed-point long(scale10000), checked add/subtract/multiply/
  abs без double. BUY/SELL pending не netting; position из initial position + signed CumQty.
  Across account/symbol cells применяется conservative gross worst-position policy.
- Design alternatives and why: private tracker с isolated copy candidate, одна monitor
  transaction check+reserve+registration. Guarded RiskReservation требуется для gateway;
  submit повторно проверяет gates и pending state. Синхронный mock dispatch под тем же lock,
  mutating callbacks запрещены. Monitor unlock happens-before следующего lock по JLS21§17.4.5;
  linearization — publication validated candidate. Два потока не видят общий бюджет свободным.
- Lifecycle: Pending New резервирует full leaves, fills переводят CumQty в position.
  Cancel Request не освобождает остаток. Pending Replace резервирует max old/proposed leaves
  и max old/proposed notional; raced fills пересчитываются. Full old fill не освобождает
  unresolved proposed remainder. Local not-sent снимает pending без потери raced executions;
  unknown send/exception сохраняет obligation и блокирует commands до reconciliation.
- Tests / invariants: 36 tests: required100→40→Cancel→20→Cancel Ack→duplicate даёт
  position60/outstanding0; лимиты и exact boundaries, global/account/instrument aggregation,
  BUY/SELL bounds, SELL fills/native partial C, replace/fill/price race и full fill,
  duplicate commands/reports/current/historical state notifications, capability bypass,
  readiness/stale/future quote/collar/kill и send-time recheck, typed local vs unknown send,
  overflow без partial publication, mismatch/atomic authority batch, reconnect и
  coordinated two-thread shared-budget reserve с ровно одним approval.
- Failure modes / limitations: mismatch сохраняет last valid accounting и требует явно
  доверенного ordered authority для всех orders. Unknown external orders требуют bootstrap,
  не arbitrary state notification. Copy O(N+R+E+J), accounting O(N+A+I), histories/allocations
  сохраняются весь epoch. Один shared budget manager, одна currency/whole shares; нет
  durable risk store, FX/PnL, real gateway или network. VM/resource rollback не обещается.
  Business journal replay проверен; bindings/quotes/token/send outcomes не durable.
- Validation: `:trading-simulation:testRisk` PASS,36 новых tests; исходные FIX28/OUCH28 tests
  PASS. Полный `clean build` PASS:541 tests, failures/errors/skipped=0, включая
  `verifySbeDependencies`. `git diff --check` без whitespace ошибок. JAVA_HOME текущего
  процесса — Corretto21.0.4; постоянные JVM settings и dependency versions не менялись.
- Next learning step: review по запросу; benchmarks и следующий этап не начаты.

## 11 ноября 2026 — LLT-022.2: Order Gateway Control & Fail-Closed Operations

- What I personally implemented: Codex по прямому запросу создал отдельную gateway lab,
  не считать самостоятельной работой учащегося. Сохранены FIX/OUCH, OwnOrder tracker/journal
  и risk accounting LLT-022.1; добавлены только safe local release/readonly/dispatch-guard APIs.
- Design / concurrency: correct synchronization alternative, все control transitions
  используют прежний risk monitor. Kill linearization — risk.killSwitch(true) под lock;
  final private dispatch permit/state/deadline проверяются внутри guarded risk submit.
  Unlock happens-before следующего lock (JLS21§17.4.5). Raw risk submit не обходит control.
  Gateway остаётся synchronous bounded mock; отдельного worker/transport не добавлено.
- States: ACTIVE/HALTED/CANCELLING/RECONCILING. Queue known-unsent освобождается безопасно,
  SENT/UNKNOWN liabilities остаются. Pending New ждёт Ack, pending Replace — разрешения,
  pending Cancel не дублируется. Partial/failed/unknown cancellation не считается отменой.
  Incident registry исключает автоматические повторные Cancel Requests при повторном kill.
  Explicit retry новым ID возможен только для known/actionable order, не UNKNOWN.
- Throttle: единый Token Bucket capacity5/refill10/s для всех messages, emergency cancels
  приоритетны и ждут общий budget. Integer nano-token units, fractions сохранены, long idle
  saturates до capacity без overflow. Queue bounded; original deadline повторно проверяется
  при actual dispatch, включая expiry во время risk preflight. Reset не пополняет budget.
- Recovery: disconnect/reconnect, успешный mass cancel, refill и timeout не дают ACTIVE.
  Authority привязана к epoch и прежнему atomic risk.reconcile; partial batch не публикуется.
  Exact duplicate result идемпотентен, stale/mismatch блокирует, protocol failure после
  success инвалидирует epoch. Только отдельный trusted authorized reset при ready state
  снимает kill. Authorization — fixture, не реализованная auth система.
- Tests / invariants: 29 новых tests. Burst20→5sent/15queued, fake-clock refill/fractions,
  long idle/overflow/backward clock, queue full/stale deadline, kill/New latch race,
  повторные kill/reports, pending cancels, mass cancel/fill/partial failures, late Ack/Reject,
  pending replace, known retry/unknown outcome, reconnect, FILLED+PENDING_CANCEL+unknown New
  reconciliation, mismatch/stale epoch, explicit reset, rate/raw-risk bypass prevention.
- Limitations / complexity: bucket O(1), queue/targets scan O(Q+N) на pass плюс прежний
  risk candidate cost; in-memory history не bounded/durable, explicit queues bounded.
  Actual mock submit под lock; blocking IO/event loop и persistent recovery отложены.
  VM/resource rollback не обещается. Performance не измерялся; load/JMH не запускались.
- Validation: `:trading-simulation:testGateway` PASS,29 новых tests; исходные risk36,
  FIX28 и OUCH28 tests PASS. Полный `clean build` PASS:570 tests,
  failures/errors/skipped=0, включая `verifySbeDependencies`. `git diff --check` без
  whitespace ошибок. JAVA_HOME текущего процесса — Corretto21.0.4; постоянные JVM
  settings и dependency versions не менялись.
- Next learning step: review по запросу; следующий этап не начат.

## 11 ноября 2026 — LLT-023.1: Single-Threaded FIFO Matching Engine

- What I personally implemented: Codex по прямому запросу создал matching lab; не считать
  самостоятельной работой учащегося. Public L3 reconstruction и FIX/OUCH/risk/gateway
  implementations не менялись. Gradle source sets matchingLab/matchingTest используют
  existing orderbook/fixLab только в output adapters; domain engine зависит от JDK.
- Contract: один symbol/owner, integer BUY/SELL limit DAY текущего epoch. Best price/FIFO,
  resting-price executions. Partial fill и same-price reduction сохраняют priority;
  increase/price change теряют priority; crossing Replace сразу исполняется. Replace total
  включает CumQty, stable order ID, новый client request ID. Used IDs не переиспользуются
  в epoch, rejected requests не потребляют counters/IDs. Arbitrary cancel идёт через
  HashMap к intrusive doubly linked node, без FIFO scan.
- Correctness: candidate copy/verify/commit сохраняет API atomicity при validation,
  ownership, duplicate/unknown ID и overflow errors. Active total=cum+remaining,
  positive remaining, index/links/aggregates/FIFO согласованы, bestBid<bestAsk после команды.
  Immutable ordered batches включают deterministic event/trade/batch IDs и обе стороны fill.
- Outputs / recovery: независимые MD и participant own-order adapters применяют целый
  batch через candidate commit. Existing BookEvent.Execute относится только к maker;
  residual Add, reduction CancelPartial, reprioritization Delete/eventual Add с тем же ID.
  Own adapter использует прежний OrderLifecycleTracker/native OrderUpdate и journal;
  synchronous command/confirmation bridge не имитирует network pending races.
  Bounded outbox сохраняет committed batch при partial downstream failure и блокирует
  новые команды; retry exact batch не дублирует public mutations и executions. Gap,
  symbol/payload conflict и last-event failure не меняют состояние adapter.
- Tests: 24 новых tests; основной BUY120 даёт 30@101/70@101/20@102, остаток ask20.
  Покрыты обе стороны, better-price priority, partial FIFO, cancel head/middle/tail,
  reduction/increase/no-op/repricing/crossing Replace, self-trade double-sided accounting,
  duplicate/invalid/overflow, detached snapshots, outbox full/reentrant/partial fan-out.
  Replay 2753 команд дважды: exact results/events/trade/order/execution IDs, own journals,
  L3/FIFO/L2 совпадают. Куплено=продано=36250 shares. Independent unsorted-list model
  сверяет этот поток и ещё 1500 seeded mixed commands после каждого шага.
  Own journal replay также даёт идентичное состояние.
- Sources: [Nasdaq market model](https://www.nasdaqtrader.com/trader.aspx?id=TradingUSEquities),
  [CME FIFO](https://cmegroupclientsite.atlassian.net/wiki/spaces/EPICSANDBOX/pages/457218521).
  Replace policy — учебный контракт, не универсальные правила площадок.
- Limitations / complexity: direct unlink O(1), level removal O(log P), но full command
  включает candidate copy/verify O(N log P+H+K log P). Histories IDs/batches/journals
  in-memory и не bounded; bounded pending outbox. Нет durable transport/recovery,
  real sessions, day-close timer, STP, routing и latency claims. Один tick=currency unit
  fixture. VM/resource rollback не обещается; adapters могут отставать после fan-out failure.
  JMH/load runs не добавлялись и не запускались.
- Validation: targeted testMatching PASS. Полный clean build PASS:594 tests,
  failures/errors/skipped=0, включая 24 matching tests и verifySbeDependencies.
  git diff --check без whitespace ошибок. JAVA_HOME процесса — Corretto21.0.4;
  постоянные JVM settings/dependency versions не менялись.
- Next learning step: review по запросу; следующий этап не начат.

## 11 ноября 2026 — LLT-023.2: Pro-Rata & Pluggable Matching Policies

- What I personally implemented: Codex по прямому запросу добавил AllocationPolicy,
  AllocationResult, FifoAllocationPolicy и ProRataAllocationPolicy в прежний matching engine;
  не считать самостоятельной работой учащегося. Default FIFO и старые constructors сохранены.
  Output adapters, public L3 book, tracker/journal, risk/gateway/FIX/OUCH не менялись.
- Contract / arithmetic: immutable FIFO Level snapshot перед mutation, match=min(incoming,
  source level total), все floors из исходных remaining sizes, затем FIFO residual по одному
  контракту. Пример30/50/20 и incoming37 →12/18/7 против FIFO30/7/0. Trades emitted FIFO,
  zero allocations не создают execution events. Price priority прежняя, каждый уровень
  планируется отдельно. Policy final за epoch, pure/stateless/deterministic contract.
- Atomicity: engine проверяет весь plan membership/order/caps/sum до mutation; неправильная
  policy не создаёт overfill/underfill loop. Reentrant commands/publication блокируются.
  Partial multiplication Math.multiplyExact, unsupported intermediate long product вызывает
  ArithmeticException. Full-level allocation прямой, без произведения. Candidate commit
  сохраняет atomicity всей New/Replace команды при overflow на следующей цене, counters,
  request/order IDs и outbox не расходуются. Double/floating fallback отсутствуют.
- Tests: 22 новых tests, прежние24 сохранены. Independent BigInteger oracle на3000 seeded
  уровнях проверяет точное округление/FIFO residual/caps/conservation и overflow rejection.
  Literal examples, incoming1/100/150, обе стороны, multiple levels, updated Cancel/Replace,
  repeated partial fills, duplicate results/journal replay, bad plans и reentry покрыты.
  Stream1204 New/Cancel/Replace дважды под FIFO и Pro-Rata: exact events/trades/order/execution
  IDs/journals/states совпадают внутри policy. После каждой команды authoritative exact
  L3/FIFO/L2 совпадает с independently reconstructed book; bought CumQty=sold CumQty.
- Review finding: existing L2 содержит orderCount. После incoming37 volume63 совпадает,
  но FIFO count2, Pro-Rata count3, full L2 различается. Отдельный incoming17 сохраняет
  count3 в обеих книгах: full L2 одинаков, L3 различен. Не подменять exact L2 только volumes.
- Complexity / limits: snapshot/plan/validation O(M) времени/памяти на touched level даже
  для FIFO; candidate-copy/history cost прежний. Только single owner, policy replay config
  задаётся отдельно от snapshots. quantityAhead не модель Pro-Rata probability. Нет TOP,
  LMM, minimum thresholds, durable transport/recovery, новых JMH и latency claims.
- Source: [Java21 Math.multiplyExact](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html#multiplyExact(long,long)).
  Pro-Rata/residual — заданный учебный контракт, не полная реплика алгоритма площадки.
- Validation: targeted testMatching PASS:46 tests. Полный clean build PASS:616 tests,
  failures/errors/skipped=0, включая verifySbeDependencies. git diff --check без whitespace
  ошибок. JAVA_HOME процесса — Corretto21.0.4, постоянные JVM/dependency settings не менялись.
- Next learning step: review по запросу; следующий этап не начат.

## 11 ноября 2026 — LLT-023.3: Inventory-Aware Market Making Strategy

- What I personally implemented: Codex по прямому запросу создал отдельную strategy lab;
  не считать самостоятельной работой учащегося. Pure evaluator/immutable snapshots,
  Quote Manager, checked strategy ledger и explicit-receipt MatchingExchange используют
  прежние FIX tracker/journal, atomic Risk Manager, GatewayControl и matching engine.
  Их исходники/semantics не менялись; source sets strategyLab/strategyTest включены в build.
- Quote contract: target0/max100/size10/halfSpread2/skew1tick per40/requote2. Half-tick mid,
  floorDiv signed skew и outward floor/ceil rounding сохраняют полтика. Observed passivity,
  positive/noncrossed desired quotes, gross outstanding capacity, managed current slot
  учитывается как total target. Current pending leaves не освобождаются: new quote только
  после terminal/pending resolution и нового atomic reserve. Position95+outstanding BUY5
  не создаёт второй BUY10, включая own managed remainder5.
- Lifecycle: Cancel/Ack/New, Pending New/Cancel/UNKNOWN держат слот; меньше2ticks не requote.
  Partial/full fill during Cancel сохраняет CumQty и risk. Independent Cancel Ack не позволяет
  новой стороне пересечь старую pending opposite quote. Все commands идут через gateway,
  shared capacity5/refill10msg/s; strategy ждёт tokens. Submit только записывает bounded mock
  send, receipt/executions позже, callbacks под risk monitor нет. Kill/stale запрещают новые
  quotes, старые liability сохраняются до подтверждения; UNKNOWN не локальная отмена.
- Accounting: unique matching event/order IDs, checked candidate ledger + existing risk
  accounting. Cash/PnL half-tick×share, mid half-ticks, quantities shares; Risk MONEY_SCALE
  конвертируется отдельно точно, units не смешиваются. First subsequent market update —
  explicit markout horizon; sell/buy sign symmetric. Native duplicate не меняет cash/position;
  conflict/overflow fail closed. Market touch не execution.
- Recovery: trusted authority + priced matching execution journal для missing CumQty.
  Candidate ledger deltas должны точно совпасть с authority; status-only не создаёт cash.
  Risk reconciliation атомарна; late duplicate recovered fill не применяется снова.
  Reconnect/successful reconciliation не дают ACTIVE, только explicit authorized reset.
  Execution corrections/durable checkpoint не реализованы.
- Tests:25 новых tests. Required quotes0/±40, odd mid/negative skew, capacity/bounds,
  arithmetic, no-op requote, pending races/self-cross prevention, dedup/conflict, kill/stale,
  throttle, risk rejects, unknown New/Cancel, priced reconciliation/reset и current95+5.
  S1/S2/S3 дважды под FIFO и Pro-Rata дают exact reports/matching events/IDs/books/journals/
  position/cash/PnL. L3/FIFO/L2 reconstruction и risk worst bounds проверяются по ходу.
  S1 buys50/sells50 position0 cash/MTM+200 tick×share; S2 position100, negative MTM;
  S3 BUY10@9999 then mid9981 →MTM−180 tick×share, negativeMarkouts1; SELL symmetric.
- Complexity / limits: evaluate O(1), manager scans O(N), ledger copy O(F), markout O(Fpending)
  плюс прежние risk/matching copy costs. Single-owner dedicated zero-initial-state account,
  in-memory histories, exogenous observed reference market + execution mini-book без ambient
  depth. Нет fees/slippage/реальной profitability модели. VM/resource rollback не обещается;
  performance/JMH не измерялись. [Java21 Math](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html)
  — primary source округления/checked arithmetic; торговые правила заданы lab contract.
- Validation: targeted testStrategy PASS:25 tests. Полный clean build PASS:641 tests,
  failures/errors/skipped=0, включая verifySbeDependencies. git diff --check без whitespace
  ошибок. JAVA_HOME процесса — Corretto21.0.4; постоянные JVM/dependency settings не менялись.
- Next learning step: review по запросу; следующий этап не начат.

## 12 ноября 2026 — LLT-024.1: Deterministic End-to-End Trading Simulation

- Topic / task ID: LLT-024.1, одна JVM / один logical event loop; [код и контракт](../trading-simulation/README.md), [verification](../trading-simulation/verification.md).
- Theory & primary sources: отдельного урока не проводили, по выбранному режиму здесь практика.
  Контракт — переданное пользователем ТЗ и прежние LLT-020–023 contracts проекта.
- What I understood / закрепление: exchange/client state независимы, transport delivery и
  authoritative matching commit — разные границы. ITCH sequence не execution ID.
  Сравнение книг корректно после согласованной delivery/recovery boundary, не при намеренной задержке.
- Design alternatives and why: вместо копий бизнес-логики физически собраны 66 main Java files
  в trading-simulation/components. Старые source sets используют те же roots, domain artifact
  остаётся JDK-only. 65 файлов содержательно неизменны; historical tests/archives сохранены.
  Новый harness — 13 main files и 2 test files, без новых runtime dependencies.
- What I personally implemented: всю интеграцию создал Codex по прямому запросу; это не
  самостоятельная работа учащегося. Пользователь сначала попросил изолированное место чтения,
  затем явно разрешил менять старые модули при необходимости хорошей структуры.
- Tests / invariants / edge cases: 33 новых JUnit invocations. Scheduler ordering/limits/overflow,
  S1–S3 под обеими policies, same-price competition, exact L3/FIFO/L2, independent BigInteger
  ledger, risk/notional/reserves, duplicate/gap/delay, pending Cancel/Replace + real matching fill,
  accepted UNKNOWN/retransmission, queued New + kill, bad/good reconciliation и authorized reset,
  rollover/late session, delivery/recovery overflow, journal replay.
- Review notes: единственная business fix в прежних компонентах — OrderLifecycleTracker.Halt
  сохраняет LocalNotSent proof для локально отклонённого New без exchange identity. Иначе
  recovery требовал у exchange неизвестную ему заявку. Без proof UNKNOWN остаётся unresolved.
  Добавлены regression для обычного случая и disconnect до LocalNotSent.
  MarketSnapshot — exogenous contract: pricing фильтрует свои acknowledged public IDs из
  клиентского L3, не читает authoritative engine. Полный L3/L2 сохраняется для oracle.
  Feed heartbeats подтверждают freshness неизменного рынка; missing sequence всё равно блокирует.
  Independent MTM mark — immutable market input, не production accounting field.
- What I actually measured: performance не измеряли. R1–R4, seed2401, 10 000 исходных шагов
  каждый, по два чистых запуска: exact ordered journals/books/state/canonical/SHA-256 PASS.
  R1/R2: 42 506 events; R3/R4: 42 529. Independent ledger: buy288/sell388, position−100,
  cash2003132, MTM3132 half-tick×share, 102fills. Outstanding BUY10/SELL0, unresolved0,
  ACTIVE только после reset. Checksums и полные итоговые state — в verification.
- Validation: финальный clean build PASS, 674 tests = прежние641 + новые33;
  failures/errors/skipped=0. verifySbeDependencies PASS. Integration demo PASS для R1–R4,
  exact reproducibility и checksum фактических canonical bytes. JDK процесса Corretto21.0.4,
  постоянные JVM flags/dependencies не менялись. git diff --check PASS.
- Failure modes and limitations: FIX/OUCH E2E использует normalized OrderUpdate; binary wire
  hop и полноценные FIX/SoupBinTCP sessions не проверены этим harness, codecs/adapters проходят
  прежние suites. In-memory trusted snapshot/reconciliation, finite histories, single symbol,
  fees0; нет durable restart/production latency guarantees. Queue overflow aborts run fail-closed.
- Next learning step: review и разбор по запросу. LLT-024.2 не начат; performance только после
  отдельного согласования boundaries/workload.

## 12 ноября 2026 — исправление структуры проекта по замечанию пользователя

- Topic / task ID: нормализация Gradle modules, source roots и Java packages после LLT-024.1.
- What I personally implemented: Codex по прямому запросу исправил своё прежнее решение
  с components source roots и повторной компиляцией. Это инфраструктурная реорганизация,
  бизнес-логика не переписывалась; самостоятельной работой учащегося не считается.
- Design alternatives and why: три модуля вместо пяти — trading-simulation, trading-labs,
  memory-layout-lab. Весь trading code/test — стандартные src/main/java и src/test/java,
  одно org.hft tree по ответственности. Book JMH — стандартный src/jmh/java.
  Trading components больше не создают отдельных source sets; потребители используют один jar.
- What I understood: физическое соседство каталогов не даёт удобного Java project.
  Несколько source roots с одинаковым org prefix и повторная компиляция скрывали ownership.
  Теперь package tree и Gradle ownership совпадают; isolated source sets остаются у experiments.
- Tests / invariants / edge cases: все 674 tests сохранены (377 trading + 287 labs + 10 layout),
  failures/errors/skipped0. Boxed/primitive A/B отдельно по104 tests PASS, JMH harness compile
  PASS без измерений. Effective Agrona classpaths 2.4.0/2.6.1 PASS. R1–R4 и logical FIX demo PASS.
- Review notes: поправлен compile classpath queueBaselineTest: baseline queue теперь в labs/main,
  поэтому нужен явный main output вместо зависимости на удалённый market-data project.
  MatchingExchange/MockOrderGateway оставлены только test fixtures; main jar без experiments namespace.
  У77 main и31 test Java files package/path alignment корректный, дубликатов FQCN нет.
- What I actually measured: performance не измеряли. Полные readable demo states/counters R1–R4
  до/после реорганизации совпали exactly, кроме SHA. Hash изменился из-за Java type names,
  которые входят в canonical representation; повторные runs новой версии детерминированны.
- Failure modes and limitations: первый clean run встретил существующий Aeron pause/window failure;
  отдельный повтор и финальный полный build прошли. Причина единичного failure не установлена,
  Aeron code не менялся. Второй run выявил описанную compile dependency, она исправлена.
  Старые configs сохранены в новом архиве, historical raw/source/checksum artifacts не переписывались.
- Validation: final clean build PASS, 72 executed tasks; evidence и новые hashes —
  [structure-verification](../trading-simulation/structure-verification.md). git diff --check PASS.
- Next learning step: review по запросу; новый roadmap/performance этап не начинался.

## 12 ноября 2026 — читаемость trading-system и граница order entry

- Topic / task ID: согласованные улучшения структуры после нормализации source roots.
- What I personally implemented: Codex по прямому запросу переименовал основной модуль
  trading-simulation → trading-system, отделил orderentry.fix/ouch и examples.fix.
  Самостоятельной работой учащегося не считается; следующий roadmap этап не начинался.
- Design alternatives and why: lifecycle принимает protocol-neutral OrderReport (прежний
  FixMessage) с прежними cumulative report/cancel-reject contracts. FIX codes остаются
  в Fix44Adapter, OUCH — в своём adapter. Sealed journal hierarchy и все её model types
  остаются в orders. Domain/tracker/risk не зависят от order-entry codecs или examples.
- What I understood: перенос одного adapter файла не убрал бы зависимость tracker от FIX.
  Нужна явная общая report model на границе нормализации при сохранении валидаций.
  Cumulative OrderReport и incremental OrderUpdate сохраняют разные формы входных данных.
- Review notes: прежние shared ID/BigDecimal checks перенесены в OrderValidation без
  дублирования условий и изменения exceptions. Пример StrategySimulator переименован в
  FixLifecycleExample и вместе с mock exchange находится в examples.fix.
  Основной Gradle-файл —47 строк, book JMH/A-B конфигурация —отдельный gradle script.
  README показывает точку входа, pipeline и маршрут чтения; новые runs централизованы
  в docs/experiments/trading-system/<дата>-<run>. Старые reports/source/checksums сохранены.
- Tests / invariants / edge cases: clean build PASS:674 tests (377 trading/287 labs/10 layout),
  failures/errors/skipped0. Literal FIX/OUCH, lifecycle races/dedup/reconciliation и risk tests
  сохранены. Boxed/primitive отдельно по104 tests PASS, JMH harness compilation PASS.
  Effective Agrona dependencies изолированы как прежде.
- What I actually measured: performance не измеряли. R1–R4 по два чистых run, exact replay/oracles
  PASS. Полные readable state/counters и SHA-256 совпали с предыдущей версией: затронутый
  FIX report type не входит в native-update journals этих четырёх E2E runs.
  JDK jdeps по собранному jar подтверждает orders→только orders/JDK и отсутствие зависимостей
  application code на examples. Это compiled dependency check, не доказательство для reflection.
- Validation: clean build PASS,72 executed tasks; оба demo и A/B/JMH checks PASS.
  Evidence — [verification](experiments/trading-system/2026-11-12-structure-cleanup/verification.md).
  Решение — [ADR0002](decisions/0002-trading-system-structure.md). git diff --check PASS.
- Failure modes and limitations: source API/type imports и Gradle project name изменены без
  compatibility wrappers. Старые отчёты содержат прежние names. Full protocol sessions,
  binary OUCH hop в E2E и performance guarantees по-прежнему не проверяются.
- Next learning step: review и разбор по запросу пользователя.

## 12 ноября 2026 — исправление границы: лабы не являются системой

- Topic / task ID: явное уточнение пользователя — завершённые labs находятся в labs,
  trading-system — самостоятельная система, они не пересекаются.
- What I personally implemented: Codex исправил ошибочную консолидацию/зависимость labs→system.
  Восстановлены96 original Java files из Git (lab main/tests/book JMH), ownership перенесён
  обратно в trading-labs. Не считать самостоятельной работой учащегося.
- Design alternatives and why: учебные versions сохраняют org.hft.experiments.*,
  включая отдельную experiments.orderbook; у системы свои runtime components и domain types.
  Нет общих source roots, symlinks, classpaths, ProjectDependency или автоматического sync.
  Перенос результата lab в систему требует отдельной согласованной задачи.
- Review notes: для96 восстановленных файлов проверено точное соответствие Git содержимому
  после замены только book namespace/imports; алгоритмы и contracts не переписывались.
  Учебные fixtures/component suites/demos/JMH-A-B исключены из system и сохранены в новом архиве.
  Система использует stateless MatchingMarketData без book/tracker/history из lab adapter.
- Tests / invariants / edge cases: все674 tests PASS (631 labs +33 system +10 layout),
  failures/errors/skipped0; lab boxed/primitive отдельно по104 PASS. Book/generic/SBE JMH
  compilation и учебный FIX demo PASS; benchmarks не запускались. Effective Agrona classpaths PASS.
- What I actually measured: performance не измеряли. Системные R1–R4 по два run на10000 исходных
  шагов дают exact replay/oracles PASS; state/counters/SHA-256 совпали с предыдущей system version.
  Main jars не имеют общих class names. Независимые build task plans не запускают чужой модуль.
- Validation: clean build PASS,74 executed tasks. verifyIsolation включён в check system/labs,
  запрещает ProjectDependency и чужие sources/classpath files. Negative init script с injected
  labs→system dependency отклонён ожидаемым diagnostic, основные configs не изменялись.
  Manifest restored sources, logs, counts и SHA — [verification](experiments/trading-system/2026-11-12-labs-system-separation/verification.md).
- What I understood: одинаковые изученные идеи не означают общий runtime или единый source owner.
  Учебные tests доказывают поведение учебной версии, а система нуждается в собственных tests.
- Failure modes and limitations: предыдущая рекомендация объединить весь trading code и подключить
  labs к system не соответствовала намерению пользователя; ADR0003 заменяет эту часть ADR0002.
  Старые reports/source/raw/checksum artifacts сохранены. Code портируется явно, не синхронизируется.
- Next learning step: review по запросу; новый roadmap/performance этап не начинался.

## 12 ноября 2026 — очистка методов trading-system

- Topic / task ID: по прямому запросу пользователя оставить в runtime только необходимый API.
- What I personally implemented: Codex удалил27 unused methods/forwarding constructors в13 system
  Java files и связанное неиспользуемое состояние; labs и существующие tests не менялись.
- Review notes: calls и method references проверялись внутри main/test всей системы. Protocol
  contracts, equals/hashCode/callbacks и диагностика не удалялись по одному счётчику вызовов.
  Matching aliases заменены одним apply; ITCH framing остаётся на SessionReceiver boundary.
  Убраны live-book queries/queue-ahead analytics, которые runtime не использует; L3/L2/FIFO
  snapshots и checksum сохранены. Неиспользуемый audit bridge убран вместе с knownStates history,
  но authoritative event validation/reconciliation/mismatch handling остаются.
- Design alternatives and why: risk начинает flat, initialPositions overload не использовался
  и не подходил dedicated zero-initial-state QuoteManager. Constructor объединён без изменения
  рабочего flow. Response cache всегда содержит один batch: List заменён на Publication.
  Возврат значения из private remove и присваивание root=null, которые никто не читал, убраны.
- Tests / invariants / edge cases:33 system tests PASS, failures/errors/skipped0, verifyIsolation PASS;
  все R1–R4 exact replay/oracles PASS, полные states/counters/SHA-256 прежние. Tests не отключались
  и не переписывались под удалённые API. Guards, atomic risk checks, pending/UNKNOWN reserves,
  Cancel/Ack/New, checked arithmetic и transactional failure handling сохранены.
- Validation: обычная Gradle конфигурация заблокирована текущими lab dependencies на отсутствующие
  :trading-orderbook/:trading-market-data. Lab scripts вне scope не менялись. Изолированный command
  --configure-on-demand :trading-system:clean :trading-system:build :trading-system:simulationDemo
  PASS; полный root build в этой задаче не заявляется. git diff --check PASS.
- What I actually measured: performance не измеряли. Удалённое состояние не было частью snapshots;
  namespace/record schemas и canonical data не менялись, итоговые hashes совпали exactly.
- Failure modes and limitations: system source API уже; учебные lab APIs сохранены. Общий Gradle
  configuration error требует отдельного исправления. Реальный protocol/network E2E не расширялся.
- Evidence: [verification](experiments/trading-system/2026-11-12-runtime-cleanup/verification.md),
  removed-methods.csv и cleanup.patch содержат перечень и точный diff.
- Next learning step: review по запросу пользователя; новый roadmap этап не начинался.

## 12 ноября 2026 — пошаговый сквозной trading flow

- Запрос: сделать процесс работы системы прозрачным через читаемый сквозной тест.
- Codex создал TradingFlowWalkthroughTest по прямому запросу; пользователь бизнес-логику
  в этой задаче не писал. Runtime и labs не изменены, новых dependencies нет.
- Один FIFO happy path: ITCH → client L3/L2 → strategy → gateway/risk reservation →
  scheduled dispatch → matching → public EXECUTE → own reports → lifecycle/accounting.
  Assertions разделяют exchange commit, public delivery и own report; position/cash
  обновляются только own fill. Покупка 4@9998 и продажа 4@10002: position0/cash+32 half-tick×share.
- 11 видимых checkpoints; тест управляет logical time, без sleeps/mocks/новых threads.
  В конце две живые заявки по6, exposure6/6; flat position не означает отсутствие риска.
- Добавлена Gradle task tradingWalkthrough с stdout, инструкция и карта runtime methods:
  trading-system/docs/trading-flow-walkthrough.md. В debugger можно проходить по одному событию.
- Focused test PASS; :trading-system:build PASS, 34 tests, failures/errors/skipped0,
  verifyIsolation PASS. Root build ограничен текущей
  lab configuration error; используется --configure-on-demand. Performance не измерялся.
- Snapshot/oracles вызываются только на drained границах; промежуточное расхождение
  exchange/client ожидаемо. Full FIX/OUCH/network/recovery этот walkthrough не показывает.
- Следующий учебный этап не начинался.

## 12 ноября 2026 — исправление Gradle Sync

- Пользователь показал ошибку Sync: labs зависели от удалённого :trading-orderbook.
- Codex исправил активную конфигурацию: локальные baseline source/test roots,
  focused component tasks вместо прежних component source sets, local queue variant
  inputs и local book-pipeline main output без протаскивания Agrona2.6.1 в SBE2.4.0.
- В 22 lab Java files изменены только references к учебному book namespace.
  Старые component build scripts сохранены без изменений в новом архиве.
  Существующий book-benchmarks script подключён; исправлен FQCN JMH runner.
- Обычный clean build PASS: 675 cases (labs631/system34/layout10), failures/errors/skipped0;
  verifyIsolation и verifySbeDependencies PASS. Все восемь focused tasks, три JMH
  source-set compilations и walkthrough без configure-on-demand PASS.
- Runtime системы не менялся. IDE UI reload не запускался; проверен Wrapper build.
  Performance experiments не запускались. Historical raw/snapshots/manifests не менялись.
- Evidence: [verification](experiments/trading-system/2026-11-12-gradle-sync-fix/verification.md).

## 12 ноября 2026 — интерактивный Debug walkthrough в IntelliJ

- По запросу пользователя Codex через computer-use поставил три line breakpoints:
  TradingFlowWalkthroughTest:24 и :149, TradingSimulation:107.
- Запущен Debug выбранного walkthrough test непосредственно в IDE. Наблюдалась
  остановка перед seed на строке24, доступны simulation/config и debugger variables.
  Сессия оставлена на паузе для пользователя; проходить сценарий за него не стали.
- Добавлена shared Gradle run configuration .run/Trading Flow Walkthrough.run.xml
  для последующих Debug запусков. Проверенный запуск в UI использовал уже выбранную
  временную конфигурацию этого же теста. Новый shared XML отдельно не запускался.
- Breakpoints локальны для workspace IDE; документация содержит точки и F7/F8/F9.
  Java-код не менялся, повторный suite не требовался.

## 12 ноября 2026 — читаемые методы на сквозном пути системы

- Запрос пользователя: разбить большие методы и дать понятные имена, объяснить влияние на performance.
  Рефакторинг выполнен Codex; labs и IDE не менялись, computer-use не использовался.
- В шести runtime classes выделены шаги command handling/commit, market/own publication,
  recovery, risk validation/reservation/accounting, quote cancellation/submission,
  own-report duplicate/buffer/contiguous delivery. Private имена вроде convert/maintain/id
  заменены на buildPublication/maintainQuote/nextRequestId. Внешние entry points сохранены.
- Copy-on-commit, порядок проверок/публикаций, locks, reentrancy guards, checked arithmetic,
  pending/UNKNOWN obligations, FIFO/Pro-Rata и error handling сохранены.
  Не добавлены новые потоки, queues, dependency layers или heap context objects.
- Проверка: :trading-system:build :trading-system:simulationDemo PASS; 34 tests,
  failures/errors/skipped0, verifyIsolation PASS. R1–R4 по два run/config, 10000 steps:
  exact replay/oracles PASS. Hashes совпали с baseline runtime-cleanup; дополнительно
  SHA-256 проверен по фактическим canonical bytes. Tests не менялись.
- Invariants/thread safety: helpers работают внутри прежних owner/monitor boundaries.
  Асимптотическая сложность операций не менялась. Performance не измерялся.
  HotSpot inlining включён по умолчанию, но extraction может менять решения компилятора;
  отсутствие регрессии latency из correctness/replay tests не следует.
- Primary source: https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html
  (Inline/FreqInlineSize/MaxInlineSize). JVM flags и benchmarks не менялись.
- Карта вызовов и debugger инструкция обновлены: trading-system/docs/trading-flow-walkthrough.md.
  Номера breakpoint lines после правок могут измениться; компьютер не контролировался.

## 12 ноября 2026 — читаемые ITCH session/feed handlers

- Прямой запрос пользователя: аналогично разобрать ItchSessionReceiver.java и ItchFeedHandler.java.
  Codex выделил private шаги, runtime entry points и record schemas сохранены.
- Session receiver: decode/explicit session validation, payload history checks,
  bounded bootstrap retention, active delivery, snapshot mapping/sequence validation,
  retained replay/horizon и final commit. Уточнены decoder names и имя startBootstrapEpoch.
- Feed handler: decodePacketMessages, copyAndBufferMessages, removeContiguousMessages,
  validateRecoveryCapacity, applyContiguousMessagesToCandidate и commitPacket.
  Mutable candidate state принадлежит прежнему owner; новые context objects/locks/threads не введены.
- Сохранены границы ошибок: framing/foreign session не переводят receiver в FAILED;
  payload/sequence/domain/capacity failures делают это, сохраняя прежний active state.
  Handler candidate commit только после validation и tracker.advanceTo; unsigned ordering,
  sequence overflow checks, EOS horizon и A/B conflict checks прежние.
- Добавлены 8 system regression tests: reordered/duplicate bootstrap, live A/B conflict,
  foreign/framing rejection, EOS with gap/recovery, failed rollover bootstrap, bootstrap
  capacity failure, domain failure посреди contiguous batch и recovery buffer overflow.
  Tests используют system SyntheticItch, не lab fixtures.
- При проверке исправлено ожидание нового duplicate test: full diagnostic View может
  менять lastDisposition на DUPLICATE. Book/sequence неизменны; после следующей ошибки
  весь active View должен совпасть с состоянием после duplicate. Runtime под test не менялся.
- :trading-system:build :trading-system:simulationDemo PASS; 42 tests,
  failures/errors/skipped0, verifyIsolation PASS. R1–R4 exact replay/oracles PASS,
  SHA-256 прежние. Labs/IDE не менялись, computer-use не использовался.
- Complexity/storage прежние: packet validation линейна по messages; snapshot replay
  использует unsigned TreeMap, history по-прежнему O(session bytes), bootstrap/recovery
  отдельно bounded. Performance не измерялся, JVM flags и следующий этап не менялись.
- Карта debugger methods обновлена в trading-system/docs/trading-flow-walkthrough.md.

## 12 ноября 2026 — читаемый ItchOrderBookAdapter

- По прямому запросу пользователя Codex выделил обработку Add/Execute/Cancel/Delete/Replace
  в applyAdd/applyExecution/applyCancellation/applyDeletion/applyReplacement.
  apply оставлен entry point: фильтрация Stock Locate и dispatch по типу message.
- Названия преобразований: toBookSide, toPriceTicks, requirePositiveOrderReference.
  fromSnapshot создаёт candidate, вызывает restoreOrdersFromSnapshot и проверяет exact equality.
- Сохранены порядок валидации аргументов, FIFO reconstruction, tick/reference constraints,
  полное снятие через Delete, частичное через CancelPartial и игнорирование non-target messages.
  Новых allocations/context objects/threads/dependencies не добавлено; single-owner contract
  и асимптотическая сложность прежние. Performance не измерялся.
- :trading-system:build :trading-system:simulationDemo PASS: 42 tests, failures/errors/skipped0,
  verifyIsolation PASS; R1–R4 exact replay/oracles PASS, SHA-256 совпали с прежним baseline.
  Existing tests не менялись. Labs/IDE не затронуты, computer-use не использовался.
- Карта методов обновлена в trading-system/docs/trading-flow-walkthrough.md.

## 12 ноября 2026 — LLT-024.2: pipeline latency/throughput

- По прямому запросу пользователя Codex реализовал system performance/performanceTest/
  performanceJmh source sets: DIRECT,2thread SPSC,2JVM Aeron IPC; W1/W2/W3, scheduled
  finite traces, seed2402, capacity и operational5/10, drain, explicit rejection counters,
  HdrHistogram, owner allocation deltas и exact post-drain oracle. Main JDK-only,
  3modules и независимость labs сохранены. Самостоятельная работа учащегося не оценивалась.
- SPSC — local object-payload port release/acquire protocol прежней numeric queue, без
  shared sources. IPC timestamps не вычитаются между JVM; RTT целиком в caller JVM.
- Финальный clean build:691test executions, failures/errors/skipped0. R1–R4 replay/oracles
  и прежние SHA-256 PASS.8новых tests включают100000ring transfers, все workload/mode paths,
  wire validation, DefinitelyNotSent, W2authority equality, operational expiry и1000strict
  echo sequences через thread/process boundary.
- Исправлена ошибка проведения эксперимента: собственный первоначальный sandbox java-version
  probe продолжал занимать≈1logical CPU. Он остановлен; все367E2E trials и component JMH
  повторены заново в002. Exploratory001 и Linux failures сохранены без переписывания.
- Финальная002:180capacity,120operational,45minimal probes,15slow consumer,5IPC window stress,
  2JFR diagnostics; все correctness PASS/outstanding0. У60W2capacity runs одинаковые
  accepted2048commands и authority checksum. W3command sets различаются из-за feedback/
  backpressure: нельзя объявлять source-throughput ratio ускорением одинаковой работы.
- JMH1.37:5domain configurations×3forks, плюс2isolated8Bhandoff modes×3forks;3×1s warmup,
  5×1s measurement,-prof gc. Risk/matching B/op включают invocation fixture setup.
  Handoff closed-loop control не подменяет W3 и не даёт overload percentiles.
- JFR samples свидетельствуют об allocations growing risk/status/lifecycle snapshots.
  Whole-process recordings включают warmup/oracle; exact measured-phase owner B/offered
  source event собираются отдельно. Minimal mode не измеряет p99 observer effect.
- Linux VM найдена и подключена; [SSH/paths](environment/linux-vm.md). Guest system build
  PASS; общий build имел3старых lab timeouts; после17valid trials IPC дал conductor timeout
  и14outstanding. Эти runs выполнялись до остановки фонового probe, причинная изоляция
  Linux/Aeron failure не установлена.
- [Контракт](experiments/trading-system/performance/README.md),
  [финальный report/raw/limitations](experiments/trading-system/2026-11-12-performance/report.md).
  Stage6 открыт: growing histories, ограниченный warmup и≈2tail observations p99.9
  на2048source samples не доказывают steady state. Оптимизация и следующий этап — по согласию.

## 13 ноября 2026 — оптимизация, шаг 1: telemetry snapshots

- По запросу двигаться небольшими шагами Codex заменил только harness-вызовы полного
  gateway.status() на два O(1) scalar observation methods под прежним risk monitor.
  Business snapshots/risk/matching не менялись. Token read сохраняет lazy refill,
  observation не отправляет и не expire команды. Это инфраструктурная работа Codex.
- Гипотеза: убрать snapshot allocations наблюдателя. Критерий: одинаковый authority
  checksum и снижение owner B/event во всех трёх A/B-парах. Старый вариант доступен
  через -Dllt.snapshotTelemetry=true, выбор записывается в metadata.
- System build/verifyIsolation PASS:51 test executions, failures/errors/skipped0.
  Новый test покрывает ordinary/urgent queues, отсутствие dispatch/expiry при reads,
  совпадение status/scalars, explicit drain и lazy refill.
- Шесть fresh JVM trials: W2/DIRECT/CAPACITY,512 measured+64 warmup,unpaced,seed2402.
  Во всех512 sent/completed/fills и один checksum. Owner B/event medians:
  1 137 031→1 076 639; парное снижение5,29–5,39%. Критерий allocations принят.
  Направление изменения времени непостоянно; доказанного ускорения нет.
- Около1MB/event остаётся. Малый finite trace не доказывает steady state или p99.9;
  прежние многосекундные schedule delays этим опытом не признаны устранёнными.
  [Отчёт/raw/source snapshot](experiments/trading-system/2026-11-13-telemetry-step1/README.md).
  Следующий шаг — только после согласования с пользователем.

## 13 ноября 2026 — оптимизация, шаг 2: killSwitch read в admission

- Пользователь согласовал profile, одно business snapshot изменение и парную проверку
  на2048 events, включая rate10000. Реализация Codex, не самостоятельная работа учащегося.
- JFR W2/DIRECT указал на risk.snapshot().killSwitch() в gateway admission:
  sampled weight≈1,70GB, самый дорогой caller полного risk snapshot в этой recording.
  Экспорт с полным stack depth128 нужен для attribution; веса sampled и включают warmup/oracle.
- Только этот вызов заменён synchronized boolean getter под прежним risk monitor.
  Getter O(1), без allocations/mutation; check/reserve/dispatch lock boundary сохранена.
  Остальные snapshots/readiness/reconciliation/strategy/matching не менялись.
- System build PASS:52tests, failures/errors/skipped0, verifyIsolation PASS.
  Новый test: risk kill flag блокирует New при ACTIVE gateway, разрешает Cancel,
  после reset New отправляется; reads совпадают со snapshot и не меняют state/journal.
  R1–R4 exact replay/oracles и прежние hashes PASS.
- 12fresh JVM A/B trials: W2/DIRECT/CAPACITY/FIFO,2048measured+256warmup,
  rate0/10000, по3пары, scalar telemetry с обеих сторон, одинаковый checksum во всех.
  Критерий одинакового state и меньших B/event принят: allocations−8,50–8,51% в каждой паре.
  В каждой паре elapsed также ниже:11,46–14,22% unpaced,6,09–13,11% при10000/s.
- При10000/s medians: elapsed3672,68→3444,59ms; scheduledFullCycle p99
  3414,16→3189,77ms; fullCycle p99 5,74→4,87ms. Отставание всё ещё секунды,
  около3,8MB/event сохраняется. Короткие growing-history traces не доказывают steady state.
  Исторические4–6s не служат A/B baseline; сравнение только внутри текущих пар.
- [Report/raw/frozen binaries и sources](experiments/trading-system/2026-11-13-snapshot-step2/README.md).
  Следующий шаг требует согласования; дальнейшие snapshot callers пока только кандидаты.

## 13 ноября 2026 — оптимизация, шаг 3: gateway readiness/reconciliation

- Пользователь согласовал убрать full risk snapshots из gateway readiness/reconciliation
  checks и повторить прежний A/B. Реализация Codex, не самостоятельная работа учащегося.
- Гипотеза: убрать accounting/reservation map copies, сохранив predicates и monitor.
  Добавлены synchronized tradingReady/reconciliationRequired getters; gateway constructor,
  status, admission, pump, onEvent и reset используют narrow reads под прежним risk lock.
  Check/reserve/dispatch атомарность сохранена. Readiness O(1); reconciliation всё ещё
  O(n), копирует tracker view и сканирует immutable orders. Никакого caching gate state нет.
- System build/verifyIsolation PASS:58tests, failures/errors/skipped0. Шесть новых cases:
  NOT_READY и восстановление, disconnect/halt/UNKNOWN/inconsistent update, read-only
  соответствие snapshot и explicit reset readiness/authorization. R1–R4 replay/oracles
  PASS, прежние hashes. Первоначальная test compilation ошибка accessor исправлена.
- Тот же bounded W2/DIRECT A/B:2048measured+256warmup,rate0/10000,по3пары,
  fresh JVM и frozen compiled variants; baseline hashes совпали с шаг2 after.
  Все12trials:2048sent/completed/fills,один прежний authority checksum,потерь нет.
  Allocations−34,67–34,69% в каждой паре; elapsed−38,03–43,82% unpaced,
  −39,76–42,10% при10000/s. Критерий correctness+allocations принят.
- При10000/s medians: пачка3432,62→2019,86ms; пачка/2048=1,676→0,986ms/event;
  fullCycle p99 4,95→2,51ms. Owner allocations≈2,49MB/event всё ещё велики.
  Входной темп задаётся due times в том же thread, ingress — опоздание подачи,
  не реальная external queue. Finite growing-history trace не доказывает steady state.
- [Report/raw/frozen artifacts](experiments/trading-system/2026-11-13-gateway-gates-step3/README.md).
  Следующий шаг не начат и требует согласования.

## 13 ноября 2026 — оптимизация, шаг 4: direct tracker reconciliation query

- Пользователь согласовал profile tracker.view, direct check без списка с сохранением
  scan и прежней синхронизации, затем tests и прежний A/B. Реализация Codex.
- JFR до: reconciliation→view sampled weight79,3MB из5,22GB (≈1,5% всей recording).
  Это умеренный кандидат, не основная стоимость. После выбранного view caller нет.
  Whole-recording sampled веса не равны точным measured allocation deltas.
- Tracker получил owner-only reconciliationRequired(): connected/halted и scan orders
  напрямую, O(n) time/O(1) auxiliary space. Risk сохраняет mismatch OR тот же predicate.
  Нет нового counter/cache или lifecycle mutations; прежний risk monitor защищает query.
- System build/verifyIsolation PASS:61tests, failures/errors/skipped0. Три новых tests:
  empty/connection/halt/resume, per-order flags после reconnect и2trusted reconciliations,
  LocalNotSent proof. Сравнение с прежней формулой, read-only, copy/replay consistency.
  R1–R4 exact replay/oracles и прежние hashes PASS.
- Тот же12trial W2/DIRECT A/B:2048measured+256warmup,rate0/10000,по3пары.
  Baseline hashes совпали с шаг3after. Все trials2048sent/completed/fills,один прежний
  checksum,потерь нет;665frozen entries и12authority binaries проверены.
  Allocations−5,04–5,07% во всех парах,≈126KB/event; критерий принят.
  Elapsed ниже во всех:3,94–11,74% unpaced,7,83–15,18% при10000/s.
- При10000/s medians:2056,28→1772,53ms на пачку;1,004→0,865ms/event;
  owner allocations2,490→2,364MB/event. p99 fullCycle меняется в разные стороны
  (3пары лучше,3хуже): устойчивого tail-latency выигрыша не доказано.
  Finite growing histories не steady state; основная стоимость transaction copies остаётся.
- [Report/raw/JFR/frozen artifacts](experiments/trading-system/2026-11-13-tracker-view-step4/README.md).
  К следующему изменению transaction history не переходили; требуется отдельное согласование.

## 13 ноября 2026 — ориентир и шаг 5: journal transaction fork

- Пользователь закрепил практическую цель W2/DIRECT:устойчивые10000events/s,
  average cost<100µs с запасом,p99 от due time<1ms,без растущего lag и correctness
  regressions. [Контракт/ограничения](experiments/trading-system/performance/targets.md).
  Цель не достигнута; короткие2048event A/B не приёмка long-run устойчивости.
- Следующее согласованное улучшение выполнено Codex. Profile показал journal copy
  внутри tracker.copy():sampled520MB из4,96GB всей recording. Гипотеза:O(1)fork
  immutable prefix вместо материализации/переноса всей истории уменьшит allocations.
- ExecutionJournal хранит immutable entry/previous nodes и owner handle tail/size.
  Candidate forks handle; append меняет только свою ветку. Public chronological
  snapshot всё ещё detached immutable List,O(n)materialization,без recursion.
  Tracker maps по-прежнему копируются; risk rules/commit boundary не менялись.
  Single-owner/risk-monitor contract прежний. Tradeoff:node/event и pointer locality;
  retained heap не измерялся, bounded retention этим не решается.
- System build/verifyIsolation PASS:65tests,failures/errors/skipped0;R1–R4 exact
  replay/oracles и прежние hashes PASS. Четыре новых tests:branches/nested snapshots,
  rejected portfolio candidate без journal leak,invalid event только с recovery Halt,
  30000event iterative materialization/replay и independent fork.
- Тот же12trial W2/DIRECT A/B,2048measured+256warmup,rate0/10000,по3пары.
  Baseline совпал с шаг4after. Все authority hashes прежние,2048sent/completed/fills,
  потерь нет;668frozen entries и12authority binaries проверены.
  Allocations−11,20–11,23% во всех парах;elapsed−8,65–10,51% unpaced,
  −5,38–13,35% при10000/s. Критерий correctness+allocations принят.
- При10000/s medians:1787,04→1618,30ms/пачку,872,58→790,19µs/event,
  allocations2,364→2,099MB/event. FullCycle p99 лучше в5парах,хуже в1;
  steady state и целевые tails не доказаны. Scheduled p99≈1394ms далеко от цели1ms.
  [Report/raw/JFR/frozen sources](experiments/trading-system/2026-11-13-journal-step5/README.md).
  Следующее изменение map copies не начато; отдельный шаг после согласования.

## 13 ноября 2026 — проверка warmup, fresh state и окон trace

- По запросу пользователя Codex проверил методику до дальнейших оптимизаций.
  Добавлена только performance infrastructure:opt-in DIRECT checkpoints и
  WarmupComparisonMain с disposable runs/новыми business instances в той же JVM.
  Main domain sources не менялись. Default single-trace protocol сохранён.
- Три JVM-блока:legacy без окон,cold с окнами256,warm5disposable+3measured.
  Везде W2/DIRECT,2048measured+256localwarmup,10000/s,один seed/начальная история.
  Всего9fresh JVM/30traces. Повторы внутри JVM не считаются независимыми forks.
- Сохраняются windows elapsed/owner B/GC/CompilationMXBean time. Предвыделенные окна
  покрывают measurement с drain;MXBean overhead включён. Compilation time — сумма
  compiler work,не wall pause;не вычитать из elapsed. New instances не сбрасывают
  JVM heap/cache/JIT,поэтому conditioning эффект не изолирует только JIT.
- Build/verifyIsolation PASS:67tests,failures/errors/skipped0. Tests подтверждают
  original/repeated oracle equality,partial window/точные counter sums,invalid bounds.
  Во всех30traces прежний checksum,2048sent/completed/fills,256warmup fills,потерь нет.
  340frozen manifest entries и30authority binaries проверены.
- First measurement medians по3forks:legacy806,12µs/event,cold818,83,warm1317,01.
  Compiler time cold1417ms,warm6ms;allocations≈2,10MB/event почти прежние.
  После warmup не быстрее,а медленнее во всех3блоках. Поздние3повтора≈1,25–1,40ms/event.
  Причина замедления не установлена;не объявляем JIT причиной без CPU/JIT diagnostics.
- Warm first/last256event windows:410,82→2087,58µs/event,allocations
  650743→3523815B/event. Цена растёт внутри trace даже после JVM conditioning.
  Старые≈790µs — short/fresh-JVM result,не steady state;старые time gains на warmed
  protocol ещё не перепроверены. Цель10000/s,<100µs,<1ms tails не достигнута.
- [Report/raw/frozen sources](experiments/trading-system/2026-11-13-warmup-check/README.md).
  Следующий шаг:диагностика cold/warm divergence;business оптимизации пока не продолжались.

## 13 ноября 2026 — commit warmup и CPU/JIT diagnostics

- По запросу пользователя warmup comparison закоммичен46e1e9db,затем Codex выполнил
  следующий диагностический шаг. Только performance infrastructure,main business
  sources/default JVM configuration не менялись.
- Opt-in JFR measurement marker+owner ThreadMXBean CPU delta отделяют measured loop/
  drain от localwarmup/setup/oracle/output. CPU values сохраняются и без recording.
  System build/verifyIsolation PASS:68tests,failures/errors/skipped0. Новый test
  проверяет markers/thread/duration/CPU file equality. Final log validation-control.
- Exploratory JFR сначала не воспроизвёл slowdown. При первом off run tools
  прервались;exit code неизвестен,outputs сохранены иисключены. После восстановления
  2чистые пары full1/off1 иoff2/full2 на одном frozen binary,без параллельного анализа.
  Slowdown воспроизвёлся и с recording,и без него;первоначальная JFR-only догадка
  не подтверждена. Observer configuration влияет на числа,не называем их универсальными.
- Поздние default medians:full2847/2790ms,off3199/3059ms/2048events.
  Owner CPU≈96–97%wall,GC reported35–38ms,compiler1–2ms;в поздних recorded phases
  deopts0. Это преимущественно вычислительная работа owner,не доказан deopt storm.
- Exclusive owner sample groups:tracker.copy+risk.calculate+risk.commit=77,8%/74,4%
  в двух default recordings. На leaves HashMap copies/inserts/resize,MapN.probe иscan.
- Проверена явная tier hypothesis одним C1-only diagnostic fork:late7125ms,
  CPU6875ms;хуже обычной tiered compilation. Не приняли flagкак оптимизацию.
  Точная причина раннего/позднего расхождения остаётся открыта,корреляция не доказательство.
- 48valid phase traces(6forks,включая exploratory иC1),везде прежнийchecksum,
  2048sent/completed/fills,потерь нет. Проверены48authority binaries и686manifest entries.
  [Report/raw/exclusions/frozen artifacts](experiments/trading-system/2026-11-13-warmup-diagnostics/README.md).
- Следующий кандидат:повторное копирование account bindings в risk.commit;
  нужно сохранить owner publication/failure atomicity/alias isolation. Не реализован.

## 13 ноября 2026 — шаг 6: transaction work counts иbindings publication

- По запросу пользователя CPU/JIT diagnostics закоммичены144f9479,затем Codex
  измерил конкретную работу ивыполнил один performance change. Opt-in JDK-only
  TransactionProbe хранит per-thread calls/copied-or-visited entries/elapsed nanos.
  По умолчанию выключен;основной warmed A/B проходит без transaction timers.
- На2048measured+256localwarmup W2events каждый участок имеет6144calls:
  tracker.copy31455232entry transfers,calculate7867392order visits,
  commit15734784bindings entry transfers. Counts независимо проверены вrunner.
  Последнее окно требует≈5,7раза больше entries,чем первое. Это прямая проверка
  источника роста costs внутри trace;отдельнаяcold/warm divergence остаётся открыта.
- Гипотеза:private risk.commit может публиковать owner-internal bindings reference,
  уже подготовленный до validation/commit,вместо copy+clear+putAll. Удалены две
  полные копии;публикация трёх fields под прежним monitor,нет новых callbacks/locks.
  Published bindings не escape ине мутируются;следующий reserve создаёт fresh candidate.
  CommitO(1),остальные transaction copies/calculation всё ещёO(history).
- Build/verifyIsolation/simulationDemo PASS:71tests,failures/errors/skipped0,
  R1–R4 exact replay/oracles ипрежниеhashes PASS. Новые tests:два аккаунта/LocalNotSent,
  rejected candidate иID reuse другим аккаунтом,reconcile routing/replay.
- Probe after:теже6144calls,тежеcopy/calculate entries,commit copied entries0.
  Probe median commit371,24→≈0,42ms/trace;короткий метод близок кclock overhead,
  поэтому основной итог —unprobed E2E,неsub-microsecond method cost claim.
- 3независимые warmed A/Bпары,по5disposable+3late repeats/fork,fresh business state,
  W2/DIRECT,2048events,10000/s. Fork medians1531,62→1336,18µs/event,
  allocations2094600→1756442B/event. Elapsed−11,30–14,03%,B/event−16,11–16,15%
  во всех3парах;критерий correctness+allocations принят. Не steady-state target acceptance.
- 2probe+6timing JVM=64valid traces,везде2048sent/completed/fills,одинпрежнийchecksum,
  потерь нет. Проверены64authority binaries и693frozen manifest entries.
  [Report/raw/frozen sources](experiments/trading-system/2026-11-13-bindings-step6/README.md).
  Следующие tracker map copies/accounting visits не менялись,требуют отдельного шага.

## 13 ноября 2026 — шаг 7: prepared native/FIX report transactions

- По запросу пользователя bindings шаг закоммиченe5e8b2d6,затем Codex реализовал
  report delta вместо полного tracker copy. Это реализация Codex,не самостоятельная
  работа учащегося. Command reservation/reconcile/matching/formulas accounting сохранены.
- Owner-bound PreparedReport хранит immutable before/after,event,dedup key,journal
  branch иожидаемый journal size. Prepare без mutations,Optional.empty дляexact dup.
  Detached orders preview остаётсяO(n). Risk рассчитывает accounting до commitReport;
  publication order/dedup/journal/accounting под прежним monitor,без callbacks/unlock.
  Foreign/stale/reused plans отвергаются до mutations,VM failures по прежнему исключены.
- Build/verifyIsolation/simulationDemo PASS:76tests,failures/errors/skipped0;
  R1–R4 exact replay/oracles ипрежниеhashes PASS. Пять новых tests:discard/preview,
  stale/foreign/duplicate,legacy FIX Trade/CancelReject/Unknown Order,replay,
  accounting overflow после valid SELL prepare без report publication,risk conflict Halt.
  Первоначальный неверный CancelReject reason fixture исправлен без изменения domain rules.
- Probe counts на2048events:tracker.copy6144→2048calls,entries31455232→10481664;
  calculate6144calls/7867392visits прежние,commit6144calls/0copied entries прежние.
  Это проверяет изоляцию удалённых copies от остальных правил/accounting work.
- Три warmed A/Bпары безtransaction timers,по5disposable+3late/fork,fresh state.
  Current medians856,93→734,37µs/event,allocations1756402→1337744B/event.
  Elapsed−6,27–18,90%,B/event−23,78–23,90% во всех3парах;критерий принят.
  Абсолютные времена тогожеbaseline отличаются от предыдущей серии(hashes совпали),
  time variability остаётся;не складываем проценты между run series ине утверждаем steady state.
- 64valid traces,везде2048sent/completed/fills,одинпрежнийchecksum,потерь нет;
  проверены64authority binaries и696frozen entries.
  [Report/raw/frozen sources](experiments/trading-system/2026-11-13-report-step7/README.md).
  Цель10000/s/<100µs/<1ms tails не достигнута;incremental accounting пока не реализовано.

## 13 ноября 2026 — JFR текущего prepared-report commit

- По запросу пользователя prepared-report этап закоммичен686b5103,затем Codex снял
  две JFR recordings иодин off-control. Business Java sources не менялись;source/class
  hashes совпали сstep7after,для которого уже прошли76tests/R1–R4;tests повторно не запускались.
- ТежеDIRECT/W2,2048measured+256localwarmup,10000/s,5disposable+3late repeats/JVM.
  Анализ только main owner внутри custom measured markers,безsetup/warmup/oracle/output.
  CPU sampling10ms,allocation samples,stackdepth128,JFR+default JVM,безC1/GC tuning.
- CPU samples:risk.calculate40–48% плюсpreview2–3%;tracker.copy14–17%;risk.snapshot12–15%.
  Allocation weights:risk.calculate52–54%. Hot lines risk:460PositionKey,
  473OrderExposure/map insert,495Map.copyOf(orderExposures),412BigDecimal conversion.
  Это оценки samples,не exact method time/bytes или обещание процента ускорения.
- Все snapshot CPU/allocation callers вmeasured intervals —QuoteManager.inventory:
  ему нужна одна позиция,но строится полныйrisk snapshot(включаяreservations).
  Gateway narrow flags уже не этот источник. Подтверждён отдельный оставшийся caller.
- Owner CPU93–99%wall,GC reported32–36ms,compiler1–31ms,recorded owner block/deopt0.
  Основная стоимость CPU copying/recalculation;прежняяcold/warm divergence полностью
  не объяснена. Off-control1345ms,JFR1268/1294ms late median;observer uncertainty остаётся.
- 24valid traces,везде2048sent/completed/fills,прежнийchecksum,потерь нет;
  проверены24authority binaries и349manifest entries.
  [Report/raw/JFR/focused analysis](experiments/trading-system/2026-11-13-jfr-current/README.md).
- Следующий узкий кандидат:позиционный getter дляinventory вместоsnapshot.
  Основной structural кандидат:incremental accounting поbefore/after,с прежней
  checked arithmetic/failure atomicity. В этом шаге ни один не реализован.

## 13 ноября 2026 — шаг 8: positionExposure дляinventory

- По запросу пользователя JFR-анализ закоммичен03abd17c,затем Codex убрал один
  hot snapshot caller. PositionExposure(account,symbol) читает одну immutable Exposure
  под прежним risk monitor,null дляabsent cell. QuoteManager.inventory используетего
  вместо full snapshot. Expected O(1)lookup,не map copy/reconciliation scan;PositionKey
  allocation возможен. Snapshot API/managedLeaves/zero branch сохранены.
- Thread-safety:тотжеmonitor иimmutable values,безновыхlocks/threads/cache.
  Compound strategy reads по прежнему single-owner,не новый atomic aggregate query.
  Incremental accounting/прочие snapshot callers не менялись.
- Build/verifyIsolation/simulationDemo PASS:79tests,failures/errors/skipped0;
  R1–R4 exact replay/oracles ипрежниеhashes PASS. Новые3tests:absent/unknown/read-only,
  full lifecycle reserved/accepted/partial/filled,retained oldExposure immutability,
  halt не reconcile/reenable. Queries равны прежнемуsnapshot.positions lookup.
- 3warmed A/Bпары,5disposable+3late/fork,fresh state,DIRECT/W2,2048events,10000/s,
  безJFR/transaction timers. Medians1044,83→935,23µs/event,allocations1336832→1228979B/event.
  Elapsed−9,01–11,71%,B/event−8,06–8,14% во всех3парах;критерий принят.
  Исторические absolute times не baseline;variability иsteady-state uncertainty остаются.
- Отдельный post-change JFR:310owner samples,inventory→risk.snapshot callers0
  в CPU/allocation measured analysis. Calculate49%,tracker.copy22% остаютсяhot.
  Sampling не доказательство отсутствия snapshots во всехworkloads/setup.
- 48A/B+8JFR=56valid traces,везде2048sent/completed/fills,прежнийchecksum,потерьнет.
  Проверены48+8authority binaries,699A/B+350JFR manifest entries.
  [Report/raw/JFR](experiments/trading-system/2026-11-13-inventory-step8/README.md).
  Следующий incremental accounting шаг не начат;цель10000/s/<100µs/<1ms не достигнута.

## 13 ноября 2026 — шаг 9: incremental report accounting

- По запросу пользователя inventory шаг закоммиченcae25838,затем Codex реализовал
  report before/after delta. New reservation/LocalNotSent/reconcile/connection/halt
  сохраняютfull calculator;matching/strategy не менялись. Не самостоятельная работа учащегося.
- Immutable changed-order contribution,cell/global/account/instrument scopes готовятся
  доpublication. После successful tracker report commit под темжеrisk monitor обновляются
  существующиеprivate maps entries иAccounting record. Нетcallbacks/unlock между ними;
  VM failures по прежнему внеcontract. Public snapshots detaching immutable maps/values,
  positionExposure immutable retained values. Частыеsnapshot callers могут платитьбольшеcopy
  наread:performance другихworkloads не объявляется улучшенной.
- Дляpreserve original insertion-order position overflow используетсяconservative
  orderCount×maxCum bound(division безoverflow);unsafe илиArithmeticException →full
  prepared preview calculation. Это сохраняет старый prefix rejection дажееслиfinal netfits.
- Build/verifyIsolation/simulationDemo PASS:82tests,failures/errors/skipped0,
  R1–R4 exact replay/oracles ипрежниеhashes PASS. Новые3tests:80orders×4transitions,
  2accounts/2symbols/BUY/SELL сBigInteger reference;pendingReplace reject/fill race/
  reduction;Long.MAX prefix overflow сfinal net3 иатомарным отказом. Retained snapshot
  maps/records проверены. Existing invalid-report/overflow/recovery tests такжеPASS.
- Probe на2048events:6144calculate ops,order states7867392→2630656(2048fullNew+
  4096delta×2snapshots). Tracker.copy2048calls/10481664entries прежние,commit6144/0copies.
  Delta fast path expectedO(1),ноfallback/полныйNew иостальнойpipeline остаютсяgrowing.
- 3warmed A/Bпары безtimers/JFR,по5disposable+3late/fork,fresh state. Medians
  974,63→556,17µs/event,allocations1229123→699513B/event. Во всех3парах
  elapsed−37,83–44,99%,B/event−43,04–43,19%;критерий correctness/counts/allocations принят.
  Этоcurrent-pair result,неsteady-state acceptance инеcumulative speedup разныхсерий.
- Post JFR152owner samples:tracker.copy32%,fullNewcalculate24%,matchingcopy17%,
  strategyledgercopy11%;delta не выделилась отдельнымиsamples,необъявляемzero cost.
  64A/B+probe+8JFR=72valid traces,везде2048sent/completed/fills,прежнийchecksum,потерьнет.
  Проверены64+8authority binaries и702A/B+352JFR manifest entries.
  [Report/raw/JFR/frozen sources](experiments/trading-system/2026-11-13-accounting-step9/README.md).
  СледующийreserveNew path не менялся;цель10000/s/<100µs/<1ms tails не достигнута.

## 13 ноября 2026 — шаг 10: New reservation без tracker copy

- По прямому согласию пользователя Codex реализовал PreparedNew: immutable order,
  journal prefix fork и owner/version validation до публикации двух tracker entries.
  Не считать самостоятельной реализацией учащегося. Risk monitor сохраняет atomic
  check+reserve и happens-before; tracker остаётся single-owner. Полный New accounting,
  account bindings copy, Cancel/Replace и recovery paths сохранены.
- Отказ lifecycle/accounting/portfolio до commit не занимает ID и не публикует
  журнал/reservation. VM failures исключены из прежнего контракта. Прямой on(New)
  и replay используют тот же путь. Preview сохраняет insertion order, detached
  immutable snapshots; scans/full calculator по-прежнему O(n), retention не решён.
- Build/verifyIsolation/simulationDemo PASS, 86 tests без failures/errors/skipped.
  Четыре новых tests: discard/retry/immutable preview/fork/replay, foreign/stale plans
  после Connection/Halt, used Cancel ID, accounting overflow с атомарным отказом
  и retry после release. R1–R4 hashes прежние; JUnit XML сохранены в run directory.
- Probe: tracker.copy 2048→0 calls, 10481664→0 переносимых entries. Calculator
  6144 calls/2630656 states прежний; risk.commit 6144 calls/0 entries прежний.
- Три independent warmed JVM пары (5 disposable +3 late traces/fork), без JFR
  и transaction timers: median fork medians 565,16→388,25 µs/event,
  allocations 698921→503064 B/event. Каждая пара: time −27,59–52,58%,
  allocations −28,02–28,21%. Разброс after 268–404 µs заметный, точную величину
  ускорения не обобщаем. Новое состояние на каждый trace; steady state не доказан.
- Рост остаётся: median first/last window after 155/592 µs/event и171/830 KB/event;
  scheduledFullCycle p99 median≈580 ms. Цель10000/s/<100µs/<1ms не достигнута.
  Все64 traces с прежним checksum;64 authority binaries и706 manifests проверены,
  window elapsed/allocation sums совпадают с whole phase. Before main sources
  побайтово совпали с after шага9. Следующий incremental New accounting не начат.
  [Отчёт, таблицы, raw и frozen sources](experiments/trading-system/2026-11-13-new-tracker-step10/README.md).

## 13 ноября 2026 — шаг 11: incremental New accounting

- По согласию пользователя Codex заменил full New accounting на delta immutable
  order/account-symbol cell/global-account-instrument scopes. Это реализация Codex,
  не самостоятельная работа учащегося. New appended с CumQty=0 сохраняет все signed
  position prefixes; проверенные неотрицательные sums и checked worst arithmetic
  позволяют обойтись без full New fallback. Report boundary fallback сохранён.
- PreparedNew.order() owner/version checked. Общий AccountingChange/helper для
  New и reports готовит значения до publication. Portfolio checks подставляют
  changed scopes без mutation, сохраняют reason/scope order. Commit под прежним
  risk monitor; callbacks/unlock нет, VM allocation failures по-прежнему исключены.
  Snapshots detach maps, values immutable. Bindings всё ещё копируются при New.
  Accounting delta expected O(1), весь New path остаётся growing O(n).
- Build/verifyIsolation/simulationDemo PASS, 90 tests, failures/errors/skipped0,
  R1–R4 прежние hashes. Новые4tests:80roots/2accounts/2symbols сBigInteger full
  oracle для pending Replace/fills/unsent release; exact limits diagnostics на
  3scopes×2limits×existing/newcell с rollback/retry; BUY/SELL exact MAX и cell/
  cross-cell overflow; 2concurrent New shared budget с1approval. PreparedNew stale
  getter проверен. XML и logs сохранены; before main sources равны step10 after.
- На2048events probe calculate entries2630656→10240 (New2622464→2048,
  reports8192 прежние). Calls6144, tracker.copy0 иcommit6144/0 entries прежние.
- Три warmed independent JVM пары (5disposable+3late/fork, fresh business state),
  безJFR/transaction timers: median fork medians406,01→324,69µs/event,
  allocations502215→278843B/event. Во всех парах time−10,03–28,54%,
  allocations−44,15–44,56%; критерий correctness/counts/allocations принят.
- Рост сохраняется: after first/last window126/487µs/event,103/451KB/event;
  scheduledFullCycle p99 median≈436ms. Target10000/s/<100µs/<1ms не достигнут,
  steady state не доказан. 64valid traces с прежним authority checksum;
  64binaries/709manifest entries иwindow totals проверены.
  [Отчёт, таблицы, raw и frozen sources](experiments/trading-system/2026-11-13-new-accounting-step11/README.md).
  Следующие bindings/matching/strategy изменения не начаты; текущие CPU доли
  оставшихся costs в этом шаге не профилировались.

## 13 ноября 2026 — LLT-024.2 History Growth Profiling

- По запросу пользователя последние оптимизации закоммичены daff4a20 отдельно,
  затем Codex создал performance-only harness/diagnostic agent/tests. Это работа
  Codex, не самостоятельная реализация учащегося. Business main sources не менялись.
- Prepared history — N terminal fully filled own orders; активная книга2external
  orders, position0 перед каждой основной точкой. N=0/256/512/1024/2048/4096/8192.
  Setup и полный checker/replay вне timer. Ровно1 New→ACK→fill cycle на fresh state,
  ростN→N+1 явно записан; read-only controls выполняются приN+1 без роста.
  Все14 tracked sizes before/after сохранены. State preparation через реальные
  API, без reflection writes, pruning или изменения команд/checks.
- 3timing JVM×3repeats/size после5disposable histories2048; shuffled size order,
  fixed clock0 для одинаковых gates, Xms256m/Xmx768m, без forced GC/JIT flags.
  Median fork medians:47/84/155/280/362/668/1916µs на cycle;
  allocations27/77/128/230/432/838/1649KB decimal. Это single-command prepared-state
  experiment, не среднее прежнего2048event trace и не offered10k latency experiment.
- Allocation slope197,99B/history-order/cycle (R²≈0,9999998); time slope≈0,219µs
  (R²≈0,968), шум/нелинейные участки значимы. Во всех63 основных samples GC delta0.
  Single-event CPU timer coarse (median0), не интерпретировался как отсутствие CPU.
- Отдельный JDK-only load-time agent считает inclusive/exclusive wall/bytes без
  изменения production source/class files. Pilot hook на record.hashCode создавал
  O(N)observer overhead; pilot сохранён/исключён, исправленный agent-v2 повторил
  только diagnostic runs. Timing JVM без agent не затронуты. Абсолютные stage times
  не являются точными CPU percentages и не смешиваются с timing medians.
- Подтверждены matching.copy historical ID/request sets (~789KB при8192), bindings
  clone вreservePreparedNew (~394KB), ledger.copy (~393KB)+awaiting list growth,
  tracker reconciliation scans11/cycle плюс validateCommand1. Tracker.copy0,
  journal fork3/O(1), full accounting0, risk.snapshot0 вcycle. Book snapshots27
  constant-sized; full risk snapshot controls дорогие, но не текущий hot caller.
- Matching.verify1/cycle обходил2active nodes, cost≈constant; полный system
  checker/BigInteger oracle/journal replay только после measurement. Проверки
  не отключались. Snapshot/status controls отделены; unused scalar-loop return
  values ограничивают интерпретацию его timing, эти числа не доказательство latency.
- GC/JFR отдельно:512cycles с явной history8192..8703, final8704;≈864MB allocated,
  measured wall≈1,043s, pause overlap≈15,30ms. 6pause samples median5,071ms против
  506безpause median1,948ms. Это усиление отдельных stalls; рост есть и безGC,
  всю разницу между группами причинно приписывать GC нельзя.
- Build/isolation/simulationDemo PASS,92tests без failures/errors/skipped,
  R1–R4 прежниеhashes. Новые tests: prepared sizes/growth0/4/16 иexact authority
  equality прежнему W2; exclusive nested allocation counters не double count.
  126authority binaries включаяpilot проверены; sameN даётsameSHA во всехforks.
  105accepted fixed samples +512GC-growth cycles; snapshots/raw/manifests сохранены.
  [Полный отчёт, таблицы, методные timings и JFR](experiments/trading-system/2026-11-13-history-growth/README.md).
  Следующие business optimizations не выполнялись; подтверждённые candidates:
  bindings copy, matching history sets, ledger copy, tracker gates.

## 13 ноября 2026 — шаг 12: New account binding без history clone

- По запросу пользователя Codex реализовал первый независимый P0 patch:
  reservePreparedNew больше не копирует accountsByRoot. Это работа Codex, не
  самостоятельная реализация учащегося. Остальные main sources не менялись.
  Matching, ledger и readiness — отдельные последующие изменения.
- Lifecycle/accounting/portfolio validation и capability/Slot создаются до
  mutation. Затем tracker commit, один private binding put, accounting/reservation
  publication под тем же monitor, без callbacks/unlock/fallible validation.
  VM failures вне прежнего rollback contract. Shared check+reserve/happens-before
  сохранены; put amortizedO(1), resize возможен. Весь New всё ещё growing O(N).
- Build/isolation/simulationDemo PASS,94tests без failures/errors/skipped.
  Два новых tests: unknown-send сохранение A/B exposures/bindings до reconcile
  и последующий Cancel account lookup; concurrent duplicate ID из разных accounts
  с1approval/1duplicate и сохранением winning account. Прежние rollback/retry,
  overflow, shared-budget, not-sent и recovery tests такжеPASS; R1–R4 прежниеhashes.
- 3independent warmed JVM пары безagent/JFR/transactiontimers: median fork medians
  285,01→246,12µs/event, allocations279365→217357B/event. Все пары time−6,28–15,95%,
  allocations−22,07–22,48%. Абсолютные numbers другихсерий не считаютсяbaseline.
  48valid traces×2048sent/completed/fills, потерьнет, прежнийauthority checksum;
  48binaries/726frozen manifest entries иwindow totals проверены.
- Отдельный agent fixed-history A/B: reservePreparedNew при8192 выделяет
  393520→168B (removed393352B), wholecycle1649112→1255944B. 42authority binaries
  совпали дляsameN, размеры14структурN→N+1/activebook2 проверены. Без pruning,
  уменьшенияworkload/отключенияchecks. Instrumented time не подмешан вmain A/B.
- After first/last window109/346µs/event и84/348KB/event: ростостаётся.
  ScheduledFullCycle p99 median≈295ms. Target10000/s/<100µs/<1ms пока не достигнут.
  [Отчёт, tests, таблицы, raw и frozen sources](experiments/trading-system/2026-11-13-new-bindings-step12/README.md).
  Остальные3hotspots в этом шаге не исправлялись; следующийP0 — transactional
  matching state/history sets с сохранением atomic failures/events/replay.

## 13 ноября 2026 — шаг 13: transactional matching history delta

- По запросу пользователя Codex реализовал следующий P0 patch, не коммитя предыдущий
  bindings шаг. Это работа Codex, не самостоятельная реализация учащегося. В before/
  after bindings одинаков; единственный changed main file — MatchingEngine.java.
- State.copy клонирует active book/counters, owner-internal histories использует
  совместно без mutation до commit. RequestKey отложен до commit; candidate New ID
  виден membership invariant через single-ID overlay. Live pending ID всегда0.
  После всехmatching/pricelevels/policy/verify/checkedcounter/result construction
  добавляются0/1ID и1request, затем публикуютсяState/outbox. VM failures исключены
  из прежнего контракта. Active mutations остаютсяdetached, undo log не вводился.
- Historical dedup/namespace/replay/counter/event semantics сохранены, pruningнет.
  Copy O(activebook), history checks/inserts expected/amortizedO(1), resize возможен.
  Single-owner engine/reentrancy и pure/stateless policy контракты прежние; новой
  concurrent guarantee не заявляется. Остальные ledger/readiness hotspots не менялись.
- Build/isolation/simulationDemo PASS,100tests без failures/errors/skipped,
  R1–R4 прежниеhashes. Initial generic assertion compile error исправлена; final
  validation logs сохранены. Шесть новых tests: historical terminalIDs/всеrequestkinds,
  participant namespaces; ProRata overflow послепервогоprice fill дляNew/Replace;
  aggregate overflow; latepolicythrow/invalidplan; finalbatchcounteroverflow;
  boundedoutbox/partialpublicationretry. Обаsets+4counters+book+outbox проверяются
  до/послеfailure; retry идентичнымиID/request даётexact controlevents/trades/priority.
- 3independent warmed W2 pairs безagent/JFR/transactiontimers: median fork medians
  245,67→206,65µs/event, allocations217752→94471B/event. Во всехпарах time−5,97–19,24%,
  allocations−55,61–56,69%; timing разбросafter198–260µs заметный, точныйgainнеобобщаем.
  48traces с2048sent/completed/fills, потерьнет, прежнийchecksum;48authority binaries/
  727manifest entries/window sums проверены. Target<100µs/<1ms/10000/s не достигнут.
- Отдельнаяagent history проверка0..8192: State.copy after ровно1864B приactivebook2
  во всехточках;before2304→788800B. При8192 wholecycle1255712→468832B,
  removedmethod786936B. 42authority binaries/14state-size countersN→N+1 совпали;
  usedIds/requests сохраняютвсюhistoryN+2. Вafter ledgercopy393456B, Newreserve168B,
  reconciliation11scans+validate1 остаются. Диагностическиеtimings не смешиваются сA/B.
  [Отчёт/tests/raw/frozen sources](experiments/trading-system/2026-11-13-matching-history-step13/README.md).
  СледующийP1 — StrategyLedger delta cpreservedmarkouts, затем readiness.

## 13 ноября 2026 — шаг 14: prepared StrategyLedger fill

- По запросу пользователя Codex реализовал следующий P1, не коммитя предыдущие
  patches. Работа Codex, не самостоятельная реализация учащегося. Main diff только
  StrategyLedger/QuoteManager, before равен aftermatching-step13.
- Immutable Totals и owner/before-identity PreparedFill рассчитываются до gateway
  event. После success/position agreement commit добавляет1fill и1pendingmarkout,
  публикуетTotals. Duplicate no-op, conflict/stale/foreign отклоняются. Checked
  arithmetic/order иfail-closed mismatch behaviour прежние; нового cross-component
  rollback successful risk нет, VM failures исключены. Market/recovery сохраняютcopy.
- Pending markouts не pruning: все живут до следующегоsuccessful onMarket, учитываются
  поfill events, очищаются одинраз. Copy сохраняет independent maps/list, immutable
  Totals shared. W3/market path speedup не заявляется. Fill expected/amortizedO(1),
  HashMap/ArrayList resize иretainedheapgrowth остаются.
- Build/isolation/simulationDemo PASS,108tests без failures/errors/skipped,
  R1–R4 прежниеhashes.8новыхtests:discard/stale/foreign/dedup/fork;1200mixedfills
  сindependent BigIntegercash/position/MTM+pendingmodel;64markouts/lifetime;
  latefill/marketoverflow;integrationriskreject/conflict/pre-riskarithmeticfailure/
  failed-valid-repeatedrecovery. XML иvalidationlog сохранены.
- 3independent warmed JVM pairs безagent/JFR/transactiontimers: median fork medians
  241,51→206,48µs/event, allocations94143→26689B/event. Пары time−2,21–31,39%,
  allocations−70,33–73,29%. Timingnoise значимый: прошлые207µs не являютсяbaseline
  текущих206µs. Lastwindow after345µs противbefore242µs хуже; причина отдельно
  не установлена, CPU/historydegradation не объявляем устранённой.
- 48validW2traces×2048sent/completed/fills с прежнимSHA,потерьнет;
  48binaries/732manifest entries/window sums проверены. Scheduledp99 median≈219ms,
  target10000/s/<100µs/<1ms не достигнут. Первое≈100µswindow может включатьpacing,
  не доказываетheadroom/steady state.
- Отдельныйagent fixedhistory0..8192:ledger.copy1→0; при8192 copy393456→0B,
  fillupdate49304→192B,wholecycle468776→26056B.42authority binaries/14sizesN→N+1
  совпали, pendingmarkoutsпотерьнет. Resize не исключён. Readiness11scans+validate1
  остаются. [Report/tests/raw/frozen sources](experiments/trading-system/2026-11-13-ledger-step14/README.md).
  Следующий отдельныйP1 — incremental unresolved/readiness со всеми lifecycle/
  reconnect/reconciliation checks. Market/recoverycopy остаютсязаscope.

## 13 ноября 2026 — шаг 15: incremental unresolved/readiness count

- По запросу пользователя Codex реализовал последний из4выделенныхhotspots.
  Не самостоятельная работа учащегося; предыдущие patches не коммитились.
  Main diff толькоOrderLifecycleTracker. unresolvedOrders точно считает recovery
  flags включаяterminal; pending action сампо себе неflag. Single-order putOrder
  обновляетdelta до/послеpublication, copy переноситcount, rareHalt/Disconnect
  сохраняютbulk replacement иfullrecount. Healthy queries/validate O(1), rarepathsO(N).
- Ready по-прежнему !connected||halted||count!=0; Resume/command guard сохраняют
  прежниеpredicates, gatewaykill/mismatch/freshness/authorizedreset не обходятся.
  Single-owner иriskmonitor/happens-before прежние, extraatomic/volatilecacheнет.
  Counterboundedbyorders.size, checkedintdelta не создаёт newvalid-stateoverflow.
- Build/isolation/simulationDemo PASS,113tests без failures/errors/skipped,
  R1–R4 прежниеhashes.5новыхtests:180mixedchains сindependentflagfullscan послекаждого
  transition+copy/replay;bulkterminal/pending/unsent count3/5 иpartialauthority;
  fillwhiledisconnected неочищаетflag;stale/foreign/rejectedauthority;candidateResume
  затемriskaccountingoverflow не публикуетfalselyready. Все113tests валидацийPASS.
- Отдельные3warmedindependent JVM пары дляpaced10k иunpaced0,5disposable+3late/fork,
  freshstate,безagent/JFR/timers. Unpaced median fork medians190,23→22,27µs/event,
  парыtime−87,30–90,22%. First/lastwindows after23,58/21,90µs вместо45,64/328,83.
  Этоfinitecapacity,неsustainedthroughput/доказательствоlongrunacceptance.
- Paced elapsed/count198,66→99,98µs — теперьpacingfloor100µs, не истиннаяprocessing
  cost. Scheduledp99median197,13→1,31ms, goal<1ms не достигнут. Numeric targets
  сохранены;отдельныйrate0контроль теперь явноописан дляprocessingheadroom.
- Allocations unpaced25,2→26,6KB (пары+1–8%,причинанебольшогосдвигаотдельнонеустановлена),
  paced25,3→37,0KB/forkmedian с большимразбросом. ПослеA/B отдельныйafterJFR подтвердил
  BenchmarkRunner.run:192 methodreference lambda вdue-timepollingloop:≈43,19%late
  sampledallocationweight. Этоharnesshotspot,неточнаядоляbytesA/B;вэтомpatchloopнеправился.
  CPU9samplesнедостаточнодлядолей. Следующийmeasurementpatch—cachedresponseconsumer,
  затемpacedtails/allocationsиlongerrun. НеобъявлятьотсутствиеGC/OSrisks.
- Historyagent0..8192:11queries+1validate calls прежние,при8192 sums380500/73200ns→
  300/600ns (instrumentedwall/quantization,неточныйCPU);recount0healthy. 14sizes и42
  authority binariesсовпали. Scheduled48+unpaced48+JFR8validtraces×2048sent/completed/
  fillsбезпотерь;96+42+8=146authorityfiles,737A/B+369JFRmanifestentries проверены.
  [Полный отчёт/raw/tests](experiments/trading-system/2026-11-13-readiness-step15/README.md).
  Общаяцельнепринята:длительность/memorybudget иtailstabilityещёнужнопроверить.

## 13 ноября 2026 — LLT-024.2: финальный committed-source run

- По прямому запросу пользователя Codex разделил изменения на commits 3522a58f и a325552b,
  затем выполнил clean build и финальные измерения. Это работа Codex, не самостоятельная реализация учащегося.
- 754 test executions, 0 failures/errors/skipped; R1–R4 hashes прежние. Все 48 traces
  прошли correctness без потерь, 48 authority binaries идентичны, 369 manifest entries проверены.
- DIRECT/W2/CAPACITY: 3 JVM × (5 prewarm + 3 late traces), 50000 events + 256 local warmup,
  отдельно scheduled 10000/s и unpaced. Runtime/harness sources после коммитов не менялись.
- Unpaced mean 17,40 мкс/event; scheduled p99 6,84 мс (5,23–9,26), цель <1 мс провалена
  во всех девяти late traces. Paced elapsed/count около 100 мкс включает ожидание rate.
- Reset между traces; это не непрерывные 45 секунд. История сохраняется, bounded memory
  не доказана. GC reported time не равен pause histogram; финальный run без JFR.
- Следующий предложенный отдельный шаг: cached response consumer в polling loop harness,
  затем точный повтор серий. Причина всех tails пока не установлена.
- [Отчёт и raw results](experiments/trading-system/2026-11-13-final-a325552b/report.md).

## 13 ноября 2026 — LLT-025.1: Trading Engine Runtime & State Ownership

- По прямому запросу пользователя Codex реализовал standalone TradingEngineMain внутри
  прежнего trading-system. Это работа Codex, не самостоятельная реализация учащегося.
- Три owner threads: trading state, existing exchange/matching, disk journal. Клиентские
  компоненты private у reducer; Thread identity проверяется до state access/mutation.
- Independent object-payload SPSC/MPSC ports сохраняют JMM publication/reuse protocol labs,
  не создают dependency на labs/performance. Существующие locks/checks не удалялись.
- Startup/restart RECOVERING, market sync + own reconciliation + отдельная authorization.
  Gap/execution loss/UNKNOWN закрывают dispatch. Kill/stop обходят переполненный control queue.
- UNKNOWN test выявил, что halted tracker нельзя кормить обычными reports: runtime теперь
  явно buffer-ит их через pauseOwnReports до reconciliation, не освобождая pending risk.
- Journal writer получает immutable sequenced inputs/outcomes; replay использует тот же
  reducer. CRC/torn-tail detection и CREATE_NEW защищают от молчаливого overwrite; unclean
  live resume отклоняется. Clean simulator restart сохраняет unresolved commitments.
- Реальный threaded demo: position4, cash−79984 half-tick*share, fills1, outstandingNotional0,
  unresolved=[], feed gap/recovery и authorized ACTIVE пройдены, full replay совпал.
- 17 специализированных runtime/queue tests; полный clean build и прежние suites —
  [verification](experiments/trading-system/2026-11-13-engine-runtime/verification.md).
- Ограничения: async journal без fsync-before-send/exactly-once; histories/recovery payload
  не ограничены общим memory budget; только synthetic exchange, authorization демонстрационная.
  Оптимизации/JMH не запускались. Следующий этап требует отдельного согласования.

## 14 ноября 2026 — LLT-025.1: packages по ответственности

- По запросу пользователя Codex перенёс runtime из simulation в org.hft.engine,
  CLI — в org.hft.engine.cli, очереди — в org.hft.concurrent; tests следуют packages.
- Reducer, события и journal/replay остаются package-private внутри engine.
  EngineReplay предоставляет immutable diagnostics для CLI. Mutable state simulator
  доступен runtime только через SimulationRuntimeAdapter; book/risk/quotes/tracker не выдаются.
- Journal v1 теперь использует прежние schema type names независимо от Java package.
  Golden fixture до переноса проверяет replay/checksum и byte-identical re-encoding.
  R1–R4 hashes сохранены; бизнес-логика и ownership contracts не менялись.
- Новых Gradle modules/dependencies нет. Старые run reports и manifests не переписывались.
- [Карта packages и проверки](architecture/trading-engine-packages.md).

## 14 ноября 2026 — LLT-025.1: новое Netty multi-instrument ТЗ

- По прямому запросу пользователя Codex реализовал новый основной runtime: одна JVM,
  один NioEventLoopGroup(1), независимые L2 contexts, Binance public WSS/HTTPS и SHADOW
  через существующую InventoryAwareStrategy. Это реализация Codex, не самостоятельная работа учащегося.
- FIXTURE_REPLAY по умолчанию, LIVE_READ_ONLY включается явно. Новых queues нет; старый
  queued runtime сохранён explicit --mode=simulation и продолжает использовать existing MatchingEngine.
- Fixed-point metadata, atomic L2 SET/delete, U/u snapshot bootstrap, generation guards,
  bounded buffer/retries/timeouts и freshness проверены. Duplicate traffic не освежает active market;
  stale SHADOW подавляется даже до periodic task. Replay chunks по64 не монополизируют owner.
- Main теперь использует разрешённые новым ТЗ Netty4.2.20.Final/Jackson2.20.2. Domain остаётся
  JDK-only, modules/source ownership не менялись. Roadmap v1.0 не редактировался.
- Полный clean build:812 test executions,0 failures/errors/skipped. Это754 прежних +18
  предыдущего runtime/refactor +40 новых tests. R1–R4 hashes сохранены. JMH не запускался.
- Установленный offline demo прошёл точные L2/sequence assertions для трёх symbols и recovery BTC;
  финальные IDs106/103/103, book checksum eea459784dbf45c7952773b75a4a12ee523f4b26340c8bc20447c911350f75c3.
- LIVE smoke не прошёл: TLS/WSS и exchangeInfo успешны, depth responses частичные и timeout;
  ready/SHADOW не открываются. Local TLS+64KB+parallel HTTP/WSS tests проходят. Пользователь сообщил
  о переключении VPN; fresh-process повтор также не синхронизировал книги. Причина не установлена,
  сетевой фактор не объявляется доказанным. Лабораторная пока не закрыта по LIVE acceptance.
- [ТЗ/архитектура/inspection](experiments/trading-system/2026-11-14-netty-runtime/README.md),
  [verification и raw logs](experiments/trading-system/2026-11-14-netty-runtime/verification.md).

## Шаблон следующей записи

- Topic / task ID:
- Theory & primary sources:
- What I understood:
- Design alternatives and why:
- What I personally implemented:
- Tests / invariants / edge cases:
- What I actually measured:
- Failure modes and limitations:
- Review notes:
- Next learning step:

## 14 ноября 2026 — LLT-025.2: Coinbase L3, venue adapters и paper execution

- Topic / task ID: продолжение LLT-025.1 по новому прямому запросу на реализацию;
  сохранить Binance L2, выбрать одну venue через config, добавить Coinbase L3 и local paper pipeline.
- Theory / sources: Coinbase FULL channel + REST level3, текущая WebSocket authentication,
  Exchange HMAC key/secret/passphrase; ссылки и точные run evidence в
  docs/experiments/trading-system/2026-11-14-paper-runtime/README.md.
- Реализацию писал Codex, не считать самостоятельной работой учащегося.
- Переиспользованы OrderBook/L2Projection, InventoryAwareStrategy/QuoteManager,
  shared PreTradeRiskManager/GatewayControl, OrderLifecycleTracker/ExecutionJournal/StrategyLedger,
  MatchingEngine FIFO/Pro-Rata. Paper state отделён от authoritative public books.
- Добавлены exact tick/lot→quote currency conversion, symbol-scoped quote isolation,
  bounded paper event dispatch, conservative consumed-liquidity ledger, fail-closed recovery/reset.
  Domain locks/checks сохранены, default old QuoteManager constructor не меняет semantics.
- Tests:37 новых, полный clean build849 tests PASS; R1–R4 hashes неизменны, exact replay/oracles PASS.
  Standalone fixtures Coinbase/Binance × FIFO/PRO_RATA проходят S1–S5 с independent accounting oracle.
- Реальный Coinbase WSS ответил, что FULL/L3 требует authentication. Пользователь разрешил key
  только для market data; signer готов и проверен offline. Ключа пока нет, authenticated LIVE
  не проверен, успешную live-приёмку не заявлять. Real order-entry отсутствует.
- Ограничения: zero fees/slippage, initial positions0, in-memory paper state,
  conservative immediate execution и bounded JSON parse; simulated PnL не реальная доходность.
- JMH/tuning не выполнялись; следующий этап без согласия пользователя не начинать.

## 14 ноября 2026 — Bybit Spot adapter к LLT-025.2

- Прямой запрос пользователя: добавить ещё Bybit, сохранить configurable one-venue runtime.
- Реализацию писал Codex; не считать самостоятельной работой учащегося.
- Bybit public full orderbook — L2, не L3. Exact REST/WS (seq,u) anchor, consecutive u,
  nonconsecutive seq, generation guards, bounded buffer/retries/64-event replay, fresh metadata
  при rebootstrap, opt-in JSON heartbeat20s. Public Spot USDT, API keys не требуются.
- Один прежний owner EventLoop и paper pipeline, без новых dependencies/modules/queues/threads.
- Live paper выявил initial empty-book gate bug: исправлен, отдельный regression test;
  после настоящего gap authorized reset по-прежнему обязателен. Scale change существующего
  paper state приводит к halt/explicit restart, без переинтерпретации старого accounting.
- Tests:14 новых Bybit +2 paper regressions; весь clean build865 tests PASS, failures/errors/skipped0.
  S1–S5 для всех3 venues ×2 matching policies проходят exact replay/independent accounting.
  R1–R4 hashes сохранены, exact replay/oracles PASS; JMH/tuning не проводились.
- Реальные Bybit LIVE_SHADOW и LIVE_PAPER: BTCUSDT/ETHUSDT SYNCED, ACTIVE, quotes;
  passive simulated fills0, shutdown reserved0/unresolved[], oracleAgrees=true.
- Raw evidence/config/policies: docs/experiments/trading-system/2026-11-14-bybit-runtime/README.md.
- Ограничения: агрегированный depth-limited snapshot, без RPI/queue-position/real orders;
  live paper PnL не является реальной доходностью. Coinbase live всё ещё требует отдельного ключа.
