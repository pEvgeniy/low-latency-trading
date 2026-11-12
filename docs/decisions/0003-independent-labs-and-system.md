# ADR 0003: независимые учебные лабы и система

Дата: 12 ноября 2026. Прямое исправление пользователя: лабы находятся в labs,
trading-system содержит самостоятельную систему; эти части не пересекаются.
В части ownership/dependencies заменяет ошибочное объединение в ADR 0002.
Предыдущие записи сохранены как история решений.

## Решение

Завершённые lab implementations, component tests, fixtures, demos и benchmarks
восстановлены из Git до ошибочного переноса. Их владелец — trading-labs.
Изменены только namespace учебной книги и соответствующие imports:
org.hft.orderbook → org.hft.experiments.orderbook. Это исключает пересечение даже
FQCN моделей с системой. Алгоритмы и прежние contracts/tests сохранены.

trading-system имеет собственные runtime components и 33 system/scheduler/E2E tests.
Они развиваются независимо от учебных версий. Historical lab suites, synchronous
matching/lifecycle fixtures, runnable teaching demos, JMH/A-B не входят в system.
System использует stateless MatchingMarketData вместо stateful lab output adapter.

Нет project dependencies в обоих направлениях, shared source roots, shared classpaths,
symbol aliases или автоматической синхронизации. Результат эксперимента можно перенести
в систему только отдельной задачей, с адаптацией и проверками системного поведения.
Общий root build агрегирует независимые checks и не объединяет runtimes.

verifyIsolation в check system/labs запрещает ProjectDependency и чужие source/classpath
files внутри репозитория. Отрицательный тест с injected labs→system dependency отклонён.
Классы main jars двух модулей не пересекаются. JOL lab может использовать учебную queue.

## Проверка

Clean build: 631 lab tests + 33 system tests + 10 layout tests, все PASS.
Отдельно lab A/B, JMH compilation, учебный FIX demo и системный replay PASS.
R1–R4 state/checksums сохранены. Benchmarks не запускались, performance step не начинался.

[Карта структуры](../architecture/repository-layout.md),
[verification](../experiments/trading-system/2026-11-12-labs-system-separation/verification.md).
