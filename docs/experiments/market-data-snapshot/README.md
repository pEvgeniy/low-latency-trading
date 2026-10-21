# LLT-004.3 — Safe Publication

21 октября 2026. MarketDataSnapshotExperiment реализован Codex по прямому запросу пользователя;
это не самостоятельная работа учащегося.

## Контракт и запуск

Один Producer публикует 1 000 000 обновлений, bid от 1 до 1 000 000, ask = bid + 1.
Один Consumer непрерывно читает данные и считает нарушения этого инварианта.
Начальная котировка (0,1) тоже корректна и включается в Reads.
Варианты выполняются последовательно, у каждого два долгоживущих platform threads:

- SeparateFields: volatile long bid и volatile long ask; Producer пишет bid, затем ask;
  Consumer читает bid, затем ask, по одному разу в локальные переменные.
- ImmutableSnapshot: volatile Quote current; Quote — record с final long bid/ask,
  проверкой инварианта в конструкторе и без утечки this. Каждое обновление создаёт новый Quote.
  Consumer ровно один раз читает current в локальную ссылку, затем оба поля этого объекта.

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :trading-orderbook:marketDataSnapshot --console=plain
```

Необязательный параметр `-PmarketDataSnapshotUpdates=1000000` — положительный int.
Исходник находится в source set experiments. Test/build не запускают эксперимент;
новых dependencies и модулей нет. Отчёт и окружение перезаписываются в
`trading-orderbook/build/reports/market-data-snapshot/`. Полный сохранённый прогон — рядом с этим README.

## Синхронизация и завершение

State создаётся до Thread.start(), что публикует начальные данные обоим workers.
Consumer проверяет начальную котировку и один раз открывает CountDownLatch.
Producer ждёт только этот стартовый сигнал; дальше нет ожидания Consumer на каждом update.
Нет barriers, locks, sleep/yield и logging между обновлениями или между чтениями котировки.
Планировщик не обязан обеспечивать определённое число чтений во время обновлений.

После последнего обновления Producer устанавливает volatile done=true. Consumer проверяет
done в условии цикла; это сигнал завершения всей серии, не handshake на update.
Чтение done=false не публикует будущие updates. Consumer может пропускать котировки
и читать одну многократно; Reads не обязано совпадать с updates. Отдельной проверки
каждой опубликованной котировки и доставки всех обновлений контракт не требует.

Счётчики локальны Consumer и передаются coordinator через успешный join. Producer отмечает
число завершённых updates, coordinator после join проверяет его и конечную согласованность.
Ожидание каждого worker ограничено 30 секундами; timeout/исключение — ошибка запуска,
успешный results.txt в этом случае не создаётся. Cleanup выставляет done, прерывает threads
и выполняет bounded join. Workers daemon; Producer не опрашивает interrupt на каждом update,
поэтому при аварии может закончить ограниченный цикл уже после cleanup timeout.

## Результат полного прогона

```text
LLT-004.3 — Safe Publication

Separate volatile fields:
  Reads: 3210018
  Inconsistent snapshots: 19328

Immutable volatile snapshot:
  Reads: 16145122
  Inconsistent snapshots: 0
```

OpenJDK21+35-2513 / Oracle Corporation, Windows11 10.0, amd64, availableProcessors=20.
Команда проверки: `./gradlew.bat clean build :trading-orderbook:marketDataSnapshot --console=plain`.
Clean build и 96 JUnit tests прошли; затем выполнен эксперимент. Дополнительные проверки:
один update на вариант прошёл; updates=0 отклонён. Принудительный timeout не инъецировался.

Два volatile long обеспечивают видимость и атомарность каждого long по отдельности,
но не атомарность пары: допустим bid новой котировки вместе с ask предыдущей либо наоборот.
Для нарушения достаточно обычного interleaving, аппаратное переупорядочивание не требуется.
Ноль нарушений для этого варианта тоже допустим.

При volatile Quote запись ссылки публикует полностью созданный объект; Consumer,
прочитавший эту ссылку, получает соответствующие записи полей через happens-before.
Локальная ссылка удерживает один immutable объект на всю проверку, поэтому инвариант
сохраняется при любом корректном выполнении. Два независимых обращения к current
для bid и ask снова позволили бы смешать разные объекты.

## Если current сделать обычным полем

Нужно разделять согласованность объекта и видимость обновлений ссылки.
При корректном конструировании без утечки this специальные гарантии final fields
сохраняют значения bid/ask у полученного Quote даже при data race на ссылке current.
Если Consumer получил объект и сохранил ссылку локально, его инвариант останется верным.
Начальная ссылка в этом harness дополнительно опубликована через Thread.start().

Но запись и чтение обычного current во время работы не упорядочены happens-before:
Consumer не обязан видеть новые публикации и может продолжать читать старый Quote.
Поэтому ноль Inconsistent snapshots не докажет корректность механизма публикации обновлений.
Final не заменяет volatile для этой цели. В данном harness завершение отдельно задаёт
volatile done: его чтение true публикует предшествующие записи Producer для последующих
действий Consumer, но Consumer после этого уже выходит из цикла. Это не обеспечивает
видимость всех промежуточных обновлений. Даже volatile current не гарантирует доставку
каждой котировки или ограничение времени обнаружения нового значения.

## Ограничения и сложность

Это проверка consistency, не performance benchmark. Reads и частоты зависят от scheduler,
JIT, CPU и allocation/GC. Числа Reads двух вариантов не доказывают преимущество в скорости.
Producer делает O(U) updates, Consumer O(R) проверок; каждый publish/read O(1).
Отдельные поля не создают Quote на update; snapshot создаёт U immutable Quote на уровне
исходного кода. Объём allocations за запуск O(U), конкретный GC/live heap здесь не измерен.
Shared state и счётчики O(1), историю котировок Consumer не хранит.

Первичные источники:

- [JLS21 §17.4.5 — happens-before, volatile и Thread.start/join](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
- [JLS21 §17.5 — специальные гарантии final fields](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.5).
- [JLS21 §17.7 — атомарность volatile long](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.7).
