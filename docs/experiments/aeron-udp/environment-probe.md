# Доступность изолированного Linux окружения

Проверено 8 ноября 2026 в текущей сессии, только read-only commands:

```text
wsl --list --quiet
docker-desktop

docker info --format '{{.OSType}}'
failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine;
check if the path is correct and if the daemon is running:
open //./pipe/dockerDesktopLinuxEngine: The system cannot find the file specified.
```

Первый sandboxed WSL inventory вернул E_ACCESSDENIED; повтор read-only inventory
с разрешённым доступом успешно показал только docker-desktop. Ограничение эксперимента
основано на недоступности готового Linux environment, а не только sandbox error.
Docker daemon/VM не запускались, новые контейнеры/netns/veth не создавались,
системные networking settings не менялись. Transport loss injection и сравнение
reliable=true/false не выполнены.
