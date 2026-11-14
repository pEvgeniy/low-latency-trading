# ADR 0002: единая торговая система и понятные границы пакетов

Дата: 12 ноября 2026. Принято по прямому запросу пользователя.
Актуализирует организацию модулей из ADR 0001; исторический ADR сохранён.

## Причина

Промежуточная структура с component source roots и повторной компиляцией затрудняла
чтение в IDEA. После её упрощения название trading-simulation всё ещё скрывало
полный trading code, а orders смешивал lifecycle, FIX adapter и runnable examples.
Основной build script в основном описывал дополнительные benchmark configurations.

## Решение

- Три модуля: trading-system, trading-labs, memory-layout-lab. Весь trading code
  компилируется один раз из одного стандартного src/main/java, tests — src/test/java.
- orders содержит нормализованные OrderReport/OrderUpdate, модель, lifecycle и journal.
  FIX tags ↔ OrderReport — ответственность orderentry.fix; OUCH ↔ OrderUpdate — orderentry.ouch.
- Прежний FixMessage переименован в OrderReport. Формы cumulative execution report
  и cancel reject, ограничения, execution identity и проверки tracker сохранены.
  Sealed journal hierarchy остаётся в orders и не ссылается на protocol packages.
- Общие прежние проверки ID/BigDecimal вынесены из OwnOrder в OrderValidation,
  чтобы adapters использовали те же invariants без дублирования или ослабления.
- Runnable FixLifecycleExample и его MockExchange — examples.fix. Domain code
  не зависит от examples. Исторические test-only fixtures остаются в test sources.
- Java/JUnit, focused tests и entry points — основной build script; JMH и сохранённые
  book A/B — gradle/book-benchmarks.gradle.kts. Новых source sets для компонентов нет.
- Новые сохранённые runs — docs/experiments/trading-system/<дата>-<run>.
  Generated canonical files остаются в build; исторические архивы не переписываются.

## Следствия

Изменены source API names/imports и имя Gradle project; пустых compatibility wrappers нет.
Business rules, cash/position accounting, risk reservation и matching semantics сохранены.
Состояния, counters и SHA-256 R1–R4 совпали с предыдущей версией: их journals используют
прежние normalized native updates, затронутые FIX report type names в этих runs не участвуют.

Trading main по-прежнему JDK-only; dependencies Aeron/SBE/Agrona в labs изолированы.
JMH не входит в test/build. Performance измерения и следующий roadmap step не начинались.

[Карта структуры](../architecture/repository-layout.md),
[verification](../experiments/trading-system/2026-11-12-structure-cleanup/verification.md).
