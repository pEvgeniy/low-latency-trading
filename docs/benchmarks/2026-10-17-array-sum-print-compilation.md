# LLT-002 — падение throughput и PrintCompilation

17 октября 2026, Europe/Moscow. Диагностический повтор array-sum benchmark с `-XX:+PrintCompilation`.

## Вывод

**Падение throughput воспроизвелось, но непосредственного совпадения с новой компиляцией
benchmark-метода или JMH stub в логе не обнаружено.** Последние распознаваемые записи по этим
методам во всех 12 forks имеют timestamps 1211–1272 ms от старта соответствующей JVM.
В большинстве forks резкая смена скорости видна позднее, в warmup 3–4.

Это ослабляет простую гипотезу «в момент падения JIT перекомпилировал цикл и он сразу стал медленнее».
Не доказывает ни отсутствие влияния JIT вообще, ни вину ОС/частот/гипервизора. PrintCompilation
не является полной трассой deoptimization, исполнения кода или планирования потоков.

## Условия

Исходник ArraySumBenchmark **не менялся**: SHA-256
`2050CDEE60975FC44A1B141971E72FB2B4F5C3617F54ED712944B0ABF21D891F`, как в исходном эксперименте.
Сохранены 10 000 int, Setup(Level.Trial), 5×1 s warmup, 5×1 s measurement, 3 forks,
1 thread, Throughput/AverageTime и GC profiler. Выполнены все 12 forks, Gradle сообщает BUILD SUCCESSFUL.

Corretto 21.0.4+7, Windows 11, i5-13600KF; сведения о машине из предыдущего запуска
сохранены в environment.json. Affinity, частоты и термальный режим по-прежнему не контролировались.
Изменена только возможность передавать JVM diagnostics в Gradle task; production-код не менялся.
Тесты и другие нагрузочные задачи одновременно не запускались.

Во всех записях results.json `jvmArgs` содержит `-XX:+PrintCompilation`:
флаг включён в измеряемых forks, а не только у Gradle/JMH runner.

## Пример: enhancedFor, Throughput, fork 1

| Warmup iteration | Throughput, ops/us |
|---|---:|
| 1 | 1,939 |
| 2 | 1,975 |
| 3 | 1,767 |
| 4 | 0,885 |
| 5 | 0,891 |

Записи JIT для этого же fork, время в миллисекундах от старта JVM:

| Timestamp | Метод | Уровень / событие |
|---:|---|---|
| 172–173 | ArraySumBenchmark::enhancedFor | level 3, OSR и обычный вход |
| 174–175 | ArraySumBenchmark::enhancedFor | level 4, OSR и обычный вход |
| 175–177 | прежние версии enhancedFor | level 3 made not entrant |
| 228 | enhancedFor_thrpt_jmhStub | level 4 OSR |
| 1183 | прежний enhancedFor_thrpt_jmhStub | level 4 OSR made not entrant |
| 1215–1219 | enhancedFor_thrpt_jmhStub | новые level 4 OSR и обычный вход |
| 1223 | прежний enhancedFor_thrpt_jmhStub | level 3 made not entrant |

После записи 1223 ms новых распознаваемых записей этих benchmark/stub методов в этом fork нет.
Warmup 2 при этом ещё показывает 1,975 ops/us. Между маркерами warmup 3 и 4 — 1,767 ops/us,
а четвёртая итерация — 0,885 ops/us. Начало warmup 3 соседствует с timestamp 2193 ms;
около конца warmup 4 появляются записи 4211–4213 ms. Границы итераций не имеют собственной
точной временной метки, поэтому интервал снижения оценивается приблизительно как 2–4 s.

Около 4211 ms компилируются `Thread::interrupted`, `ClassCache`, `ClassValue`,
`ObjectOutputStream` и другие служебные методы. Это факт наличия другой JIT-активности
рядом с концом медленной итерации, но не свидетельство перекомпиляции суммирующего цикла
и не объяснение устойчивой смены скорости.

## Другие Throughput forks

| Метод / fork | Warmup 2 | Warmup 3 | Warmup 4 | Warmup 5 | Последняя распознаваемая benchmark/stub JIT-запись, ms |
|---|---:|---:|---:|---:|---:|
| enhancedFor / 1 | 1,975 | 1,767 | 0,885 | 0,891 | 1223 |
| enhancedFor / 2 | 1,983 | 1,735 | — | 0,908 | 1234 |
| enhancedFor / 3 | 1,967 | 1,728 | 0,900 | 0,912 | 1245 |
| indexedFor / 1 | 1,975 | 1,715 | 0,908 | 0,907 | 1252 |
| indexedFor / 2 | 1,971 | 1,705 | 0,907 | 0,907 | 1263 |
| indexedFor / 3 | 1,954 | 1,922 | 1,939 | 1,410 | 1254 |

