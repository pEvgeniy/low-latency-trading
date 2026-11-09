package org.hft.benchmarks.transport;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** Post-processing only, never executes in workers. Reads persisted CSV, excludes warmups. */
final class SummaryReporter {
    record Row(String transport, int producers, int batch, int fork, double throughput,
               double full, double consumed, double bytes, double cpu, double gc, double gcMs) { }

    static List<Row> read(Path path) throws IOException {
        List<Row> result = new ArrayList<>();
        for (String line : Files.readAllLines(path).subList(1, Files.readAllLines(path).size())) {
            String[] c = line.split(",");
            if (!c[6].equals("measurement")) continue;
            for (int i = 11; i <= 14; i++) if (!c[i].equals("0")) throw new IOException("invalid CSV result");
            result.add(new Row(c[1], Integer.parseInt(c[2]), Integer.parseInt(c[3]), Integer.parseInt(c[4]),
                    number(c[8]), number(c[9]), number(c[10]), number(c[15]), number(c[16]), number(c[17]), number(c[18])));
        }
        return result;
    }
    static double number(String value) { return value.equals("UNAVAILABLE") ? Double.NaN : Double.parseDouble(value); }
    static double median(List<Row> rows, ToDoubleFunction<Row> f) {
        double[] values = rows.stream().mapToDouble(f).sorted().toArray();
        if (values.length == 0 || Arrays.stream(values).anyMatch(Double::isNaN)) return Double.NaN;
        return (values[(values.length - 1) / 2] + values[values.length / 2]) / 2;
    }
    static String fmt(double value) { return Double.isNaN(value) ? "UNAVAILABLE" : String.format(Locale.ROOT, "%.3f", value); }
    static List<Row> select(List<Row> rows, String kind, int producers, int batch) {
        return rows.stream().filter(r -> r.transport.equals(kind) && r.producers == producers && r.batch == batch).toList();
    }
    static String table(List<Row> rows) {
        StringBuilder s = new StringBuilder("| Transport | 1P | 2P | 4P | 8P |\n|---|---:|---:|---:|---:|\n");
        for (var kind : TransportAdapter.Kind.values()) {
            s.append("| ").append(kind);
            for (int p : new int[]{1, 2, 4, 8}) s.append(" | ").append(fmt(median(select(rows, kind.name(), p, 1), r -> r.throughput / 1e6)));
            s.append(" |\n");
        }
        return s.toString();
    }
    static String details(List<Row> rows, boolean batching) {
        StringBuilder s = new StringBuilder("| Transport | P | batch | median M/s | min–max M/s | fork1 / fork2 median M/s | B/msg | CPU ms / 1M msg | FULL/msg | GC count sum | GC ms sum |\n|---|---:|---:|---:|---|---|---:|---:|---:|---:|---:|\n");
        for (var kind : TransportAdapter.Kind.values()) for (int p : new int[]{1, 2, 4, 8}) for (int batch : new int[]{1, 32}) {
            List<Row> group = select(rows, kind.name(), p, batch);
            if (group.isEmpty()) continue;
            if (group.size() != 20) throw new IllegalStateException("incomplete measurement group");
            s.append("| ").append(kind).append(" | ").append(p).append(" | ").append(batch)
                    .append(" | ").append(fmt(median(group, r -> r.throughput / 1e6)))
                    .append(" | ").append(fmt(group.stream().mapToDouble(r -> r.throughput / 1e6).min().orElseThrow()))
                    .append("–").append(fmt(group.stream().mapToDouble(r -> r.throughput / 1e6).max().orElseThrow()))
                    .append(" | ").append(fmt(median(group.stream().filter(r -> r.fork == 1).toList(), r -> r.throughput / 1e6)))
                    .append(" / ").append(fmt(median(group.stream().filter(r -> r.fork == 2).toList(), r -> r.throughput / 1e6)))
                    .append(" | ").append(fmt(median(group, r -> r.bytes / r.consumed)))
                    .append(" | ").append(fmt(median(group, r -> r.cpu / r.consumed)))
                    .append(" | ").append(fmt(median(group, r -> r.full / r.consumed)))
                    .append(" | ").append(fmt(group.stream().mapToDouble(Row::gc).sum()))
                    .append(" | ").append(fmt(group.stream().mapToDouble(Row::gcMs).sum())).append(" |\n");
        }
        return s.toString();
    }

