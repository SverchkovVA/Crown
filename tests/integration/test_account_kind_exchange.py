"""Виды счетов не должны меняться при обмене, копировании и повторном открытии."""

from datetime import date
from uuid import uuid4

import pytest
from sqlalchemy.exc import IntegrityError

from personal_finance.application.book_restore import read_book_copy, restore_book_copy
from personal_finance.application.book_sync import receive_versions
from personal_finance.application.book_transfer import snapshot_for_android
from personal_finance.application.sync_preflight import book_transfer_exclusions
from personal_finance.application.vault import open_vault
from personal_finance.domain.errors import ValidationError, VaultError
from personal_finance.domain.ledger import OperationDraft, OperationKind
from personal_finance.domain.models import AccountKind, Money
from personal_finance.infrastructure.backup.container import create_backup, restore_backup
from tests.conftest import BACKUP_PASSWORD, PASSWORD


def has_details(session):
    with session.engine.connect() as connection:
        return bool(
            connection.exec_driver_sql(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='account_kind_details'"
            ).first()
        )


@pytest.mark.parametrize("kind", [AccountKind.OTHER, AccountKind.CREDIT_CARD, AccountKind.DEPOSIT])
def test_kind_round_trip_reopen_and_encrypted_backup(tmp_path, session, kind):
    assert not has_details(session)
    bank = session.catalog.add_institution("Банк")
    basic = session.catalog.add_account("Обычный", AccountKind.DEBIT, bank.id)
    data = snapshot_for_android(session)
    folder = tmp_path / "Копия.pfvault"
    try:
        peer, _ = restore_book_copy(folder, BACKUP_PASSWORD, data, expected_name=session.name)
    finally:
        data[:] = bytes(len(data))
    try:
        assert peer.catalog.accounts() == [basic]
        assert not has_details(peer)
        account = session.catalog.add_account("Отдельный", kind, bank.id)
        session.ledger.add(
            OperationDraft(OperationKind.OPENING, date(2026, 12, 15), account.id, Money(23500))
        )
        data = snapshot_for_android(session, synchronizing=True)
        try:
            assert receive_versions(peer, data).applied == 1
            assert receive_versions(peer, data).applied == 0
        finally:
            data[:] = bytes(len(data))
        assert not book_transfer_exclusions(peer)
        peer.check_integrity()
    finally:
        peer.close()
    reopened = open_vault(folder, BACKUP_PASSWORD)
    try:
        assert set(reopened.catalog.accounts()) == {basic, account}
        assert next(
            row for row in reopened.ledger.balances() if row.account_id == account.id
        ).amount == Money(23500)
        data = snapshot_for_android(reopened, synchronizing=True)
        try:
            assert receive_versions(session, data).known == 1
            assert kind.value.encode() in data and b"debit_card" in data
        finally:
            data[:] = bytes(len(data))
        destination = tmp_path / "test.pfbackup"
        create_backup(reopened, destination, PASSWORD)
    finally:
        reopened.close()
    recovered, _ = restore_backup(
        destination, tmp_path / "Новая.pfvault", PASSWORD, BACKUP_PASSWORD
    )
    try:
        assert set(recovered.catalog.accounts()) == {basic, account}
        recovered.check_integrity()
    finally:
        recovered.close()


def test_kind_cannot_be_substituted_or_lost(session):
    account = session.catalog.add_account("Отдельный", AccountKind.OTHER)
    revision = account.revision_id
    with session.engine.begin() as conn, pytest.raises(IntegrityError):
        conn.exec_driver_sql("DELETE FROM account_kind_details WHERE revision_id=?", (revision,))
    packet = snapshot_for_android(session, synchronizing=True)
    try:
        assert b"other" in packet
        changed = packet.replace(b"\x00\x00\x00\x05other", b"\x00\x00\x00\x0adebit_card")
        with pytest.raises(ValidationError, match="Версии справочника"):
            receive_versions(session, changed)
        with pytest.raises(ValidationError):
            read_book_copy(packet.replace(b"other", b"xxxxx"))
    finally:
        packet[:] = bytes(len(packet))
    session.check_integrity()
    with session.engine.begin() as conn:
        conn.exec_driver_sql("DROP TABLE account_kind_details")
    with pytest.raises(VaultError, match="хешу"):
        session.check_integrity()


def test_other_is_a_distinct_idempotent_command(session):
    command_id = str(uuid4())
    a = session.catalog.add_account("Счёт", AccountKind.OTHER, command_id=command_id)
    assert a == session.catalog.add_account("Счёт", AccountKind.OTHER, command_id=command_id)
    with pytest.raises(ValidationError):
        session.catalog.add_account("Счёт", AccountKind.DEBIT, command_id=command_id)
    assert session.catalog.accounts() == [a]
    session.check_integrity()
