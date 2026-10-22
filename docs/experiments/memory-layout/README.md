# JOL на Java 21

Экспериментальный модуль `memory-layout-lab` зависит только от `org.openjdk.jol:jol-core:0.17`.
Основной source set не зависит от `trading-orderbook` и не изменяет его Order/зависимости.
Order здесь — обычный class с long/long/int/boolean; ReorderedOrder содержит те же
поля, но объявленные в порядке boolean/int/long/long.

Запуск из корня: `.\gradlew.bat :memory-layout-lab:run --console=plain`.
Применяется Java toolchain21; в выполненном запуске — OpenJDK21+35-2513,64bit,
compressed class pointers, object alignment8B. Точный вывод — `jol-java21.txt`.

Оба `ClassLayout.parseClass(...).toPrintable()` показали:

- Header:8B mark +4B class pointer =12B.
- Поля:8+8+4+1=21B.
- Всего до выравнивания:12+21=33B; округление до кратного8 даёт **40B**.
- HotSpot размещает int по offset12, long по16/24, boolean по32.
- Внутренних промежутков нет;7B внешнего padding по offset33..39.
- При перестановке priceTicks/orderId поменялись местами (offset16/24), но оба
  класса остались40B. Порядок деклараций не обязан совпадать с physical layout.

Это shallow instance size для этой JVM/конфигурации, не обещание layout для всех
JDK/флагов/наследований. Здесь нет reference fields/вложенных объектов. Значения N/A
нормальны для parseClass: экземпляр для печати значений не передаётся.

Выполнен именно обычный запуск без tuning flags. JOL сообщил:
`Unable to get Instrumentation. Dynamic Attach failed.` Полный текст сохранён.
Layout обычных classes получен через доступный JOL механизм introspection;
отдельного подтверждения Instrumentation.getObjectSize в этом упражнении нет.
Предупреждение не скрывается и не выдаётся за успешное подключение agent.

Версия зависимости зафиксирована; SHA-256 jol-core JAR:
`BD73D9AD265D8478CCDE06130200877F3A4F0A6E2D44E7FB8CBB2E6F4104CBDC`.
Первоисточники: [OpenJDK JOL](https://github.com/openjdk/jol),
[jol-core0.17](https://central.sonatype.com/artifact/org.openjdk.jol/jol-core/0.17).

## 18 октября 2026: Long и массивы

В LayoutDemo добавлены три запрошенных parseInstance. Тот же OpenJDK21+35,
compressed references4B, alignment8B; вывод в `jol-arrays-java21.txt`.

| Объект | Расчёт shallow size | JOL |
|---|---|---:|
| Long.valueOf(1000L) | header12 + padding4 + value8 | 24B |
| new long[10] | header12 + length4 + 10×8 | 96B |
| new Long[10] | header12 + length4 + 10×4 | 56B |

Long[10] изначально содержит десять null references, а не десять объектов Long.
parseInstance показывает только layout самого массива; объекты по ссылкам не входят
в этот размер. Если заполнить массив десятью разными экземплярами Long размера24B,
его shallow size останется56B, а суммарный размер массива и этих объектов составит296B.
Это условный расчёт, не отдельный запуск GraphLayout; shared/cached references нельзя
считать как независимые объекты при оценке всего графа.

Сборка/run успешны. Предупреждение JOL о недоступном Instrumentation сохранилось;
agent/дополнительные JVM flags не добавлялись. Production код и benchmark не менялись.

## 22 октября 2026: текущий SpscRingBuffer

Отдельный source set/task `spscLayout` использует реальный класс из trading-orderbook
и jol-core0.17. Эта зависимость направлена от диагностического source set к основному
модулю; JOL не добавлен к production dependencies. Обычный LayoutDemo не изменён.
Запуск: `.\gradlew.bat :memory-layout-lab:spscLayout --console=plain`.
[Результат и ограничения false-sharing гипотезы](../spsc-ring-buffer/layout/README.md).
Отдельные tasks `spscContendedLayout` и `spscContendedLayoutRestricted` исследуют
аннотированный экспериментальный вариант с разрешённым/запрещённым padding;
[результаты и важное ограничение JOL размера @Contended-объектов](../spsc-ring-buffer/contended/README.md).
