# Почему Disruptor был медленным в LLT-010.3

## Вывод

В4P/1C аномалия воспроизводится при maxBatchSize1. Увеличение лимита до32/1024
дало12.293×/12.458× throughput. Это сильное экспериментальное свидетельство
влияния конфигурации batch limit на измеренный путь. Correctness-дефект
claim/publish/gating в адаптере при review и тестировании не обнаружен.

Исходная таблица измерила особенно дорогой для Disruptor режим без batching.
Она не обосновывает универсальный вывод о медленном Disruptor или стоимости CAS.
Первоначальный8P разрыв17.3× этот контроль отдельно не раскладывает:здесь только4P.

## Реальное выполнение и результаты

Disruptor4.0.0,MULTI,BusySpin,1024slots,4platform producers и1consumer.
6отдельных JVM последовательно,shuffled seed20261030;в каждой5warmup и
10measurement trials,по10000000сообщений. Всего90trials/900млн сообщений.
Preflight:по100000сообщений для каждого лимита. Все проверки доставки,
payload и per-producer order прошли. Affinity и JVM tuning отсутствуют.

В transfer path изменён только параметр batch limit и разрешены
endOfBatch=false callbacks при batch>1. Та же validation на каждом событии,
send/retry,новые workers/queue на trial,start gate и timer boundaries.
В batch1 проверка !endOfBatch имеет прежнее поведение. Счётчики диагностического
теста не используются в performance. Архив исходного run-001 не менялся.

Median по20measurement trials;CPU — ms на1млн сообщений.

| maxBatchSize | Throughput M/s | Fork1 / fork2 M/s | CPU consumer | CPU producers sum | CPU total | FULL/message |
|---:|---:|---|---:|---:|---:|---:|
| 1 | 1.471 | 1.494 / 1.461 | 677.344 | 2644.531 | 3321.875 | 22.278 |
| 32 | 18.088 | 19.606 / 16.985 | 54.688 | 211.719 | 266.406 | 0.053 |
| 1024 | 18.330 | 17.562 / 21.417 | 53.906 | 213.281 | 268.750 | 0.007 |

Это медианы отдельных метрик:сумма медиан может отличаться от медианы суммы.
Min/max:batch1 —1.353–1.550M/s;32 —15.131–23.078;1024 —13.465–22.216.
Рост виден в обоих forks. Между32 и1024 разница медиан лишь1.34%,диапазоны
и fork medians перекрываются:оснований утверждать превосходство1024 нет.
Фактические размеры batches и latency не измерялись.

У batch1/32 все measurement worker allocation deltas0. У1024 один producer-1
delta712bytes:fork1,trial10,index0-based. Медиана0B/msg;весь run не объявляется
zero-allocation. Trial сохранён в сводке,причина allocation не установлена.

## Механизм по исходникам и тесту

BatchEventProcessor4.0.0 вызывает barrier.waitFor(nextSequence),затем ограничивает
обработку через maxBatchSize. В MULTI barrier обращается к
getHighestPublishedSequence,проверяющему availability markers диапазона.
При backlog и maxBatchSize1 следующие итерации могут повторно проверять
уже просмотренные будущие sequences. После каждого batch обновляется
consumer sequence и выполняется новый проход barrier.

Первичные исходники точной версии сохранены с лицензиями и SHA256:
[BatchEventProcessor](../run-001/raw/disruptor-source-inspection/BatchEventProcessor.java),
[ProcessingSequenceBarrier](../run-001/raw/disruptor-source-inspection/ProcessingSequenceBarrier.java),
[MultiProducerSequencer](../run-001/raw/disruptor-source-inspection/MultiProducerSequencer.java).
Текущий harness сохранён в raw/sources.

В deterministic test заранее опубликованы1024events;producer во время consume
отсутствует. CountingBarrier оборачивает настоящий library barrier:

| maxBatchSize | Успешных barrier calls | Сумма длин возвращённых диапазонов | Элементов диапазона/event |
|---:|---:|---:|---:|
| 1 | 1024 | 524800 | 512.5 |
| 32 | 32 | 16896 | 16.5 |
| 1024 | 1 | 1024 | 1 |

Пример для1:диапазон0..1023,затем1..1023,затем2..1023 и т.д.
Это измеренные вызовы и возвращённые диапазоны. По исходникам при полностью
опубликованном backlog каждый их элемент проверяется внутри sequencer.
Тест не инструментирует отдельные marker loads и не считает hardware instructions.
Он подтверждает механизм повторной работы в этом сценарии,не утверждая,
что такой backlog сохранялся на всём performance transfer loop.

Снижение CPU consumer и FULL producers согласуется с устранением значительной
доли этой работы. Контроль меняет вместе scan frequency,barrier calls,
sequence updates и backpressure/scheduling;их отдельные вклады не измерены.
Приписывать весь выигрыш только marker scan было бы слишком сильно.

## Review адаптера

- Один EventHandler/processor,MULTI,правильная gating sequence до публикаций.
- tryNext→fill→publish finally;каждый claim публикуется. Ошибка прекращает trial.
- Event используется только в callback;payload читается до освобождения slot.
- Validation проверяет каждое событие,включая batch>1;после последнего halt,
  итоговый progress processor,shutdown/join и post-validation до записи результата.
- Setup вне timing. Elapsed=min(start)..max(end);consumer end включает краткое
  завершение processor.run. Отдельный shutdown overhead не измерялся.

Нет обнаруженной ошибки передачи/подсчёта. maxBatchSize1 функционально выполняет
требование «batching off»,но создаёт дорогой путь конкретного library processor.
Представлять его результат общей характеристикой Disruptor было бы ошибкой
интерпретации benchmark. Старые числа других библиотек не являются новым A/B
с этим контролем;можно отметить лишь исчезновение разрыва по порядку величины.

Исправлен отдельный дефект metadata helper:waitFor до чтения большого stdout
мог заполнить pipe и заблокировать git status при накоплении raw-файлов.
Теперь output направлен во временный файл с bounded wait;regression test
100000символов прошёл. Это вне transfer timing и не объясняет1.5M/s.

## Проверки и ограничения

clean build и последующий финальный build успешны;финальный набор282JUnit
executions,0failures/errors/skipped. Добавлены concurrent batch tests,
deterministic backlog test,plan test и metadata regression test.
Независимо прочитаны90trial rows и450worker rows:полнота6конфигураций,
worker counts,CPU/bytes/FULL sums,elapsed/throughput,GC и source checksums сошлись.
Архивные source checksums исходного run-001 также проверены.
Evidence:raw/verification/validation.json,JUnit XML и исходник нового теста.

Нет affinity,hardware counters,profiling,учёта P/E placement,migrations,frequency
и temperature. Два forks недостаточны для точного ранжирования32 vs1024.
CPU/allocation boundaries чуть шире таймера;GC counters JVM-wide. Другие
библиотеки в этом контроле не измерялись. Новые profiler runs и следующий
учебный этап не запускались.
