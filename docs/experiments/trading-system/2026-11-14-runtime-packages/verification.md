# LLT-025.1 — package refactor, 14 ноября 2026

По запросу пользователя runtime распределён по [packages и границам](../../../architecture/trading-engine-packages.md).
Бизнес-семантика, monitors, ownership, queue и lifecycle contracts сохранены.
Новых Gradle modules/dependencies нет.

## Проверки

- `:trading-system:test` и отдельно runtime tests + `:trading-system:simulationDemo` — PASS.
- `build :trading-system:installDist :trading-system:run` — BUILD SUCCESSFUL,16s,
  79 tasks:13 executed,66 up-to-date. [Log](build.log).
- Final system test results:131 executions,0 failures/errors/skipped. Полный root build
  использовал сохранённые up-to-date results labs631 и memory-layout10; общий ledger772,
  все успешные. [Totals](test-totals.json). Это incremental build, не новый clean run.
- R1–R4 текущей simulation сохранили прежние SHA-256:
  R1 `3646ef47a98967f2ca5c87a195fb172a5a7f18bbab20372e9d89c02efd614038`,
  R2 `4bab2c8ffd2152831378831168f436a99a26f903115b5b6036a13c4c2c53236e`,
  R3 `3f67c6dbca41083aed5f687910fb5379571cdd4e3f3ca004263a51957c996dca`,
  R4 `3528fca968cf35d65097972e865892211fd48e857e93d440364435248f6053ad`.
- Demo новой main class прошёл gap → DEGRADED → recovery/reconciliation → authorized ACTIVE
  → shutdown. Position4,cash−79984,fills1,outstandingNotional0,unresolved=[],overflows0.
  Full replay checksum прежний: `2e9286c54cc40572679cea60c0f01d962382aaa3510ffc8d38572200bd8b7ba7`.
- Новый golden test читает journal v1 до переноса, проверяет checksum и byte-identical
  re-encoding. Дополнительно установленный launcher прочёл оригинальный archived demo:
  [legacy replay](legacy-replay.log).
- Проверен состав jar: runtime находится в engine/cli/concurrent, старых runtime classes
  в simulation нет. `verifyIsolation` и `verifySbeDependencies` прошли.
- Все14 hashes прежнего artifacts.sha256 проверены: архивные files не менялись.
  `git diff --check` — PASS. Benchmarks/profiling не запускались.

При переносе намеренно оставлены package-private engine reducer/events/journal.
CLI использует immutable EngineReplay.Summary; simulator boundary — SimulationRuntimeAdapter.
Существующие ограничения runtime из LLT-025.1 остаются в силе.
