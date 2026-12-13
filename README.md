<h1 align="center">Crown</h1>
<p align="center"><strong>Личные финансы на компьютере и телефоне</strong></p>
<p align="center">Ведите счета и операции, следите за остатками. Ваши финансовые книги хранятся на ваших устройствах в зашифрованном виде.</p>

<p align="center">
  <strong><a href="https://github.com/SverchkovVA/Crown/archive/refs/heads/main.zip">Скачать&nbsp;для&nbsp;Windows</a></strong>
  ·
  <strong><a href="https://github.com/SverchkovVA/Crown/raw/refs/heads/main/Crown-Android.apk">Скачать&nbsp;APK</a></strong>
</p>
<p align="center">Windows 11 x64 · Android 8.0 и новее</p>

<p align="center">
  <a href="#скриншоты">Скриншоты</a> ·
  <a href="#сравнение">Сравнение</a> ·
  <a href="#как-устроен-crown">Реализация</a><br>
  <a href="#установка">Установка</a> ·
  <a href="#первый-запуск">Старт</a> ·
  <a href="#поддержка">Поддержка</a>
</p>

## Возможности

- **Учёт денег.** Ведите несколько счетов, записывайте доходы, расходы и переводы, распределяйте операции по категориям.
- **Планирование на Windows.** Анализируйте доходы и расходы в отчётах, составляйте бюджеты и планируйте накопления.
- **Импорт на Windows.** Загружайте CSV, OFX и PDF с текстовой таблицей и проверяйте выписку перед записью.
- **Обмен по локальной сети.** Подключите телефон по QR-коду, перенесите книгу и запускайте обмен совместимыми операциями вручную.

## Скриншоты

Так выглядит журнал в Windows и на телефоне. Нажмите на снимок, чтобы рассмотреть детали. Все данные вымышлены.

<p align="center">
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/windows-operations.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/windows-operations.png" alt="Журнал Crown: в учебной книге видны даты, счета, категории и суммы операций" width="614"></a>
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/android-operations.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/android-operations.png" alt="Операции за месяц и остаток в Crown для Android" width="175"></a>
</p>

<details>
<summary>Android · отчёты и тёмная тема с увеличенным шрифтом</summary>

<p align="center">
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/android-reports.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/android-reports.png" alt="Сводка и расходы по категориям за месяц" width="247"></a>
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/android-dark.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/android-dark.png" alt="Журнал в тёмной теме со шрифтом 130%" width="247"></a>
</p>

</details>

<details>
<summary>Windows · график доходов и расходов по месяцам</summary>

[![Отчёт Crown с доходами и расходами учебной книги за четыре месяца](https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/windows-report.png)](https://raw.githubusercontent.com/SverchkovVA/Crown/977e8879785d31614362c9500883ecd0ab08151c/windows-report.png)

</details>

## Сравнение

Как устроена работа с данными на компьютере и телефоне.

| Приложение | Работа на двух устройствах |
| --- | --- |
| **Crown** | Отдельные приложения для Windows и Android. Сопряжение по QR и ручной обмен совместимыми операциями в одной локальной сети. |
| **Actual Budget** | На компьютере доступно настольное приложение, на Android — веб-приложение. Для синхронизации используется Actual Server. |
| **Money Manager Ex** | Есть приложения для компьютера и Android. Для работы на двух устройствах руководство проекта описывает синхронизацию файла базы через выбранное облачное хранилище. |

[Документация Actual Budget](https://actualbudget.org/docs/faq/) · [Actual Server](https://actualbudget.com/download/) · [Руководство Money Manager Ex](https://android.moneymanagerex.org/quickstart/)

## Как устроен Crown

- **Windows.** Интерфейс на PySide6 Widgets и Python 3.13. Экран вызывает прикладные сценарии, а правила финансового учёта живут отдельно от интерфейса и базы. SQLAlchemy отвечает за доступ к данным, Alembic — за версии схемы.
- **Android.** Интерфейс на Kotlin и Jetpack Compose. Для доступа к локальной базе используется Room.
- **Хранение.** Книги на обеих платформах шифруются SQLCipher. Суммы хранятся целыми числами в минимальных единицах валюты, например в копейках.
- **Обмен.** QR помогает подключить устройства, а код на обоих экранах подтверждает сопряжение. По TLS в локальной сети передаются версии совместимых операций. У каждого устройства своя база книги.

[Архитектура проекта](https://github.com/SverchkovVA/Crown/blob/source/docs/architecture.md) · [Устройство локального обмена](https://github.com/SverchkovVA/Crown/blob/source/docs/stage-11-sync-exchange.md)

## Установка

### Windows

Распакуйте скачанный архив целиком и запустите `Windows/PersonalFinance.exe`. Оставьте папку `_internal` рядом с программой. Установка не требуется.

### Android

Откройте скачанный `Crown-Android.apk` на телефоне. APK также лежит в корне репозитория.

> **Публичная предварительная версия.** Windows `0.2.0.dev150` · Android `0.1.0-dev49-lan`. Программа для Windows поставляется без цифровой подписи, APK подписан отладочным ключом.

## Первый запуск

1. Создайте финансовую книгу и задайте пароль.
2. Добавьте счёт. В Windows выберите «Счета» → «Начальный остаток», чтобы записать сумму на дату начала учёта.
3. Запишите первый доход или расход. Для движения денег между своими счетами выберите «Перевод».

<details>
<summary>Перенести книгу с Windows на Android</summary>

1. Подключите оба устройства к одной локальной сети. В Windows откройте нужную книгу и нажмите **«Подключить телефон»**.
2. Отсканируйте QR-код камерой телефона, откройте Crown и подтвердите совпадающий код на обоих устройствах.
3. Разрешите телефону доступ к книге и нажмите **«Отправить копию на телефон»**. Если в книге есть разделы вне формата переноса, Windows покажет список исключений перед отправкой.
4. На телефоне примите копию на экране выбора книги и задайте для неё пароль.

</details>

## Поддержка

В сообщении об ошибке укажите версию Crown, устройство, версию системы и шаг, на котором возникла проблема. Для примеров используйте учебную книгу.

[Сообщить о проблеме](https://github.com/SverchkovVA/Crown/issues/new) · [Исходный код](https://github.com/SverchkovVA/Crown/tree/source) · [Лицензии компонентов](Windows/_internal/THIRD_PARTY_NOTICES.md)
