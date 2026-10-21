# LLT-004.1 — Message Passing

20 октября 2026. Реализация Codex по прямому запросу пользователя; это не самостоятельная работа учащегося.
Идентификатор упражнения сохранён из задания; это не означает завершения всего этапа LLT-004 из roadmap.

## Запуск

Из корня репозитория, с JDK 21 в JAVA_HOME:

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :trading-orderbook:messagePassing --console=plain
```

Необязательные параметры: `-PmessagePassingIterations=10000`,
`-PmessagePassingThreadTimeoutMillis=1000`, `-PmessagePassingProcessTimeoutMillis=120000`.
Все значения — положительные int; два последних — миллисекунды.
Результаты нового запуска: `trading-orderbook/build/reports/message-passing/`.
Сохранённый здесь `results.txt` относится к основному прогону с 10 000 итераций на вариант;
`environment.txt` фиксирует его окружение. Дополнительные JVM flags не задавались.

Source set `experiments` не входит в production JAR и обычный build/test.
Отдельные типы Message и PlainMessage позволяют запускать все варианты без редактирования исходников.
Новых зависимостей нет.

## Методика и ограничения harness

- Каждый вариант выполняется в отдельной worker JVM. В каждой итерации — новый Message
  (либо PlainMessage), новый producer и новый consumer, оба platform Thread.
- Consumer стартует первым, producer — вторым. Это повышает шанс ожидания, но не гарантирует
  одновременного выполнения: общей стартовой barrier нет. В C нет искусственной задержки между записями.
- В ожидании только чтение ready и Thread.onSpinWait(). Нет sleep, логирования, проверки
  interrupt или дополнительного volatile-флага, которые могли бы менять исследуемый путь.
- Consumer сохраняет прочитанный data в отдельный int-массив. Supervisor читает результат
  только после успешного join consumer: завершение потока обеспечивает видимость результата.
  Это не создаёт producer → consumer happens-before для data в B/C. Producer не join-ится
  до старта consumer; запись producer выполняется уже после запуска обоих actors.
- Один deadline на завершение пары потоков — 1000 мс от момента перед start. Timeout означает
  незавершение в пределах лимита, а не доказанное вечное зацикливание или ошибка JMM.
  У A/C планирование тоже может вызвать timeout; volatile не гарантирует deadline/fair scheduling.
- Потоки daemon. После timeout worker записывает T и выходит: потенциально зависший spinner
  исчезает вместе с JVM. Родитель запускает новую JVM для оставшихся итераций, не накапливая spinners.
- Независимый внешний лимит — 120 секунд на worker JVM, включая startup. Родитель использует
  destroyForcibly и ограниченное ожидание завершения. Внешний timeout останавливает запуск
  с ошибкой и сохраняет частичные .progress; его нельзя честно считать исходом одной итерации,
  поскольку JVM могла ещё не запустить actors.
- После завершённой итерации worker пишет и flush-ит один ASCII-символ: S, I или T.
  Это происходит вне actors; .progress — исходные наблюдения. Success + Invalid + Timeouts = Iterations
  для каждого завершённого варианта. Invalid — consumer прочитал значение, отличное от 42.
- Подготовка и отчёт требуют O(N) места для N исходов; живая пара actors использует O(1)
  состояния на итерацию. Всего создаётся 2N потоков на вариант, без пула и reuse сообщений.
  Spin расходует CPU; это наблюдательный concurrency experiment, не throughput/latency benchmark.
  Fresh threads и особенности JIT/OS/CPU влияют на частоту наблюдаемых исходов.

## Основной результат

| Вариант | Success | Invalid | Timeouts |
|---|---:|---:|---:|
| A: data=42; volatile ready=true | 10000 | 0 | 0 |
| B: data=42; plain ready=true | 10000 | 0 | 0 |
| C: volatile ready=true; data=42 | 9634 | 366 | 0 |

JDK 21+35-2513, Oracle Corporation, Windows 11 10.0, amd64.
Одновременно с экспериментом benchmark не запускался. Перед ним прошёл clean build:
96 JUnit tests, failures/errors = 0. Команда: `./gradlew.bat clean build :trading-orderbook:messagePassing --console=plain`.

## Гарантии JMM и интерпретация

**A:** запись data=42 happens-before volatile-запись ready=true по program order.
Эта запись ready synchronizes-with чтением ready, увидевшим true; далее по program order
consumer читает data. По транзитивности data=42 happens-before чтением data: если consumer
увидел true и прочитал data, он обязан получить 42. Invalid недопустим в корректном harness/JVM.
Завершение за определённое время спецификация не обещает.

**B:** обычные обращения к ready/data между producer и consumer не упорядочены happens-before:
есть data races. Consumer может увидеть true и прочитать 0 либо 42; выход из spin-loop не гарантирован.
В этом прогоне наблюдалось только 42 и все итерации завершились. Это не доказывает корректность,
в том числе после миллиона повторений. Thread.onSpinWait — hint, не средство публикации.

**C:** volatile связывает запись ready и прочитавшего true consumer, однако data=42 идёт
после публикации ready. Запись data и чтение data не упорядочены happens-before.
Допустимы 0 и 42: в этом прогоне 366 раз consumer прочитал 0. Для такого исхода достаточно
обычного выполнения consumer между двумя producer-записями; результат не доказывает
аппаратное или JIT-переупорядочивание. Volatile не публикует будущие записи автоматически.

Первичные источники: [JLS 21 §17.4.5 — happens-before](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5),
[Thread.onSpinWait](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html#onSpinWait()).

## Дополнительные проверки

При 100 итерациях и thread deadline 1 мс все пары успели завершиться: это само по себе
не проверяет ветку thread timeout. При process deadline 1 мс внешний watchdog завершил
worker, сохранил partial progress и выбросил ожидаемый External JVM timeout;
вымышленные Success/Invalid/Timeouts в итоговый отчёт не добавлялись.
Дополнительный прогон 10 000 итераций при thread deadline 1 мс: A=10000/0/0,
B=10000/0/0, C=9459/541/0. Он не заменяет основной результат с deadline 1000 мс.
Для детерминированной проверки ветки thread timeout временный reflection-probe вызвал
private runWorker с уже истёкшим deadline (timeout=-1, в обход CLI-валидации): записан
ровно один T и batch завершён, хотя было запрошено 10 итераций. Probe выполнен в отдельной JVM;
production CLI по-прежнему отклоняет неположительные параметры.
Следующий этап автоматически не начат.
