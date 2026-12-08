# Сторонние компоненты

Разрабатываемая программа использует сторонние библиотеки. Собственная лицензия
проекта пока не выбрана владельцем. Репозиторий и проверочные сборки опубликованы
для разработки; полная лицензионная проверка финального дистрибутива ещё впереди.

| Компонент | Назначение | Лицензирование / источник |
|---|---|---|
| CPython | Среда Python | PSF, https://www.python.org/psf/license/ |
| PySide6 Essentials, Shiboken6, Qt | Интерфейс | LGPLv3 и другие применимые условия, https://doc.qt.io/qtforpython-6/ |
| SQLAlchemy | Доступ к данным | MIT, https://github.com/sqlalchemy/sqlalchemy |
| Alembic | Миграции | MIT, https://github.com/sqlalchemy/alembic |
| sqlcipher3 | Python DB-API | Условия пакета, https://github.com/coleifer/sqlcipher3 |
| SQLCipher Community | Шифрование SQLite | BSD-style с уведомлениями, https://www.zetetic.net/sqlcipher/license/ |
| SQLite | Локальная база | Public domain, https://www.sqlite.org/copyright.html |
| PyNaCl / libsodium | Argon2id, AEAD, secretstream | Apache-2.0 / ISC, https://github.com/pyca/pynacl |
| filelock | Блокировка книги | Unlicense, https://github.com/tox-dev/filelock |
| platformdirs | Пользовательские каталоги | MIT, https://github.com/tox-dev/platformdirs |
| pypdf | Локальное чтение текста PDF | BSD-3-Clause, https://pypi.org/project/pypdf/ |
| PyInstaller | Сборка | GPL с исключением для собранных приложений, https://pyinstaller.org/en/stable/license.html |

SQLCipher: This product includes software developed by Zetetic LLC.
Qt: This product uses the Qt framework and Qt for Python.

Используются Qt Core, Gui и Widgets. Приложение не импортирует Qt Charts, Graphs, WebEngine и QtNetwork.
В Windows-сборке dev128 исключены сетевой плагин ввода TUIO и зависимая
Qt6Network.dll. Сборка имеет вид каталога; не вводятся ограничения
на замену LGPL-библиотек и исследование изменений этих библиотек.

Перед внешним распространением необходимо проверить лицензии именно собранных
DLL, OpenSSL, Qt и прочих транзитивных компонентов, вложить их полные тексты и
обеспечить выполнение применимых требований LGPL. Эта проверка ещё не завершена;
сборка этапа 3 является локальной проверочной версией.

## Основа Windows-поставки

18 лицензионных файлов основных компонентов, CPython 3.13.16 и нативных
зависимостей его среды входят в
[комплект Windows](docs/legal/windows-foundation/manifest.json).
Состав и открытые вопросы описаны в [отчёте](docs/stage-9-windows-foundation-notices.md).

## Графики этапа 6

Matplotlib 3.11.2 использует QtAgg и PySide6. Для графиков приложение не запрашивает
данные из сети и не подключает pyplot или панель экспорта. Закреплённые зависимости указаны в uv.lock.
Полные лицензионные файлы из установленных wheel сохранены без изменений в
[docs/legal/python-packages](docs/legal/python-packages/manifest.json); manifest.json
фиксирует версии, относительные пути и SHA-256. Каталог включается в _internal/legal
при сборке. Тексты Matplotlib, NumPy, Pillow, contourpy, cycler, fonttools,
kiwisolver, pyparsing, python-dateutil, six, tzdata и packaging включены вместе
с содержащимися в пакетах вложенными уведомлениями и лицензиями шрифтов.

Первичные источники: [Matplotlib](https://matplotlib.org/stable/project/license.html),
[NumPy](https://numpy.org/doc/stable/license.html),
[Pillow](https://pillow.readthedocs.io/en/stable/about.html#license).
Наличие этих текстов не подменяет проверку всех DLL и обязательств финальной поставки.

## Отдельный локальный OCR-модуль

Dev21 поддерживает подключение закреплённого Tesseract 5.5.3.20260724 и моделей
rus/eng по доверенному манифесту packaging/ocr/runtime-candidate.json. В обычный
архив CI входит манифест и код подключения; бинарные файлы и модели OCR-модуля в него не
собираются. Локальный проверочный комплект находится только в игнорируемых
artifacts и используется на искусственных данных.

Tesseract и модели имеют Apache-2.0; лицензии всех транзитивных DLL и требования
поставки отдельного комплекта ещё подлежат полной проверке. Подключение модуля
не означает завершённую лицензионную приёмку, проверку чистой Windows или
подтверждённую банковскую точность. Шрифт контрольного PNG — DejaVu Sans из
закреплённого Matplotlib; его лицензия включена в пакет текстов выше.


## Подготовка тёмных изображений OCR

В dev47 уже поставляемая Pillow 13.0.0 явно закреплена для локальной
нормализации пикселей перед Tesseract. Новых пакетов и обновлений версий нет.
Полный текст лицензии Pillow входит в существующий комплект
[уведомлений Python-пакетов](docs/legal/python-packages/manifest.json).

## Справочные уведомления OCR

В репозитории сохранены [лицензионные тексты Tesseract и tessdata-fast](docs/legal/ocr-source-notices/README.md).
Сопоставление исходных пакетов и границы аудита описаны в
[отчёте о происхождении OCR](docs/ocr-package-evidence-report.md).
Оно не завершает проверку происхождения и лицензий всего исполняемого модуля.

## Локальное QR-сопряжение

Windows использует cryptography 51.0.1 для временного сертификата TLS и
Segno 1.6.6 для формирования QR. В каталог поставки входят тексты лицензий
из закреплённых пакетов. Android использует ZXing core 3.5.4 в варианте LAN
и включает его Apache-2.0 в каталог лицензий APK.
[cryptography](https://pypi.org/project/cryptography/51.0.1/),
[Segno](https://pypi.org/project/segno/1.6.6/),
[ZXing](https://github.com/zxing/zxing/tree/zxing-3.5.4).
