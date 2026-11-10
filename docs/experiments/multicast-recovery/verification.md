# LLT-018.2 — проверка 9 ноября 2026

Обе части завершены. **392 tests PASS**, failures/errors/skipped=0;
`clean build`, dependency isolation verification, multicast smoke и recovery smoke PASS.
Новых benchmarks/profiling не запускалось.

## Multicast

Выбран активный Ethernet с default gateway: Realtek Gaming 2.5GbE Family Controller,
IPv4 `192.168.0.102`. Проверка Windows/.NET показала SupportsMulticast=true;
Java NetworkInterface также сообщил up=true/multicastFlag=true. Реальный
DatagramChannel.join группы `239.255.18.1` завершился успешно.

После preflight выполнен Aeron UDP multicast с explicit interface и TTL1.
Три embedded MediaDrivers: publisher и два независимых subscribers с отдельными
sockets/clients/subscriptions/decoders/threads. Каждый subscriber получил
**10000 из 10000** SBE frames, sequence=1..10000 и все поля равны source events.
Это локальная проверка на одном Windows host; межхостовая сеть/маршрутизация
и controlled UDP packet loss не проверялись. Firewall и настройки системы не менялись.

```text
Multicast preflight: up=true, multicastFlag=true, joined=true
Multicast PASS: subscriber counts=[10000, 10000], sequence/full-field validation OK
```

Полная исходная строка preflight и фактический вывод сохранены в
[build/smoke log](run-001/clean-build-and-smokes.log), список IPv4-интерфейсов —
в [interface inventory](run-001/interface-inventory.json).

## Application recovery

Transport callback получил и полностью проверил **800 из 800** SBE frames через IPC.
Омиссии выполнены между callback и application handler:

| Проверка | Исход |
|---|---|
| Пропуск #403, после него #404..800 | DESYNCED; active book остаётся на #402 |
| Full snapshot после S=397 | Candidate восстановлена с точным FIFO/remaining quantities |
| Повторный gap на replay #410 | RECOVERING на #409; complete=false; active book не меняется |
| Restart, полный replay #398..800 с дублем каждого события | Применяется ровно один раз; complete=true |
| Потеря последнего #800 без watermark | SYNCED на #799, потеря не обнаруживается |
| Внешний ordered watermark=800 | DESYNCED, затем успешное snapshot/replay recovery |
| Финальное состояние обеих восстановленных книг | Exact full snapshot равен direct replay |

Итоговый checksum обеих книг и direct replay:
`410c73604023c19df7889ba1a1640cc154ac0683b72bdb2f1780dea4da5def78`.
Проверялся и exact snapshot, checksum не заменял структурное сравнение.

Потеря application delivery подтверждает application recovery. Она не является
свидетельством UDP transport retransmission; Aeron IPC получил весь исходный поток.

## Tests и артефакты

12 новых tests в [RecoveryTest](../../../trading-labs/transport/book-pipeline/src/test/java/org/hft/experiments/pipeline/RecoveryTest.java):
duplicates live/replay, gap/restart, missing tail/watermark, effective horizon,
incomplete replay, FIFO/remaining amounts и snapshot isolation, atomic rejection
повреждённых snapshots/overflow, replay domain error, zero snapshot/sequence bounds,
дальнейшие live events после promotion, callback omission и cleanup при handler failure.

- [Recovery JUnit XML](run-001/TEST-org.hft.experiments.pipeline.RecoveryTest.xml).
- [Полная test summary](run-001/test-summary.json).
- [Команда и параметры проверки](run-001/verification.json).
- [SBE/Aeron effective dependency report](run-001/dependencies.txt).
- [Source snapshots](run-001/sources/) и [SHA-256](run-001/source-sha256.json).

[Контракты, ограничения и команды воспроизведения](README.md).
