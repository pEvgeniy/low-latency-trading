# Linux VM: подключение и проверки

Проверено 12 ноября 2026: VirtualBox VM `LLT-Linux` уже запущена, hostname
`llt-linux`, user `progg`, OpenJDK 21.0.12.1. NAT forwarding: localhost port2222 → guest22.

```powershell
& 'C:\Program Files\Oracle\VirtualBox\VBoxManage.exe' list runningvms
# Если VM выключена:
& 'C:\Program Files\Oracle\VirtualBox\VBoxManage.exe' startvm LLT-Linux --type headless

& 'C:\Windows\System32\OpenSSH\ssh.exe' `
  -i 'D:\VirtualMachines\LLT-Linux\access\id_ed25519' -p 2222 `
  -o BatchMode=yes -o ConnectTimeout=8 `
  -o UserKnownHostsFile='D:\VirtualMachines\LLT-Linux\access\known_hosts' `
  progg@127.0.0.1
```

Внутри guest:

```bash
cd /home/progg/IdeaProjects/low-latency-trading
java -version
bash gradlew clean build --console=plain
```

SSH key и known_hosts находятся вне проекта; их содержимое не переносить в Git.
Не отключать host-key verification. Пароль для работы через SSH не нужен.
VM config: `D:\VirtualMachines\LLT-Linux\LLT-Linux.vbox`.

Guest checkout самостоятельный: наличие проекта не означает совпадения с Windows.
Перед запуском переносить актуальные sources в отдельный run checkout, сверять SHA-256,
не перезаписывать старые run reports/raw results. Не запускать tests/profiling одновременно
с latency measurements. VM results отражают VirtualBox/host scheduler, не bare-metal latency.

Performance workflow: [LLT-024.2](../experiments/trading-system/performance/README.md).
