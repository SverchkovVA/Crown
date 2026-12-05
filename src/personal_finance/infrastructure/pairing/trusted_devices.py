"""Хранилище доверенных устройств, отдельное от финансовых книг."""

import json
import os
import re
from dataclasses import dataclass
from pathlib import Path
from tempfile import NamedTemporaryFile

from cryptography.hazmat.primitives import serialization
from filelock import FileLock
from platformdirs import user_data_dir

from personal_finance.infrastructure.pairing.host_identity import HostIdentity, protect_user_data

_FINGERPRINT = re.compile(r"[0-9a-f]{64}")
_LIMIT = 32


@dataclass(frozen=True)
class _TrustState:
    identity: HostIdentity
    peers: tuple[str, ...]


class TrustedDevices:
    def __init__(self, path: Path | None = None) -> None:
        self._path = path or (
            Path(user_data_dir("PersonalFinance", appauthor=False)) / "lan" / "devices.bin"
        )

    def _lock(self) -> FileLock:
        self._path.parent.mkdir(parents=True, exist_ok=True)
        return FileLock(self._path.with_suffix(".lock"), timeout=1)

    def identity(self) -> HostIdentity:
        with self._lock():
            state = self._read()
            if state is None:
                state = _TrustState(HostIdentity.create(), ())
                self._write(state)
            return state.identity

    def list(self) -> tuple[str, ...]:
        state = self._read()
        return state.peers if state else ()

    def remember(self, peer: str) -> None:
        if _FINGERPRINT.fullmatch(peer) is None:
            raise ValueError("Недопустимый отпечаток телефона")
        with self._lock():
            state = self._read()
            if state is None:
                raise ValueError("Хранилище сопряжения не найдено")
            if peer in state.peers:
                return
            if len(state.peers) >= _LIMIT:
                raise ValueError("Достигнут предел сохранённых устройств")
            self._write(_TrustState(state.identity, (*state.peers, peer)))

    def forget(self, peer: str) -> None:
        with self._lock():
            state = self._read()
            if state and peer in state.peers:
                peers = tuple(value for value in state.peers if value != peer)
                self._write(_TrustState(state.identity, peers))

    def _read(self) -> _TrustState | None:
        try:
            with self._path.open("rb") as stream:
                protected = stream.read(65537)
        except FileNotFoundError:
            return None
        raw = json.loads(protect_user_data(protected, decrypt=True))
        if not isinstance(raw, dict) or set(raw) != {"version", "identity", "peers"}:
            raise ValueError("Повреждено хранилище сопряжения")
        peers = raw["peers"]
        identity = raw["identity"]
        if (
            raw["version"] != 1
            or not isinstance(identity, str)
            or not isinstance(peers, list)
            or len(peers) > _LIMIT
            or any(not isinstance(peer, str) or _FINGERPRINT.fullmatch(peer) is None for peer in peers)
            or len(set(peers)) != len(peers)
        ):
            raise ValueError("Повреждено хранилище сопряжения")
        return _TrustState(HostIdentity.read(identity.encode("ascii")), tuple(peers))

    def _write(self, state: _TrustState) -> None:
        plaintext = json.dumps(
            {
                "version": 1,
                "identity": state.identity.bundle(serialization.NoEncryption()).decode("ascii"),
                "peers": state.peers,
            },
            separators=(",", ":"),
        ).encode("ascii")
        sealed = protect_user_data(plaintext)
        with NamedTemporaryFile(dir=self._path.parent, prefix=".lan-", delete=False) as stream:
            staged = Path(stream.name)
            try:
                stream.write(sealed)
                stream.flush()
                os.fsync(stream.fileno())
                stream.close()
                staged.replace(self._path)
            finally:
                stream.close()
                staged.unlink(missing_ok=True)
