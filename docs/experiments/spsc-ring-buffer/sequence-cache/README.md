# SPSC: кеширование peer sequence

22 октября 2026. Codex реализовал изменение по прямому запросу пользователя.
Сохранены исходники и raw results в before/ и after/. Исходный baseline в родительской
папке остаётся историческим; before/ содержит новый прогон непосредственно перед изменением.

## Гипотеза и эксперимент

Гипотеза: acquire peer cursor на каждое сообщение не нужен, если предыдущее acquire
уже подтвердило доступный префикс сообщений или свободных ячеек. Кеширование уменьшает
число обращений к peer cursor на source level и может увеличить throughput.
Release каждой публикации/освобождения сохраняется, padding и batching не добавлены.
Фактическое число acquire/cache misses и hardware-причина timing не измерялись.

Сначала повторён неизменённый baseline, затем добавлены кеши и пройдены clean build/tests,
после чего выполнен candidate. Одинаковая команда:

```powershell
$env:JAVA_HOME = 'C:/Users/progg/.jdks/openjdk-21'
.\gradlew.bat :trading-orderbook:spscRingBuffer --console=plain
```

На вариант: correctness 10 млн, 3 JVM forks, в каждой 3 warmup, 1 allocation diagnostic,
5 measurements; каждая серия по 10 млн, capacity1024, та же validation и timeout180s.
Tests и benchmarks не запускались одновременно. Runner и JVM flags между вариантами
не менялись. Windows11/amd64, i5-13600KF, Oracle OpenJDK21+35-2513, 20 processors,
worker JVM args=[]; без affinity/контроля CPU частот. Working tree незакоммичен.

Критерий отклонения реализации: нарушение FIFO/payload/полноты доставки, overwrite,
ошибки overflow или allocations в штатном transfer loop. Критерий отказа от performance
вывода: отсутствие устойчивого улучшения при воспроизводимых измерениях; один A/B
без чередования и контроля внешних факторов не устанавливает устойчивое ускорение.

## Изменение и корректность

- cachedConsumerSequence читает/пишет только Producer. Когда producer-cache>=capacity,
  Producer делает acquire consumerSequence и повторяет проверку. Если по обновлённой
  границе места нет, возвращает false, не изменяя payload.
- cachedProducerSequence читает/пишет только Consumer. Дойдя до известной границы,
  Consumer делает acquire producerSequence и повторяет EMPTY check.
- Одно acquire упорядочивает доступ ко всему подтверждённому префиксу. Оно не обязано
  повторяться перед каждой ячейкой: действия владельца кеша следуют после него в program order.
  Последующие release peer могут открыть новые ячейки, но кеш их не разрешает до refresh.
- Кеши консервативны. Producer может не знать о недавно освобождённых ячейках, Consumer —
  о новых публикациях; обновление выполняется при достижении известной границы.
- Кеш Producer отстаёт от его позиции максимум на capacity: при достижении границы
  без обновления нельзя продвинуться дальше. Поэтому разность остаётся небольшой и
  signed overflow не ломает >=capacity. Consumer проверяет равенство границы,
  а не signed ordering cursors. Индексация маской не менялась.

Операции O(1), память O(capacity)+два long; allocations в штатном offer/poll не добавлены.
Контракт ровно одного writer каждой роли сохранён. False offer/poll не меняют
payload/target, хотя обновление соответствующего локального кеша возможно.

## Проверки и результаты

Clean build, 115 JUnit tests без failures/errors. Три новых случая проверяют refresh
после partial drain, чтение нового опубликованного префикса и EMPTY→nonempty,
включая переходы Long.MAX_VALUE→Long.MIN_VALUE и -1→0. Старые model/skew/full tests прошли.
Во всех correctness/warmup/diagnostic/measurement сериях обоих вариантов
Processed=10000000, Invalid=0. В каждой diagnostic серии Producer/Consumer=0/0 bytes
по приблизительным ThreadMXBean counters. Zero-GC всей JVM не заявляется.

| Вариант | Min | Median | Max |
|---|---:|---:|---:|
| Before: acquire на каждое сообщение | 52.223 | 82.754 | 98.138 |
| After: кеширование peer sequence | 85.598 | 141.529 | 179.889 |

Единицы: млн доставленных сообщений/с; 15 trial rates на вариант. Median after выше
в этом локальном A/B. Диапазоны пересекаются, есть существенный разброс, trials короткие,
порядок только before→after. Вывод ограничен наблюдением этого запуска; устойчивое
ускорение и конкретная CPU-причина не доказаны. Это component throughput с validation,
не latency сообщения и не сравнительный benchmark с другими очередями.

Метод timing, ограничения warmup и counters — в [основном описании](../README.md).
Memory ordering: [Java21 VarHandle](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/VarHandle.html).
