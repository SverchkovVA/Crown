# Crown — личные финансы для Windows и Android

Crown хранит финансовые книги на устройствах. Данные шифруются, резервные
копии защищаются отдельным паролем, а обмен между устройствами запускается
вручную по локальной сети.

**[Скачать Crown для Windows и Android](https://github.com/SverchkovVA/Crown/archive/refs/heads/downloads.zip)** · [Скачать только Android APK](https://github.com/SverchkovVA/Crown/raw/refs/heads/downloads/Crown-Android.apk)

В корне архива лежит Crown-Android.apk, а в папке Windows — готовая программа для запуска.

## Текущая проверочная сборка

| Платформа | Версия |
| --- | --- |
| Windows 11 x64 | `0.2.0.dev148` |
| Android с локальным обменом | `0.1.0-dev47-lan` |

Для проверки создайте отдельную учебную книгу. На Windows распакуйте весь
каталог и запустите `PersonalFinance.exe` рядом с папкой `_internal`.
На телефон установите APK LAN. Компьютер и телефон подключите к одной сети
Wi‑Fi или Ethernet. Для получения копии оставьте Crown на телефоне на
экране выбора книги.

- [Короткая проверка на Windows и Android](docs/manual-acceptance-current.md)
- [Фактические результаты, сборки и контрольные суммы](docs/stage-11-sync-exchange.md)
- [Известные ограничения](docs/known-limitations.md)

## Возможности

- Счета, категории, начальные остатки, операции, переводы, возвраты и история.
- Сверка остатков, закрытые периоды, теги и правила категорий, CSV/OFX-импорт.
- Отчёты, бюджеты, цели, регулярные платежи, вклады и инвестиции. Состав
  функций отличается на Windows и Android.
- Локальное распознавание банковских изображений на Windows с отдельным
  модулем OCR. Результаты можно сверить перед записью.
- Сопряжение по QR, передача копии и двусторонний обмен совместимым журналом.
  Если книга содержит разделы вне базового формата, Windows показывает
  список исключений перед созданием частичной копии.

## Запуск из исходников

Для Windows используйте uv и зафиксированные зависимости.

```powershell
uv sync --frozen
uv run --frozen python -m personal_finance.bootstrap.main
```

Команда `.\packaging\windows\build.ps1` собирает переносимый каталог Windows.
Порядок сборки и проверки описан в [документации Windows](docs/build-windows.md).
Для Android используются Kotlin, Compose и Room. См. [порядок установки
и работы с Android](docs/android-quickstart.md).

## Документация проекта

- [Архитектура](docs/architecture.md), [модель данных](docs/data-model.md), [контракты](docs/contracts.md).
- [Защита данных](docs/security.md), [резервирование](docs/backup-restore.md), [уведомления о зависимостях](THIRD_PARTY_NOTICES.md).
- [Тестирование](docs/testing.md), [требования](docs/requirements.md), [план развития](docs/roadmap.md).
- [История прежних срезов](https://github.com/SverchkovVA/Crown/blob/3ea0becc01add9d7f8ca9ea395457f71e56a8564/README.md).
