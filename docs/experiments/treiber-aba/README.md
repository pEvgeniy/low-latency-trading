# LLT-006.3 — Treiber Stack ABA

Codex реализовал упражнение по прямому запросу пользователя 22 октября 2026.
Пакет `org.hft.experiments.treiber`, существующий `experiments` source set.
Два небольших intrusive стека с push(Node)/pop(), production OrderBook не менялся.

## Детерминированный сценарий

Начальное состояние — три **различных объекта** A → B → C → null.

1. Первый поток внутри обычного pop-loop читает head=A и successor=B.
   Package-private PopProbe после обоих чтений открывает `captured` и ждёт `abaDone`.
2. Второй после `captured.await()` снимает A, снимает B и возвращает **тот же** A.
   Получается A → C; B остаётся у второго потока вне стека.
3. Второй проверяет цепочку A → C и открывает `abaDone`.
4. Первый выполняет сохранённую попытку CAS, затем продолжает стандартный pop-loop.
5. После join обоих потоков coordinator проверяет весь оставшийся список по identity,
   а не только значение head. Diagnostic traversal также выявляет циклы.

Latch задаёт read-next → ABA → stale CAS без sleep. Поток2 больше не меняет stack
после открытия abaDone, поэтому diagnostic traversal в этот момент и после join
выполняется без конкурентных writers. Result lists принадлежат потоку1 до join.
Ошибки actors передаются coordinator; latch timeout5s, join timeout10s на actor.
При interruption coordinator прерывает actors с interruptible waits.

## Результат запуска

```yaml
Experiment: LLT-006.3 — Treiber Stack ABA

AtomicReference:
  Stale CAS: SUCCESS
  ABA detected: false
  Stack corrupted: true

AtomicStampedReference:
  Stale CAS: FAILED
  ABA detected: true
  Stack corrupted: false
```

У UnsafeTreiberStack head содержит AtomicReference<Node>. Старый CAS(A,B) успешен:
он возвращает B в стек, хотя B уже извлечён другим потоком. Фактическая оставшаяся
цепочка B → C, ожидаемая C. Это нарушение ownership и последовательной семантики
push/pop, даже если цепочка остаётся ацикличной. Первый pop возвращает A.

У StampedTreiberStack head содержит AtomicStampedReference<Node>:

| Изменение | Head после него |
|---|---|
| Создание | (null,0) |
| push C, push B, push A | (A,3) |
| Второй pop A | (B,4) |
| Второй pop B | (C,5) |
| Второй push прежнего A | (A,6) |
| Первый CAS((A,3),(B,4)) | FAILED, остаётся (A,6) |
| Retry: заново прочитать A.next=C, CAS((A,6),(C,7)) | SUCCESS, (C,7) |

Каждое успешное изменение head увеличивает stamp на1. Неудачный CAS и pop пустого
стека stamp не изменяют. Каждая попытка push/pop получает согласованную пару
через `head.get(int[] stampHolder)`; отдельных getReference/getStamp нет.
После failed CAS pop перечитывает **и пару, и next**, не переносит устаревший B
в следующую попытку. PopProbe вызывается из того же loop, что использует public pop;
тест не выполняет CAS вместо стека и не исправляет его состояние вручную.

`ABA detected` здесь означает отклонение конкретной сохранённой пары в заранее
известном сценарии с одинаковым head и изменившимся stamp. В общем случае failed CAS
сам по себе не различает ABA и обычное изменение head другим потоком.

## Контракт узлов, JMM и ограничения

- Node имеет immutable String value и package-private volatile next. Equals остаётся
  identity-based. Метки A/B/C служат только отчёту, CAS работает по ссылкам.
- Push принимает ненулевой node, который принадлежит вызывающему потоку и сейчас
  не находится ни в одном стеке. Один node нельзя одновременно push двумя writers,
  push повторно без pop или помещать в два стека. Эти preconditions не проверяются
  дорогим глобальным registry. После успешного push caller не меняет links.
- Pop возвращает сам node либо null для пустого стека. После pop node может быть
  повторно помещён владельцем, хотя stale readers ещё держат ссылки. Next намеренно
  не очищается после pop: последующая очистка могла бы затереть link повторно
  опубликованного node. Старый next не означает, что successor принадлежит caller.
- Atomic head публикует node/links; volatile next делает повторное изменение link
  при reuse и чтение stale reader корректными по JMM. Volatile не предотвращает ABA.
  Stamped CAS отбрасывает попытки, чей head/next мог устареть из-за изменения head,
  при условии, что старая пара reference+stamp ещё не повторилась.
- CountDownLatch создаёт happens-before для каждой границы сценария; join публикует
  результат coordinator. Версия увеличивается нашим CAS-loop, автоматически API
  её не ведёт. Int stamp может обернуться после2^32 успешных изменений; бесконечной
  защиты нет. Wraparound здесь не моделируется.
- Это managed-Java nodes: память не освобождается вручную, пока stale reader держит
  ссылку. Stamping не заменяет reclamation для off-heap/native memory и не разрешает
  произвольно менять внутренние links узлов в стеке.
- Одна CAS-попытка O(1), число retries не ограничено, fairness/wait-freedom отдельной
  операции не обещаются. Память стека O(n), diagnostic chain O(n) времени и памяти.
  Stamped операции выделяют int[1] на вызов; AtomicStampedReference может создавать
  внутренние пары. Allocations и latency не измерялись, zero-allocation не заявляется.

## Проверки и воспроизведение

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat clean build :trading-orderbook:treiberAba --console=plain
.\gradlew.bat :trading-orderbook:testAba --console=plain
```

Выполнено на Windows11/OpenJDK21. Clean build и main прошли, всего165 JUnit executions,
из них22 новых Treiber:10 unsafe reproductions,10 stamped reproductions и2 sequential
tests. Проверены полный remaining chain, resurrection B, return A, outcomes[true] против
[false,true], expected stamps[3,6] у попыток stamped pop. Sequential tests проверяют
empty/null/LIFO, reuse detached node, stamp при каждом push/pop и неизменность при
empty pop/null push. Repeated tests проверяют harness; общий correctness всех возможных
interleavings ими не доказан. Benchmarks и profiling не запускались.

## Первоисточники

- [AtomicStampedReference Java21: согласованная пара и CAS](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicStampedReference.html).
- [CountDownLatch Java21: memory consistency](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CountDownLatch.html).
- [JLS17.4.5: volatile и happens-before](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
