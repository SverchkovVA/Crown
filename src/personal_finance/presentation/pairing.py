import io

import segno
from PySide6.QtCore import Qt, QTimer, Slot
from PySide6.QtGui import QHideEvent, QPixmap
from PySide6.QtWidgets import QComboBox, QHBoxLayout, QLabel, QPushButton, QVBoxLayout, QWidget

from personal_finance.infrastructure.pairing.server import PairingPhase, PairingServer
from personal_finance.infrastructure.pairing.windows_addresses import private_windows_addresses


class PairingPane(QWidget):
    def __init__(self) -> None:
        super().__init__()
        self._server: PairingServer | None = None
        self._timer = QTimer(self)
        self._timer.timeout.connect(self._update_status)
        self.interface = QComboBox()
        self.interface.setAccessibleName("Сетевое подключение компьютера")
        self.refresh_button = QPushButton("Обновить список")
        self.refresh_button.clicked.connect(self._refresh_interfaces)
        self.start_button = QPushButton("Показать QR-код")
        self.start_button.clicked.connect(self._start)
        self.approve_button = QPushButton("Коды совпадают")
        self.approve_button.clicked.connect(self._approve)
        self.cancel_button = QPushButton("Отменить сопряжение")
        self.cancel_button.clicked.connect(self.reset)
        self.status = QLabel()
        self.status.setWordWrap(True)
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
            "Подключите телефон и компьютер к одной сети. В Crown на телефоне откройте "
            "«Настройки → Подключить компьютер»."
        )
        intro.setWordWrap(True)
        layout = QVBoxLayout(self)
        layout.addWidget(intro)
        interfaces = QHBoxLayout()
        interfaces.addWidget(self.interface, 1)
        interfaces.addWidget(self.refresh_button)
        layout.addLayout(interfaces)
        layout.addWidget(self.status)
        layout.addWidget(self.qr)
        layout.addWidget(self.code)
        actions = QHBoxLayout()
        actions.addWidget(self.start_button)
        actions.addWidget(self.approve_button)
        actions.addWidget(self.cancel_button)
        actions.addStretch()
        layout.addLayout(actions)
        layout.addStretch()
        self.reset()
        self._refresh_interfaces()

    @Slot()
    def _refresh_interfaces(self) -> None:
        selected = self.interface.currentData()
        self.interface.clear()
        for address in private_windows_addresses():
            self.interface.addItem(address, address)
        index = self.interface.findData(selected)
        if index >= 0:
            self.interface.setCurrentIndex(index)
        ready = self.interface.count() > 0
        self.start_button.setEnabled(ready)
        self.status.setText(
            "Выберите сеть, к которой подключён телефон."
            if ready
            else "Подключите компьютер к локальной сети и обновите список."
        )

    @Slot()
    def _start(self) -> None:
        address = self.interface.currentData()
        if self._server is not None or not isinstance(address, str):
            return
        try:
            self._server = PairingServer(address)
            image = io.BytesIO()
            segno.make_qr(self._server.invitation.qr_text(), error="m").save(
                image, kind="png", scale=5, border=4
            )
            pixmap = QPixmap()
            if not pixmap.loadFromData(image.getvalue(), "PNG"):
                raise ValueError
        except (OSError, ValueError):
            self.reset()
            self.status.setText("Не удалось открыть подключение. Проверьте выбранную сеть.")
            return
        self.qr.setPixmap(pixmap)
        self.qr.show()
        self.cancel_button.show()
        self.start_button.hide()
        self.interface.setEnabled(False)
        self.refresh_button.setEnabled(False)
        self._timer.start(250)
        self._update_status()

    @Slot()
    def reset(self) -> None:
        self._timer.stop()
        if self._server is not None:
            self._server.close()
            self._server = None
        self.qr.clear()
        self.qr.hide()
        self.code.clear()
        self.code.hide()
        self.approve_button.hide()
        self.cancel_button.hide()
        self.start_button.show()
        self.interface.setEnabled(True)
        self.refresh_button.setEnabled(True)
        self.status.setText("Покажите новый QR-код, когда телефон будет готов.")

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
            self.status.setText(f"Наведите камеру телефона на QR-код. Осталось {left} с.")
        elif status.phase is PairingPhase.VERIFY:
            self.qr.clear()
            self.qr.hide()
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
            self.status.setText(
                {
                    PairingPhase.CONNECTED: "Сопряжение подтверждено. Проверочный сеанс завершён.",
                    PairingPhase.EXPIRED: "Срок QR-кода истёк. Покажите новый код.",
                    PairingPhase.CANCELLED: "Сопряжение отменено.",
                    PairingPhase.INTERRUPTED: "Подключение прервано. Покажите новый QR-код.",
                }[status.phase]
            )

    def hideEvent(self, event: QHideEvent) -> None:
        self.reset()
        super().hideEvent(event)
