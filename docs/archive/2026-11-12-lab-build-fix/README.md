# Неактивные component source-set scripts

Сохранены без изменений при исправлении Gradle Sync 12 ноября 2026.
Эти scripts ссылались на старые каталоги компонентов и удалённые Gradle projects.
Не подключаются к активной сборке. Их задачи заменены
`trading-labs/gradle/component-tasks.gradle.kts`: тот же локальный main/test output,
focused test filters и fixLifecycleDemo без дополнительных component source sets.

Runtime учебных компонентов находится в `trading-labs/src/main/java`,
tests — в `trading-labs/src/test/java`; system остаётся независимым модулем.
