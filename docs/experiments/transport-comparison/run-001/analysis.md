# LLT-010.3 — анализ

## 1. Максимальный throughput

По медиане measurement trials лучшая конфигурация: JCTOOLS_ALLOCATING, 8P: 25.318 млн сообщений/с. Это результат данного workload и машины.

## 2. Масштабирование

| Transport | 1P | 2P | 4P | 8P |
|---|---:|---:|---:|---:|
| CUSTOM | 19.088 | 13.292 | 10.416 | 7.343 |
| AGRONA | 24.267 | 18.968 | 15.937 | 19.491 |
| JCTOOLS_ALLOCATING | 21.949 | 18.916 | 20.217 | 25.318 |
| DISRUPTOR_MULTI | 1.518 | 1.598 | 1.485 | 1.460 |

CUSTOM: отношение throughput 8P/1P = 0.385.

AGRONA: отношение throughput 8P/1P = 0.803.

JCTOOLS_ALLOCATING: отношение throughput 8P/1P = 1.153.

DISRUPTOR_MULTI: отношение throughput 8P/1P = 0.961.

Custom снижается на каждом шаге 1→2→4→8P. Agrona снижается до4P,
затем восстанавливается при8P, оставаясь ниже1P. JCTools после снижения при2P
восстанавливается при4P и достигает максимума при8P, несмотря на32B/msg.
Disruptor остаётся в диапазоне медиан1.460–1.598M/s; это данный режим без batching.

## 3. Allocation JCTools

1P: 32.000 B/msg.

2P: 32.000 B/msg.

4P: 32.000 B/msg.

8P: 32.000 B/msg.

Объекты Quote создаются один раз на сообщение, повторные offer используют тот же объект. Измерена стоимость allocating пути целиком. Долю изменения throughput, вызванную allocation, установить нельзя: нет контролируемого non-allocating варианта; GC deltas не изолируют эту причину.

У Custom и Agrona все measurement worker allocation deltas равны0. У JCTools
каждый producer имеет ровно32B/message, consumer0; в80measurement trials
суммарный GC count delta84, collection time93ms. Это JVM-wide counters,
не отдельное измерение stop-the-world pause distribution.

У Disruptor медиана0B/msg, однако в8P/fork1/trial9 (measurement, index0-based)
consumer выделил776bytes. Остальные measurement worker deltas Disruptor равны0.
Причина этого одиночного allocation не установлена; **весь Disruptor run нельзя
назвать zero-allocation**. Значение сохранено в raw, trial не исключался из сводки.

## 4. Возможные объяснения

Custom передаёт два long в heap-массивах с ticket publication; Agrona — binary records с заголовком и padding в direct buffer; JCTools передаёт ссылки на immutable heap objects; Disruptor MULTI использует preallocated events, publication availability и gating sequence. Различия layout, publication, CAS retries, object lifetime и обращений к памяти могут влиять на результат. FULL отражает только внешние неудачные попытки, внутренние CAS retries не измерены.

Факт из исходников Disruptor4.0.0: `BatchEventProcessor` сначала вызывает
`sequenceBarrier.waitFor(nextSequence)`, затем ограничивает возвращённый диапазон
через maxBatchSize. `ProcessingSequenceBarrier` вызывает
`MultiProducerSequencer.getHighestPublishedSequence`, который проверяет availability
последовательностей от requested sequence до доступной верхней границы.
При maxBatchSize1 и backlog возможен повторный проход перекрывающихся диапазонов
на каждом событии. Это важная особенность выбранной конфигурации. Гипотеза:
она существенно увеличивает consumer CPU cost и FULL retries. Доля её влияния
**не измерена**; profiling или контролируемый вариант не выполнялись.
По этому результату нельзя судить об обычном batching-режиме Disruptor.
Точные файлы с лицензиями и checksums сохранены в
[raw/disruptor-source-inspection](raw/disruptor-source-inspection/).

## 5. Agrona batching

| Transport | P | batch | median M/s | min–max M/s | fork1 / fork2 median M/s | B/msg | CPU ms / 1M msg | FULL/msg | GC count sum | GC ms sum |
|---|---:|---:|---:|---|---|---:|---:|---:|---:|---:|
| AGRONA | 4 | 1 | 13.969 | 13.166–24.379 | 15.307 / 13.883 | 0.000 | 350.781 | 0.012 | 0.000 | 0.000 |
| AGRONA | 4 | 32 | 16.776 | 13.707–24.025 | 16.116 / 17.484 | 0.000 | 285.938 | 0.015 | 0.000 | 0.000 |

Отношение median batch32/batch1 = 1.201. Это изменение лимита read, фактический размер каждой порции не записывался. Batch32 не включён в основную таблицу.

Локальное увеличение медианы20.1%; CPU cost снизился350.781→285.938ms/1Mmsg.
Диапазоны min/max перекрываются. Основной Agrona4P дал15.937M/s, а отдельно
повторённый batch1 —13.969M/s; это ещё один признак вариативности окружения.
Сравнение batching берёт собственный batch1 control из отдельного эксперимента.

## 6. Ограничения причинных выводов

Нет CPU affinity; размещение на P/E cores и миграции не записывались. Не измерены hardware counters, cache misses/coherence traffic, CAS failures, частоты/температуры и scheduling events. CPU time — совокупная занятость workers, а не число циклов или системная загрузка; GC counters относятся ко всей JVM. Нельзя однозначно разделить contention, coherence, GC и scheduling по одному throughput и CPU time. Два forks не дают надёжного статистического описания всей вариативности машины.

## 7. Более строгое сравнение

Нужны отдельные контролируемые опыты: сопоставимая эффективная capacity, одинаковые представление payload и ownership, контролируемое размещение потоков и топология CPU, больше forks и повторов с перемешанным порядком. Для причинных гипотез — отдельное profiling/counter измерение с оценкой overhead, allocation control и запись scheduler/frequency/thermal состояния. Эти дополнительные эксперименты здесь не выполнялись.

## Границы и корректность методики

Elapsed = max(worker.end) − min(worker.start); в интервал входят payload generation, retry SPIN и consumer validation, но не создание очереди/потоков/CSV. CPU/allocation deltas немного шире таймера из-за граничных management calls. GC snapshot берётся до start gate и после done всех workers, поэтому граница шире elapsed. Проверка per-producer sequence fail-fast: успешные строки имеют нулевые lost/duplicate/order/payload violations; ошибочный trial не записывается как успешный.

Agrona 32 KiB — bytes, остальные capacity1024 — элементы; 16-byte payload плюс 8-byte header даёт до 1365 records без wrap padding, что не эквивалентно 1024 slots. Agrona read limit1 и Disruptor maxBatchSize1; JCTools poll, без relaxedPoll/pooling. Disruptor timer охватывает processor.run, включая короткое завершение после последнего handler callback. JCTools poll может внутренне ждать publication; внешняя отмена дополнена hard timeout/kill fork. Общий adapter dispatch и проверки входят в workload; изоляция в отдельной JVM оставляет JIT возможность специализации, фактический inlining не исследовался. Fresh workers/queues на каждый trial и 5 warmup не гарантируют отсутствия дальнейшей JIT-компиляции. Фоновые OS/IDE нагрузки не контролировались; одновременно с запуском не запускались наши тесты или профилировщики. Default GC/heap сохранены, эффективные настройки записаны по каждой JVM. С LLT-007/009 напрямую не сравниваем; latency percentiles не измерялись.
