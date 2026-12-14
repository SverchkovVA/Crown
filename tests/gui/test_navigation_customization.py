"""Настройка панели, переходы и обучение без изменения книги."""

from pathlib import Path
from unittest.mock import Mock

from PySide6.QtCore import QSettings
from PySide6.QtWidgets import QTabBar

from personal_finance.presentation.book_navigation import (
    DEFAULTS,
    OPTIONAL,
    Sections,
    SidebarPreferences,
)
from personal_finance.presentation.main_window import MainWindow


def prefs(path: Path):
    return QSettings(str(path / "sidebar.ini"), QSettings.Format.IniFormat)


def visible(sections):
    return [sections.section(i) for i in range(sections.count()) if not sections.isRowHidden(i)]


def test_pins_restore_reorder_and_reset(qtbot, tmp_path):
    panel = MainWindow(navigation_settings=prefs(tmp_path))
    qtbot.addWidget(panel)
    nav = panel.navigation
    panel.navigation.go(8)
    ui = panel.sidebar_prefs
    assert visible(nav) == [0, 2, 3, 5, 6, 8]
    ui.controls[1][0].click()
    ui.controls[3][1].click()
    assert visible(nav) == [0, 1, 3, 2, 5, 6, 8]
    assert panel.pages.currentIndex() == 8 and ui.controls[3][0].isChecked()
    saved = MainWindow(navigation_settings=prefs(tmp_path))
    qtbot.addWidget(saved)
    assert visible(saved.navigation) == visible(nav)
    saved.navigation.go(2)
    assert saved.pages.currentIndex() == 2 and saved.workspace_header.currentIndex() == 2
    saved.sidebar_prefs.reset.click()
    assert visible(saved.navigation) == [0, 2, 3, 5, 6, 8]
    assert saved.pages.currentIndex() == 2


def test_invalid_or_partial_settings_fall_back(qtbot, tmp_path):
    storage = prefs(tmp_path)
    for value in ("{}", "null", "[false]", '{"order":[1,1],"pinned":[5]}', "{bad"):
        storage.setValue("sidebar/v1", value)
        nav = Sections()
        qtbot.addWidget(nav)
        ui = SidebarPreferences(nav, storage)
        qtbot.addWidget(ui)
        assert ui.order == list(OPTIONAL) and ui.pinned == DEFAULTS


def test_hidden_sections_and_history_stay_reachable(qtbot, tmp_path, session):
    w = MainWindow(navigation_settings=prefs(tmp_path))
    qtbot.addWidget(w)
    w.activate_session(session)
    w.show()
    w.navigation.go(5)
    tabs = w.pages.currentWidget().findChild(QTabBar, "related")
    tabs.setCurrentIndex(1)
    assert w.pages.currentIndex() == 7 and w.rule_page.isVisible()
    w._navigate_history(-1)
    assert w.pages.currentIndex() == 5
    w._navigate_history(1)
    assert w.pages.currentIndex() == 7
    for i in DEFAULTS:
        w.sidebar_prefs.controls[i][0].click()
    assert visible(w.navigation) == [0, 8]
    action = next(item for item in w.all_sections.menu().actions() if item.text() == "Бонусы")
    action.trigger()
    assert w.bonuses_button.isVisible() and w.pages.currentIndex() == 1
    w.lock_book()


def test_phone_shortcut_only_opens_settings(qtbot, tmp_path, session, monkeypatch):
    w = MainWindow(navigation_settings=prefs(tmp_path))
    qtbot.addWidget(w)
    start = Mock()
    monkeypatch.setattr(w.pairing_pane, "_open_connection", start)
    monkeypatch.setattr(w.pairing_pane, "_refresh_devices", lambda: None)
    w.activate_session(session)
    w.show()
    w.phone_shortcut.click()
    assert w.settings_tabs.currentWidget().isAncestorOf(w.pairing_pane)
    assert w.pairing_pane.isVisible() and w.pairing_pane._server is None
    start.assert_not_called()
    w.lock_book()
    assert not w.phone_shortcut.isVisible()


def test_tour_replays_returns_and_closes_with_book(qtbot, tmp_path, session):
    w = MainWindow(navigation_settings=prefs(tmp_path))
    qtbot.addWidget(w)
    w.activate_session(session)
    w.show()
    assert not w.tour.isVisible()
    w.navigation.go(8)
    w.replay.click()
    assert w.pages.currentIndex() == 3
    w.tour.advance.click()
    w.tour.previous.click()
    assert w.pages.currentIndex() == 3
    for index, _, _ in w.tour.STEPS:
        assert w.pages.currentIndex() == index and w.tour.isVisible()
        w.tour.advance.click()
    assert not w.tour.isVisible() and w.pages.currentIndex() == 8
    assert not session.catalog.accounts()
    w.replay.click()
    w.lock_book()
    assert w.tour.isHidden()
