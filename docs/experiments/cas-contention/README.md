# LLT-006.1 — CAS Counter Under Contention

Реализовано Codex по прямому запросу пользователя 22 октября 2026.
Изолированный `experiments` source set; domain OrderBook не менялся, новых dependencies нет.

## Контракт и correctness

- `CasCounter`: volatile long, повторяет `getVolatile` + `compareAndSet(current, current + 1)`.
  Успешный strong CAS — linearization point. При провале заново читает значение.
- `AtomicCounter`: `AtomicLong.getAndIncrement()`; возвращаемое старое значение не используется.
- `AdderCounter`: `LongAdder.increment()`, итоговый `sum()` только после завершения writers.
- Все счётчики начинаются с нуля. `increment()` возвращает число неуспешных CAS
  **этого вызова**, для Atomic/Adder — служебный 0, а не наблюдение их внутренних retries.
  Worker складывает retries в локальный primitive long и один раз публикует итог.
  Дополнительного shared atomic counter для статистики нет.
- Thread-safe updates; у CAS/Atomic чтение атомарно, у Adder concurrent sum не snapshot.
  Overflow long следует Java wraparound; фиксированный workload далёк от границы.
- Start публикует подготовленные ссылки; start latch выпускает всех готовых writers
  через один gate. Это не обещает одновременного исполнения на CPU: планирует OS.
  Завершение `done.await()` публикует результаты; затем `join()` каждого worker создаёт
  happens-before для всех его действий перед окончательным чтением counter/retries.
- CAS: число попыток не ограничено, нет гарантии fairness/wait-freedom отдельного writer;
  одна попытка O(1). Atomic/Adder API не обещает постоянное время под contention.
  Adder sum проходит по cells; дополнительная память зависит от числа cells.

8 JUnit cases: ноль/последовательные increments, отсутствие lost updates на 1/2/4/8
writers для всех вариантов, передача исключения worker, отклонение нулевой нагрузки.
CAS без конкуренции обязан иметь 0 failures; положительные failures при конкуренции
не требуются тестом, поскольку scheduling может фактически сериализовать writers.
Эти stress tests дополняют JMM reasoning, не являются формальным доказательством.

## Эксперимент

Гипотеза: общий CAS location ограничивает масштабирование; striped LongAdder может
дать больше throughput при нескольких writers. CAS-loop дополнительно платит за
подсчёт retries. Подтверждение — воспроизводимые fork rates; большой разброс или
отсутствие выигрыша исключает утверждение об устойчивом ускорении.

Всего 36 JVM, запускаются **последовательно**, порядок фиксированно перемешан seed20261022:
3 counters × 4 thread counts × 3 forks. Каждый fork имеет один counter type,
3 warmup + 5 measurements, каждый writer всегда делает **2 000 000** increments.
Каждый trial использует новый нулевой counter, в том числе новые LongAdder cells.
Измерение поэтому включает начальное развитие stripes; это fixed-work workload,
не гарантированный steady-state benchmark с заранее стабилизированным layout.

В таймер входят start-gate release, scheduling, increments, одна публикация retries
на worker и завершение done gate. Создание counter/threads/latches, готовность workers,
join и проверка final value — вне таймера. Coordinator ждёт, writers — platform threads
без affinity. На каждой операции нет logging, коллекций, boxing и явного `new`.
LongAdder может выделять/расширять внутренние cells; GC/allocation profiler не запускался,
zero-allocation всей JVM не заявляется. Часы читаются дважды на trial.

Каждый trial, включая warmup, проверяет `value == threads * 2_000_000`.
Ошибки workers прерывают suite; timeout trial60s, whole fork180s; нет успешного summary
при частичном выполнении. Отдельный каталог не должен существовать до запуска.

Throughput = `total increments * 1e9 / elapsedNanos`, ops/s всей группы writers.
Summary — median трёх fork medians (каждая по пяти measurement trials), также min/max
fork medians. Failed CAS — **сумма за 15 measured trials** для соответствующего числа
потоков, warmup исключён. Final value — проверяемый итог **каждого** trial, не сумма trials.
Все elapsed times/retries/final values сохранены в CSV, включая warmup.

## Воспроизведение

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-orderbook:casContention `
  '-PcasContentionOutputDir=docs/benchmarks/NEW-cas-contention' --console=plain
```

Не запускать тесты и другие нагрузки параллельно с benchmark.
Default output: `trading-orderbook/build/reports/cas-contention`; для повторения указать
новый каталог. Итог появляется в `results.yaml` только после всех 36 successful forks.

## Источники

- [Java21 VarHandle: strong CAS и memory effects](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
- [Java21 LongAdder: dynamic cells и non-atomic sum](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/LongAdder.html).
- [JLS17.4.5: start/join happens-before](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).

Результаты текущей машины: [raw и summary](../../benchmarks/2026-10-22-cas-contention/results.yaml).

## Локальный результат 22 октября 2026

Windows11/amd64, Oracle OpenJDK21+35-2513, G1,20 logical processors.
CPU identifier: Intel64 Family6 Model183 Stepping1; предыдущая topology-диагностика
этой машины определила i5-13600KF (14 cores/20 LP), здесь topology заново не снималась.
Affinity, частоты, температура, hardware counters и RAM не измерялись.
Gradle9.6.0, worker JVM args `[]`, специальных GC/heap/JIT flags нет.
Исходный commit `b5acad682892b4bf495147e0685ff157a7ee381c` + добавленные файлы упражнения;
[SHA256 исходников запуска](../../benchmarks/2026-10-22-cas-contention/source-sha256.txt).

| Writers | CAS, млн ops/s | Atomic, млн ops/s | Adder, млн ops/s | Failed CAS за 15 trials |
|---|---:|---:|---:|---:|
| 1 | 156.293 | 278.420 | 156.866 | 0 |
| 2 | 62.771 | 80.511 | 309.475 | 15 346 046 |
| 4 | 54.906 | 66.993 | 614.661 | 30 823 268 |
| 8 | 49.417 | 70.116 | 1 050.634 | 105 406 514 |

36 successful forks,288 successful trials:108 warmup +180 measured.
Final values каждого trial:2/4/8/16 млн соответственно; проверены **все**, не только
последний trial каждого fork. У CAS8 за15 measured trials240 млн успешных increments
и105406514 failures, около0.439 failed CAS на успешный increment.

Факт: на этой машине CAS/Atomic теряют aggregate throughput после перехода от одного
writer к нескольким; Adder растёт с числом writers. При одном writer Atomic быстрее
остальных. CAS-loop включает дополнительный retry accounting, поэтому сравнение
не изолирует стоимость instruction CAS против getAndIncrement.

Разброс fork medians Atomic2:70.071–125.989 млн ops/s; CAS2:54.352–68.449;
Adder8:1012.549–1068.719. Три forks — небольшой набор, confidence intervals не вычислены.
Короткий fixed-work warmup, JIT, OS scheduling, hybrid/SMT placement и внешняя нагрузка
могут влиять на числа; timing не доказывает конкретную hardware-причину.
Это component throughput без affinity, не latency книги и не универсальное обещание
масштабирования на другом CPU. Условия fresh LongAdder и retry accounting надо
сохранять при повторении; оптимизацию/профилирование в рамках задания не выполняли.