    static void write(Path output) throws IOException {
        List<Row> rows = read(output.resolve("raw/trials.csv")), batch = read(output.resolve("raw/agrona-batching.csv"));
        if (rows.size() != 320 || batch.size() != 40) throw new IOException("missing measurements");
        String results = "LLT-010.3 — локальный сравнительный эксперимент\n\n"
                + "Выполнено: 32 основные JVM / 480 trials (160 warmup + 320 measurement); "
                + "4 отдельные batching JVM / 60 trials (20 warmup + 40 measurement).\n"
                + "Каждый trial: 10000000 сообщений, новая очередь и platform threads; все проверки пройдены.\n"
                + "Throughput: млн сообщений/с, median по 20 measurement trials двух forks; warmup исключён.\n\n"
                + table(rows) + "\nМетрики: median отношения на trial; min/max и fork medians — throughput.\n"
                + "CPU ms / 1M msg = сумма CPU ns workers / число сообщений (численно ns/msg). GC суммы — только measurement trials.\n\n"
                + details(rows, false) + "\nОтдельный Agrona batching experiment:\n\n" + details(batch, true);
        Files.writeString(output.resolve("results.txt"), results, StandardOpenOption.CREATE_NEW);
        Row winner = rows.stream().max(Comparator.comparingDouble(r -> median(select(rows, r.transport, r.producers, 1), Row::throughput))).orElseThrow();
        StringBuilder analysis = new StringBuilder("# LLT-010.3 — анализ\n\n## 1. Максимальный throughput\n\nПо медиане measurement trials лучшая конфигурация: ")
                .append(winner.transport).append(", ").append(winner.producers).append("P: ")
                .append(fmt(median(select(rows, winner.transport, winner.producers, 1), r -> r.throughput / 1e6))).append(" млн сообщений/с. Это результат данного workload и машины.\n\n## 2. Масштабирование\n\n").append(table(rows));
        for (var kind : TransportAdapter.Kind.values()) {
            double one = median(select(rows, kind.name(), 1, 1), Row::throughput);
            double eight = median(select(rows, kind.name(), 8, 1), Row::throughput);
            analysis.append("\n").append(kind).append(": отношение throughput 8P/1P = ").append(fmt(eight / one)).append(".\n");
        }
        analysis.append("\n## 3. Allocation JCTools\n\n");
        for (int p : new int[]{1, 2, 4, 8}) analysis.append(p).append("P: ")
                .append(fmt(median(select(rows, "JCTOOLS_ALLOCATING", p, 1), r -> r.bytes / r.consumed))).append(" B/msg.\n\n");
        analysis.append("Объекты Quote создаются один раз на сообщение, повторные offer используют тот же объект. "
                + "Измерена стоимость allocating пути целиком. Долю изменения throughput, вызванную allocation, "
                + "установить нельзя: нет контролируемого non-allocating варианта; GC deltas не изолируют эту причину.\n\n"
                + "## 4. Возможные объяснения\n\nCustom передаёт два long в heap-массивах с ticket publication; "
                + "Agrona — binary records с заголовком и padding в direct buffer; JCTools передаёт ссылки на immutable heap objects; "
                + "Disruptor MULTI использует preallocated events, publication availability и gating sequence. "
                + "Различия layout, publication, CAS retries, object lifetime и обращений к памяти могут влиять на результат. "
                + "FULL отражает только внешние неудачные попытки, внутренние CAS retries не измерены.\n\n"
                + "## 5. Agrona batching\n\n").append(details(batch, true));
        double b1 = median(select(batch, "AGRONA", 4, 1), Row::throughput);
        double b32 = median(select(batch, "AGRONA", 4, 32), Row::throughput);
        analysis.append("\nОтношение median batch32/batch1 = ").append(fmt(b32 / b1)).append(". "
                + "Это изменение лимита read, фактический размер каждой порции не записывался. "
                + "Batch32 не включён в основную таблицу.\n\n"
                + "## 6. Ограничения причинных выводов\n\nНет CPU affinity; размещение на P/E cores и миграции не записывались. "
                + "Не измерены hardware counters, cache misses/coherence traffic, CAS failures, частоты/температуры и scheduling events. "
                + "CPU time — совокупная занятость workers, а не число циклов или системная загрузка; GC counters относятся ко всей JVM. "
                + "Нельзя однозначно разделить contention, coherence, GC и scheduling по одному throughput и CPU time. "
                + "Два forks не дают надёжного статистического описания всей вариативности машины.\n\n"
                + "## 7. Более строгое сравнение\n\nНужны отдельные контролируемые опыты: сопоставимая эффективная capacity, "
                + "одинаковые представление payload и ownership, контролируемое размещение потоков и топология CPU, "
                + "больше forks и повторов с перемешанным порядком. Для причинных гипотез — отдельное profiling/counter измерение с оценкой overhead, "
                + "allocation control и запись scheduler/frequency/thermal состояния. Эти дополнительные эксперименты здесь не выполнялись.\n\n"
                + "## Границы и корректность методики\n\nElapsed = max(worker.end) − min(worker.start); в интервал входят payload generation, "
                + "retry SPIN и consumer validation, но не создание очереди/потоков/CSV. CPU/allocation deltas немного шире таймера "
                + "из-за граничных management calls. GC snapshot берётся до start gate и после done всех workers, поэтому граница шире elapsed. "
                + "Проверка per-producer sequence fail-fast: успешные строки имеют нулевые lost/duplicate/order/payload violations; "
                + "ошибочный trial не записывается как успешный.\n\n"
                + "Agrona 32 KiB — bytes, остальные capacity1024 — элементы; 16-byte payload плюс 8-byte header "
                + "даёт до 1365 records без wrap padding, что не эквивалентно 1024 slots. "
                + "Agrona read limit1 и Disruptor maxBatchSize1; JCTools poll, без relaxedPoll/pooling. "
                + "Disruptor timer охватывает processor.run, включая короткое завершение после последнего handler callback. "
                + "JCTools poll может внутренне ждать publication; внешняя отмена дополнена hard timeout/kill fork. "
                + "Общий adapter dispatch и проверки входят в workload; изоляция в отдельной JVM оставляет JIT возможность специализации, "
                + "фактический inlining не исследовался. Fresh workers/queues на каждый trial и 5 warmup не гарантируют отсутствия дальнейшей JIT-компиляции. "
                + "Фоновые OS/IDE нагрузки не контролировались; одновременно с запуском не запускались наши тесты или профилировщики. "
                + "Default GC/heap сохранены, эффективные настройки записаны по каждой JVM. "
                + "С LLT-007/009 напрямую не сравниваем; latency percentiles не измерялись.\n");
        Files.writeString(output.resolve("analysis.md"), analysis, StandardOpenOption.CREATE_NEW);
    }
}
