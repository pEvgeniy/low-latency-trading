# Trading system: runs и проверки

Актуальный код — [trading-system](../../../trading-system/README.md).
Для чтения: SimulationDemo → TradingSimulation → client/exchange → компоненты по
ссылкам в README. [Карта пакетов и задач](../../architecture/repository-layout.md).

| Run | Что проверено |
|---|---|
| [2026-11-12-performance](2026-11-12-performance/report.md) | LLT-024.2: 3execution modes, W1/W2/W3,367Windows trials + Linux failures, JFR/JMH, finite-history limitations |
| [2026-11-12-gradle-sync-fix](2026-11-12-gradle-sync-fix/verification.md) | Исправление lab configuration, обычный clean build: 675 tests PASS; walkthrough без обходных опций |
| [2026-11-12-runtime-cleanup](2026-11-12-runtime-cleanup/verification.md) | Сокращение unused runtime API, 33 system tests, неизменный replay; отдельная проверка из-за lab configuration error |
| [2026-11-12-labs-system-separation](2026-11-12-labs-system-separation/verification.md) | Исправление ownership: независимые labs/system, восстановленные учебные suites и build guard |
| [2026-11-12-structure-cleanup](2026-11-12-structure-cleanup/verification.md) | Разделение orders/FIX/OUCH/examples, module rename, clean build, A/B, R1–R4 и compiled dependencies |

Новые runs сохраняются в `<дата>-<run>`: verification.md, logs, test-counts.csv,
readable state и SHA-256. Полные canonical snapshots создаёт demo в
trading-system/build/reports/simulation; их можно пересоздать после clean.

Предыдущие отчёты [первоначальной интеграции](../../../trading-system/verification.md)
и [первого упрощения структуры](../../../trading-system/structure-verification.md)
сохранены как исторические. Команды и module names внутри них относятся к той версии.
Raw/source/checksum artifacts прежних runs не переписываются.
