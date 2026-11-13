# LLT-024.2 — результаты

[Итоговый report: серия002](../2026-11-12-performance/report.md).
[12 workload/rate comparison tables](../2026-11-12-performance/comparison.md).
[Контракт и команды](README.md). [Linux VM / SSH](../../../environment/linux-vm.md).

Финальный Windows clean build:691test executions, failures/errors/skipped0; R1–R4
exact replay/oracles и прежние canonical hashes PASS.367финальных E2E trials серии002
прошли post-drain correctness; JMH:5component configurations и2isolated handoff modes,
по3forks. Sources, commands, raw histograms, JFR/GC и checksums сохранены.

Серия001 выполнялась с поздно обнаруженным собственным зависшим java-version probe,
занимавшим около1logical CPU. Он остановлен, все финальные измерения повторены в002.
[Exploratory001 report](../2026-11-12-performance/report-contention-001.md) и raw не переписывались.
Linux system build PASS; общий build имел3старых lab timeouts. Linux capacity остановлен
после17successful trials на ConductorServiceTimeout≈11,3s и drain14outstanding. Эти
результаты получены до остановки probe и не агрегируются с финальной Windows серией.

Stage6 оставлен открытым: finite-history traces,2048source samples и иногда единицы
W3command samples не доказывают steady-state p99.9. W3modes выполняют разный объём
принятых commands при asynchronous feedback; source throughput не является ускорением
одинаковой trading work. Полные ограничения и allocation evidence находятся в report.
