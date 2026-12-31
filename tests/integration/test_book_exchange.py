"""Перенос и двусторонний обмен между независимыми учебными хранилищами."""

from contextlib import contextmanager
from dataclasses import replace
from datetime import date

import pytest

from personal_finance.application.book_restore import read_book_copy, restore_book_copy
from personal_finance.application.book_sync import (
    choose_sync_version,
    inspect_pending_versions,
    receive_versions,
    retry_pending_versions,
)
from personal_finance.application.book_transfer import snapshot_for_android
from personal_finance.application.sync_preflight import (
    TAG_CATALOG_SECTION,
    TAG_SECTION,
    book_transfer_exclusions,
)
from personal_finance.domain.errors import ValidationError
from personal_finance.domain.ledger import OperationDraft, OperationKind
from personal_finance.domain.models import AccountKind, CategoryKind, Money
from personal_finance.domain.periods import AccountingMonth
from tests.conftest import BACKUP_PASSWORD

DAY = date(2026, 11, 12)


@contextmanager
def packet(book, **options):
    payload = snapshot_for_android(book, **options)
    try:
        yield payload
    finally:
        payload[:] = bytes(len(payload))


def send(source, target):
    with packet(source, synchronizing=True) as payload:
        return receive_versions(target, payload)


@pytest.fixture
def purchase(session):
    account = session.catalog.add_account("Учебный счёт", AccountKind.CASH)
    category = next(c for c in session.catalog.categories() if c.kind == CategoryKind.EXPENSE)
    return session.ledger.add(
        OperationDraft(OperationKind.EXPENSE, DAY, account.id, Money(2500), category.id)
    )


@pytest.fixture
def peer(tmp_path, session, purchase):
    with packet(session) as data:
        other, _ = restore_book_copy(
            tmp_path / "peer.pfvault", BACKUP_PASSWORD, data, expected_name=session.name
        )
    try:
        yield other
    finally:
        other.close()


def revise(book, previous, amount):
    return book.ledger.replace(
        previous.id, previous.revision_id, replace(previous.draft, amount=Money(amount))
    )


def test_restore_followed_by_bidirectional_edits_is_idempotent(session, purchase, peer):
    assert session.replica_id != peer.replica_id
    assert peer.ledger.operations() == [purchase]
    assert send(session, peer).known == 1
    updated = revise(peer, purchase, 1750)
    assert send(peer, session).applied == 1
    final = revise(session, updated, 1999)
    assert send(session, peer).applied == 1
    for sender, receiver in ((peer, session), (session, peer)):
        result = send(sender, receiver)
        assert (result.applied, result.known, result.pending) == (0, 3, {})
        assert receiver.ledger.history(purchase.id) == [purchase, updated, final]
        assert receiver.ledger.balances()[0].amount == Money(-1999)
        receiver.check_integrity()


def test_closed_period_defers_once_and_applies_only_after_reopening(session, purchase, peer):
    month = AccountingMonth.from_date(DAY)
    closed = session.periods.close(month)
    updated = revise(peer, purchase, 2125)
    assert send(peer, session).pending == {"closed": 1}
    assert retry_pending_versions(session).pending == {"closed": 1}
    (review,) = inspect_pending_versions(session)
    assert review.incoming == updated and review.local == purchase and not review.can_choose
    assert session.ledger.operations() == [purchase]
    session.periods.reopen(month, closed.revision_id, reason="Учебная сверка")
    assert retry_pending_versions(session).applied == 1
    assert retry_pending_versions(session).applied == 0
    assert not inspect_pending_versions(session)
    assert session.ledger.operations() == [updated]


@pytest.mark.parametrize("take_incoming", [True, False])
def test_conflict_requires_current_revision_and_result_reaches_peer(
    session, purchase, peer, take_incoming
):
    local = revise(session, purchase, 1540)
    remote = revise(peer, purchase, 3270)
    assert send(peer, session).pending == {"conflict": 1}
    (review,) = inspect_pending_versions(session)
    assert review.can_choose and review.local == local and review.incoming == remote
    with pytest.raises(ValidationError, match="Местная версия уже изменилась"):
        choose_sync_version(session, remote.revision_id, purchase.revision_id, take_incoming=True)
    assert session.ledger.operations() == [local]
    choose_sync_version(session, remote.revision_id, local.revision_id, take_incoming=take_incoming)
    chosen = remote if take_incoming else local
    (merged,) = session.ledger.operations()
    assert merged.draft == chosen.draft
    assert merged.revision_id not in {local.revision_id, remote.revision_id}
    assert send(session, peer).applied == 1
    for sender, receiver in ((peer, session), (session, peer)):
        result = send(sender, receiver)
        assert result.applied == 0 and not result.pending
        assert receiver.ledger.operations() == [merged]
        assert receiver.ledger.balances()[0].amount.minor == -chosen.draft.amount.minor
        receiver.check_integrity()


def test_unused_tag_preserves_link_and_assignment_requires_new_consent(session, purchase, tmp_path):
    tag = session.organization.add_tag("Планы")
    original = book_transfer_exclusions(session)
    assert original == {TAG_CATALOG_SECTION}
    with pytest.raises(ValidationError, match=TAG_CATALOG_SECTION):
        snapshot_for_android(session)
    with packet(session, excluded_sections=original) as payload:
        other, _ = restore_book_copy(
            tmp_path / "linked.pfvault", BACKUP_PASSWORD, payload, expected_name=session.name
        )
    try:
        assert not book_transfer_exclusions(other)
        updated = revise(other, purchase, 1250)
        assert send(other, session).applied == 1
        assert send(session, other).known == 2
        tagged = session.ledger.replace(
            purchase.id, updated.revision_id, replace(updated.draft, tag_ids=(tag.id,))
        )
        with pytest.raises(ValidationError, match="Состав книги изменился"):
            snapshot_for_android(session, excluded_sections=original)
        session.ledger.replace(purchase.id, tagged.revision_id, updated.draft)
        assert book_transfer_exclusions(session) == {TAG_SECTION}
        with pytest.raises(ValidationError, match="В истории операций есть теги"):
            send(session, other)
        assert other.ledger.history(purchase.id) == [purchase, updated]
        session.check_integrity()
        other.check_integrity()
    finally:
        other.close()


def test_omitting_tags_requires_consent_and_detaches_copy(session, purchase, tmp_path):
    tag = session.organization.add_tag("Поездка")
    tagged = session.ledger.replace(
        purchase.id, purchase.revision_id, replace(purchase.draft, tag_ids=(tag.id,))
    )
    exclusions = book_transfer_exclusions(session)
    assert exclusions == {TAG_SECTION}
    with pytest.raises(ValidationError, match="Состав книги изменился"):
        snapshot_for_android(session, excluded_sections=frozenset())
    with packet(session, excluded_sections=exclusions) as payload:
        parsed = read_book_copy(payload)
        assert len(parsed.history) == 1 and parsed.history[0].operation == purchase
        other, _ = restore_book_copy(
            tmp_path / "detached.pfvault", BACKUP_PASSWORD, payload, expected_name=session.name
        )
    try:
        with pytest.raises(ValidationError, match="разные книги"):
            send(other, session)
        assert session.ledger.operations() == [tagged]
        assert other.ledger.operations() == [purchase]
    finally:
        other.close()
