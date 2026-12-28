# Rinko 0.2.24 для Ринтавы

Расширение и шаблон проверены с Ринтавой dev.107 и rtwKit `fc5566e`. Мод для Minecraft 1.21.1 остаётся на версии `0.2.83-hug.12`. Настройка описана в [инструкции к панели](START-RU.txt) и [инструкции к установщику](installer/README.md).

## Сборка в Windows

Установите Git for Windows, Python 3.11 или новее, Node.js 24 с npm, JDK 21, Rust 1.99.1 с целью `wasm32-unknown-unknown` и .NET Framework 4.x с компилятором C#. Для каталога блоков пригодятся игровые ресурсы версии 1.21 в стандартной папке Minecraft. Если они находятся в другом месте, укажите готовый каталог через параметр `-BlockCatalog`.

Из корня репозитория подготовьте две зависимости. Исходники ядра используются только для описания программного интерфейса WIT. Для создания мира укажите официальный исполняемый файл dev.107 с комплектом пакетов рядом с ним.

```powershell
git clone -c core.autocrlf=false https://github.com/martrtr/rtwKit.git references/rtwKit-fc5566e
git -C references/rtwKit-fc5566e checkout --detach fc5566e8b3d58702ad111dd8eb95d5af8c0fdce8
git clone -c core.autocrlf=false https://github.com/martrtr/rintawa.git references/rintawa-native23
git -C references/rintawa-native23 checkout --detach 083e43a52d410709b41ed0f9190f0bab3da246b6
npm.cmd ci --prefix references/rtwKit-fc5566e --ignore-scripts --no-audit --no-fund
$env:RINTAWA_BINARY = Join-Path $env:LOCALAPPDATA 'Programs/Rintawa/rintawa.exe'
Set-Location Rinko-rtw
python build-dev-kit.py --bundled
./build.ps1 -Dev
```

Скрипт подготовки применяет исправления для Windows к двум скриптам сборки шаблона в рабочей копии rtwKit. Ключ `--bundled` копирует базовые пакеты из поставки Ринтавы, чтобы требования шаблона совпадали с установленным Web Runtime. Если локальные копии зависимостей уже есть, сборка принимает параметры `-Esbuild` для esbuild 0.25.12 и `-BlockCatalog` для проверенного файла block-catalog.json версии 1.21.1.

В `build/dev` появятся расширение `Rinko.rtw`, шаблон `text-roleplay-minecraft-dev.rtw` и оба установщика. Для проверки этих файлов выполните команды из папки `Rinko-rtw`.

```powershell
cargo +1.99.1 test --locked --features dev
python installer/tests/check_bundle.py build/dev/Rinko.rtw build/dev/text-roleplay-minecraft-dev.rtw build/dev/Rinko-Setup-Web.exe build/dev/Rinko-Setup-Linux.jar
```

## Отдельное расширение для Хаба

Обычная сборка `./build.ps1 -Dev` включает выбор папки и оба установщика. Она же входит в шаблон мира. Для отдельной карточки Хаба после полной сборки запустите `./build.ps1 -Dev -HubStandalone`. В `build/hub/Rinko.rtw` будут те же установщики Windows и Linux. Установка через папку и разрешение `file-access` в этот вариант не входят. Файлы полной сборки сохраняются в `build/dev`.

Проверка двух вариантов и встроенных файлов

```powershell
python installer/tests/check_bundle.py build/dev/Rinko.rtw build/dev/text-roleplay-minecraft-dev.rtw build/dev/Rinko-Setup-Web.exe build/dev/Rinko-Setup-Linux.jar build/hub/Rinko.rtw
```
