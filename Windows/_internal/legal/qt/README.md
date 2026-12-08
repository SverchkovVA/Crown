# Сторонние компоненты Windows

Crown использует Qt 6.12.0, PySide6 Essentials 6.12.0 и Shiboken6 6.12.0. Эти библиотеки используются по LGPL версии 3. Полные тексты LGPL 3 и GPL 3 находятся рядом с этим файлом.

Библиотеки Qt и PySide6 загружаются из каталога `Windows/_internal/PySide6`. При закрытой программе совместимые библиотеки можно заменить. Подпись пакета или приложения не используется для проверки целостности этих DLL при запуске.

- [Исходники Qt 6.12.0](https://download.qt.io/official_releases/qt/6.12/6.12.0/submodules/)
- [Исходники PySide6 и Shiboken6 6.12.0](https://download.qt.io/official_releases/QtForPython/pyside6/PySide6-6.12.0-src/)
- [Сторонние компоненты Qt и их уведомления](https://doc.qt.io/qt-6/licenses-used-in-qt.html)
- [Уведомления Qt for Python](https://doc.qt.io/qtforpython-6/licenses.html)
- [Mesa llvmpipe из состава Windows-библиотек Qt](https://doc.qt.io/qt-6/qt-attribution-llvmpipe.html)
- [Microsoft Visual C++ Runtime](https://learn.microsoft.com/en-us/cpp/windows/redistributing-visual-cpp-files)
- [Исходный проект Crown и его уведомления](https://github.com/SverchkovVA/Crown/blob/de21f0089eb6cbbaa9334dd88c75e2630a0d7ff5/THIRD_PARTY_NOTICES.md)

Лицензии Python и его зависимостей включены в соседние каталоги `windows-foundation` и `python-packages`. Уведомления Android находятся внутри APK.
