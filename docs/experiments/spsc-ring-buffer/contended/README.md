# SPSC: @Contended по владельцам

22 октября 2026. Codex реализовал отдельный эксперимент по прямому запросу пользователя.
Основной SpscRingBuffer не менялся: internal API и специальные flags не входят в обычную сборку.
Последующая [валидация на6 JVM на версию, с чередованием и CPU affinity](../validation/README.md)
сохранена отдельно; данный документ описывает первый A/B.

## Вариант и воспроизведение

prepareContendedSpsc берёт текущий baseline source и генерирует копию того же FQN/API,
добавляя только import и четыре field annotations. Producer group: producerSequence,
cachedConsumerSequence; Consumer group: consumerSequence, cachedProducerSequence.
Generated source: trading-orderbook/build/generated/sources/contendedSpsc/org/hft/concurrent/SpscRingBuffer.java.
Snapshot источников и raw результатов сохранён в baseline/ и enabled/.

compileContendedSpsc компилирует только эту копию в build/classes/java/contendedSpsc.
Compiler — строго JDK21; source/target21 и
`--add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED`.
Именно у этой задачи отключён options.release: javac не разрешает --add-exports
для внутренних пакетов системного модуля одновременно с --release.
Обычные compileJava/compileTestJava сохраняют --release21.

В экспериментальных tasks output variant ставится первым в classpath. Основной
source не переключается, копия алгоритма вручную не поддерживается. JOL остаётся в
memory-layout-lab; новых production dependencies нет. Обычные build/test не запускают вариант.

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
# Тот же набор correctness tests с экспериментальным классом:
.\gradlew.bat :trading-orderbook:testContendedSpsc --console=plain
# Контроль: аннотации есть, но HotSpot игнорирует их для пользовательского класса:
.\gradlew.bat :memory-layout-lab:spscContendedLayoutRestricted --console=plain
# Padding применяется:
.\gradlew.bat :memory-layout-lab:spscContendedLayout --console=plain
# Baseline и отдельный warmed throughput вариант (выполнять последовательно):
.\gradlew.bat :trading-orderbook:spscRingBuffer --console=plain
.\gradlew.bat :trading-orderbook:spscRingBufferContended --console=plain
```

Все contended runtime tasks используют export и `-XX:-RestrictContended`.
Restricted-control task намеренно не передаёт последний flag.
Supervisor benchmark получает marker `spsc.contended=true` и явно передаёт export,
RestrictContended и marker в ProcessBuilder children: flags JavaExec автоматически
в дочерние JVM не наследуются. Raw worker environments подтверждают эти flags.
Для correctness-only передачи 10 млн есть task `spscRingBufferContendedCorrectness`.

## Проверка layout

Java21+35-2513 / Oracle OpenJDK64-Bit Server VM, Windows11/amd64,
compressed references4B, object alignment8B. См. jol-enabled-java21.txt и
jol-restricted-java21.txt. @Contended не добавляет memory-ordering semantics:
acquire/release и SPSC ownership остаются прежними.

| Поле | Без разрешения @Contended, offset | С -XX:-RestrictContended, offset |
|---|---:|---:|
| producerSequence | 16 | 152 |
| cachedConsumerSequence | 32 | 160 |
| consumerSequence | 24 | 296 |
| cachedProducerSequence | 40 | 304 |

Enabled layout: обычные поля находятся до offset24; gap128B на24..151;
producer group152..167; gap128B на168..295; consumer group296..311.
Группы разнесены; для предполагаемых 64B cache lines поля разных групп не могут
занимать одну линию независимо от base address. Пара внутри группы занимает16B,
но не обязана попадать целиком в одну линию. True sharing чужих published cursors
остаётся частью протокола; совместное использование payload array тоже остаётся.
JOL не измерял cache line size, invalidations или hardware coherence traffic.

**Размер: важное ограничение JOL0.17.** Enabled report печатает instance size312B
и internal gaps256B; restricted report —56B. Для @Contended нельзя принимать312B
за подтверждённый полный shallow size: CurrentLayouter считает размер по концу
последнего поля и прямо содержит TODO о неверном размере при trailing @Contended.
Хвостовой padding за последним полем может не попасть в отчёт. Поэтому прирост
полного размера не заявляем равным256B и footprint по этому числу не рассчитываем.
Offsets взяты через VM fieldOffset и подтверждают разнесение независимо от этой ошибки size.

В обоих JOL runs: `Unable to get Instrumentation. Dynamic Attach failed.`
Agent не подключался; Instrumentation.getObjectSize отдельно не проверялся.
Flags и gaps видны в raw reports. Это ограничение диагностики размера, не основание
игнорировать наблюдаемые offsets. @Contended — внутренний HotSpot API, не контракт Java SE.

## Correctness и performance-гипотеза

Гипотеза: разнесение полей по владельцам уменьшит false sharing и может увеличить
component throughput при том же алгоритме/числе release-публикаций.
Ожидаемое наблюдение: разные offsets групп и более высокая скорость без потери
инвариантов/allocations. Критерий отказа: неразнесённые группы, correctness errors,
allocations или отсутствие воспроизводимого улучшения при контролируемых условиях.

Те же115 JUnit tests прошли с contended output первым на classpath и runtime flags.
Проверки FIFO/FULL/EMPTY, model/skew и cursor overflow сохранены. Обычный build тоже прошёл.
Отдельные correctness workers обоих вариантов обработали 10000000 сообщений без ошибок.
Во всех warmup/allocation/measurement сериях Processed=10000000, Invalid=0.
Во всех трёх diagnostic сериях каждого варианта Producer/Consumer=0/0 bytes по
приблизительным ThreadMXBean counters. Padding выделяется при создании buffer до transfer loop.

## Локальное сравнение throughput

Измерено последовательно baseline→contended. На вариант3 JVM forks, в каждом
3 warmup +1 allocation diagnostic +5 measurements, N=10 млн на серию, capacity1024.
Тот же runner, payload validation и timing boundaries; tests/JOL не запускались параллельно.
Worker flags baseline=[], candidate=[export, -XX:-RestrictContended, marker].
Source/runtime изменения ограничены annotations и их активацией; measured loop не менялся.
CPU i5-13600KF,20 processors, Windows11/amd64, OpenJDK21+35-2513, Gradle9.6.0,
без affinity/CPU-frequency control. Raw CSV/environments/results сохранены для обоих вариантов.

| Вариант | Min | Median | Max |
|---|---:|---:|---:|
| Cached baseline | 69.342 | 109.963 | 148.258 |
| @Contended owner groups | 137.486 | 204.987 | 347.061 |

Единицы: млн доставленных сообщений/с,15 trial rates на вариант. Медиана выше в этом
локальном запуске; диапазоны пересекаются. Один A/B без чередования, короткие trials,
ограниченный warmup и отсутствие affinity не устанавливают устойчивое ускорение.
Разнесение layout подтверждено, CPU-причина изменения throughput не доказана counters.
Это component throughput с validation, не latency distribution и не production target.

Источники:

- [OpenJDK21 Contended: группировка и смысл hint](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/java.base/share/classes/jdk/internal/vm/annotation/Contended.java).
- [JOL0.17 CurrentLayouter: field offsets и ограничение trailing padding](https://raw.githubusercontent.com/openjdk/jol/0.17/jol-core/src/main/java/org/openjdk/jol/layouters/CurrentLayouter.java).
