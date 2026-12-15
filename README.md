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
  <a href="#обмен-с-телефоном">Обмен</a> ·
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
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-operations.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-operations.png" alt="Журнал Crown: в учебной книге видны даты, счета, категории и суммы операций" width="614"></a>
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-operations.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-operations.png" alt="Операции за месяц и остаток в Crown для Android" width="175"></a>
</p>

<details>
<summary>Android · отчёты и тёмная тема с увеличенным шрифтом</summary>

<p align="center">
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-reports.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-reports.png" alt="Сводка и расходы по категориям за месяц" width="247"></a>
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-dark.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-dark.png" alt="Журнал в тёмной теме со шрифтом 130%" width="247"></a>
</p>

</details>

<details>
<summary>Windows · график доходов и расходов по месяцам</summary>

[![Отчёт Crown с доходами и расходами учебной книги за четыре месяца](https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-report.png)](https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-report.png)

</details>

<details>
<summary>Настройки · порядок разделов и быстрый доступ</summary>

<p align="center">
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-settings.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-settings.png" alt="Выбор и порядок пунктов боковой панели в Windows" width="596"></a>
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-settings.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-settings.png" alt="Интерфейс, обмен, книга и защита в настройках Android" width="186"></a>
</p>

</details>

<details>
<summary>Первые шаги · обучение внутри книги</summary>

<p align="center">
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-tour.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/windows-tour.png" alt="Подсказка про счета и начальный остаток в Windows" width="596"></a>
  <a href="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-tour.png"><img src="https://raw.githubusercontent.com/SverchkovVA/Crown/05b209cda356e47114448abd7c95456916bac5ff/android-tour.png" alt="Первый шаг обучения в Android с кнопкой пропуска" width="186"></a>
</p>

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

> **Публичная предварительная версия.** Windows `0.2.0.dev152` · Android `0.1.0-dev50-lan`. Программа для Windows поставляется без цифровой подписи, APK подписан отладочным ключом.

## Первый запуск

1. Дайте книге название. В Windows проверьте, где будет создана её папка.
2. Задайте парольную фразу и введите её повторно.
3. Сохраните код восстановления отдельно от книги и подтвердите сохранение.

**Как начать вести учёт.** После создания книги Crown покажет пять подсказок. Можно нажать «Пропустить» и позже выбрать «Настройки → Пройти обучение». Добавьте первый счёт, укажите начальный остаток и запишите доход или расход. Для движения между своими счетами выберите «Перевод».

**Как настроить меню.** В Windows откройте «Настройки → Вид и меню», на телефоне — «Настройки → Нижняя панель». Отметьте нужные разделы и поменяйте их порядок стрелками. Скрытые разделы остаются доступны через «Все разделы» в Windows и через настройки на телефоне. В «Категориях» собраны правила, теги и бонусы.

## Обмен с телефоном

Оба устройства должны быть в одной локальной сети. При первом подключении покажите QR-код на компьютере и отсканируйте его телефоном. Если камера не открывает Crown, выберите «Подключить компьютер» в приложении. Сверьте шестизначный код на обоих устройствах.

<details>
<summary>Перенести книгу с Windows на Android</summary>

1. В Windows откройте нужную книгу. Нажмите **«Телефон»** в боковой панели. Для первого подключения выберите «Показать QR-код».
2. На телефоне оставьте Crown на экране «Ваши книги». В Windows выберите подключённый телефон, разрешите ему доступ к книге и нажмите **«Отправить копию на телефон»**.
3. Проверьте перечень исключений, если он появился. Указанные разделы останутся на компьютере. **Копия без тегов операций будет самостоятельной.** Её нельзя синхронизировать с исходной книгой.
4. На телефоне проверьте название входящей книги, задайте пароль и нажмите «Принять и сохранить новую книгу». Сохраните новый код восстановления отдельно.

</details>

<details>
<summary>Перенести книгу с Android на Windows</summary>

1. В Windows на экране выбора книги нажмите **«Подключить телефон»**. После сопряжения выберите телефон и нажмите **«Получить копию с телефона»**. Задайте новую папку и пароль.
2. На телефоне откройте книгу и нажмите значок обмена вверху. Разрешите компьютеру доступ к этой книге, выберите его и нажмите **«Отправить новую копию»**.
3. В Windows проверьте название книги, нажмите «Принять копию» и сохраните новый код восстановления. Откройте новую книгу и сверьте остаток.

Для первой проверки подойдёт счёт «Наличные» без привязки к банку. Также поддерживаются «Дебетовая карта», «Накопительный счёт» и «Брокерский счёт». Вариант «Другой счёт», выбранный по умолчанию на Android, Windows пока не принимает. Если Crown перечислит несовместимые разделы, перенос остановится.

</details>

<details>
<summary>Синхронизировать две связанные копии</summary>

1. Откройте исходную книгу и полученную копию. Две книги с одинаковым названием, созданные по отдельности, не связаны.
2. В Windows нажмите «Телефон», на Android — значок обмена вверху. На каждом устройстве разрешите доступ к открытой книге и выберите второе устройство.
3. В Windows нажмите **«Синхронизировать открытую книгу»**, на телефоне — **«Синхронизировать»**. Дождитесь результата на обоих экранах.
4. Если одну операцию исправили на обоих устройствах, откройте на телефоне «Посмотреть отложенные изменения». Сравните варианты, выберите нужный и повторите обмен, чтобы решение появилось на компьютере.

</details>

## Поддержка

В сообщении об ошибке укажите версию Crown, устройство, версию системы и шаг, на котором возникла проблема. Для примеров используйте учебную книгу.

[Сообщить о проблеме](https://github.com/SverchkovVA/Crown/issues/new) · [Исходный код](https://github.com/SverchkovVA/Crown/tree/source) · [Лицензии компонентов](Windows/_internal/THIRD_PARTY_NOTICES.md)
