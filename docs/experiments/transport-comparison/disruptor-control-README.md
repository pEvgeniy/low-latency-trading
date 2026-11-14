# Disruptor maxBatchSize control

По запросу пользователя исследуется аномалия LLT-010.3, без перехода на LLT-011.
Основной run-001 остаётся неизменным. Реализация и эксперимент — работа Codex.

Гипотеза: maxBatchSize1 у BatchEventProcessor4.0.0 приводит к частым проходам
barrier/publication scan и consumer sequence updates; это может ограничивать
throughput и удерживать producers в FULL retry.

Контроль: только Disruptor4.0.0,MULTI,4P/1C,BusySpin,1024slots;
maxBatchSize1/32/1024,2JVMforks каждого лимита,5warmup+10measurement trials,
по10000000сообщений. Та же payload generation,validation,SPIN,worker lifecycle,
timing и metrics.6JVM выполняются последовательно,порядок перемешан seed20261030.
GC/heap default,affinity отсутствует. Не запускать tests/profilers одновременно.

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\corretto-21.0.4"
.\gradlew.bat clean build --console=plain
.\gradlew.bat :trading-orderbook:disruptorBatchControl -PdisruptorControlOutputDir=docs/experiments/transport-comparison/disruptor-control-001 --console=plain
```

Повторный запуск требует нового каталога. Внутренний preflight — по100000сообщений
с4P на каждый batch limit. Тестовый CountingBarrier не используется в performance.
CSV,метрики каждого worker,environment,command,fork logs,исходники и SHA256
сохраняются отдельно. COMPLETE появляется после6JVM/90trials и results.txt.

Ожидаемое наблюдение: при увеличении batch throughput вырастет,consumer CPU
на сообщение и FULL/msg уменьшатся. При отсутствии воспроизводимого роста
в обоих forks гипотезу о значительной роли лимита нельзя принять по этому опыту.
Даже при росте нельзя разделить scan/barrier/sequence updates/scheduling по
этому единственному контролю. Новые profiler/counter запуски сюда не входят.

Дополнительный deterministic test: полностью опубликованный backlog1024,
без новых публикаций. При лимитах1/32/1024 наблюдается1024/32/1 успешных
barrier calls с суммами возвращённых диапазонов524800/16896/1024.
Декоратор считает **диапазоны**, а не instrumented availability loads;
код MultiProducerSequencer4.0.0 показывает последовательную проверку каждого
элемента этих диапазонов при полностью опубликованном backlog.
Этот тест подтверждает механизм повторных проверок, не долю его CPU time.

Review адаптера: один EventHandler/processor;sequence processor зарегистрирован
как gating;tryNext→fill→publish finally;borrowed event не уходит из callback;
consumer проверяет все10млн сообщений,после последнего halt,join перед post-check.
Elapsed охватывает run processor включая короткое завершение,setup вне timing.
Изменение benchmark-кода: параметризация лимита и допуск endOfBatch=false
при batch>1;исходная ветка при batch1 сохранена. Production не менялся.

Исправлен отдельный дефект metadata helper: waitFor до чтения большого stdout
мог блокировать git status при заполнении pipe. Теперь stdout перенаправлен
во временный файл с bounded wait;regression test проверяет100000символов.
Этот helper не выполняется в transfer timing и не объясняет медленный Disruptor.

Результаты и ручной анализ после выполнения:
[results.txt](disruptor-control-001/results.txt),
[analysis.md](disruptor-control-001/analysis.md).

Run завершён:6JVM/90trials,900млн сообщений без нарушений.
Median batch1/32/1024:1.471/18.088/18.330M/s;consumer CPU:
677.344/54.688/53.906ms на1Mmsg. Это12.293×/12.458× к batch1.
282JUnit executions прошли;CSV/source checksums проверены независимо.