Все скорости — ops/us. Прочерк означает перемешанный текст вывода, не отсутствие итерации.
В indexedFor/fork 3 смена скорости началась позже, хотя последние JIT-записи benchmark/stub
остались около 1,25 s. В AverageTime/enhancedFor/fork 1 все warmup значения около 0,51 us/op,
тогда как остальные AverageTime forks обычно переходят к ~1,1 us/op; характер JIT-записей
остаётся ранним (последние benchmark/stub записи 1211–1272 ms).

Это ещё одно основание не привязывать смену скорости к единственному переходу C1→C2 без
дополнительной трассы. Тimestamps между forks сравниваются только относительно старта своей JVM.

## Как читать PrintCompilation

Пример из raw log:

```text
174  798 %     4  org.hft.benchmarks.ArraySumBenchmark::enhancedFor @ 14 (41 bytes)
```

- 174 — timestamp в ms от старта forked JVM, не длительность компиляции.
- 798 — compile ID, не количество вызовов.
- `%` и `@ 14` — OSR-компиляция с входом в уже выполняющийся метод по bytecode index 14.
- Уровень 3 — C1 с profiling, уровень 4 — полностью оптимизированная C2-компиляция в этом HotSpot.
- `made not entrant` означает запрет новых входов в данную compiled version. Это бывает при
  обычной замене версии, поэтому такая строка сама по себе не доказывает проблемную deoptimization.

Первоисточники: [Java 21: PrintCompilation/LogCompilation](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html),
[HotSpot tiered compilation](https://docs.oracle.com/en/java/javase/21/vm/java-hotspot-virtual-machine-performance-enhancements.html),
[OpenJDK 21 CompileTask, формат вывода](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/compiler/compileTask.cpp).

## Ограничения диагностики и следующий эксперимент

PrintCompilation добавляет I/O и сам способен влиять на измерение. JMH и JVM печатают в общий
вывод: часть строк перемешана даже внутри чисел и имён методов. Поэтому raw log сохранён без
исправлений, а сомнительные warmup значения в timeline.json оставлены null с пояснением.
Остальные данные — извлечение из текстового лога, не независимая timestamped tracing-система.
Для measurement-результатов надёжнее структурированный results.json; его значения не извлекаются
из перемешанных строк.

Следующая гипотеза для согласованного опыта: смена аппаратного режима исполнения
(например, миграция P/E-ядер либо частоты) без новой компиляции. Сравнить одинаковые запуски
без pinning и с affinity на проверенном P-ядре, записывая размещение потока и effective frequency.
Если падение исчезнет при фиксированном размещении, появится аргумент в пользу scheduling-гипотезы;
если останется, искать другие причины. Для JIT-причин нужна отдельная запись deoptimization/JFR
и, при необходимости, машинного кода. Эти следующие эксперименты пока не выполнялись.

## Воспроизведение и артефакты

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/corretto-21.0.4'
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
.\gradlew.bat :trading-orderbook:jmh `
  -PjmhOutputDir=docs/benchmarks/2026-10-17-array-sum-print-compilation `
  '-PjmhJvmArgs=-XX:+PrintCompilation' --console=plain
```

Property передаётся через JMH `-jvmArgsAppend`. Если property не задана, дополнительного флага нет.
Для нового запуска выбрать новую папку результатов; исходный эксперимент сохранён отдельно.

- [Raw JMH + PrintCompilation](2026-10-17-array-sum-print-compilation/jmh.txt).
- [Структурированные measurement-результаты](2026-10-17-array-sum-print-compilation/results.json).
- [Benchmark/stub JIT-строки с номерами строк raw log](2026-10-17-array-sum-print-compilation/benchmark-jit-lines.txt).
- [Временная сводка forks](2026-10-17-array-sum-print-compilation/timeline.json).
- [Окружение, команда, source hashes](2026-10-17-array-sum-print-compilation/environment.json).
- [Вывод Gradle launcher](2026-10-17-array-sum-print-compilation-launcher.txt).

Итоговые scores этого диагностического запуска: enhancedFor 0,901626 ± 0,012218 ops/us,
indexedFor 1,091032 ± 0,418484 ops/us; enhancedFor 0,944773 ± 0,277412 us/op,
indexedFor 1,023112 ± 0,195674 us/op. Они не заменяют исходный baseline: режим логирования другой,
разброс велик, порядок причин и следствий не установлен.
