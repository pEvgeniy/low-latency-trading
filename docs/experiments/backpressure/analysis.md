# LLT-009.1 — выводы по локальному запуску

25 октября 2026. Intel Core i5-13600KF,20 logical processors, Windows11 amd64,
OpenJDK21+35-2513, G1, без affinity и дополнительных JVM flags. P/E cores и SMT
не контролировались. Base commit81a03d72876e2e37f8391863f9d851f2e12a5722, dirty working tree;
[точные sources и SHA-256](run-2026-10-25-cpuwork/sources/SHA256SUMS.txt).
Production queue не менялась. Полный clean build успешен:243 JUnit executions,
включая14 новых BackpressureTest; [сохранённый XML](run-2026-10-25-cpuwork/correctness-tests.xml).

Основной run:32 sequential JVMs,480 trials (160warmup+320measurement),
capacity1024,65 536 attempted/trial,1/4P+1C, consumer2048 dependent work iterations/message.
Данные: [run](run-2026-10-25-cpuwork/SUCCESS.txt), [все таблицы](results.md),
[машиночитаемый summary](summary.csv). Percentiles — медианы per-trial percentiles
диагностического pass; counters — суммы10 measurement trials throughput pass.

## Что показали четыре политики

Для CLOSED4P+1C:

| Policy | Throughput median msg/s | FULL total | Rejected total | Send p99 µs | Send p99.9 µs | Producer CPU median ms/trial |
|---|---:|---:|---:|---:|---:|---:|
| SPIN | 268596 | 398968333 | 0 | 95.95 | 336.80 | 906.25 |
| YIELD | 270187 | 114862096 | 0 | 71.70 | 138.00 | 945.31 |
| PARK | 67495 | 2369 | 0 | 1.60 | 15529.80 | 0.00* |
| REJECT | 253740 | 638019 | 638019 | 0.40 | 1.00 | 0.00* |

\* CPU0 и latency0 не означают бесплатную работу. CPU counters здесь дают грубые
кванты (часто15.625ms); короткая CPU-работа отдельных workers может дать нулевой delta.
В latency также встречаются нулевые значения из-за разрешения clock. Документация
ThreadMXBean гарантирует nanosecond precision, но не nanosecond accuracy.

**SPIN и YIELD.** При одинаковой CPU work consumer их throughput близок к269–270тыс.
msg/s. В4P YIELD дал меньшие send p99/p99.9, чем SPIN; универсальное преимущество
SPIN по latency не подтвердилось. YIELD уменьшил число FULL retries, но не producer CPU:
его median945ms против906ms SPIN. FULL — число попыток, а не время ожидания.

**PARK.** Producer CPU заметно ниже на уровне доступного counter. Однако throughput
упал примерно до67.5тыс.msg/s, E2E p99 вырос до6.47ms против4.45ms SPIN.
Consumer продолжает spin при EMPTY/PENDING, поэтому его CPU вырос с250ms до953ms/trial.
Экономия CPU producers не равна экономии CPU всего процесса: для CLOSED1P сумма
медиан producer+consumer CPU у PARK около938ms против484ms у SPIN.

Малый send p99 PARK требует осторожности. Producer быстро заполняет очередной burst,
потом редко надолго паркуется. В1P было63FULL/trial, то есть около0.096% сообщений:
даже p99.9 может почти не видеть этих редких пауз. В4P send p99.9 около15.5ms
хорошо показывает длинный хвост. Нельзя выбрать «лучший policy» только по p99.
Запрошенные10µs producer park не считаются реальной длительностью ожидания.

**REJECT.** Для CLOSED4P отвергнуто638019 из655360 attempted measured сообщений:
около97.35%. Все оставшиеся17341 доставлены. Throughput253740msg/s относится к реально
обработанным accepted сообщениям, а не к исходной интенсивности attempts. Время отказа
из отдельного pass: p50≈0,p99≈0.1µs,p99.9≈0.2µs с оговоркой о clock resolution.
Малые успешные send latency не компенсируют высокий rejection ratio.

## Расписание поступлений и coordinated omission

Target —1млн generated messages/s aggregate. В SCHEDULED4P фактическая median
generation rate составила270105(SPIN),271833(YIELD),67763(PARK),1000015(REJECT)msg/s.
Небольшое превышение1млн объясняется формулой N/(lastGeneration−epoch): первое событие
запланировано на epoch, а последнее на (N−1)/rate.

Send retry удерживает генератор на текущем сообщении. Поэтому SPIN/YIELD/PARK не
являются чистым open-loop этого target. Median trial lag p99 около176.8/175.7/889.3ms,
хотя E2E p99 от фактического создания всего4.34/5.21/6.37ms. Это разные интервалы:
большое отставание до создания нельзя скрывать хорошей latency уже созданных сообщений.
Отдельных scheduled-to-processing percentiles здесь не вычисляли; складывать p99 этих
двух популяций для получения нового p99 нельзя.

REJECT поддержал среднюю generation rate около target, сохранив scheduler jitter:
lag p99≈1.6µs, max≈146µs в throughput pass4P. Отвергнуто468608 из655360 attempts,
около71.50%; accepted ровно186752 в throughput pass (разность totals).
Диагностический pass имеет другую историю и184433 accepted latency samples;
эти counts нельзя смешивать. Consumer реально обработал около270тыс.msg/s.
Отказы позволили генератору продолжать расписание, а не повысили delivery rate.

## Occupancy, PENDING и корректность

Во всех16 (load,P,policy) конфигурациях диагностический sampler хотя бы раз увидел1024
occupied positions. Так как capacity1024, фактический max установлен:1024.
Чтение p−c учитывает RESERVED и PUBLISHED; сама sampling техника не гарантировала бы
точного max при меньших значениях. Throughput pass не читал private cursors.

Например, CLOSED4P PENDING totals за10 throughput trials:0SPIN,0YIELD,595PARK,1REJECT.
Это число наблюдений consumer, а не число уникальных holes или их суммарная длительность.
Нулевые observations не доказывают отсутствия коротких publication holes.

Во всех480 trials принятые сообщения доставлены ровно один раз; rejected IDs не
появились; payload invariant и порядок каждого producer сохранены. Это не отдельное
доказательство глобального ticket order: wrapper не записывает внутренние tickets.
Deterministic REJECT дал1024accepted/1024rejected, после запуска consumer извлечены
ровно1024 accepted; для retry policies доставлены все2048.

## Границы выводов

Один fork на configuration/pass; min–max trials показывает существенный разброс у
SPIN и YIELD (примерно168–273тыс.msg/s для CLOSED4P). Нестабильность исключительно
YIELD не установлена. Причины JIT/GC/placement/frequency/scheduling не разделены.
PARK снижает producer CPU в этой оболочке, но влияет на batching и загрузку consumer.
REJECT быстрее прекращает неуспешную отправку, но серия не проверяет монотонный рост
rejections при разных интенсивностях: scheduled target выбран только один.

Результат относится к коротким finite trials с artificial consumer work, public wrapper
и online correctness checks. Это не latency production trading pipeline, не универсальная
рекомендация policy и не доказательство steady state. Предыдущий park-consumer pilot
с partial CSV помечен [ABORTED](run-2026-10-25/ABORTED.txt) и полностью исключён из сравнения.
Benchmark/profiling или следующий этап отдельно согласуются.
