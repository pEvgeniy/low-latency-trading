# Store Buffering Litmus Test

21 октября 2026. Реализация Codex по запросу пользователя, не самостоятельная работа учащегося.

## Контракт и запуск

Два долгоживущих platform threads на вариант. Начальное состояние каждой итерации:
`x = y = 0`. Первый actor выполняет `x = 1; r1 = y;`, второй — `y = 1; r2 = x;`.
Пара результата — `(r1, r2)`. Plain и volatile используют отдельные классы состояния;
оба поля x/y во втором классе объявлены volatile. На каждый вариант — 1 000 000 итераций.
Варианты запускаются последовательно, с отдельной парой threads для каждого.

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :trading-orderbook:storeBuffering --console=plain
```

Необязательный параметр: `-PstoreBufferingIterations=1000000`, строго положительный int.
Результаты и окружение — `trading-orderbook/build/reports/store-buffering/`;
повторный запуск перезаписывает отчёт. Сохранённый полный прогон — в этой директории docs.
Source set experiments изолирован от production; обычные test/build эксперимент не запускают.

## Изоляция и thread-safety

Один Phaser с тремя участниками: coordinator и два actors, по две фазы на итерацию.
Coordinator сбрасывает x/y и results, затем проходит start-фазу. Reset happens-before
операциями actors после её завершения. Каждый actor делает запись, чтение и сохраняет
свой результат, затем проходит finish-фазу. Записи результатов happens-before чтением
coordinator после finish. Actors могут перейти к ожиданию следующего start, но не выполнять
следующий trial, пока coordinator не соберёт исход и не сбросит состояние.

Между store и load нет harness synchronization, logging, allocations или чтения управляющего
флага. Барьеры на границах не задают happens-before между store одного actor и load другого
внутри текущего trial. Data races на plain x/y намеренны. Результаты r1/r2 обычные:
у каждого свой actor-writer, coordinator читает и сбрасывает их только через границы фаз.

Coordinator ждёт фазу максимум 30 секунд. Timeout/ошибка actor прерывают запуск через
forceTermination, без добавления вымышленного исхода; workers освобождаются и join выполняется
с ограничением времени. Daemon threads не удерживают JVM при аварии harness.
Полный results.txt создаётся только после успешной проверки обоих вариантов.

Четыре long-счётчика принадлежат coordinator. Сумма обязана совпасть с iterations;
любое значение чтения вне 0/1 — ошибка. Volatile (0,0) — ошибка эксперимента/JVM.
Время — O(N) операций протокола (wall-clock зависит от планировщика), live state — O(1).
Phaser может выделять служебные объекты ожидания; zero-allocation не заявляется.

## Допустимые и наблюдаемые исходы

| Исход | Plain | Volatile | Plain, наблюдалось | Volatile, наблюдалось |
|---|---|---|---:|---:|
| (0,0) | допустим | запрещён | 153314 | 0 |
| (0,1) | допустим | допустим | 416555 | 494093 |
| (1,0) | допустим | допустим | 430124 | 496334 |
| (1,1) | допустим | допустим | 7 | 9573 |
| Всего | | | 1000000 | 1000000 |

Полный прогон: OpenJDK 21+35-2513 / Oracle Corporation, Windows 11 10.0, amd64.
Команда: `./gradlew.bat clean build :trading-orderbook:storeBuffering --console=plain`.
Build и 96 JUnit tests прошли; benchmark одновременно не запускался.
Дополнительно проверены один trial на вариант и отклонение iterations=0.

Для volatile все обращения к x/y входят в общий synchronization order, согласованный
с program order. Исход (0,0) потребовал бы цикл:
`write x < read y < write y < read x < write x`, что невозможно. Reset отделён фазами,
поэтому записи нулей следующей итерации не могут объяснить чтения текущей.
Для plain такого ограничения нет. Наличие (0,0) не позволяет по одному отчёту отделить
эффекты JIT от аппаратного исполнения. Отсутствие (0,0) в другом запуске не докажет запрет.

Частоты зависят от JVM/JIT, scheduler, CPU и layout; barrier harness также влияет на них.
Это concurrency experiment, не latency benchmark и не оценка вероятностей для production.
Каждый разрешённый исход не обязан встретиться. Новые JVM flags, affinity и padding не вводились.

Источники:

- [JLS 21 §17.4.4–17.4.7: synchronization order, happens-before и допустимость чтений](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4).
- [Phaser: memory consistency effects](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Phaser.html).
