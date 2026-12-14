import io
from collections.abc import Callable

import segno
from PySide6.QtCore import QSignalBlocker, Qt, QTimer, Slot
from PySide6.QtGui import QHideEvent, QPixmap, QShowEvent
from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QHBoxLayout,
    QLabel,
    QPlainTextEdit,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

from personal_finance.infrastructure.pairing.discovery import DiscoveryResponder
from personal_finance.infrastructure.pairing.server import (
    BookExchange,
    BookOffer,
    PairingPhase,
    PairingServer,
)
from personal_finance.infrastructure.pairing.trusted_devices import TrustedDevices
from personal_finance.infrastructure.pairing.windows_addresses import windows_lan_addresses


class PairingPane(QWidget):
    def __init__(self) -> None:
        super().__init__()
        self._registry = TrustedDevices()
        self._source_replica: Callable[[], str | None] | None = None
        self._server: PairingServer | None = None
        self._discovery: DiscoveryResponder | None = None
        self._timer = QTimer(self)
        self._timer.timeout.connect(self._update_status)
        self.interface = QComboBox()
        self.interface.setAccessibleName("Сетевое подключение компьютера")
        self.refresh_button = QPushButton("Обновить список")
        self.refresh_button.clicked.connect(self._refresh_interfaces)
        self.start_button = QPushButton("Показать QR-код")
        self.start_button.setObjectName("primary")
        self.start_button.clicked.connect(self._start)
        self._legacy_qr = QCheckBox("QR для старой версии Android")
        self._legacy_qr.toggled.connect(self._show_invitation)
        self._legacy_qr.hide()
        self.peer = QComboBox()
        self.peer.setAccessibleName("Сохранённый телефон")
        self.peer.setPlaceholderText("Нет сохранённых телефонов")
        self.peer.currentIndexChanged.connect(self._refresh_permission)
        self.check_button = QPushButton("Проверить связь")
        self.check_button.clicked.connect(self._check_peer)
        self.forget_button = QPushButton("Забыть устройство")
        self.forget_button.clicked.connect(self._forget_peer)
        self.approve_button = QPushButton("Коды совпадают")
        self.approve_button.clicked.connect(self._approve)
        self.cancel_button = QPushButton("Закрыть подключение")
        self.cancel_button.clicked.connect(self._cancel)
        self.status = QLabel()
        self.status.setWordWrap(True)
        self.status.setTextFormat(Qt.TextFormat.PlainText)
        self._connection_status = QLabel("Нет активного соединения")
        self._connection_status.setObjectName("lanConnectionStatus")
        self.qr = QLabel()
        self.qr.setAlignment(Qt.AlignmentFlag.AlignHCenter)
        self.qr.setAccessibleName("QR-код сопряжения")
        self.code = QLabel()
        self.code.setAlignment(Qt.AlignmentFlag.AlignHCenter)
        self.code.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        font = self.code.font()
        font.setPointSize(21)
        font.setBold(True)
        self.code.setFont(font)
        intro = QLabel(
            "Подключите телефон и компьютер к одной сети. На телефоне нажмите "
            "«Подключить компьютер» в списке книг или в настройках."
        )
        intro.setWordWrap(True)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 16, 0, 0)
        header = QHBoxLayout()
        heading = QLabel("Подключение по локальной сети")
        heading.setObjectName("sectionTitle")
        heading.setWordWrap(True)
        header.addWidget(heading, 1)
        header.addWidget(self._connection_status)
        layout.addLayout(header)
        intro.setObjectName("muted")
        layout.addWidget(intro)
        interfaces = QHBoxLayout()
        interfaces.addWidget(self.interface, 1)
        interfaces.addWidget(self.refresh_button)
        layout.addLayout(interfaces)
        device_header = QHBoxLayout()
        layout.addSpacing(8)
        devices = QLabel("Доверенные телефоны")
        devices.setObjectName("sectionTitle")
        device_header.addWidget(devices)
        device_header.addStretch()
        layout.addLayout(device_header)
        peers = QHBoxLayout()
        peers.addWidget(self.peer, 1)
        peers.addWidget(self.check_button)
        peers.addWidget(self.forget_button)
        layout.addLayout(peers)
        layout.addWidget(self.status)
        layout.addWidget(self.qr)
        layout.addWidget(self._legacy_qr)
        layout.addWidget(self.code)
        actions = QHBoxLayout()
        actions.addWidget(self.start_button)
        actions.addWidget(self.approve_button)
        actions.addWidget(self.cancel_button)
        actions.addStretch()
        layout.addLayout(actions)
        self._book_layout = QVBoxLayout()
        self._permission = QCheckBox("Разрешить доступ к этой книге")
        self._permission.toggled.connect(self._set_permission)
        self._permission.hide()
        self._copy_button = QPushButton("Отправить копию на телефон")
        self._copy_button.hide()
        self._sync_button = QPushButton("Синхронизировать открытую книгу")
        self._sync_button.hide()
        self._retry_button = QPushButton("Повторить отложенные изменения")
        self._retry_button.hide()
        self._receive_button = QPushButton("Получить копию с телефона")
        self._receive_button.hide()
        self._book_layout.addWidget(self._receive_button, alignment=Qt.AlignmentFlag.AlignLeft)
        self._pending_view = QPlainTextEdit()
        self._pending_view.setReadOnly(True)
        self._pending_view.setAccessibleName("Отложенные изменения книги")
        self._pending_view.hide()
        self._pending_selector = QComboBox()
        self._pending_selector.setAccessibleName("Отложенная версия")
        self._pending_selector.hide()
        self._pending_selector.currentIndexChanged.connect(self._show_pending_item)
        self._keep_pending = QPushButton("Оставить свою версию")
        self._take_pending = QPushButton("Принять входящую версию")
        self._keep_pending.hide()
        self._take_pending.hide()
        self._book_review = QLabel()
        self._book_review.setWordWrap(True)
        self._book_review.hide()
        layout.addLayout(self._book_layout)
        layout.addStretch()
        self.reset()
        self._refresh_interfaces()

    def add_book_review(
        self,
        action: Callable[[], None],
        source_replica: Callable[[], str | None],
        copy_action: Callable[[], None],
        sync_action: Callable[[], None] | None = None,
        retry_action: Callable[[], None] | None = None,
        pending_action: Callable[[], None] | None = None,
        choose_pending: Callable[[str, str, bool], None] | None = None,
    ) -> None:
        self._source_replica = source_replica
        self._book_layout.addSpacing(10)
        heading = QLabel("Обмен данными книги")
        heading.setObjectName("sectionTitle")
        self._book_layout.addWidget(heading)
        self._book_layout.addWidget(self._permission)
        self._permission.show()
        self._refresh_permission()
        button = QPushButton("Проверить состав книги")
        button.clicked.connect(action)
        transfers = QHBoxLayout()
        transfers.addWidget(button)
        self._book_layout.addLayout(transfers)
        self._copy_button.clicked.connect(copy_action)
        transfers.addWidget(self._copy_button)
        self._copy_button.show()
        if sync_action is not None:
            self._sync_button.clicked.connect(sync_action)
            self._book_layout.addWidget(self._sync_button, alignment=Qt.AlignmentFlag.AlignLeft)
            self._sync_button.show()
        if retry_action is not None:
            self._retry_button.clicked.connect(retry_action)
            self._book_layout.addWidget(self._retry_button, alignment=Qt.AlignmentFlag.AlignLeft)
            self._retry_button.show()
        if pending_action is not None:
            pending = QPushButton("Посмотреть отложенные изменения")
            pending.clicked.connect(pending_action)
            self._book_layout.addWidget(pending, alignment=Qt.AlignmentFlag.AlignLeft)
            self._book_layout.addWidget(self._pending_selector)
            self._book_layout.addWidget(self._pending_view)
            actions = QHBoxLayout()
            actions.addWidget(self._keep_pending)
            actions.addWidget(self._take_pending)
            self._book_layout.addLayout(actions)
        if choose_pending is not None:
            self._keep_pending.clicked.connect(lambda: self._choose_pending(choose_pending, False))
            self._take_pending.clicked.connect(lambda: self._choose_pending(choose_pending, True))
        self._book_layout.addWidget(self._book_review)

    def add_book_receive(self, action: Callable[[], None]) -> None:
        self._receive_button.clicked.connect(action)
        self._receive_button.show()
        self._refresh_devices()

    def receive_copy(self, save: Callable[[str, bytearray], None]) -> None:
        peer = self.peer.currentData()
        if isinstance(peer, str) and self.isVisible():
            self._open_connection(peer, receive_book=save)

    def set_pending_review(self, message: str) -> None:
        self._pending_selector.clear()
        self._pending_selector.hide()
        self._keep_pending.hide()
        self._take_pending.hide()
        self._pending_view.setPlainText(message)
        self._pending_view.setVisible(bool(message))

    def show_pending_items(self, items: list[tuple[str, tuple[str, str] | None]]) -> None:
        self.set_pending_review("" if items else "Отложенных изменений нет.")
        for index, row in enumerate(items, start=1):
            self._pending_selector.addItem(f"Изменение {index} из {len(items)}", row)
        self._pending_selector.setVisible(len(items) > 1)
        self._show_pending_item()

    @Slot()
    def _show_pending_item(self) -> None:
        row = self._pending_selector.currentData()
        if row is None:
            return
        message, decision = row
        self._pending_view.setPlainText(message)
        self._pending_view.show()
        self._keep_pending.setVisible(decision is not None)
        self._take_pending.setVisible(decision is not None)

    def _choose_pending(self, apply: Callable[[str, str, bool], None], remote: bool) -> None:
        row = self._pending_selector.currentData()
        if row is not None and row[1] is not None:
            revision, other = row[1]
            apply(revision, other, remote)

    def set_book_review(self, message: str) -> None:
        self._book_review.setText(message)
        self._book_review.setVisible(bool(message))

    @Slot()
    def _refresh_permission(self) -> None:
        peer = self.peer.currentData()
        idle = self._server is None
        has_selection = idle and isinstance(peer, str)
        has_interface = self.interface.count() > 0
        self.check_button.setEnabled(has_selection and has_interface)
        self.forget_button.setEnabled(has_selection)
        self._receive_button.setEnabled(has_selection and has_interface)
        if self._source_replica is None:
            return
        replica = self._source_replica()
        available = has_selection and replica is not None
        checked = False
        if isinstance(peer, str) and replica is not None:
            try:
                checked = self._registry.allows_book(peer, replica)
            except (OSError, ValueError):
                available = False
                self.status.setText("Не удалось прочитать разрешение для книги.")
        blocked = self._permission.blockSignals(True)
        self._permission.setChecked(checked)
        self._permission.blockSignals(blocked)
        self._permission.setEnabled(available)
        self._copy_button.setEnabled(available and checked and has_interface)
        self._sync_button.setEnabled(self._copy_button.isEnabled())
        self._retry_button.setEnabled(idle and replica is not None)

    @Slot(bool)
    def _set_permission(self, allowed: bool) -> None:
        if self._source_replica is None or self._server is not None:
            return
        replica = self._source_replica()
        peer = self.peer.currentData()
        if replica is None or not isinstance(peer, str):
            self._refresh_permission()
            return
        try:
            self._registry.set_book_access(peer, replica, allowed)
        except (OSError, ValueError):
            self._refresh_permission()
            self.status.setText("Не удалось изменить доступ к открытой книге.")
            return
        self.status.setText(
            "Разрешение для открытой книги сохранено."
            if allowed
            else "Доступ выбранного телефона к открытой книге отозван."
        )
        self._refresh_permission()

    @Slot()
    def _refresh_interfaces(self) -> None:
        selected = self.interface.currentData()
        self.interface.clear()
        for adapter in windows_lan_addresses():
            self.interface.addItem(f"{adapter.label} · {adapter.address}", adapter.address)
            self.interface.setItemData(
                self.interface.count() - 1, adapter.interface_index, Qt.ItemDataRole.UserRole + 1
            )
        index = self.interface.findData(selected)
        if index >= 0:
            self.interface.setCurrentIndex(index)
        ready = self.interface.count() > 0
        self.start_button.setEnabled(ready)
        self._refresh_permission()
        self.status.setText(
            "Выберите сеть, к которой подключён телефон."
            if ready
            else "Подключите компьютер к локальной сети и обновите список."
        )

    @Slot()
    def _start(self) -> None:
        self._open_connection(None)

    @Slot()
    def _check_peer(self) -> None:
        selected = self.peer.currentData()
        if isinstance(selected, str):
            self._open_connection(selected)

    @Slot()
    def _forget_peer(self) -> None:
        selected = self.peer.currentData()
        if self._server is not None or not isinstance(selected, str):
            return
        try:
            self._registry.forget(selected)
        except (OSError, ValueError):
            self.status.setText("Не удалось отозвать доступ на этом компьютере.")
            return
        self._refresh_devices()
        self.status.setText("Доступ телефона отозван. Для подключения потребуется новый QR-код.")

    def _refresh_devices(self) -> None:
        selected = self.peer.currentData()
        with QSignalBlocker(self.peer):
            self.peer.clear()
            try:
                for peer in self._registry.list():
                    self.peer.addItem(f"Телефон · {peer[:12]}", peer)
            except (OSError, ValueError):
                self.status.setText("Не удалось прочитать список доверенных телефонов.")
            count = self.peer.count()
            self.peer.setPlaceholderText(
                "Выберите телефон" if count else "Нет сохранённых телефонов"
            )
            index = self.peer.findData(selected)
            self.peer.setCurrentIndex(0 if count == 1 else index)
            self.peer.setEnabled(self._server is None and count > 0)
        self._refresh_permission()

    def offer_copy(self, title: str, payload: bytearray, replica: str) -> None:
        peer = self.peer.currentData()
        if not self.isVisible() or not isinstance(peer, str) or self._server is not None:
            payload[:] = bytes(len(payload))
            return
        book = BookOffer(title, payload, lambda: self._registry.allows_book(peer, replica))
        self._open_connection(peer, book=book)

    def offer_sync(
        self, family: bytes, payload: bytearray, replica: str, merge: Callable[[bytearray], str]
    ) -> None:
        peer = self.peer.currentData()
        if not self.isVisible() or not isinstance(peer, str) or self._server is not None:
            payload[:] = bytes(len(payload))
            return
        exchange = BookExchange(
            family, payload, lambda: self._registry.allows_book(peer, replica), merge
        )
        self._open_connection(peer, exchange=exchange)

    def _open_connection(
        self,
        known_peer: str | None,
        *,
        book: BookOffer | None = None,
        receive_book: Callable[[str, bytearray], None] | None = None,
        exchange: BookExchange | None = None,
    ) -> None:
        address = self.interface.currentData()
        interface_index = self.interface.currentData(Qt.ItemDataRole.UserRole + 1)
        if (
            self._server is not None
            or not isinstance(address, str)
            or not isinstance(interface_index, int)
        ):
            if book is not None:
                book.clear()
            if exchange is not None:
                exchange.clear()
            return
        try:
            self._server = PairingServer(
                address,
                self._registry,
                known_peer=known_peer,
                book=book,
                receive_book=receive_book,
                exchange=exchange,
                interface_index=interface_index,
            )
            if known_peer is None:
                self._show_invitation()
                self._legacy_qr.show()
        except (OSError, ValueError):
            if book is not None:
                book.clear()
            if exchange is not None:
                exchange.clear()
            self.reset()
            self.status.setText(
                "Не удалось открыть подключение. Проверьте сеть и список устройств."
            )
            return
        if known_peer is not None:
            try:
                invitation = self._server.invitation
                self._discovery = DiscoveryResponder(
                    address,
                    invitation.port,
                    invitation.certificate_sha256,
                    offers_copy=book is not None,
                    interface_index=interface_index,
                )
            except OSError:
                self._discovery = None
        if exchange is not None:
            self.set_book_review("")
            self.set_pending_review("")
        self.cancel_button.show()
        self.start_button.hide()
        self.check_button.setEnabled(False)
        self.peer.setEnabled(False)
        self.forget_button.setEnabled(False)
        self._permission.setEnabled(False)
        self._copy_button.setEnabled(False)
        self._sync_button.setEnabled(False)
        self._retry_button.setEnabled(False)
        self._receive_button.setEnabled(False)
        self.interface.setEnabled(False)
        self.refresh_button.setEnabled(False)
        self._timer.start(250)
        self._update_status()

    @Slot()
    def _cancel(self) -> None:
        self.reset()
        self.status.setText("Подключение закрыто.")

    @Slot()
    def _show_invitation(self) -> None:
        if self._server is None or self._server.known_peer is not None:
            return
        invitation = self._server.invitation.qr_text()
        if not self._legacy_qr.isChecked():
            invitation = "crown://pair/#" + invitation
        image = io.BytesIO()
        segno.make_qr(invitation, error="m").save(image, kind="png", scale=5, border=4)
        pixmap = QPixmap()
        if not pixmap.loadFromData(image.getvalue(), "PNG"):
            self.qr.hide()
            return
        self.qr.setPixmap(pixmap)
        self.qr.show()

    @Slot()
    def reset(self) -> None:
        self._timer.stop()
        if self._discovery is not None:
            self._discovery.close()
            self._discovery = None
        if self._server is not None:
            self._server.close()
            self._server = None
        self.qr.clear()
        self.qr.hide()
        self._legacy_qr.hide()
        self._legacy_qr.setChecked(False)
        self.code.clear()
        self.code.hide()
        self.approve_button.hide()
        self.approve_button.setText("Коды совпадают")
        self.cancel_button.hide()
        self.start_button.show()
        self.interface.setEnabled(True)
        self.refresh_button.setEnabled(True)
        self._connection_status.setText("Нет активного соединения")
        self.status.setText("Покажите новый QR-код, когда телефон будет готов.")
        self._refresh_devices()

    @Slot()
    def _approve(self) -> None:
        if self._server is not None:
            self._server.approve()
            self._update_status()

    @Slot()
    def _update_status(self) -> None:
        server = self._server
        if server is None:
            return
        status = server.status()
        left = server.seconds_left()
        if status.phase is PairingPhase.WAITING:
            self._connection_status.setText("Ожидаем телефон")
            hint = (
                "Откройте QR штатной камерой и нажмите на подсказку. "
                "QR также можно считать из экрана подключения Crown."
                if server.known_peer is None
                else "На выбранном телефоне нажмите «Проверить связь»."
            )
            if server.known_peer is not None:
                invitation = server.invitation
                hint += f" Адрес для ручного ввода · {invitation.address}:{invitation.port}."
            if server.book is not None:
                hint = (
                    "Откройте Crown на телефоне. На экране списка книг или входа "
                    "появится предложение принять копию. Если его нет, выберите "
                    "«Подключить компьютер» → «Получить копию». "
                    "Адрес для ручного ввода · "
                    f"{server.invitation.address}:{server.invitation.port}."
                )
            if server.receive_book is not None:
                hint = (
                    "На телефоне откройте настройки книги и нажмите «Отправить копию». "
                    f"Адрес · {server.invitation.address}:{server.invitation.port}."
                )
            if server.exchange is not None:
                hint = (
                    "На телефоне откройте связанную книгу и нажмите «Синхронизировать». "
                    f"Адрес · {server.invitation.address}:{server.invitation.port}."
                )
            self.status.setText(f"{hint} Осталось {left} с.")
        elif status.phase is PairingPhase.INCOMING:
            self._connection_status.setText("Копия ждёт подтверждения")
            self.approve_button.setText("Принять копию")
            self.approve_button.setVisible(not status.local_approval)
            self.status.setText(f"Телефон предлагает книгу «{status.title}». Осталось {left} с.")
        elif status.phase is PairingPhase.COPYING:
            self._connection_status.setText("Передача данных")
            self.approve_button.hide()
            self.status.setText(
                "Обмениваемся изменениями…"
                if server.exchange is not None
                else "Получаем и сохраняем книгу…"
                if server.receive_book is not None
                else f"Телефон получает и сохраняет книгу. Осталось {left} с."
            )
        elif status.phase is PairingPhase.VERIFY:
            self._connection_status.setText("Сверка кода")
            self.qr.clear()
            self.qr.hide()
            self._legacy_qr.hide()
            code = status.code or ""
            self.code.setText(f"{code[:3]} {code[3:]}")
            self.code.show()
            self.approve_button.setVisible(not status.local_approval)
            message = (
                "Дождитесь подтверждения на телефоне."
                if status.local_approval
                else "Сверьте этот код с телефоном и подтвердите на обоих устройствах."
            )
            self.status.setText(f"{message} Осталось {left} с.")
        else:
            self.reset()
            messages = {
                PairingPhase.CONNECTED: self._connected_message(server),
                PairingPhase.EXPIRED: "Срок ожидания истёк. Откройте подключение заново.",
                PairingPhase.CANCELLED: "Подключение закрыто.",
                PairingPhase.INTERRUPTED: (
                    "Сохранение не подтверждено. Проверьте список книг на телефоне."
                    if server.book is not None
                    else "Подключение прервано. Попробуйте ещё раз."
                ),
            }
            if status.phase is PairingPhase.EXPIRED:
                self._connection_status.setText("Телефон не подключился")
            elif status.phase is PairingPhase.INTERRUPTED:
                self._connection_status.setText("Соединение прервано")
            self.status.setText(status.message or messages[status.phase])

    @staticmethod
    def _connected_message(server: PairingServer) -> str:
        if server.book is not None:
            return "Телефон подтвердил сохранение новой книги."
        if server.receive_book is not None:
            return "Новая книга сохранена на компьютере."
        if server.known_peer is None:
            return "Сопряжение подтверждено. Телефон сохранён."
        return "Связь с доверенным телефоном подтверждена."

    def showEvent(self, event: QShowEvent) -> None:
        self._refresh_devices()
        super().showEvent(event)

    def hideEvent(self, event: QHideEvent) -> None:
        self.set_book_review("")
        self.set_pending_review("")
        self.reset()
        super().hideEvent(event)
