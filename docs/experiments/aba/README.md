# LLT-006.2 — ABA

Реализация Codex по прямому запросу пользователя 22 октября 2026.
Класс `org.hft.experiments.aba.AbaExperiment` в существующем `experiments` source set;
production/domain code не менялся, dependencies не добавлены.

## Детерминированный порядок

В каждом сценарии два новых platform threads и общий atomic object:

1. Первый actor сохраняет первоначальное ожидание и открывает `readDone`.
2. Первый ждёт `abaDone`. Второй после `readDone.await()` выполняет A → B → A.
3. Второй открывает `abaDone` только после обоих изменений.
4. Первый делает CAS с **первоначальным** ожиданием и сохраняет результат.
5. Coordinator после join обоих actors читает результаты и final state.

`countDown` happens-before успешного возврата соответствующего `await`: начальное
чтение гарантированно предшествует ABA, ABA гарантированно предшествует stale CAS.
Это порядок операций, а не требование, чтобы первый actor физически успел припарковаться.
Join публикует результаты coordinator. Поля результатов — массивы с одним writer;
coordinator читает их только после join, поэтому дополнительный volatile не нужен.

Ожидания latch ограничены5s, join каждого actor10s; ошибки actors передаются coordinator.
При ошибке latch освобождает peer, успешный результат не выдаётся. При interruption
coordinator прерывает actors; их latch waits interruptible. Sleep и timing assumptions нет.
Число операций и дополнительная память O(1), но wall-clock время зависит от scheduler.
Методы можно вызывать независимо: состояние каждого вызова изолировано.

## Результат

| Вариант | Ожидание первого | Изменения второго | Перед CAS | CAS первого | Итог |
|---|---|---|---|---|---|
| AtomicInteger | A=1 | 1 → 2 → 1 | 1 | CAS(1,3) = true | C=3 |
| AtomicStampedReference | (A,0) | (A,0) → (B,1) → (A,2) | (A,2) | CAS((A,0),(C,1)) = false | (A,2) |

У stamped-варианта A/B/C — enum constants: возвращается **та же** ссылка A.
Reference и stamp считываются вместе через `get(int[])`, CAS сравнивает пару.
Начальное ожидание не обновляется после ABA; отдельное чтение перед CAS нужно
только для отчёта. Проверяется отсутствие изменения состояния после rejected CAS.

AtomicInteger корректно выполняет свой контракт: он сравнивает текущее число
с ожидаемым, не историю изменений. ABA сама по себе не означает ошибку для scalar
counter; проблема возникает, когда алгоритм делает вывод «состояние не менялось».
Версия позволяет заметить изменение даже при возврате той же ссылки.

Stamp обновляет **пользовательский код** при каждой модификации, не atomic-класс.
Забытое обновление/повторное использование stamp либо его int wraparound могут
вернуть совпадение старой пары. Здесь только два перехода0→1→2, wraparound исключён.
Stamped reference не заменяет протокол владения/изменения внутренних связей узлов;
связные структуры в этот шаг не входят. Производительность и allocations не измерялись.

## Запуск и проверки

```powershell
$env:JAVA_HOME='C:\Users\progg\.jdks\openjdk-21'
.\gradlew.bat clean build :trading-orderbook:aba --console=plain
# Только проверки ABA:
.\gradlew.bat :trading-orderbook:testAba --console=plain
```

Выполнено на Windows11/OpenJDK21: build успешен,143 JUnit executions без ошибок,
из них20 ABA repetitions (10 на сценарий), плюс запуск main с проверкой обоих outcomes.
Повторы подтверждают работу harness; детерминизм следует из latch protocol и atomic
контрактов, не из частоты наблюдений. Main выводит:

```text
IntegerResult[initialRead=1, beforeCas=1, casSucceeded=true, finalValue=3]
StampedResult[initialRead=A, initialStamp=0, beforeCas=A, stampBeforeCas=2, casSucceeded=false, finalValue=A, finalStamp=2]
```

## Первоисточники

- [AtomicStampedReference Java21: get пары и compareAndSet по reference identity и stamp](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicStampedReference.html).
- [CountDownLatch Java21: memory consistency effects](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CountDownLatch.html).
- [JLS17.4.5: happens-before, start/join](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5).
