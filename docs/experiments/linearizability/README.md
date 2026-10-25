# LLT-008.1 — Linearizability Checker

Дата: 25 октября 2026. Реализация Codex по прямому запросу пользователя;
не считать самостоятельной реализацией учащегося.

## Запуск

```powershell
$env:JAVA_HOME = 'C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat :trading-orderbook:testLinearizability --console=plain
.\gradlew.bat clean build --console=plain
```

Тесты входят в `check`/`build`; benchmarks не запускаются. Для повторного исполнения
при актуальном Gradle cache добавить `--rerun-tasks` к первой команде.
XML и HTML: `trading-orderbook/build/test-results/testLinearizability/` и
`trading-orderbook/build/reports/tests/testLinearizability/`.
Весь checker и recorder находятся в отдельном test source set `linearizabilityTest`,
пакет `org.hft.experiments.linearizability`. Новых библиотек нет.

## Контракт и поиск

Начальное состояние — пустой стек. История содержит только нормально завершившиеся
операции, не более десяти. `PUSH`: ненулевой `argument`, `result=null` обозначает
нормальное void completion. `POP`: `argument=null`, `result=null` означает empty.
Значения payload могут быть любыми `long`, включая ноль и отрицательные числа.
Исключения и незавершённые вызовы не моделируются. В примере с пересечением push/pop
push завершается позже pop, но его response обязательно присутствует в истории.

ID положительны и уникальны; threadId неотрицателен. Границы положительны, уникальны
во всей истории и `invocationOrder < responseOrder`. Один поток выполняет вызовы
последовательно. Некорректная структура истории вызывает исключение; `false` означает
отсутствие линеаризации структурно допустимой истории. Порядок элементов входного
списка значения не имеет. Пустая история линеаризуема.

1. Для каждой операции вычисляются predecessors: `A.responseOrder < B.invocationOrder`
   требует поставить A перед B. Пересекающиеся операции могут идти в любом порядке.
2. DFS выбирает ещё не использованную операцию, все predecessors которой уже выбраны.
3. На копии `SequentialStackModel` применяется операция. POP сравнивает вершину
   с записанным результатом через value equality до изменения модели.
4. Несовпадение отсекает ветку. Успешный шаг помечает операцию использованной и
   продолжает DFS. При возврате отметка снимается, модель родителя остаётся прежней.
5. Только префикс длиной ровно N означает успех: каждая операция включена один раз.

Любая найденная последовательность сохраняет real-time order и воспроизводит результаты.
Обратно, следующий элемент любой допустимой линеаризации доступен среди кандидатов DFS;
поэтому полный перебор не пропускает её. Это довод для алгоритма на заданной истории,
а не доказательство реализации Treiber Stack для всех возможных исполнений.

Preprocessing O(N²), поиск в худшем случае factorial, консервативная верхняя оценка
O(N² · N!) времени. Живая память O(N²): матрица predecessors и копии моделей вдоль
DFS глубиной N. Суммарные allocations зависят от числа рассмотренных ветвей.
Memoization не используется. Checker не хранит shared mutable state и допускает
независимые параллельные вызовы при стабильных входных списках; модель thread-confined.

## Детерминированные проверки

17 историй: 10 valid и 7 invalid. Каждая также проверена с обратным порядком входного
списка. Есть все случаи задания, empty history/pop, обычный LIFO, duplicate payloads,
повторное получение одного элемента, выдуманное значение, empty после завершённого push,
запрет потребления будущего push, крайние long values и границы времени.

Ключевой тест backtracking: два overlapping push(10)/push(20), затем последовательно
pop→10 и pop→20. Первый кандидат DFS ставит push(10) раньше push(20), и дальнейший pop
не совпадает. Только возврат к предыдущему состоянию и перестановка push дают успех.
Отдельно проверены copy isolation, неизменность модели после несовпадения, malformed
histories и лимит 10/11 операций.

## Реальные истории и happens-before

Recorder использует существующий `StampedTreiberStack` через public push/pop.
Для каждой истории создаётся новый пустой стек, для каждого push — свежий `Node`.
Его string payload переводится в Long вне границ вызова. Стек, Node и PopProbe
не изменялись; внутренние probes не вызываются recorder.

Три долгоживущих worker threads выполняют по два случайно выбранных push/pop на
историю. Seed `20261025 + iteration * 31`, отдельный SplittableRandom на поток.
Перед invocation случайно выполняется yield, parkNanos(1..20000) либо ничего.
Старт разрешается CountDownLatch; барьеров между отдельными операциями нет.
Seed воспроизводит выбор операций и задержек, но не расписание ОС.

Глобальный AtomicLong нумерует invocation непосредственно перед вызовом и response
непосредственно после возврата. Payload и тип готовятся до invocation, HistoryOperation
создаётся после response. У каждого worker собственный ArrayList; основной поток
объединяет их после Future.get. Согласно [Future, Java 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html),
действия worker happen-before действия после соответствующего get.
[AtomicLong.incrementAndGet](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicLong.html#incrementAndGet())
атомарно выдаёт порядковые номера. Recorder добавляет синхронизацию и влияет на расписание;
полученный результат относится к записанным интервалам.

Есть timeout ожидания histories и завершения workers; ошибка worker или timeout проваливают
тест. При нелинеаризуемости assertion выводит seed и полную историю.
Проверка использует только наблюдаемые результаты: позиции CAS checker не известны.
У успешного push/непустого pop точка линеаризации — успешный CAS, у пустого pop —
чтение пустой вершины. Fresh nodes не исследуют ABA при reuse; wrap-around stamp
и progress guarantees также не проверяются. Предыдущий ABA experiment сохраняется отдельно.

## Локальный результат

OpenJDK 21+35, Windows amd64, Gradle Wrapper 9.6.0. Targeted suite и полный
`clean build` прошли успешно. [Сохранённый JUnit XML с summary](raw/checker-tests.xml).

```yaml
LLT-008.1 — Linearizability Checker:
  Deterministic histories:
    Valid histories accepted: 10
    Invalid histories rejected: 7
  Treiber Stack:
    Implementation: StampedTreiberStack
    Threads: 3
    Operations per history: 6
    Histories checked: 1000
    Linearizable: 1000
    Non-linearizable: 0
  Checker:
    Backtracking implemented: yes
    Real-time order preserved: yes
    Sequential reference model: yes
```

Дополнительно прошли 20 историй по 10 операций на двух потоках. Полный suite содержит
22 JUnit executions (17 parameterized histories и 5 дополнительных тестов).
Локальных latency/throughput измерений нет. Результат не доказывает корректность стека
для всех расписаний или полноту покрытия Java Memory Model. Lincheck/JCStress не подключались;
следующее упражнение отдельно согласуется.
