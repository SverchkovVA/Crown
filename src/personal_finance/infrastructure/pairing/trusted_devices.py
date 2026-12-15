"""Хранилище доверенных устройств, отдельное от финансовых книг."""

import hashlib
import json
import os
import re
from dataclasses import dataclass
from pathlib import Path
from tempfile import NamedTemporaryFile
from uuid import UUID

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
    grants: frozenset[str] = frozenset()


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
            self._write(_TrustState(state.identity, (*state.peers, peer), state.grants))

    def forget(self, peer: str) -> None:
        with self._lock():
            state = self._read()
            if state and peer in state.peers:
                peers = tuple(value for value in state.peers if value != peer)
                grants = frozenset(
                    value for value in state.grants if not value.startswith(f"{peer}:")
                )
                self._write(_TrustState(state.identity, peers, grants))

    def allows_book(self, peer: str, replica_id: str) -> bool:
        grant = _grant_key(peer, replica_id)
        state = self._read()
        return state is not None and peer in state.peers and grant in state.grants

    def set_book_access(self, peer: str, replica_id: str, allowed: bool) -> None:
        grant = _grant_key(peer, replica_id)
        with self._lock():
            state = self._read()
            if state is None or peer not in state.peers:
                raise ValueError("Телефон больше не сохранён")
            grants = state.grants | {grant} if allowed else state.grants - {grant}
            if grants != state.grants:
                self._write(_TrustState(state.identity, state.peers, grants))

    def _read(self) -> _TrustState | None:
        try:
            with self._path.open("rb") as stream:
                protected = stream.read(65537)
        except FileNotFoundError:
            return None
        raw = json.loads(protect_user_data(protected, decrypt=True))
        if not isinstance(raw, dict):
            raise ValueError("Повреждено хранилище сопряжения")
        version = raw.get("version")
        expected = {"version", "identity", "peers"}
        if version == 2:
            expected.add("grants")
        if version not in (1, 2) or set(raw) != expected:
            raise ValueError("Повреждено хранилище сопряжения")
        peers = raw["peers"]
        identity = raw["identity"]
        if (
            not isinstance(identity, str)
            or not isinstance(peers, list)
            or len(peers) > _LIMIT
            or any(
                not isinstance(peer, str) or _FINGERPRINT.fullmatch(peer) is None for peer in peers
            )
            or len(set(peers)) != len(peers)
        ):
            raise ValueError("Повреждено хранилище сопряжения")
        grants = raw.get("grants", [])
        if not isinstance(grants, list) or not all(_valid_grant(value, peers) for value in grants):
            raise ValueError("Повреждены разрешения книг")
        return _TrustState(
            HostIdentity.read(identity.encode("ascii")), tuple(peers), frozenset(grants)
        )

    def _write(self, state: _TrustState) -> None:
        plaintext = json.dumps(
            {
                "version": 2,
                "identity": state.identity.bundle(serialization.NoEncryption()).decode("ascii"),
                "peers": state.peers,
                "grants": sorted(state.grants),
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


def _grant_key(peer: str, replica_id: str) -> str:
    replica = UUID(replica_id)
    if _FINGERPRINT.fullmatch(peer) is None or str(replica) != replica_id:
        raise ValueError("Недопустимая книга или телефон")
    digest = hashlib.sha256(b"CROWN-LAN-BOOK\x01" + bytes.fromhex(peer) + replica.bytes)
    return f"{peer}:{digest.hexdigest()}"


def _valid_grant(value: object, peers: list[str]) -> bool:
    if not isinstance(value, str):
        return False
    peer, delimiter, digest = value.partition(":")
    return delimiter == ":" and peer in peers and _FINGERPRINT.fullmatch(digest) is not None
