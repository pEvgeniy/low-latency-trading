# ADR 0001: отделить книгу, pipelines и лабораторные

Дата: 9 ноября 2026. Решение принято по запросу пользователя на реорганизацию проекта.

## Причина

В `trading-orderbook/src` накопилось 36 каталогов. Один build script в 981 строку
настраивал книгу, pipelines, concurrency, JVM, networking и serialization experiments.
Название `schedulerLab` уже не объясняло содержимое, а корневой README в 847 строк
совмещал входную страницу, контракт, roadmap и инструкции к измерениям.

## Решение

Выделить `trading-market-data` для очередей и quote pipelines, `trading-labs` для
существующих experiments. В labs сгруппировать физические каталоги по темам
concurrency/JVM/transport, сохранив отдельные source sets и версии зависимостей.
Оставить книгу, correctness tests и book A/B в `trading-orderbook`.
Существующий `memory-layout-lab` сохранить.

Разделить lab build scripts по ответственности. Сделать корневой README точкой
входа; подробное руководство с прежней нумерацией разделов сохранить в
`docs/project-guide.md`. Добавить карту исходников и индекс документации.

## Следствия и ограничения

- Пакеты, API, алгоритмы и performance-параметры не меняются.
- У книги нет runtime dependencies на Disruptor, Agrona или Netty.
- Основные модули не зависят от labs; JOL может читать экспериментальный bytecode
  только через явно выбранную opt-in task.
- Source-set isolation сохраняется, в частности Agrona 2.4.0 и 2.6.1.
- Старые lab task paths поддерживаются aliases; output directories перемещены к владельцам.
- Исторические измерения и frozen source snapshots не переписываются.
- Дополнительные Gradle-модули по каждой библиотеке или DDD-слою не создаются.
- Benchmark harness компилируется для проверки переноса; новые performance-выводы
  требуют отдельных измерений и в эту реорганизацию не входят.
