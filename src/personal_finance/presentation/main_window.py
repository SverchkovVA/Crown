"""Рабочая основа: защищённые книги, справочники и резервирование."""

from collections.abc import Callable
from dataclasses import replace
from datetime import UTC, date, datetime
from functools import partial
from html import escape
from pathlib import Path
from typing import Any
from uuid import uuid4

from platformdirs import user_data_dir
from PySide6.QtCore import QDate, QEvent, QObject, QSettings, Qt, QThreadPool, QTimer, Signal, Slot
from PySide6.QtGui import QAction, QCloseEvent, QImage, QKeyEvent, QMouseEvent, QShowEvent
from PySide6.QtWidgets import (
    QAbstractItemView,
    QApplication,
    QCheckBox,
    QComboBox,
    QDateEdit,
    QDialog,
    QDialogButtonBox,
    QFileDialog,
    QFormLayout,
    QFrame,
    QGridLayout,
    QHBoxLayout,
    QHeaderView,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMainWindow,
    QMenu,
    QMessageBox,
    QPushButton,
    QScrollArea,
    QStackedWidget,
    QTableView,
    QTabWidget,
    QToolButton,
    QTreeWidget,
    QTreeWidgetItem,
    QVBoxLayout,
    QWidget,
)

from personal_finance import __version__
from personal_finance.application.analytics import Analytics
from personal_finance.application.book_restore import restore_book_copy
from personal_finance.application.book_sync import (
    PendingSyncReview,
    SyncSummary,
    choose_sync_version,
    inspect_pending_versions,
    receive_versions,
    retry_pending_versions,
)
from personal_finance.application.book_transfer import SIGNATURE, snapshot_for_android
from personal_finance.application.classification import (
    PreparedImportCategories,
    prepare_import_categories,
)
from personal_finance.application.importing import read_statement
from personal_finance.application.market_price_refresh import (
    BookQuoteAccess,
    QuoteBinding,
    QuoteRefreshRow,
    QuoteStatus,
    update_market_quote_cache,
)
from personal_finance.application.ocr_cards import (
    CardRecognition,
    OcrCardPreview,
    OcrHistoryPreview,
)
from personal_finance.application.ocr_review import OcrReviewDefaults, suggest_corrections
from personal_finance.application.sync_choices import decode_choices
from personal_finance.application.sync_preflight import (
    TAG_CATALOG_SECTION,
    TAG_SECTION,
    book_transfer_exclusions,
    describe_book_transfer,
)
from personal_finance.application.vault import VaultSession, create_vault, open_vault
from personal_finance.domain.account_position import AccountPosition
from personal_finance.domain.analysis_package import AnalysisPackage, serialize_analysis_package
from personal_finance.domain.analytics import (
    IncomeExpenseReport,
    ReportPeriod,
    ReportScope,
    income_expense_report,
)
from personal_finance.domain.analytics_cashflow import CashFlowReport
from personal_finance.domain.analytics_comparison import IncomeExpenseComparison
from personal_finance.domain.balance_forecast import BalanceForecast
from personal_finance.domain.bonus_export import (
    BonusExport,
    prepare_bonus_export,
    serialize_bonus_export,
)
from personal_finance.domain.budget import BudgetExecution
from personal_finance.domain.catalog_export import (
    CatalogExport,
    prepare_catalog_export,
    serialize_catalog_export,
)
from personal_finance.domain.classification import CategoryRule
from personal_finance.domain.deposit_forecast_export import serialize_deposit_forecast
from personal_finance.domain.deposits import DepositForecast, forecast_deposit
from personal_finance.domain.errors import FinanceError, ValidationError
from personal_finance.domain.exporting import ExportFormat, ExportPreview
from personal_finance.domain.financial_assets import (
    FinancialAssetTotal,
    summarize_financial_assets,
)
from personal_finance.domain.imports import ImportPreview, ImportResult
from personal_finance.domain.investment_cash_reconciliation import (
    InvestmentCashRow,
    reconcile_investment_cash,
)
from personal_finance.domain.investment_export import serialize_portfolio_export
from personal_finance.domain.investment_portfolio import (
    SavedPortfolioReport,
    report_saved_portfolio,
)
from personal_finance.domain.investment_positions import SavedInvestmentPosition
from personal_finance.domain.investment_prices import InvestmentValuation, value_investments
from personal_finance.domain.investments import project_investments
from personal_finance.domain.ledger import OPERATION_LABELS, Operation, OperationKind
from personal_finance.domain.models import (
    ACCOUNT_LABELS,
    EXTENDED_ACCOUNT_KINDS,
    RUB,
    Account,
    AccountKind,
    Category,
    CategoryKind,
    validate_name,
)
from personal_finance.domain.ocr_cards import ReviewedOcrCard
from personal_finance.domain.ocr_imports import OcrImportPreview, OcrImportResult, OcrImportStatus
from personal_finance.domain.ocr_profiles import UNIVERSAL_PROFILE
from personal_finance.domain.organization import SavedFilter, Tag
from personal_finance.domain.periods import AccountingMonth
from personal_finance.domain.planning_scenarios import SavedPlanningScenario
from personal_finance.domain.query import OperationQuery
from personal_finance.domain.reconciliation import Reconciliation
from personal_finance.domain.recurring_payments import (
    PaymentCalendarScenario,
    PaymentForecast,
    forecast_payments,
)
from personal_finance.domain.refunds import RefundCandidate
from personal_finance.domain.savings_goals import SavingsGoalProjection, project_savings_goal
from personal_finance.infrastructure.backup.container import (
    create_backup,
    inspect_backup,
    restore_backup,
)
from personal_finance.infrastructure.exporting.files import write_export_contents
from personal_finance.infrastructure.ocr.images import load_clipboard_image
from personal_finance.infrastructure.ocr_preferences import LocalOcrPreferences
from personal_finance.infrastructure.payment_reminder_preferences import PaymentReminderPreferences
from personal_finance.infrastructure.recent_books import LocalRecentBooks
from personal_finance.presentation import book_navigation
from personal_finance.presentation.account_position import (
    AccountPositionDialog,
    AccountPositionOptions,
)
from personal_finance.presentation.analysis_package import (
    AnalysisPackageOptions,
    AnalysisPackagePreview,
)
from personal_finance.presentation.analytics import IncomeExpenseDialog, ReportPeriodDialog
from personal_finance.presentation.analytics_cashflow import CashFlowDialog, CashFlowPeriodDialog
from personal_finance.presentation.analytics_comparison import (
    ComparisonPeriodDialog,
    IncomeExpenseComparisonDialog,
)
from personal_finance.presentation.backup_contents import BackupContentsDialog
from personal_finance.presentation.balance_forecast import BalanceForecastDialog
from personal_finance.presentation.bonus_export import BonusExportOptions, BonusExportPreview
from personal_finance.presentation.bonuses import BonusesDialog, BonusSeed
from personal_finance.presentation.book_navigation import (
    GROUP,
    TITLES,
    BookTour,
    Sections,
    SidebarPreferences,
    related_tabs,
)
from personal_finance.presentation.budget import BudgetDialog, BudgetOptions
from personal_finance.presentation.calendar_reminders import CalendarReminders
from personal_finance.presentation.calendar_storage import CalendarStorage
from personal_finance.presentation.catalog_export import CatalogExportOptions, CatalogExportPreview
from personal_finance.presentation.classification import (
    CategoryRuleDialog,
    CategoryRuleHistoryDialog,
    CategoryRulePage,
)
from personal_finance.presentation.deposit_scenarios_workflow import DepositScenariosController
from personal_finance.presentation.deposits import DepositForecastDialog, DepositScenarioDialog
from personal_finance.presentation.dialogs import (
    ChangePasswordDialog,
    CreateDialog,
    NameDialog,
    OpenDialog,
    PasswordDialog,
    RecoveryDialog,
    library_directory,
)
from personal_finance.presentation.export_dialogs import (
    ExportOptions,
    ExportOptionsDialog,
    ExportPreviewDialog,
)
from personal_finance.presentation.import_dialogs import (
    ImportOptions,
    ImportOptionsDialog,
    ImportPreviewDialog,
)
from personal_finance.presentation.inline_forms import (
    InlineForms,
    confirm_form,
    form_warning,
    present_form,
)
from personal_finance.presentation.investment_export import InvestmentExportDialog
from personal_finance.presentation.investment_portfolio import (
    InvestmentPortfolioDialog,
    InvestmentPortfolioOptions,
)
from personal_finance.presentation.investment_preview import (
    InvestmentPreviewDialog,
    InvestmentPreviewOptions,
    InvestmentPreviewRequest,
)
from personal_finance.presentation.investment_storage import InvestmentStorage
from personal_finance.presentation.jobs import Job, JobSignals
from personal_finance.presentation.ledger_dialogs import (
    OperationDialog,
    OperationHistoryDialog,
    category_title,
    format_money,
)
from personal_finance.presentation.navigation import Location, NavigationHistory, living_view
from personal_finance.presentation.ocr_batch import OcrBatchDialog
from personal_finance.presentation.ocr_confirmation import OcrConfirmationDialog, OcrOperationDialog
from personal_finance.presentation.ocr_history import OcrHistoryDialog
from personal_finance.presentation.ocr_input import OcrInputPanel
from personal_finance.presentation.ocr_metadata import bank_category_match
from personal_finance.presentation.ocr_preview import OcrPreviewDialog
from personal_finance.presentation.ocr_settings import OcrSettingsDialog
from personal_finance.presentation.organization import (
    DefinitionHistoryDialog,
    OrganizationPage,
    describe_query,
)
from personal_finance.presentation.pairing import PairingPane
from personal_finance.presentation.periods import (
    PeriodChangeDialog,
    PeriodHistoryDialog,
    PeriodPage,
)
from personal_finance.presentation.planning_scenarios_workflow import PlanningScenariosController
from personal_finance.presentation.query_dialog import QueryDialog
from personal_finance.presentation.reconciliation import (
    ReconciliationInputDialog,
    ReconciliationResultDialog,
)
from personal_finance.presentation.recurring_payments import (
    PaymentCalendarDialog,
    PaymentCalendarOptions,
)
from personal_finance.presentation.savings_goals import SavingsGoalDialog, SavingsGoalOptions
from personal_finance.presentation.table_keys import table_key
from personal_finance.presentation.tables import (
    ACCOUNT_HEADERS,
    JOURNAL_HEADERS,
    JournalTable,
    replace_table,
)
from personal_finance.presentation.theme import LIGHT_STYLE, ThemeManager

STYLE = LIGHT_STYLE


def label(text: str, name: str = "") -> QLabel:
    result = QLabel(text)
    result.setTextFormat(Qt.TextFormat.PlainText)
    result.setWordWrap(True)
    if name:
        result.setObjectName(name)
    return result


def button(text: str, callback: Callable[..., Any], *, primary: bool = False) -> QPushButton:
    result = QPushButton(text)
    if primary:
        result.setObjectName("primary")
    result.clicked.connect(callback)
    return result


def accept_named_form(dialog: QDialog, field: QLineEdit) -> None:
    try:
        validate_name(field.text())
    except ValidationError as exc:
        form_warning(dialog, "Проверьте название", str(exc))
        return
    dialog.accept()


class MainWindow(QMainWindow):
    _received_book_code = Signal(str)
    _received_versions = Signal(object)

    def __init__(
        self,
        *,
        ocr_recognitions: tuple[CardRecognition, ...] = (),
        recent_books: LocalRecentBooks | None = None,
        payment_reminders: PaymentReminderPreferences | None = None,
        market_quote_access: BookQuoteAccess | None = None,
        idle_lock_settings: QSettings | None = None,
        onboarding_settings: QSettings | None = None,
        navigation_settings: QSettings | None = None,
    ) -> None:
        super().__init__()
        self.setWindowTitle("Личные финансы")
        self._fit_on_first_show = True
        self.resize(1160, 760)
        self.setMinimumSize(920, 620)
        self._themes = ThemeManager(self)
        self._navigation_settings = (
            navigation_settings
            if navigation_settings is not None
            else book_navigation.navigation_store()
        )
        self._history = NavigationHistory(
            self._valid_location, self._activate_location, self._update_navigation
        )
        app = QApplication.instance()
        assert isinstance(app, QApplication)
        self._idle_lock_settings = (
            idle_lock_settings if idle_lock_settings is not None else QSettings("Crown", "Security")
        )
        self._onboarding_settings = (
            onboarding_settings
            if onboarding_settings is not None
            else QSettings("Crown", "Onboarding")
        )
        self._idle_lock_ms = 0
        self._idle_lock_timer = QTimer(self)
        self._idle_lock_timer.setSingleShot(True)
        self._idle_lock_timer.setTimerType(Qt.TimerType.PreciseTimer)
        self._idle_lock_timer.timeout.connect(self._lock_when_idle)
        app.installEventFilter(self)
        self._recent_books = recent_books if recent_books is not None else LocalRecentBooks()
        self._local_ocr_preferences = LocalOcrPreferences()
        self._ocr_preferences = self._local_ocr_preferences.load()
        self._ocr_recognitions = ocr_recognitions
        self._ocr_service = next(
            (value for value in ocr_recognitions if value.bank_name == UNIVERSAL_PROFILE),
            ocr_recognitions[0] if ocr_recognitions else None,
        )
        self._ocr_actions: list[QAction] = []
        self._market_quote_access = market_quote_access
        self.session: VaultSession | None = None
        self._account_records: list[Account] = []
        self._journal_operations: list[Operation] = []
        self._refund_candidates: list[RefundCandidate] = []
        self._closed_months: set[AccountingMonth] = set()
        self._tag_records: list[Tag] = []
        self._saved_filters: list[SavedFilter] = []
        self._active_query = OperationQuery()
        self._jobs: set[Job] = set()
        self._job_errors: dict[JobSignals, Callable[[str], None]] = {}
        self._job_callbacks: dict[JobSignals, Callable[[Any], object]] = {}
        self._job_deferred: set[JobSignals] = set()
        self._job_results: dict[JobSignals, object] = {}
        self._pool = QThreadPool(self)
        self._pool.setMaxThreadCount(1)
        self._busy = False
        self._action_panels: list[InlineForms] = []
        self._calendar_reminders = CalendarReminders(
            self,
            payment_reminders if payment_reminders is not None else PaymentReminderPreferences(),
        )
        self.last_backup = "Резервная копия ещё не создана в этом сеансе"
        self.root_stack = QStackedWidget()
        self.root_stack.currentChanged.connect(self._restart_idle_lock)
        self.setCentralWidget(self.root_stack)
        welcome, self._welcome_forms = self._wrap_actions(self._welcome())
        self.root_stack.addWidget(welcome)
        self.statusBar().showMessage("Работает без интернета · Книга закрыта")

        def command(title: str, callback: Callable[..., Any]) -> QAction:
            action = QAction(title, self)
            action.triggered.connect(callback)
            return action

        if (service := self._ocr_service) is not None:
            for title, history in (("Карточка операции", False), ("История операций", True)):
                if history and not service.supports_history:
                    continue
                self._ocr_actions.append(
                    command(title, partial(self.review_ocr, service=service, history=history))
                )
        self.ocr_settings_action = command(
            "Распознавание и свои переводы", lambda: self.configure_ocr(panel=self._settings_forms)
        )
        self.bonuses_action = command(
            "Программы и журнал…",
            lambda checked=False: self.request_bonuses(panel=self._bonus_forms),
        )
        self.bonuses_action.setEnabled(False)
        self.bonus_export_action = command("Экспорт бонусного журнала…", self.request_bonus_export)
        self.bonus_export_action.setEnabled(False)
        self.report_action = command(
            "Доходы и расходы…", lambda: self.request_analytics(panel=self._report_forms)
        )
        self.compare_action = command(
            "Сравнить периоды…", lambda: self.request_comparison(panel=self._report_forms)
        )
        self.cash_flow_action = command(
            "Движение средств…", lambda: self.request_cash_flow(panel=self._report_forms)
        )
        self.account_position_action = command(
            "Средства на счетах…", lambda: self.request_account_position(panel=self._report_forms)
        )
        self.analysis_package_action = command("Пакет для ChatGPT…", self.request_analysis_package)
        self.catalog_export_action = command("Экспорт справочников…", self.request_catalog_export)
        self.catalog_export_action.setEnabled(False)
        self.budget_action = command(
            "Бюджет расходов…", lambda: self.request_budget(panel=self._report_forms)
        )
        self.savings_goal_action = command(
            "Цель накоплений…", lambda: self.request_savings_goal(panel=self._report_forms)
        )
        self.saved_planning_action = command(
            "Сохранённые бюджеты и цели…", self.request_saved_planning
        )
        self.payment_calendar_action = command("Календарь платежей…", self.request_payment_calendar)
        self.investment_preview_action = command(
            "Расчёт инвестиционной позиции…", self.request_investment_preview
        )
        self.investment_portfolio_action = command(
            "Инвестиционный портфель…", self.request_investment_portfolio
        )
        self.deposit_action = command(
            "Прогноз вклада…", lambda: self.request_deposit(panel=self._report_forms)
        )
        self.saved_deposits_action = command(
            "Сохранённые сценарии вкладов…",
            lambda: self.request_saved_deposits(panel=self._report_forms),
        )
        for action in (
            self.report_action,
            self.compare_action,
            self.cash_flow_action,
            self.account_position_action,
            self.analysis_package_action,
            self.budget_action,
            self.savings_goal_action,
            self.saved_planning_action,
            self.payment_calendar_action,
            self.investment_preview_action,
            self.investment_portfolio_action,
            self.saved_deposits_action,
        ):
            action.setEnabled(False)
        self.root_stack.addWidget(self._workspace())
        self._welcome_pairing_page = QWidget()
        welcome_pairing = QVBoxLayout(self._welcome_pairing_page)
        welcome_pairing.addWidget(button("← К книгам", lambda: self.root_stack.setCurrentIndex(0)))
        self.welcome_pairing = PairingPane()
        self.welcome_pairing.add_book_receive(self._prepare_book_receive)
        self._received_book_code.connect(self._show_received_book_code)
        self._received_versions.connect(self._refresh_sync_book)
        welcome_pairing.addWidget(self.welcome_pairing, 1)
        self.root_stack.addWidget(self._welcome_pairing_page)
        self._themes.apply()
        self.menuBar().hide()

    def _update_report_action(self) -> None:
        self.bonuses_action.setEnabled(
            not self._busy
            and self.session is not None
            and getattr(self.session, "bonuses", None) is not None
        )
        self.bonus_export_action.setEnabled(self.bonuses_action.isEnabled())
        self.catalog_export_action.setEnabled(not self._busy and self.session is not None)
        self.bonuses_action.setToolTip(
            "Программы лояльности, отдельные остатки и отчёт по категориям"
            if self.bonuses_action.isEnabled()
            else "Для учёта бонусов создайте новую книгу или восстановите копию в новую папку."
        )
        enabled = not self._busy and self.session is not None and self.session.ledger is not None
        self.report_action.setEnabled(enabled)
        self.compare_action.setEnabled(enabled)
        self.cash_flow_action.setEnabled(enabled)
        self.account_position_action.setEnabled(enabled)
        self.analysis_package_action.setEnabled(enabled)
        self.budget_action.setEnabled(enabled)
        self.savings_goal_action.setEnabled(enabled)
        self.payment_calendar_action.setEnabled(enabled)
        self.investment_preview_action.setEnabled(enabled)
        self.investment_portfolio_action.setEnabled(
            enabled and getattr(self.session, "investment_positions", None) is not None
        )
        self.investment_portfolio_action.setToolTip(
            "Сделки, остатки, ручные оценки и выплаты по сохранённым позициям."
            if self.investment_portfolio_action.isEnabled()
            else "Портфель доступен в книге с сохранением инвестиционных позиций."
        )
        planning_enabled = (
            not self._busy
            and self.session is not None
            and getattr(self.session, "planning_scenarios", None) is not None
        )
        self.saved_planning_action.setEnabled(planning_enabled)
        self.saved_planning_action.setToolTip(
            "Условия, история и повторный расчёт."
            if planning_enabled
            else "Сохранение доступно в новой книге или в копии, восстановленной в новую папку."
        )
        self.deposit_action.setEnabled(not self._busy)
        saved_enabled = (
            not self._busy
            and self.session is not None
            and self.session.deposit_scenarios is not None
        )
        self.saved_deposits_action.setEnabled(saved_enabled)
        self.saved_deposits_action.setToolTip(
            "Сохранение условий расчёта без фактических выплат."
            if saved_enabled
            else "Откройте новую книгу или восстановленную копию с поддержкой сценариев."
        )
        self._update_navigation()

    def request_analytics(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        with session.mutex:
            session.ensure_open()
            accounts = session.catalog.accounts()
            categories = session.catalog.categories()
            institutions = session.catalog.institutions()
        dialog = ReportPeriodDialog(
            self, accounts=accounts, categories=categories, institutions=institutions
        )

        def completed(code: int) -> None:
            if (
                code != QDialog.DialogCode.Accepted
                or self.session is not session
                or dialog.result_period is None
            ):
                return
            self.build_analytics(dialog.result_period, dialog.result_scope, panel=panel)

        present_form(dialog, panel, completed)

    def build_analytics(
        self,
        period: ReportPeriod,
        scope: ReportScope | None = None,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        analytics = Analytics(session.ledger, session.mutex, session.ensure_open)

        def build() -> tuple[IncomeExpenseReport, list[Category], list[Account]]:
            with session.mutex:
                return (
                    analytics.report(period, scope),
                    session.catalog.categories(),
                    session.catalog.accounts(),
                )

        self._panel_job(
            panel,
            build,
            lambda data: (
                self._show_analytics(session, data)
                if panel is None
                else self._show_analytics(session, data, panel=panel)
            ),
            "Расчёт доходов и расходов…",
        )

    def _show_analytics(
        self,
        session: VaultSession,
        result: tuple[IncomeExpenseReport, list[Category], list[Account]],
        *,
        panel: InlineForms | None = None,
    ) -> None:
        if self.session is not session:
            return
        dialog = IncomeExpenseDialog(result[0], result[1], self, accounts=result[2])
        present_form(dialog, panel, lambda _: dialog.charts.dispose())

    def request_analysis_package(self) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        ledger = session.ledger
        storage = session.investment_positions
        panel = self._report_forms
        options = AnalysisPackageOptions(self, has_portfolio=storage is not None)

        def preview() -> None:
            if self._busy or self.session is not session or (period := options.period()) is None:
                return
            categories = options.categories.isChecked()
            include_portfolio = options.portfolio.isChecked()

            def build() -> AnalysisPackage:
                with session.mutex:
                    session.ensure_open()
                    operations = ledger.operations()
                    accounts = session.catalog.accounts() if include_portfolio else []
                    positions = storage.items() if include_portfolio and storage is not None else []
                portfolio = (
                    report_saved_portfolio(accounts, positions, period.end)
                    if include_portfolio and storage is not None
                    else None
                )
                return AnalysisPackage(
                    income_expense_report(operations, period), categories, portfolio
                )

            def show(package: AnalysisPackage) -> None:
                if self.session is not session:
                    return
                dialog = AnalysisPackagePreview(package, self)

                def completed(code: int) -> None:
                    if code == QDialog.DialogCode.Accepted:
                        self._save_report_file(
                            session,
                            "Новый пакет для ChatGPT",
                            "crown-analysis",
                            ExportFormat.JSON,
                            lambda: serialize_analysis_package(package),
                        )

                present_form(dialog, panel, completed)

            self._panel_job(panel, build, show, "Подготовка пакета для ChatGPT…")

        options.previewRequested.connect(preview)
        present_form(options, panel)

    def request_account_position(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        with session.mutex:
            session.ensure_open()
            accounts, categories = session.catalog.accounts(), session.catalog.categories()
        dialog = AccountPositionOptions(self)
        analytics = Analytics(session.ledger, session.mutex, session.ensure_open)

        def show(report: AccountPosition) -> None:
            if self.session is session:
                present_form(AccountPositionDialog(report, categories, self), panel)

        def calculate() -> None:
            as_of = dialog.result_request
            if self._busy or self.session is not session or as_of is None:
                return
            self._panel_job(
                panel,
                lambda: analytics.account_position(accounts, as_of),
                show,
                "Расчёт средств на счетах…",
            )

        dialog.calculationRequested.connect(calculate)
        present_form(dialog, panel)

    def request_savings_goal(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        dialog = SavingsGoalOptions(self)

        def show(result: SavingsGoalProjection) -> None:
            if self.session is session:
                present_form(SavingsGoalDialog(result, self), panel)

        def calculate() -> None:
            request = dialog.result_request
            if self._busy or self.session is not session or request is None:
                return
            self._panel_job(
                panel, lambda: project_savings_goal(request), show, "Расчёт цели накоплений…"
            )

        dialog.calculationRequested.connect(calculate)
        present_form(dialog, panel)

    def request_payment_calendar(self, *, record: SavedPlanningScenario | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        service = session.planning_scenarios if session.supports_payment_calendars else None
        scenario = None if record is None else record.scenario
        if record is not None and (
            service is None or not isinstance(scenario, PaymentCalendarScenario)
        ):
            return
        dialog = PaymentCalendarOptions(
            self,
            accounts=session.catalog.accounts(),
            schedules=scenario.schedules if isinstance(scenario, PaymentCalendarScenario) else (),
            storage=service is not None,
        )
        analytics = Analytics(session.ledger, session.mutex, session.ensure_open)
        panel = self._report_forms

        def show(result: PaymentForecast | BalanceForecast) -> None:
            if self.session is session:
                view = (
                    BalanceForecastDialog(result, self)
                    if isinstance(result, BalanceForecast)
                    else PaymentCalendarDialog(result, self)
                )
                present_form(view, panel)

        def calculate() -> None:
            request = dialog.request
            if self._busy or self.session is not session or request is None:
                return
            schedules, period, accounts = request

            def build() -> PaymentForecast | BalanceForecast:
                if not accounts:
                    return forecast_payments(schedules, period)
                with session.mutex:
                    session.ensure_open()
                    current = {
                        item.id: item
                        for item in session.catalog.accounts()
                        if item.currency == RUB.code
                    }
                    selected = {account.id for account in accounts}
                    if not selected <= current.keys() or (
                        len(accounts) > 1 and selected != current.keys()
                    ):
                        raise ValidationError("Список счетов изменился. Откройте календарь заново.")
                    if len(accounts) == 1:
                        return analytics.balance_forecast(
                            current[accounts[0].id], period, schedules
                        )
                    return analytics.combined_balance_forecast(
                        tuple(current[account.id] for account in accounts), period, schedules
                    )

            self._panel_job(panel, build, show, "Расчёт календаря платежей…")

        dialog.calculationRequested.connect(calculate)
        if service is not None:
            if record is not None:
                dialog.set_saved_name(record.name)
            CalendarStorage(
                self,
                session,
                panel,
                dialog,
                service,
                record,
                lambda selected: self.request_payment_calendar(record=selected),
            )
        present_form(dialog, panel)

    def request_investment_portfolio(self) -> None:
        session = self.session
        if (
            self._busy
            or session is None
            or session.ledger is None
            or session.investment_positions is None
        ):
            return
        panel = self._report_forms
        storage, ledger = session.investment_positions, session.ledger
        cache = session.market_quote_cache
        access = self._market_quote_access
        bindings = (
            access.bindings
            if cache is not None and access and access.book_id == session.book_id
            else ()
        )
        options = InvestmentPortfolioOptions(self)

        def calculate() -> None:
            if self._busy or self.session is not session:
                return
            as_of = options.report_day

            def build() -> tuple[
                SavedPortfolioReport,
                tuple[InvestmentCashRow, ...],
                tuple[FinancialAssetTotal, ...],
                list[Account],
                list[Category],
            ]:
                with session.mutex:
                    session.ensure_open()
                    accounts = session.catalog.accounts()
                    categories = session.catalog.categories()
                    records = storage.items()
                    operations = ledger.operations()
                    balances = ledger.balances(as_of)
                    quotes = cache.snapshot(bindings, through=as_of) if cache and bindings else {}
                report = report_saved_portfolio(accounts, records, as_of, market_quotes=quotes)
                matches = reconcile_investment_cash(report, operations)
                assets = summarize_financial_assets(accounts, balances, report)
                return report, matches, assets, accounts, categories

            def refresh_prices(
                dialog: InvestmentPortfolioDialog, active_bindings: tuple[QuoteBinding, ...]
            ) -> None:
                if self._busy or self.session is not session or cache is None or access is None:
                    return
                if as_of != date.today():
                    panel.message("Откройте портфель на сегодня, чтобы обновить цены.")
                    return

                def update() -> tuple[
                    tuple[QuoteRefreshRow, ...],
                    SavedPortfolioReport,
                    tuple[FinancialAssetTotal, ...],
                ]:
                    rows = update_market_quote_cache(
                        access.provider,
                        cache,
                        active_bindings,
                        as_of=as_of,
                        clock=lambda: datetime.now(UTC),
                    )
                    report, _, assets, _, _ = build()
                    return rows, report, assets

                def completed(
                    result: tuple[
                        tuple[QuoteRefreshRow, ...],
                        SavedPortfolioReport,
                        tuple[FinancialAssetTotal, ...],
                    ],
                ) -> None:
                    if self.session is not session:
                        return
                    rows, report, assets = result
                    dialog.show_refreshed(report, assets, rows)
                    updated = sum(row.status is QuoteStatus.UPDATED for row in rows)
                    current = sum(row.status is QuoteStatus.CURRENT for row in rows)
                    unavailable = len(rows) - updated - current
                    panel.message(
                        f"Цены обновлены: {updated}. Уже актуальны: {current}. "
                        f"Нет подходящего ответа: {unavailable}."
                    )

                self._panel_job(panel, update, completed, "Обновление цен…")

            def show(
                result: tuple[
                    SavedPortfolioReport,
                    tuple[InvestmentCashRow, ...],
                    tuple[FinancialAssetTotal, ...],
                    list[Account],
                    list[Category],
                ],
            ) -> None:
                if self.session is not session:
                    return
                report, matches, assets, accounts, categories = result
                held = {row.position.security for row in report.rows if row.position.quantity > 0}
                active_bindings = tuple(binding for binding in bindings if binding.security in held)
                dialog = InvestmentPortfolioDialog(
                    report,
                    self,
                    reconciliation=matches,
                    assets=assets,
                    account_names={item.id: item.name for item in accounts},
                    category_names={
                        item.id: category_title(item, categories) for item in categories
                    },
                    can_refresh_prices=bool(active_bindings) and as_of == date.today(),
                )
                dialog.exportRequested.connect(
                    lambda: self._request_portfolio_export(session, dialog.report)
                )
                dialog.priceRefreshRequested.connect(
                    lambda: refresh_prices(dialog, active_bindings)
                )
                present_form(dialog, panel)

            self._panel_job(panel, build, show, "Расчёт инвестиционного портфеля…")

        options.calculationRequested.connect(calculate)
        present_form(options, panel)

    def _request_portfolio_export(
        self, session: VaultSession, report: SavedPortfolioReport
    ) -> None:
        if self._busy or self.session is not session:
            return
        panel = self._report_forms
        dialog = InvestmentExportDialog(report, self)

        def completed(code: int) -> None:
            if code != QDialog.DialogCode.Accepted or self.session is not session:
                return
            preview, format = dialog.selection()
            self._save_report_file(
                session,
                "Новый файл портфеля",
                "crown-portfolio",
                format,
                lambda: serialize_portfolio_export(preview, format),
            )

        present_form(dialog, panel, completed)

    def _save_report_file(
        self,
        session: VaultSession,
        title: str,
        prefix: str,
        format: ExportFormat,
        contents: Callable[[], bytes],
        *,
        panel: InlineForms | None = None,
    ) -> None:
        if self._busy or self.session is not session:
            return
        panel = panel or self._report_forms
        stamp = datetime.now(UTC).strftime("%Y%m%d-%H%M%S")
        name = f"{prefix}-{stamp}-{uuid4().hex[:4]}.{format.value}"
        filename, _ = QFileDialog.getSaveFileName(
            self,
            title,
            str(session.root.parent / name),
            f"{format.value.upper()} (*.{format.value})",
            options=QFileDialog.Option.DontConfirmOverwrite,
        )
        if not filename or self.session is not session:
            return
        destination = Path(filename)
        if not destination.suffix:
            destination = destination.with_suffix("." + format.value)

        def save() -> Path:
            with session.mutex:
                session.ensure_open()
                return write_export_contents(destination, contents, format, vault_root=session.root)

        self._panel_job(
            panel,
            save,
            lambda path: self._panel_notice(panel, "Экспорт сохранён", f"Файл сохранён:\n{path}"),
            "Сохранение файла отчёта…",
        )

    def request_investment_preview(self, *, record: SavedInvestmentPosition | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        panel = self._report_forms
        accounts = [
            account
            for account in session.catalog.accounts()
            if account.kind is AccountKind.INVESTMENT and account.currency == RUB.code
        ]
        if not accounts:
            panel.message("Добавьте инвестиционный счёт RUB в разделе «Счета».")
            return
        storage = session.investment_positions
        if record is not None and (
            storage is None
            or record.is_deleted
            or record.inputs.account_id not in {account.id for account in accounts}
            or record.inputs.security.currency != RUB
        ):
            panel.message("Сохранённая позиция недоступна для выбранной книги.")
            return
        options = InvestmentPreviewOptions(
            self,
            accounts,
            storage=storage is not None,
            supports_corporate_events=session.supports_corporate_events,
            inputs=record.inputs if record else None,
        )
        if storage is not None:
            InvestmentStorage(
                self,
                session,
                panel,
                options,
                storage,
                record,
                lambda selected: self.request_investment_preview(record=selected),
            )

        def calculate() -> None:
            if options.request is not None:
                self._show_investment_calculation(session, options.request)

        options.calculationRequested.connect(calculate)
        present_form(options, panel)

    def _show_investment_calculation(
        self, session: VaultSession, request: InvestmentPreviewRequest
    ) -> None:
        if self._busy or self.session is not session:
            return
        panel = self._report_forms

        def build() -> InvestmentValuation:
            with session.mutex:
                session.ensure_open()
                account = next(
                    (item for item in session.catalog.accounts() if item.id == request.account.id),
                    None,
                )
            if account is None:
                raise ValidationError("Инвестиционный счёт больше недоступен.")
            portfolio = project_investments(
                (account,),
                (request.security,),
                request.events,
                request.as_of,
                splits=request.splits,
                amortizations=request.amortizations,
            )
            return value_investments(portfolio, request.prices)

        def show(result: InvestmentValuation) -> None:
            if self.session is session:
                present_form(InvestmentPreviewDialog(request, result, self), panel)

        self._panel_job(panel, build, show, "Расчёт инвестиционной позиции…")

    def request_budget(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        with session.mutex:
            session.ensure_open()
            accounts, categories = session.catalog.accounts(), session.catalog.categories()
        dialog = BudgetOptions(accounts, categories, self)
        analytics = Analytics(session.ledger, session.mutex, session.ensure_open)

        def show(report: BudgetExecution) -> None:
            if self.session is session:
                present_form(BudgetDialog(report, accounts, categories, self), panel)

        def calculate() -> None:
            request = dialog.result_request
            if self._busy or self.session is not session or request is None:
                return
            self._panel_job(
                panel,
                lambda: analytics.budget(*request),
                show,
                "Расчёт исполнения бюджета расходов…",
            )

        dialog.calculationRequested.connect(calculate)
        present_form(dialog, panel)

    def request_comparison(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        with session.mutex:
            session.ensure_open()
            accounts = session.catalog.accounts()
            categories = session.catalog.categories()
            institutions = session.catalog.institutions()
        dialog = ComparisonPeriodDialog(
            self, accounts=accounts, categories=categories, institutions=institutions
        )

        def completed(code: int) -> None:
            if (
                code != QDialog.DialogCode.Accepted
                or self.session is not session
                or dialog.result_period is None
                or dialog.result_scope is None
                or dialog.result_second_period is None
            ):
                return
            self.build_comparison(
                dialog.result_period, dialog.result_second_period, dialog.result_scope, panel=panel
            )

        present_form(dialog, panel, completed)

    def build_comparison(
        self,
        before: ReportPeriod,
        after: ReportPeriod,
        scope: ReportScope | None = None,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        analytics = Analytics(session.ledger, session.mutex, session.ensure_open)

        def build() -> tuple[IncomeExpenseComparison, list[Category], list[Account]]:
            with session.mutex:
                return (
                    analytics.compare(before, after, scope),
                    session.catalog.categories(),
                    session.catalog.accounts(),
                )

        self._panel_job(
            panel,
            build,
            lambda data: (
                self._show_comparison(session, data)
                if panel is None
                else self._show_comparison(session, data, panel=panel)
            ),
            "Сравнение доходов и расходов…",
        )

    def _show_comparison(
        self,
        session: VaultSession,
        result: tuple[IncomeExpenseComparison, list[Category], list[Account]],
        *,
        panel: InlineForms | None = None,
    ) -> None:
        if self.session is not session:
            return
        dialog = IncomeExpenseComparisonDialog(result[0], result[1], self, accounts=result[2])
        present_form(dialog, panel)

    def _review_defaults(self) -> OcrReviewDefaults:
        value = self._ocr_preferences
        return OcrReviewDefaults(value.default_currency, value.year, value.confirm_fields)

    def request_cash_flow(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        with session.mutex:
            session.ensure_open()
            accounts = session.catalog.accounts()
            institutions = session.catalog.institutions()
        dialog = CashFlowPeriodDialog(self, accounts=accounts, institutions=institutions)

        def completed(code: int) -> None:
            if (
                code != QDialog.DialogCode.Accepted
                or self.session is not session
                or dialog.result_period is None
                or dialog.result_scope is None
            ):
                return
            self.build_cash_flow(dialog.result_period, dialog.result_scope, panel=panel)

        present_form(dialog, panel, completed)

    def build_cash_flow(
        self,
        period: ReportPeriod,
        scope: ReportScope | None = None,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        session = self.session
        if self._busy or session is None or session.ledger is None:
            return
        analytics = Analytics(session.ledger, session.mutex, session.ensure_open)

        def build() -> tuple[CashFlowReport, list[Account], list[Category]]:
            with session.mutex:
                return (
                    analytics.cash_flow(period, scope),
                    session.catalog.accounts(),
                    session.catalog.categories(),
                )

        self._panel_job(
            panel,
            build,
            lambda data: (
                self._show_cash_flow(session, data)
                if panel is None
                else self._show_cash_flow(session, data, panel=panel)
            ),
            "Расчёт движения средств…",
        )

    def _show_cash_flow(
        self,
        session: VaultSession,
        result: tuple[CashFlowReport, list[Account], list[Category]],
        *,
        panel: InlineForms | None = None,
    ) -> None:
        if self.session is not session:
            return
        dialog = CashFlowDialog(result[0], result[1], self, categories=result[2])
        present_form(dialog, panel)

    def request_saved_planning(self) -> None:
        session = self.session
        if self._busy or session is None or session.planning_scenarios is None:
            return
        PlanningScenariosController(
            self, session, session.planning_scenarios, self._report_forms
        ).open()

    def request_saved_deposits(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if self._busy or session is None or session.deposit_scenarios is None:
            return
        DepositScenariosController(self, session, panel).open()

    def request_deposit(self, *, panel: InlineForms | None = None) -> None:
        if not self._busy:
            self._run_deposit_form(DepositScenarioDialog(self), panel=panel)

    def _run_deposit_form(
        self, dialog: DepositScenarioDialog, *, panel: InlineForms | None = None
    ) -> None:
        session = self.session

        def completed(code: int) -> None:
            scenario = dialog.result_scenario
            if (
                code != QDialog.DialogCode.Accepted
                or scenario is None
                or self.session is not session
            ):
                dialog.deleteLater()
                return

            def calculate() -> DepositForecast | str:
                try:
                    return forecast_deposit(scenario)
                except ValidationError as error:
                    return str(error)
                except Exception:
                    return "Не удалось рассчитать прогноз. Проверьте условия и повторите попытку."

            self._panel_job(
                panel,
                calculate,
                lambda result: self._show_deposit(dialog, result, panel=panel),
                "Расчёт прогнозных процентов без записи в книгу…",
            )

        present_form(dialog, panel, completed, dispose=False)

    def _show_deposit(
        self,
        input_dialog: DepositScenarioDialog,
        result: DepositForecast | str,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        if isinstance(result, str):
            input_dialog.feedback.setText(result)
            input_dialog.feedback.show()
            self._run_deposit_form(input_dialog, panel=panel)
            return
        session = self.session
        try:
            dialog = DepositForecastDialog(
                result,
                self,
                allow_edit=True,
                on_export=self._deposit_export_action(session, result)
                if session and panel
                else None,
            )
        except Exception:
            input_dialog.deleteLater()
            raise

        def completed(code: int) -> None:
            if code == QDialog.DialogCode.Accepted and dialog.edit_requested:
                self._run_deposit_form(input_dialog, panel=panel)
            else:
                input_dialog.deleteLater()

        try:
            present_form(dialog, panel, completed)
        except Exception:
            input_dialog.deleteLater()
            raise

    def _deposit_export_action(
        self, session: VaultSession, forecast: DepositForecast
    ) -> Callable[[ExportFormat], None]:
        def save(format: ExportFormat) -> None:
            self._save_report_file(
                session,
                "Новый файл прогноза вклада",
                "crown-deposit-forecast",
                format,
                lambda: serialize_deposit_forecast(forecast, format),
            )

        return save

    def request_catalog_export(self) -> None:
        session = self.session
        if self._busy or session is None:
            return
        panel = self._report_forms
        options = CatalogExportOptions(self)

        def preview() -> None:
            if self._busy or self.session is not session:
                return
            sections, format, names = options.selection()
            if not sections:
                return

            def build() -> CatalogExport:
                with session.mutex:
                    session.ensure_open()
                    return prepare_catalog_export(
                        session.catalog.institutions(),
                        session.catalog.accounts(),
                        session.catalog.categories(),
                        sections,
                        include_names=names,
                    )

            def show(snapshot: CatalogExport) -> None:
                if self.session is not session or not options.isVisible():
                    return
                dialog = CatalogExportPreview(snapshot, format, self)

                def completed(code: int) -> None:
                    if code == QDialog.DialogCode.Accepted:
                        self._save_report_file(
                            session,
                            "Новый файл справочников",
                            "crown-catalogs",
                            format,
                            lambda: serialize_catalog_export(snapshot, format),
                        )

                present_form(dialog, panel, completed)

            self._panel_job(panel, build, show, "Подготовка справочников…")

        options.previewRequested.connect(preview)
        present_form(options, panel)

    def request_bonus_export(self) -> None:
        session = self.session
        if self._busy or session is None or session.bonuses is None:
            return
        service = session.bonuses
        panel = self._bonus_forms
        options = BonusExportOptions(self)

        def preview() -> None:
            selection = options.selection()
            if self._busy or self.session is not session or selection is None:
                return
            period, format, names = selection

            def build() -> BonusExport:
                with session.mutex:
                    session.ensure_open()
                    return prepare_bonus_export(
                        period,
                        service.entries(),
                        {value.id: value.name for value in service.programs(include_archived=True)},
                        {value.id: value.name for value in session.catalog.categories()},
                        include_names=names,
                    )

            def show(snapshot: BonusExport) -> None:
                if self.session is not session or not options.isVisible():
                    return
                dialog = BonusExportPreview(snapshot, format, self)

                def completed(code: int) -> None:
                    if code == QDialog.DialogCode.Accepted:
                        self._save_report_file(
                            session,
                            "Новый файл бонусного журнала",
                            "crown-bonuses",
                            format,
                            lambda: serialize_bonus_export(snapshot, format),
                            panel=panel,
                        )

                present_form(dialog, panel, completed)

            self._panel_job(panel, build, show, "Подготовка бонусного журнала…")

        options.previewRequested.connect(preview)
        present_form(options, panel)

    def request_bonuses(
        self,
        seeds: tuple[BonusSeed, ...] = (),
        parent: QWidget | None = None,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        session = self.session
        if self._busy or session is None or session.bonuses is None:
            return
        dialog = BonusesDialog(self, session, parent, seeds, panel=panel)
        present_form(dialog, panel)

    def _attach_bonus_action(
        self,
        dialog: QDialog,
        preview: OcrCardPreview | OcrHistoryPreview,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        cards = preview.history.cards if isinstance(preview, OcrHistoryPreview) else (preview.card,)
        if not any(card.metadata.bonuses for card in cards):
            return
        button = QPushButton("Учесть бонусы отдельно…")
        session = self.session
        button.setEnabled(session is not None and session.bonuses is not None)
        button.setToolTip(
            "Бонусные записи сохраняются отдельно от денежных операций."
            if button.isEnabled()
            else "Для учёта бонусов откройте новую или восстановленную книгу."
        )

        def open_bonuses() -> None:
            if self.session is not session or session is None or session.bonuses is None:
                return
            categories = session.catalog.categories()
            seeds = []
            for index, card in enumerate(cards):
                corrections = suggest_corrections(card, self._review_defaults())
                occurred = corrections.occurred_on
                category_id = bank_category_match(card.metadata, categories, OperationKind.EXPENSE)
                if isinstance(dialog, OcrBatchDialog):
                    occurred = dialog.rows[index].occurred_on.text()
                    if dialog.rows[index].kind.currentData() == OperationKind.EXPENSE:
                        category_id = dialog.rows[index].category.currentData() or category_id
                elif isinstance(dialog, OcrPreviewDialog):
                    occurred = dialog.occurred_on.text()
                for bonus in card.metadata.bonuses:
                    seeds.append(
                        BonusSeed(
                            bonus.units_minor,
                            occurred,
                            bonus.source_key,
                            card.metadata.bank_category,
                            category_id,
                            corrections.description,
                        )
                    )
            self.request_bonuses(tuple(seeds), dialog, panel=panel)

        button.clicked.connect(open_bonuses)
        layout = dialog.layout()
        if panel is not None and isinstance(layout, QVBoxLayout):
            layout.insertWidget(1, button)
        elif layout is not None:
            layout.addWidget(button)

    def configure_ocr(self, *, panel: InlineForms | None = None) -> None:
        if self._busy:
            return
        session = self.session
        service = session.ocr_settings if session is not None else None
        revision = None
        if service is not None:
            _, revision = service.load()
        dialog = OcrSettingsDialog(
            self._ocr_preferences, self._account_records, self, allow_parties=service is not None
        )

        def completed(code: int) -> None:
            value = dialog.result_preferences
            if code != QDialog.DialogCode.Accepted or value is None or self.session is not session:
                return

            def applied(_: object = None) -> None:
                if self.session is session:
                    self._ocr_preferences = value
                    self._local_ocr_preferences.save(value)
                    self.statusBar().showMessage("Настройки распознавания сохранены")

            if service is None:
                applied()
            else:
                self._panel_job(
                    panel,
                    lambda: service.save(value, revision),
                    applied,
                    "Сохранение настроек OCR…",
                )

        present_form(dialog, panel, completed)

    def _ocr_batch_busy(self, busy: bool) -> None:
        self._busy = busy
        self._update_report_action()
        self.root_stack.setEnabled(not busy)
        for action in self._ocr_actions:
            action.setEnabled(not busy)

    def review_ocr(
        self,
        checked: bool = False,
        *,
        service: CardRecognition | None = None,
        history: bool = False,
        auto_detect: bool = False,
    ) -> None:
        if self._busy or not self._ocr_recognitions:
            return
        service = service or self._ocr_recognitions[0]
        if service not in self._ocr_recognitions:
            return
        title = (
            "Распознать изображение"
            if auto_detect
            else "История операций"
            if history
            else "Карточка одной операции"
        )
        path, _ = QFileDialog.getOpenFileName(
            self,
            f"{title} · {service.bank_name}",
            "",
            "Изображения (*.png *.jpg *.jpeg)",
        )
        if not path:
            return
        self._job(
            lambda: (
                service.analyze(Path(path))
                if auto_detect
                else service.history(Path(path))
                if history
                else service.preview(Path(path))
            ),
            self._show_ocr_preview,
            f"Локальное распознавание · {service.bank_name}…",
            defer_success=True,
        )

    def _toggle_ocr_input(self) -> None:
        if self.session is not None and self._ocr_service is not None:
            self.ocr_input.setVisible(self.ocr_input.isHidden())
            if not self.ocr_input.isHidden():
                self.ocr_input.mode.setFocus()

    def _recognize_input(self, source: Path | QImage, history: bool) -> None:
        session, service = self.session, self._ocr_service
        if self._busy or session is None or service is None:
            return

        def recognize() -> OcrCardPreview | OcrHistoryPreview:
            if isinstance(source, Path):
                return service.history(source) if history else service.preview(source)
            loaded = load_clipboard_image(source)
            return service.history_image(loaded) if history else service.preview_image(loaded)

        def show(preview: OcrCardPreview | OcrHistoryPreview) -> None:
            if self.session is session:
                self.ocr_input.notice.setText("Снимок обработан. Можно выбрать следующий.")
                self._show_ocr_preview(preview, panel=self._journal_forms)

        self._job(
            recognize,
            show,
            "Локальное распознавание…",
            defer_success=True,
            on_error=self.ocr_input.notice.setText,
        )

    def _show_ocr_preview(
        self, preview: OcrCardPreview | OcrHistoryPreview, *, panel: InlineForms | None = None
    ) -> None:
        session = self.session
        universal = preview.bank_name == UNIVERSAL_PROFILE
        allow = (
            session is not None
            and session.ocr_importing is not None
            and (not universal or session.ocr_importing.supports_universal)
        )
        schema_notice = (
            "Для записи универсального OCR нужна новая схема книги. Создайте новую книгу "
            "или восстановите проверенную резервную копию в новую папку. "
            "При открытии исходная книга не обновляется."
            if universal and session is not None and not allow
            else ""
        )
        if isinstance(preview, OcrHistoryPreview) and universal and not allow:
            batch = OcrBatchDialog(preview, None, [], [], self._ocr_preferences, self, panel=panel)
            if schema_notice:
                batch.notice.setText(batch.notice.text() + " " + schema_notice)
            self._attach_bonus_action(batch, preview, panel=panel)
            present_form(batch, panel)
            return
        if (
            isinstance(preview, OcrHistoryPreview)
            and session is not None
            and session.ocr_importing is not None
            and session.ocr_importing.supports_batches
        ):
            batch = OcrBatchDialog(
                preview,
                session.ocr_importing,
                self._account_records,
                session.catalog.categories(),
                self._ocr_preferences,
                self,
                on_saved=lambda _: self.refresh() if self.session is session else None,
                on_busy=self._ocr_batch_busy,
                panel=panel,
                classification=session.classification.snapshot()
                if session.classification is not None
                else None,
            )
            self._attach_bonus_action(batch, preview, panel=panel)
            present_form(batch, panel)
            return
        dialog = (
            OcrHistoryDialog(
                preview,
                self,
                allow_financial_prepare=allow,
                review_defaults=self._review_defaults(),
                panel=panel,
            )
            if isinstance(preview, OcrHistoryPreview)
            else OcrPreviewDialog(
                preview,
                self,
                allow_financial_prepare=allow,
                review_defaults=self._review_defaults(),
            )
        )
        self._attach_bonus_action(dialog, preview, panel=panel)
        if schema_notice and isinstance(dialog, OcrPreviewDialog):
            dialog.notice.setText(dialog.notice.text() + " " + schema_notice)

        def completed(result: int) -> None:
            if result != QDialog.DialogCode.Accepted:
                return
            requested = None
            if isinstance(dialog, OcrHistoryDialog):
                requested = dialog.selected_for_financial
            elif dialog.financial_requested and dialog.reviewed is not None:
                requested = (dialog.preview, dialog.reviewed)
            if requested is None:
                self.statusBar().showMessage("Поля OCR проверены · Операция в книгу не записана")
            elif session is not None and self.session is session:
                if panel is None:
                    self._prepare_ocr_operation(session, *requested)
                else:
                    self._prepare_ocr_operation(session, *requested, panel=panel)

        present_form(dialog, panel, completed)

    def _prepare_ocr_operation(
        self,
        session: VaultSession,
        preview: OcrCardPreview,
        reviewed: ReviewedOcrCard,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        if self.session is not session or session.ocr_importing is None or session.ledger is None:
            return
        if not any(account.currency == "RUB" for account in self._account_records):
            self._ocr_notice(panel, "Создайте счёт RUB для операции OCR.")
            return
        dialog = OcrOperationDialog(
            preview,
            reviewed,
            self._account_records,
            session.catalog.categories(),
            session.catalog.institutions(),
            self,
            allow_splits=session.ledger.supports_splits,
            allow_refunds=session.ledger.supports_refunds,
            refund_candidates=self._refund_candidates,
            tags=self._tag_records,
            allow_tags=session.ledger.supports_tags,
        )
        if not self._ocr_preferences.review_before_save:
            buttons = dialog.findChild(QDialogButtonBox)
            if buttons is not None:
                buttons.button(QDialogButtonBox.StandardButton.Save).setText("Добавить операцию")
        parties = self._ocr_preferences.matching_parties(reviewed.description)
        if len(parties) == 1 and parties[0].exclude:
            self._ocr_notice(panel, "По настройке эта строка не импортируется и не меняет остатки.")
            dialog.deleteLater()
            return
        if len(parties) == 1:
            dialog.kind.setCurrentIndex(dialog.kind.findData(OperationKind.TRANSFER.value))
            other = parties[0].account_id
            if other is not None:
                target = dialog.account if reviewed.direction.value == "in" else dialog.destination
                target.setCurrentIndex(target.findData(other))

        def completed(result: int) -> None:
            selection = dialog.result_selection
            if (
                result != QDialog.DialogCode.Accepted
                or selection is None
                or self.session is not session
            ):
                return
            service = session.ocr_importing
            assert service is not None
            self._job(
                lambda: service.preview(selection),
                lambda prepared: (
                    self._show_ocr_confirmation(session, prepared)
                    if panel is None
                    else self._show_ocr_confirmation(session, prepared, panel=panel)
                ),
                "Проверка повторов и финансового смысла OCR…",
                defer_success=True,
                on_error=self.ocr_input.notice.setText if panel is not None else None,
            )

        present_form(dialog, panel, completed)

    def _ocr_notice(self, panel: InlineForms | None, message: str) -> None:
        if panel is None:
            QMessageBox.information(self, "Распознавание", message)
        else:
            self.ocr_input.notice.setText(message)

    def _show_ocr_confirmation(
        self, session: VaultSession, prepared: OcrImportPreview, *, panel: InlineForms | None = None
    ) -> None:
        if self.session is not session or session.ocr_importing is None:
            return
        if not self._ocr_preferences.review_before_save and prepared.status in (
            OcrImportStatus.DUPLICATE,
            OcrImportStatus.CONFLICT,
        ):
            self.statusBar().showMessage(prepared.message + " · Новых движений нет")
            return
        if not self._ocr_preferences.review_before_save and prepared.status == OcrImportStatus.NEW:
            service = session.ocr_importing
            command_id = str(uuid4())
            self._job(
                lambda: service.confirm(prepared.selection, command_id=command_id),
                lambda result: self._ocr_saved(session, result),
                "Добавление операции OCR…",
                defer_success=True,
                on_error=self.ocr_input.notice.setText if panel is not None else None,
            )
            return
        dialog = OcrConfirmationDialog(
            prepared,
            self._account_records,
            session.catalog.categories(),
            self._tag_records,
            self,
            require_agreement=self._ocr_preferences.review_before_save,
        )

        def completed(result: int) -> None:
            selection = dialog.result_selection
            if (
                result != QDialog.DialogCode.Accepted
                or selection is None
                or self.session is not session
            ):
                return
            service, command_id = session.ocr_importing, str(uuid4())
            assert service is not None
            self._job(
                lambda: service.confirm(selection, command_id=command_id),
                lambda result: self._ocr_saved(session, result),
                "Подтверждение операции и происхождения OCR…",
                defer_success=True,
                on_error=self.ocr_input.notice.setText if panel is not None else None,
            )

        present_form(dialog, panel, completed)

    def _ocr_saved(self, session: VaultSession, result: OcrImportResult) -> None:
        if self.session is not session:
            return
        self.refresh()
        self.statusBar().showMessage(
            "Источник OCR связан с операцией · Новые движения не создавались"
            if result.linked
            else "Операция OCR и её происхождение сохранены"
        )

    def _first_steps(self, close: Callable[[], None]) -> QFrame:
        guide = QFrame()
        guide.setObjectName("guide")
        layout = QVBoxLayout(guide)
        layout.setContentsMargins(18, 14, 18, 14)
        layout.setSpacing(8)
        row = QHBoxLayout()
        row.addWidget(label("Первые шаги", "sectionTitle"), 1)
        row.addWidget(button("Готово", close))
        layout.addLayout(row)
        for step in (
            "1. Создайте книгу и сохраните код восстановления.",
            "2. Добавьте счёт. Запишите начальный остаток как первую операцию.",
            "3. Внесите операцию или выберите «Импорт и экспорт» → «Импорт выписки».",
        ):
            layout.addWidget(label(step))
        return guide

    def _finish_intro(self) -> None:
        self._onboarding_settings.setValue("first_steps_seen", True)
        self.welcome_guide.hide()
        self.guide_button.show()
        self.guide_button.setFocus()

    def _show_intro(self) -> None:
        self.guide_button.hide()
        self.welcome_guide.show()
        self.intro_done.setFocus()

    def _welcome(self) -> QWidget:
        page = QWidget()
        frame = QHBoxLayout(page)
        frame.setContentsMargins(32, 24, 32, 24)
        body = QWidget()
        body.setMaximumWidth(900)
        frame.addWidget(body)
        layout = QVBoxLayout(body)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(16)
        layout.addStretch()
        heading = QHBoxLayout()
        heading.addWidget(label("Crown", "brand"))
        heading.addStretch()
        self.guide_button = button("Первые шаги", self._show_intro)
        heading.addWidget(self.guide_button)
        layout.addLayout(heading)

        books = QFrame()
        books.setObjectName("card")
        stack = QVBoxLayout(books)
        stack.setContentsMargins(24, 20, 24, 20)
        stack.setSpacing(12)
        stack.addWidget(label("Ваши книги", "heading"))
        stack.addWidget(label("Книги зашифрованы и хранятся на этом компьютере.", "muted"))
        row = QHBoxLayout()
        create_button = button(
            "Создать книгу", lambda: self.create_book(panel=self._welcome_forms), primary=True
        )
        row.addWidget(create_button)
        row.addWidget(button("Открыть книгу", lambda: self.open_book(panel=self._welcome_forms)))
        row.addStretch()
        row.addWidget(
            button(
                "Подключить телефон",
                lambda: self.root_stack.setCurrentWidget(self._welcome_pairing_page),
            )
        )
        stack.addLayout(row)
        self.recent_section = QWidget()
        self.recent_section.setObjectName("recentSection")
        recent = QVBoxLayout(self.recent_section)
        recent.setContentsMargins(0, 8, 0, 0)
        recent.addWidget(label("Недавние книги", "sectionTitle"))
        self.recent_books_list = QListWidget()
        self.recent_books_list.setAccessibleName("Недавние книги на этом компьютере")
        self.recent_books_list.itemDoubleClicked.connect(self._open_recent_item)
        recent.addWidget(self.recent_books_list)
        recent_actions = QHBoxLayout()
        self.open_recent_button = button(
            "Открыть выбранную", lambda: self.open_recent_book(panel=self._welcome_forms)
        )
        self.forget_recent_button = button("Убрать из списка", self.forget_recent_book)
        recent_actions.addWidget(self.open_recent_button)
        recent_actions.addWidget(self.forget_recent_button)
        recent_actions.addStretch()
        recent.addLayout(recent_actions)
        stack.addWidget(self.recent_section)
        self.recent_books_list.itemSelectionChanged.connect(self._recent_selection)
        self._refresh_recent_books()
        layout.addWidget(books)

        self.welcome_guide = self._first_steps(self._finish_intro)
        done = self.welcome_guide.findChild(QPushButton)
        assert done is not None
        self.intro_done = done
        seen = self._onboarding_settings.value("first_steps_seen", False, type=bool)
        self.welcome_guide.setVisible(not seen)
        self.guide_button.setVisible(bool(seen))
        layout.addWidget(self.welcome_guide)
        backup_actions = QHBoxLayout()
        backup_actions.addWidget(
            button(
                "Восстановить из резервной копии",
                lambda: self.restore_book(panel=self._welcome_forms),
            )
        )
        backup_actions.addWidget(
            button("Проверить резервную копию", lambda: self.verify_copy(panel=self._welcome_forms))
        )
        backup_actions.addStretch()
        layout.addLayout(backup_actions)
        layout.addWidget(
            label(
                f"Предварительная сборка {__version__} · Используйте только проверочные данные",
                "muted",
            )
        )
        layout.addStretch()
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.Shape.NoFrame)
        scroll.setWidget(page)
        return scroll

    def _action_button(self, action: QAction) -> QPushButton:
        result = button(action.text(), action.trigger)

        def update() -> None:
            result.setEnabled(action.isEnabled())
            result.setToolTip(action.toolTip())

        action.changed.connect(update)
        update()
        return result

    def _bonuses_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.addWidget(
            label(
                "Программы лояльности, отдельные остатки и начисления по категориям. "
                "Бонусы не изменяют денежные остатки."
            )
        )
        self.bonuses_button = self._action_button(self.bonuses_action)
        self.bonuses_button.setObjectName("primary")
        actions = QHBoxLayout()
        actions.addWidget(self.bonuses_button)
        actions.addWidget(self._action_button(self.bonus_export_action))
        actions.addStretch()
        layout.addLayout(actions)
        layout.addStretch()
        return page

    def _reports_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        groups = QHBoxLayout()
        groups.setSpacing(24)
        self.report_buttons: list[QPushButton] = []
        for title, actions in (
            (
                "Аналитика",
                (
                    self.report_action,
                    self.compare_action,
                    self.cash_flow_action,
                    self.account_position_action,
                    self.analysis_package_action,
                    self.catalog_export_action,
                ),
            ),
            (
                "Планирование",
                (
                    self.budget_action,
                    self.savings_goal_action,
                    self.saved_planning_action,
                    self.payment_calendar_action,
                    self.investment_preview_action,
                    self.investment_portfolio_action,
                    self.deposit_action,
                    self.saved_deposits_action,
                ),
            ),
        ):
            column = QVBoxLayout()
            column.setSpacing(6)
            heading = label(title, "sectionTitle")
            column.addWidget(heading)
            for action in actions:
                if action in (self.investment_preview_action, self.analysis_package_action):
                    column.addSpacing(12)
                    column.addWidget(
                        label(
                            "Сбережения и инвестиции"
                            if action is self.investment_preview_action
                            else "Выгрузка",
                            "sectionTitle",
                        )
                    )
                widget = self._action_button(action)
                widget.setObjectName("reportCommand")
                self.report_buttons.append(widget)
                column.addWidget(widget)
            column.addStretch()
            groups.addLayout(column, 1)
        layout.addLayout(groups)
        layout.addStretch()
        return page

    def _settings(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 4, 0, 0)
        self.settings_tabs = QTabWidget()
        self.settings_tabs.setObjectName("preferences")

        def tab(content: QWidget, title: str) -> None:
            viewport = QScrollArea()
            viewport.setFrameShape(QFrame.Shape.NoFrame)
            viewport.setWidgetResizable(True)
            viewport.setWidget(content)
            self.settings_tabs.addTab(viewport, title)

        appearance = QWidget()
        appearance_layout = QVBoxLayout(appearance)
        appearance_layout.setContentsMargins(0, 16, 0, 0)
        theme = QHBoxLayout()
        theme.addWidget(label("Тема оформления", "sectionTitle"))
        theme.addStretch()
        theme.addWidget(self._themes.selector())
        appearance_layout.addLayout(theme)
        appearance_layout.addSpacing(8)
        self.sidebar_prefs = SidebarPreferences(self.navigation, self._navigation_settings)
        appearance_layout.addWidget(self.sidebar_prefs)
        appearance_layout.addStretch()
        tab(appearance, "Вид и меню")
        tab(self._security(), "Защита и копии")
        recognition = QWidget()
        settings = QVBoxLayout(recognition)
        settings.setContentsMargins(0, 16, 0, 0)
        settings.addWidget(label("Распознавание и переводы", "sectionTitle"))
        settings.addWidget(
            label(
                "Задайте валюту, год и способ проверки снимков. "
                "Добавьте отправителей, чьи переводы не считаются доходом.",
                "muted",
            )
        )
        settings.addWidget(
            self._action_button(self.ocr_settings_action), alignment=Qt.AlignmentFlag.AlignLeft
        )
        settings.addStretch()
        tab(recognition, "Распознавание")
        self.pairing_pane = PairingPane()
        self.pairing_pane.add_book_review(
            self._inspect_book_transfer,
            lambda: self.session.replica_id if self.session else None,
            self._offer_book_transfer,
            self._offer_book_sync,
            self._retry_book_sync,
            self._view_pending_sync,
            self._choose_pending_sync,
        )
        tab(self.pairing_pane, "Телефон")
        layout.addWidget(self.settings_tabs, 1)
        footer = QHBoxLayout()
        self.replay = button("Пройти обучение", lambda: self.tour.start(8))
        footer.addWidget(self.replay)
        footer.addStretch()
        self.close_book_button = button("Закрыть книгу", self.lock_book)
        self.close_book_button.setObjectName("closeBook")
        footer.addWidget(self.close_book_button)
        layout.addLayout(footer)
        return page

    @Slot()
    def _inspect_book_transfer(self) -> None:
        session = self.session
        if session is None:
            return

        def show(result: str) -> None:
            if self.session is session:
                self.pairing_pane.set_book_review(result)

        self._job(lambda: describe_book_transfer(session), show, "Проверка состава открытой книги…")

    @Slot()
    def _offer_book_transfer(self) -> None:
        session = self.session
        if session is None:
            return

        def ready(payload: bytearray) -> None:
            if self.session is session:
                self.pairing_pane.offer_copy(session.name, payload, session.replica_id)
            else:
                payload[:] = bytes(len(payload))

        def confirm(sections: frozenset[str]) -> None:
            if self.session is not session:
                return
            if sections:
                tag_notice = ""
                if TAG_SECTION in sections:
                    tag_notice = (
                        "\n\nТеги и правки только тегов останутся в исходной книге. "
                        "Эта копия не будет участвовать в двустороннем обмене с исходной книгой."
                    )
                elif TAG_CATALOG_SECTION in sections:
                    tag_notice = (
                        "\n\nТеги ещё не назначались операциям. Копии сохранят связь. "
                        "Если позже назначить тег операции в Windows, обмен приостановится."
                    )
                answer = QMessageBox.question(
                    self,
                    "Отправить только базовый журнал?",
                    "На телефоне будет создана отдельная книга со счетами, категориями, "
                    "операциями и их версиями. Эти разделы останутся только в исходной книге:\n\n"
                    + "\n".join(f"• {section}" for section in sorted(sections))
                    + tag_notice
                    + "\n\nОтправить журнал без этих разделов?",
                    QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                    QMessageBox.StandardButton.No,
                )
                if answer != QMessageBox.StandardButton.Yes or self.session is not session:
                    return
            self._job(
                lambda: snapshot_for_android(session, excluded_sections=sections),
                ready,
                "Подготовка копии для телефона…",
            )

        self._job(
            lambda: book_transfer_exclusions(session),
            confirm,
            "Проверка состава открытой книги…",
            defer_success=True,
        )

    @Slot()
    def _offer_book_sync(self) -> None:
        session = self.session
        if session is None:
            return

        def merge(payload: bytearray) -> str:
            result = receive_versions(session, payload)
            self._received_versions.emit(session)
            return result.message()

        def ready(payload: bytearray) -> None:
            if self.session is session:
                plain, _ = decode_choices(payload)
                family = bytes(plain[len(SIGNATURE) : len(SIGNATURE) + 16])
                if isinstance(plain, bytearray) and plain is not payload:
                    plain[:] = bytes(len(plain))
                self.pairing_pane.offer_sync(family, payload, session.replica_id, merge)
            else:
                payload[:] = bytes(len(payload))

        self._job(
            lambda: snapshot_for_android(session, synchronizing=True),
            ready,
            "Подготовка версий книги…",
        )

    @Slot()
    def _retry_book_sync(self) -> None:
        session = self.session
        if session is None:
            return

        def ready(result: SyncSummary) -> None:
            if self.session is session:
                self.refresh()
                self.pairing_pane.set_book_review(result.message())

        self._job(lambda: retry_pending_versions(session), ready, "Обработка отложенных версий…")

    @Slot()
    def _view_pending_sync(self) -> None:
        session = self.session
        if session is None:
            return

        def describe(operation: Operation | None, names: dict[str, str]) -> str:
            if operation is None:
                return "Операции ещё нет"
            draft = operation.draft
            label = "Отменена" if operation.is_deleted else OPERATION_LABELS[draft.kind]
            details = [draft.occurred_on.strftime("%d.%m.%Y"), label, format_money(draft.amount)]
            details.append(names.get(draft.account_id, draft.account_id))
            if draft.destination_account_id:
                details.append(
                    "на счёт "
                    + names.get(draft.destination_account_id, draft.destination_account_id)
                )
            if draft.category_id:
                details.append(names.get(draft.category_id, draft.category_id))
            for part in draft.parts:
                details.append(
                    names.get(part.category_id, part.category_id) + " " + format_money(part.amount)
                )
            if draft.fee.minor:
                category = names.get(draft.fee_category_id or "", "Без категории")
                details.append(f"комиссия {format_money(draft.fee)} · {category}")
            if draft.note:
                details.append(draft.note)
            return " · ".join(details)

        def load() -> tuple[list[PendingSyncReview], dict[str, str]]:
            names = {row.id: row.name for row in session.catalog.accounts()}
            names.update({row.id: row.name for row in session.catalog.categories()})
            return inspect_pending_versions(session), names

        def ready(result: tuple[list[PendingSyncReview], dict[str, str]]) -> None:
            entries, names = result
            if self.session is not session:
                return
            self.pairing_pane.show_pending_items(
                [
                    (
                        f"{item.reason.capitalize()}\n"
                        f"В этой книге · {describe(item.local, names)}\n"
                        f"С другого устройства · {describe(item.incoming, names)}",
                        (item.incoming.revision_id, item.local.revision_id)
                        if item.can_choose and item.local
                        else None,
                    )
                    for item in entries
                ]
            )

        self._job(load, ready, "Чтение отложенных версий…")

    def _choose_pending_sync(self, incoming: str, expected: str, take_incoming: bool) -> None:
        session = self.session
        if session is None:
            return

        def ready(message: str) -> None:
            if self.session is session:
                self.pairing_pane.set_book_review(message)
                self.pairing_pane.set_pending_review("")
                self.refresh()

        self._job(
            lambda: choose_sync_version(session, incoming, expected, take_incoming=take_incoming),
            ready,
            "Сохраняем решение конфликта…",
        )

    @Slot(object)
    def _refresh_sync_book(self, session: object) -> None:
        if self.session is session:
            self.refresh()

    @Slot()
    def _prepare_book_receive(self) -> None:
        form = CreateDialog(self, receiving=True, directory=self._book_directory())

        def configured(code: int) -> None:
            if code != QDialog.DialogCode.Accepted:
                return
            destination = Path(form.path.text())
            password = form.password.text()
            form.password.clear()
            form.confirm.clear()

            def save(title: str, payload: bytearray) -> None:
                destination.parent.mkdir(parents=True, exist_ok=True)
                book, recovery = restore_book_copy(
                    destination, password, payload, expected_name=title
                )
                book.close()
                self._received_book_code.emit(recovery)

            self.welcome_pairing.receive_copy(save)

        present_form(form, None, configured)

    @Slot(str)
    def _show_received_book_code(self, recovery: str) -> None:
        present_form(RecoveryDialog(recovery, self), None)

    def _workspace(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(0)
        body = QHBoxLayout()
        body.setSpacing(0)
        self.workspace_header = QStackedWidget()
        self.workspace_header.setObjectName("workspaceHeader")
        sidebar = QFrame()
        sidebar.setObjectName("sidebar")
        sidebar.setFixedWidth(230)
        side = QVBoxLayout(sidebar)
        side.setContentsMargins(12, 16, 12, 16)
        self.book_title = label("", "brand")
        self.book_title.setContentsMargins(12, 0, 8, 8)
        side.addWidget(self.book_title)
        self.navigation = Sections()
        side.addWidget(self.navigation, 1)
        self.all_sections = QPushButton("Все разделы")
        self.all_sections.setObjectName("sideCommand")
        menu = QMenu(self.all_sections)
        for key in (0, 3, 2, 6, 5, 7, 1, 4, 8):
            if key in (5, 8):
                menu.addSeparator()
            menu.addAction(TITLES[key]).triggered.connect(
                lambda checked=False, k=key: self.navigation.go(k)
            )
        menu.addAction("Настроить панель…").triggered.connect(lambda: self._open_settings(0))
        self.all_sections.setMenu(menu)
        side.addWidget(self.all_sections)
        self.phone_shortcut = button("Телефон", lambda: self._open_settings(3))
        self.phone_shortcut.setAccessibleName("Телефон · подключение и синхронизация")
        self.phone_shortcut.setToolTip("Подключить телефон или синхронизировать книгу")
        self.phone_shortcut.setObjectName("sideCommand")
        side.addWidget(self.phone_shortcut)
        local_status = label("Книга зашифрована", "muted")
        local_status.setContentsMargins(12, 4, 0, 4)
        side.addWidget(local_status)
        self.sidebar = sidebar
        content = QVBoxLayout()
        content.setContentsMargins(24, 8, 24, 16)
        self.pages = QStackedWidget()
        journal_page = self._journal()
        accounts_page, self._account_forms = self._wrap_actions(self._accounts())
        categories_page, self._category_forms = self._wrap_actions(self._categories())
        settings_page, self._settings_forms = self._wrap_actions(self._settings())
        bonus_page, self._bonus_forms = self._wrap_actions(self._bonuses_page())
        reports_page, self._report_forms = self._wrap_actions(self._reports_page())
        self.period_page = PeriodPage()
        periods_page, self._period_forms = self._wrap_actions(self.period_page)
        self.period_page.closeRequested.connect(
            lambda: self._change_period(True, panel=self._period_forms)
        )
        self.period_page.reopenRequested.connect(
            lambda: self._change_period(False, panel=self._period_forms)
        )
        self.period_page.historyRequested.connect(
            lambda: self.period_history(panel=self._period_forms)
        )
        self.organization_page = OrganizationPage()
        organization_page, self._organization_forms = self._wrap_actions(self.organization_page)
        self.organization_page.changedArchive.connect(self.refresh)
        self.organization_page.addTagRequested.connect(
            lambda: self.definition_action("tag", "add", panel=self._organization_forms)
        )
        self.organization_page.renameTagRequested.connect(
            lambda: self.definition_action("tag", "rename", panel=self._organization_forms)
        )
        self.organization_page.archiveTagRequested.connect(
            lambda: self.definition_action("tag", "archive", panel=self._organization_forms)
        )
        self.organization_page.restoreTagRequested.connect(
            lambda: self.definition_action("tag", "restore", panel=self._organization_forms)
        )
        self.organization_page.tagHistoryRequested.connect(
            lambda: self.definition_action("tag", "history", panel=self._organization_forms)
        )
        self.organization_page.renameFilterRequested.connect(
            lambda: self.definition_action("saved_filter", "rename", panel=self._organization_forms)
        )
        self.organization_page.archiveFilterRequested.connect(
            lambda: self.definition_action(
                "saved_filter", "archive", panel=self._organization_forms
            )
        )
        self.organization_page.restoreFilterRequested.connect(
            lambda: self.definition_action(
                "saved_filter", "restore", panel=self._organization_forms
            )
        )
        self.organization_page.filterHistoryRequested.connect(
            lambda: self.definition_action(
                "saved_filter", "history", panel=self._organization_forms
            )
        )
        self.rule_page = CategoryRulePage()
        rules_page, self._rule_forms = self._wrap_actions(self.rule_page)
        self.rule_page.changedFilter.connect(self.refresh)
        self.rule_page.addRequested.connect(lambda: self.rule_action("add", panel=self._rule_forms))
        self.rule_page.editRequested.connect(
            lambda: self.rule_action("edit", panel=self._rule_forms)
        )
        self.rule_page.toggleRequested.connect(
            lambda: self.rule_action("toggle", panel=self._rule_forms)
        )
        self.rule_page.historyRequested.connect(
            lambda: self.rule_action("history", panel=self._rule_forms)
        )
        for table in (
            self.rule_page.table,
            self.period_page.table,
            self.organization_page.tag_table,
            self.organization_page.filter_table,
        ):
            self._style_register(table)
        self.rule_page.add.setObjectName("primary")
        self.organization_page.add_tag.setObjectName("primary")
        for section in (
            journal_page,
            bonus_page,
            reports_page,
            accounts_page,
            organization_page,
            categories_page,
            periods_page,
            rules_page,
            settings_page,
        ):
            self.pages.addWidget(section)
        for index in range(self.pages.count()):
            panel = self._panel_for_section(index)
            assert panel is not None
            if index in GROUP:
                scroll = panel.page
                assert isinstance(scroll, QScrollArea)
                group_page = scroll.widget()
                assert group_page is not None
                inner = group_page.layout()
                assert isinstance(inner, QVBoxLayout)
                inner.setContentsMargins(0, 4, 0, 0)
                inner.setSpacing(10)
                inner.insertWidget(0, related_tabs(index, self.navigation.go))
            panel.header_managed = True
            panel.base_title = self.navigation.item(index).text()
            panel.heading.setText(panel.base_title)
            panel.controls.setFixedWidth(sidebar.width())
            controls_layout = panel.controls.layout()
            assert controls_layout is not None
            controls_layout.setContentsMargins(20, 4, 20, 4)
            header_layout = panel.header.layout()
            assert header_layout is not None
            header_layout.setSpacing(24)
            header_owner = panel.header.parentWidget()
            assert header_owner is not None
            owner_layout = header_owner.layout()
            if owner_layout is not None:
                owner_layout.removeWidget(panel.header)
            self.workspace_header.addWidget(panel.header)
        self.navigation.arrange(self.sidebar_prefs.order, self.sidebar_prefs.pinned)
        self.navigation.currentRowChanged.connect(self._section_changed)
        self.tour = BookTour(self._tour_step)
        content.addWidget(self.tour)
        self._section_changed(self.navigation.currentRow())
        content.addWidget(self.pages, 1)
        body.addWidget(sidebar)
        body.addLayout(content, 1)
        layout.addWidget(self.workspace_header)
        layout.addLayout(body, 1)
        return page

    def _wrap_actions(self, page: QWidget) -> tuple[QWidget, InlineForms]:
        wrapper = QWidget()
        layout = QVBoxLayout(wrapper)
        layout.setContentsMargins(0, 0, 0, 0)
        page_scroll = QScrollArea()
        page_scroll.setFrameShape(QFrame.Shape.NoFrame)
        page_scroll.setWidgetResizable(True)
        page_scroll.setWidget(page)
        panel = InlineForms(page_scroll, wrapper)
        panel.page_notice = label("", "muted")
        panel.page_notice.hide()
        layout.addWidget(panel.header)
        layout.addWidget(panel.page_notice)
        layout.addWidget(page_scroll, 1)
        layout.addWidget(panel, 1)
        self._action_panels.append(panel)
        panel.navigator = self._navigate_history
        panel.locationChanged.connect(lambda view, p=panel: self._record_location(p, view))
        return wrapper, panel

    def _clear_action_panels(self) -> None:
        self.tour.hide()
        self.settings_tabs.setCurrentIndex(0)
        self._history.moving = True
        for panel in self._action_panels:
            panel.clear()
        self._history.moving = False
        self._history.reset()

    def _panel_for_section(self, section: int) -> InlineForms | None:
        if section == -1:
            return getattr(self, "_welcome_forms", None)
        if not hasattr(self, "pages") or not 0 <= section < self.pages.count():
            return None
        wrapper = self.pages.widget(section)
        return next((p for p in self._action_panels if p.parentWidget() is wrapper), None)

    def _open_settings(self, tab: int) -> None:
        self.tour.hide()
        self.settings_tabs.setCurrentIndex(tab)
        self.navigation.go(8)
        self._update_navigation()
        if self._settings_forms._position >= 0:
            self._settings_forms.show_location(None)

    def _tour_step(self, section: int) -> None:
        if section == 8 and not self.tour.isHidden():
            self.settings_tabs.setCurrentIndex(1)
        self.navigation.go(section)
        self._update_navigation()

    def _section_changed(self, row: int) -> None:
        if row < 0:
            return
        section = self.navigation.section(row)
        if not self.tour.isHidden() and self.tour.STEPS[self.tour.step][0] != section:
            self.tour.hide()
        self.pages.setCurrentIndex(section)
        self.navigation.mark_group(section)
        if hasattr(self, "workspace_header"):
            self.workspace_header.setCurrentIndex(section)
        self._record_section()

    def _record_section(self) -> None:
        if self.session is None or not self.tour.isHidden():
            self._update_navigation()
            return
        section = self.pages.currentIndex()
        panel = self._panel_for_section(section)
        view = None
        if panel is not None and panel._position >= 0:
            current = panel.stack.currentWidget()
            view = current if isinstance(current, QScrollArea) else None
        self._history.record(Location.at(section, view))

    def _record_location(self, panel: InlineForms, view: object) -> None:
        if panel.clearing or self._history.moving:
            return
        if view is not None and hasattr(self, "tour"):
            self.tour.hide()
        if panel is getattr(self, "_welcome_forms", None):
            section = -1
        else:
            owner = panel.parentWidget()
            section = (
                self.pages.indexOf(owner) if hasattr(self, "pages") and owner is not None else -1
            )
            if section < 0:
                return
        if not self._history.entries:
            self._history.record(Location.at(section, None))
        self._history.record(Location.at(section, view if isinstance(view, QScrollArea) else None))

    def _valid_location(self, location: Location) -> bool:
        if location.section >= 0 and self.session is None:
            return False
        if (
            location.section == -1
            and hasattr(self, "root_stack")
            and self.root_stack.currentIndex() != 0
        ):
            return False
        panel = self._panel_for_section(location.section)
        if panel is None:
            return False
        if location.view is None:
            return True
        view = living_view(location)
        return view is not None and panel.stack.indexOf(view) >= 0

    def _activate_location(self, location: Location) -> None:
        if location.section >= 0:
            self.navigation.go(location.section)
        panel = self._panel_for_section(location.section)
        if panel is not None:
            panel.show_location(living_view(location))

    def _update_navigation(self) -> None:
        if not hasattr(self, "_action_panels"):
            return
        pending_code = self.session is not None and self.root_stack.currentIndex() == 0
        enabled = not getattr(self, "_busy", False) and not pending_code
        for panel in self._action_panels:
            touring = hasattr(self, "tour") and not self.tour.isHidden()
            panel.back.setEnabled(enabled and (touring or self._history.target(-1) is not None))
            panel.forward.setEnabled(enabled and (touring or self._history.target(1) is not None))
            if not panel.header_managed:
                panel.header.setVisible(self.session is not None or panel.stack.count() > 0)

    def _navigate_history(self, direction: int) -> None:
        if self._busy or (self.session is not None and self.root_stack.currentIndex() == 0):
            return
        if not self.tour.isHidden():
            if direction < 0 and self.tour.step == 0:
                self.tour.finish()
            else:
                (self.tour.previous if direction < 0 else self.tour.advance).click()
            return
        if self.root_stack.currentIndex() == 0 and direction < 0:
            scroll = self._welcome_forms.stack.currentWidget()
            if (
                isinstance(scroll, QScrollArea)
                and isinstance(form := scroll.widget(), CreateDialog)
                and form.previous_step()
            ):
                return
        self._history.move(direction)

    def eventFilter(self, watched: QObject, event: QEvent) -> bool:
        owned = isinstance(watched, QWidget) and (watched is self or self.isAncestorOf(watched))
        if (
            owned
            and event.type()
            in (
                QEvent.Type.MouseButtonPress,
                QEvent.Type.KeyPress,
                QEvent.Type.Wheel,
                QEvent.Type.TouchBegin,
            )
            and self._idle_lock_timer.isActive()
        ):
            self._restart_idle_lock()
        if (
            owned
            and isinstance(watched, QTableView)
            and isinstance(event, QKeyEvent)
            and event.type() == QEvent.Type.KeyPress
            and table_key(watched, event)
        ):
            return True
        app = QApplication.instance()
        if not owned or not isinstance(app, QApplication) or app.activeModalWidget() is not None:
            return super().eventFilter(watched, event)
        if (
            isinstance(event, QMouseEvent)
            and event.type() in (QEvent.Type.MouseButtonPress, QEvent.Type.MouseButtonRelease)
            and event.button() in (Qt.MouseButton.BackButton, Qt.MouseButton.ForwardButton)
        ):
            if event.type() == QEvent.Type.MouseButtonRelease:
                self._navigate_history(-1 if event.button() == Qt.MouseButton.BackButton else 1)
            return True
        if isinstance(event, QKeyEvent) and event.type() == QEvent.Type.KeyPress:
            if event.key() in (Qt.Key.Key_Back, Qt.Key.Key_Forward):
                self._navigate_history(-1 if event.key() == Qt.Key.Key_Back else 1)
                return True
            if event.modifiers() == Qt.KeyboardModifier.AltModifier and event.key() in (
                Qt.Key.Key_Left,
                Qt.Key.Key_Right,
            ):
                self._navigate_history(-1 if event.key() == Qt.Key.Key_Left else 1)
                return True
        return super().eventFilter(watched, event)

    def _accounts(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 20, 0, 0)
        row = QHBoxLayout()
        row.addWidget(label("Банки и наличные", "sectionTitle"), 1)
        row.addWidget(button("Добавить банк", lambda: self.add_bank(panel=self._account_forms)))
        row.addWidget(
            button(
                "Добавить счёт", lambda: self.add_account(panel=self._account_forms), primary=True
            )
        )
        layout.addLayout(row)
        balance_row = QHBoxLayout()
        balance_row.addWidget(label("Остаток на дату"))
        self.balance_date = QDateEdit(QDate.currentDate())
        self.balance_date.setCalendarPopup(True)
        self.balance_date.setDisplayFormat("dd.MM.yyyy")
        self.balance_date.setMinimumDate(QDate(1, 1, 1))
        self.balance_date.dateChanged.connect(self.refresh)
        balance_row.addWidget(self.balance_date)
        balance_row.addStretch()
        self.opening_button = button(
            "Начальный остаток", lambda: self.add_opening_balance(panel=self._account_forms)
        )
        balance_row.addWidget(self.opening_button)
        self.reconcile_button = button(
            "Сверить остаток", lambda: self.reconcile_account(panel=self._account_forms)
        )
        balance_row.addWidget(self.reconcile_button)
        layout.addLayout(balance_row)
        self.balance_notice = label("", "muted")
        layout.addWidget(self.balance_notice)
        self.account_table = QTableView()
        self._style_register(self.account_table)
        self.account_model = replace_table(self.account_table, ACCOUNT_HEADERS, [])
        self.account_table.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.account_table.verticalHeader().hide()
        self.account_table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.account_table.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
        self.account_table.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
        self.account_empty = label(
            "Счетов пока нет. Нажмите «Добавить счёт», чтобы начать.", "emptyState"
        )
        layout.addWidget(self.account_empty)
        layout.addWidget(self.account_table, 1)
        return page

    @staticmethod
    def _style_register(table: QTableView) -> None:
        table.setObjectName("register")
        table.setShowGrid(False)
        table.setAlternatingRowColors(True)
        table.verticalHeader().setDefaultSectionSize(max(36, table.fontMetrics().height() + 16))
        table.horizontalHeader().setDefaultAlignment(
            Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter
        )

    def _journal(self) -> QWidget:
        wrapper = QWidget()
        outer = QVBoxLayout(wrapper)
        outer.setContentsMargins(0, 0, 0, 0)
        page = QWidget()
        page_scroll = QScrollArea()
        page_scroll.setFrameShape(QFrame.Shape.NoFrame)
        page_scroll.setWidgetResizable(True)
        page_scroll.setWidget(page)
        self._journal_forms = InlineForms(page_scroll, wrapper)
        outer.addWidget(self._journal_forms.header)
        outer.addWidget(page_scroll, 1)
        self._action_panels.append(self._journal_forms)
        self._journal_forms.navigator = self._navigate_history
        self._journal_forms.locationChanged.connect(
            lambda view: self._record_location(self._journal_forms, view)
        )
        outer.addWidget(self._journal_forms, 1)
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 4, 0, 0)
        layout.setSpacing(10)
        layout.addWidget(self._calendar_reminders.button, 0, Qt.AlignmentFlag.AlignLeft)
        self.journal_notice = label(
            "Переводы исключены из доходов и расходов; комиссия — расход. "
            "Возврат уменьшает расходы.",
            "muted",
        )
        layout.addWidget(self.journal_notice)
        self.journal_feedback = label("", "muted")
        self._journal_forms.page_notice = self.journal_feedback
        self.journal_feedback.hide()
        layout.addWidget(self.journal_feedback)
        actions = QHBoxLayout()
        self.add_operation_button = button(
            "Добавить операцию", lambda: self.add_operation(panel=self._journal_forms), primary=True
        )
        self.first_account_button = button(
            "Добавить счёт", lambda: self.add_account(panel=self._journal_forms), primary=True
        )
        self.first_account_button.hide()
        actions.addWidget(self.first_account_button)
        actions.addWidget(self.add_operation_button)
        self.ocr_button = button("Распознать снимок", self._toggle_ocr_input)
        self.ocr_button.setAccessibleName("Распознать карточку или историю операций")
        self.ocr_button.setEnabled(bool(self._ocr_actions))
        self.ocr_button.setToolTip(
            "Выберите карточку одной операции или историю"
            if self._ocr_actions
            else "В каталоге приложения нет проверенного OCR-модуля."
        )
        actions.addWidget(self.ocr_button)
        actions.addStretch()
        self.import_button = button(
            "Импорт выписки…", lambda: self.import_statement(panel=self._journal_forms)
        )
        self.export_button = button(
            "Экспорт…", lambda: self.export_journal(panel=self._journal_forms)
        )
        self.import_button.setParent(page)
        self.export_button.setParent(page)
        self.import_button.hide()
        self.export_button.hide()
        self.journal_more = button("Импорт и экспорт", lambda: None)
        self.journal_more.setAccessibleName("Импорт выписки и экспорт журнала")
        menu = QMenu(self.journal_more)
        self.journal_file_actions: list[tuple[QAction, QPushButton]] = []
        for source in (self.import_button, self.export_button):
            file_action = menu.addAction(source.text())
            file_action.triggered.connect(source.click)
            self.journal_file_actions.append((file_action, source))
        menu.aboutToShow.connect(self._update_journal_menu)
        self.journal_more.setMenu(menu)
        actions.addWidget(self.journal_more)
        layout.addLayout(actions)
        self.ocr_input = OcrInputPanel(
            self._ocr_service is not None and self._ocr_service.supports_history, page
        )
        self.ocr_input.submitted.connect(self._recognize_input)
        layout.addWidget(self.ocr_input)
        self.ocr_input.hide()

        filter_summary = QHBoxLayout()
        self.journal_filters_toggle = QToolButton()
        self.journal_filters_toggle.setText("Фильтры")
        self.journal_filters_toggle.setToolButtonStyle(Qt.ToolButtonStyle.ToolButtonTextBesideIcon)
        self.journal_filters_toggle.setArrowType(Qt.ArrowType.DownArrow)
        self.journal_filters_toggle.setCheckable(True)
        self.journal_filters_toggle.setAccessibleName("Показать или скрыть фильтры журнала")
        actions.insertWidget(actions.indexOf(self.journal_more), self.journal_filters_toggle)
        self.query_status = label("Все действующие операции", "muted")
        filter_summary.addWidget(self.query_status, 1)
        self.journal_count = label("", "muted")
        self.journal_count.setWordWrap(False)
        filter_summary.addWidget(self.journal_count)
        layout.addLayout(filter_summary)
        self.journal_filters = QWidget()
        self.journal_filters.setObjectName("journalFilters")
        filters = QVBoxLayout(self.journal_filters)
        filters.setContentsMargins(0, 0, 0, 0)
        filter_row = QHBoxLayout()
        self.filter_button = button(
            "Настроить условия…", lambda: self.edit_query(panel=self._journal_forms)
        )
        self.reset_filter_button = button("Сбросить фильтр", self.reset_query)
        filter_row.addWidget(self.filter_button)
        filter_row.addWidget(self.reset_filter_button)
        self.show_deleted = QCheckBox("Показывать удалённые")
        self.show_deleted.toggled.connect(self.refresh)
        filter_row.addWidget(self.show_deleted)
        filter_row.addStretch()
        filters.addLayout(filter_row)
        saved_row = QHBoxLayout()
        self.saved_filter_combo = QComboBox()
        self.saved_filter_combo.setAccessibleName("Сохранённые фильтры журнала")
        self.apply_filter_button = button("Применить", self.apply_saved_filter)
        self.save_filter_button = button(
            "Сохранить как…", lambda: self.save_query(panel=self._journal_forms)
        )
        self.update_filter_button = button(
            "Обновить", lambda: self.update_saved_filter(panel=self._journal_forms)
        )
        saved_row.addWidget(self.saved_filter_combo, 1)
        for widget in (
            self.apply_filter_button,
            self.save_filter_button,
            self.update_filter_button,
        ):
            saved_row.addWidget(widget)
        filters.addLayout(saved_row)
        self.saved_filter_combo.currentIndexChanged.connect(self._update_saved_filter_actions)
        layout.addWidget(self.journal_filters)
        self.journal_filters.hide()
        self.journal_filters_toggle.toggled.connect(self.journal_filters.setVisible)
        self.journal_filters_toggle.toggled.connect(
            lambda opened: self.journal_filters_toggle.setArrowType(
                Qt.ArrowType.UpArrow if opened else Qt.ArrowType.DownArrow
            )
        )

        self.journal_selection_tools = QWidget()
        selection = QHBoxLayout(self.journal_selection_tools)
        selection.setContentsMargins(0, 0, 0, 0)
        self.edit_operation_button = button(
            "Исправить", lambda: self.edit_operation(panel=self._journal_forms)
        )
        self.refund_button = button(
            "Оформить возврат", lambda: self.add_refund(panel=self._journal_forms)
        )
        self.history_operation_button = button(
            "История", lambda: self.operation_history(panel=self._journal_forms)
        )
        self.delete_operation_button = button(
            "Удалить", lambda: self.delete_operation(panel=self._journal_forms)
        )
        for action in (
            self.edit_operation_button,
            self.refund_button,
            self.history_operation_button,
        ):
            selection.addWidget(action)
        selection.addStretch()
        selection.addWidget(self.delete_operation_button)
        self.journal_selection_tools.hide()
        self.operation_table = JournalTable()
        self._style_register(self.operation_table)
        self.operation_table.setAccessibleName("Журнал операций")
        self.operation_model = replace_table(self.operation_table, JOURNAL_HEADERS, [])
        self.operation_table.verticalHeader().hide()
        self.operation_table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.operation_table.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
        self.operation_table.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.operation_table.configure_columns()
        self.operation_table.selectionModel().selectionChanged.connect(self._update_journal_actions)
        self.operation_table.doubleClicked.connect(
            lambda _: self.edit_operation(panel=self._journal_forms)
        )
        self.journal_empty = label("Операций пока нет.", "emptyState")
        layout.addWidget(self.journal_empty, 1, Qt.AlignmentFlag.AlignTop)
        layout.addWidget(self.operation_table, 1)
        layout.addWidget(self.journal_selection_tools)
        return wrapper

    def _update_journal_menu(self) -> None:
        for action, source in self.journal_file_actions:
            action.setEnabled(source.isEnabled())
            action.setToolTip(source.toolTip())

    def _selected_operation(self) -> Operation | None:
        selected = self.operation_table.selectionModel().selectedRows()
        if len(selected) != 1:
            return None
        row = selected[0].row()
        if not 0 <= row < len(self._journal_operations):
            return None
        return self._journal_operations[row]

    @Slot()
    def _update_journal_actions(self) -> None:
        available = self.session is not None and self.session.ledger is not None
        needs_account = available and not self._account_records
        self.first_account_button.setVisible(needs_account)
        self.add_operation_button.setVisible(not needs_account)
        self.add_operation_button.setEnabled(available and bool(self._account_records))
        self.show_deleted.setEnabled(available)
        self.export_button.setEnabled(
            self.session is not None and self.session.exporting is not None
        )
        can_import = self.session is not None and self.session.importing is not None
        self.import_button.setEnabled(
            can_import and any(a.currency == "RUB" for a in self._account_records)
        )
        self.import_button.setToolTip(
            "Локальный файл, предпросмотр и подтверждение выбранных строк."
            if can_import
            else "Для импорта восстановите копию старой книги в новую папку."
        )
        selected = self._selected_operation() if available else None
        count = len(self.operation_table.selectionModel().selectedRows())
        total = len(self._journal_operations)
        self.journal_count.setText(
            f"Выбрано {count} из {total}" if count else f"Всего записей · {total}"
        )
        self.journal_selection_tools.setVisible(selected is not None)
        self.history_operation_button.setEnabled(selected is not None)
        editable = (
            selected is not None
            and not selected.is_deleted
            and AccountingMonth.from_date(selected.draft.occurred_on) not in self._closed_months
        )
        self.edit_operation_button.setEnabled(editable)
        self.delete_operation_button.setEnabled(editable)
        eligible = {
            candidate.expense.id
            for candidate in self._refund_candidates
            if candidate.amount_remaining.minor > 0
        }
        can_refund = (
            available
            and self.session is not None
            and self.session.ledger is not None
            and self.session.ledger.supports_refunds
            and bool(eligible)
        )
        if selected is not None and selected.draft.kind == OperationKind.EXPENSE:
            can_refund = can_refund and not selected.is_deleted and selected.id in eligible
        self.refund_button.setEnabled(can_refund)
        self.refund_button.setToolTip(
            "Оформить полный или частичный возврат по расходу."
            if can_refund
            else "Нужен действующий расход с остатком к возврату. "
            "Для новых функций старой книги восстановите копию в новую папку."
        )

    @Slot()
    def add_refund(self, *, panel: InlineForms | None = None) -> None:
        if (
            self.session is not None
            and self.session.ledger is not None
            and self.session.ledger.supports_refunds
        ):
            self.add_operation(OperationKind.REFUND, panel=panel)

    @Slot()
    def reconcile_account(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.ledger is None:
            return
        selected = self.account_table.currentIndex().row()
        account_id = (
            self._account_records[selected].id
            if self.account_table.selectionModel().hasSelection()
            and 0 <= selected < len(self._account_records)
            else None
        )
        qdate = self.balance_date.date()
        dialog = ReconciliationInputDialog(
            self._account_records,
            date(qdate.year(), qdate.month(), qdate.day()),
            self,
            account_id=account_id,
        )
        ledger = session.ledger
        names = {account.id: account.name for account in self._account_records}

        def completed(code: int) -> None:
            request = dialog.result_request
            if (
                code != QDialog.DialogCode.Accepted
                or request is None
                or self.session is not session
            ):
                return
            identifier, as_of, statement = request

            def show(result: Reconciliation) -> None:
                if self.session is session:
                    output = ReconciliationResultDialog(result, names.get(identifier, "Счёт"), self)
                    present_form(output, panel)

            self._panel_job(
                panel,
                lambda: ledger.reconcile(identifier, as_of, statement),
                show,
                "Сверка остатка…",
            )

        present_form(dialog, panel, completed)

    @Slot()
    def add_opening_balance(self, *, panel: InlineForms | None = None) -> None:
        self.add_operation(OperationKind.OPENING, panel=panel)

    @Slot()
    def export_journal(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.exporting is None or session.ledger is None:
            return
        dialog = ExportOptionsDialog(
            self._active_query,
            self._account_records,
            session.catalog.categories(),
            session.catalog.institutions(),
            self._tag_records,
            allow_tags=session.ledger.supports_tags,
            parent=self,
        )
        service = session.exporting

        def completed(result: int) -> None:
            options = dialog.options
            if (
                result != QDialog.DialogCode.Accepted
                or options is None
                or self.session is not session
            ):
                return
            self._panel_job(
                panel,
                lambda: service.preview(options.settings),
                lambda preview: self._show_export_preview(session, options, preview, panel=panel),
                "Подготовка снимка экспорта…",
            )

        present_form(dialog, panel, completed)

    def _show_export_preview(
        self,
        session: VaultSession,
        options: ExportOptions,
        preview: ExportPreview,
        *,
        panel: InlineForms | None = None,
    ) -> None:
        service = session.exporting
        if self.session is not session or service is None:
            return
        dialog = ExportPreviewDialog(preview, options.format, self)

        def completed(result: int) -> None:
            if result != QDialog.DialogCode.Accepted or self.session is not session:
                return
            base = Path(user_data_dir("PersonalFinance", appauthor=False))
            folder = base / "exports"
            if folder.resolve().is_relative_to(session.root.resolve()):
                folder = session.root.parent
            try:
                folder.mkdir(parents=True, exist_ok=True)
            except OSError:
                folder = base.parent
            stamp = datetime.now(UTC).strftime("%Y%m%d-%H%M%S")
            filename, _ = QFileDialog.getSaveFileName(
                self,
                "Новый файл экспорта",
                str(folder / f"crown-journal-{stamp}-{uuid4().hex[:4]}.{options.format.value}"),
                f"{options.format.value.upper()} (*.{options.format.value})",
                options=QFileDialog.Option.DontConfirmOverwrite,
            )
            if not filename or self.session is not session:
                return
            destination = Path(filename)
            if not destination.suffix:
                destination = destination.with_suffix("." + options.format.value)
            self._panel_job(
                panel,
                lambda: service.save(destination, preview, options.format),
                lambda path: self._panel_notice(
                    panel, "Экспорт сохранён", f"Файл сохранён:\n{path}"
                ),
                "Сохранение нового файла экспорта…",
            )

        present_form(dialog, panel, completed)

    def rule_action(self, action: str, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.classification is None:
            return
        service, selected = session.classification, self.rule_page.selected()
        if action != "add" and selected is None:
            return
        categories = session.catalog.categories()
        if action == "history" and selected is not None:
            history = CategoryRuleHistoryDialog(
                service.history(selected.rule.id), self._account_records, categories, self
            )
            present_form(history, panel)
            return
        expected = selected.revision_id if action != "add" and selected is not None else None

        def save(rule: CategoryRule) -> None:
            command = str(uuid4())
            self._panel_job(
                panel,
                lambda: service.save(rule, expected_revision_id=expected, command_id=command),
                lambda _: self.refresh(),
                "Сохранение версии правила…",
            )

        if action == "toggle" and selected is not None:
            save(replace(selected.rule, enabled=not selected.rule.enabled))
            return
        dialog = CategoryRuleDialog(
            self._account_records,
            categories,
            self,
            existing=selected.rule if action == "edit" and selected is not None else None,
        )

        def completed(result: int) -> None:
            if (
                result == QDialog.DialogCode.Accepted
                and dialog.rule is not None
                and self.session is session
            ):
                save(dialog.rule)

        present_form(dialog, panel, completed)

    @Slot()
    def import_statement(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.importing is None:
            return
        filename, _ = QFileDialog.getOpenFileName(
            self, "Выбрать локальную выписку", "", "Выписки (*.csv *.ofx *.pdf)"
        )
        if not filename:
            return
        path = Path(filename)
        self._panel_job(
            panel,
            lambda: read_statement(path),
            lambda contents: self._configure_import(
                session,
                path.suffix.lower() == ".csv",
                contents,
                is_pdf=path.suffix.lower() == ".pdf",
                panel=panel,
            ),
            "Чтение локального файла…",
        )

    def _configure_import(
        self,
        session: VaultSession,
        is_csv: bool,
        contents: bytes,
        *,
        is_pdf: bool = False,
        panel: InlineForms | None = None,
    ) -> None:
        if self.session is not session or session.importing is None:
            return
        dialog = ImportOptionsDialog(
            contents,
            is_csv=is_csv,
            is_pdf=is_pdf,
            accounts=self._account_records,
            categories=session.catalog.categories(),
            allow_rules=session.classification is not None,
            parent=self,
        )
        service = session.importing

        def completed(result: int) -> None:
            options = dialog.options
            if (
                result != QDialog.DialogCode.Accepted
                or options is None
                or self.session is not session
            ):
                return

            def prepare() -> tuple[ImportPreview, PreparedImportCategories | None]:
                if options.mapping is not None:
                    document = service.parse_csv(contents, options.mapping)
                elif is_pdf:
                    document = service.parse_pdf(contents)
                else:
                    document = service.parse_ofx(contents)
                preview = service.preview(document, options.account_id)
                classification = (
                    session.classification.snapshot()
                    if options.use_rules and session.classification is not None
                    else None
                )
                prepared = (
                    prepare_import_categories(
                        classification,
                        preview,
                        options.expense_category_id,
                        options.income_category_id,
                    )
                    if classification is not None
                    else None
                )
                return preview, prepared

            self._panel_job(
                panel,
                prepare,
                lambda prepared: self._preview_import(
                    session, options, prepared[0], classification=prepared[1], panel=panel
                ),
                "Подготовка предпросмотра без записи…",
            )

        present_form(dialog, panel, completed)

    def _preview_import(
        self,
        session: VaultSession,
        options: ImportOptions,
        preview: ImportPreview,
        *,
        classification: PreparedImportCategories | None = None,
        panel: InlineForms | None = None,
    ) -> None:
        if self.session is not session or session.importing is None or session.ledger is None:
            return
        dialog = ImportPreviewDialog(
            preview,
            options,
            self._account_records,
            session.catalog.categories(),
            session.catalog.institutions(),
            self._tag_records,
            session.ledger.refund_candidates(),
            self,
            classification=classification,
        )
        service = session.importing

        def completed(result: int) -> None:
            selected = dialog.selections
            if result != QDialog.DialogCode.Accepted or not selected or self.session is not session:
                return
            command = str(uuid4())
            self._panel_job(
                panel,
                lambda: service.confirm(
                    preview.document, options.account_id, selected, command_id=command
                ),
                lambda imported: self._import_complete(imported, panel=panel),
                "Сохранение всей группы импорта…",
            )

        present_form(dialog, panel, completed)

    def _import_complete(self, result: ImportResult, *, panel: InlineForms | None = None) -> None:
        self.refresh()
        self.navigation.go(0)
        self._panel_notice(
            panel,
            "Импорт подтверждён",
            f"Создано операций: {len(result.operations) - result.linked_count}. "
            f"Связано с существующими: {result.linked_count}. "
            "Связи не создают повторного движения. Текущий фильтр может скрывать строки.",
        )

    def add_operation(
        self, kind: OperationKind = OperationKind.EXPENSE, *, panel: InlineForms | None = None
    ) -> None:
        session = self.session
        if session is None or session.ledger is None:
            return
        if not self._account_records:
            self._panel_notice(panel, "Сначала добавьте счёт", "Создайте счёт в разделе «Счета».")
            return
        selected = self.account_table.currentIndex().row()
        account_id = (
            self._account_records[selected].id
            if kind == OperationKind.OPENING
            and self.account_table.selectionModel().hasSelection()
            and 0 <= selected < len(self._account_records)
            else None
        )
        selected_operation = self._selected_operation()
        refund_of_id = (
            selected_operation.id
            if kind == OperationKind.REFUND
            and selected_operation is not None
            and selected_operation.draft.kind == OperationKind.EXPENSE
            else None
        )
        dialog = OperationDialog(
            self._account_records,
            session.catalog.categories(),
            session.catalog.institutions(),
            self,
            kind=kind,
            account_id=account_id,
            allow_splits=session.ledger.supports_splits,
            allow_refunds=session.ledger.supports_refunds,
            refund_candidates=self._refund_candidates,
            refund_of_id=refund_of_id,
            tags=self._tag_records,
            allow_tags=session.ledger.supports_tags,
        )
        ledger = session.ledger

        def completed(result: int) -> None:
            draft = dialog.result_draft
            if (
                result != QDialog.DialogCode.Accepted
                or draft is None
                or self.session is not session
            ):
                return
            command_id = str(uuid4())
            self._panel_job(
                panel,
                lambda: ledger.add(draft, command_id=command_id),
                lambda _: self.refresh(),
                "Сохранение операции и проводок…",
            )

        present_form(dialog, panel, completed)

    @Slot()
    def edit_operation(self, *, panel: InlineForms | None = None) -> None:
        session, selected = self.session, self._selected_operation()
        if session is None or session.ledger is None or selected is None or selected.is_deleted:
            return
        dialog = OperationDialog(
            self._account_records,
            session.catalog.categories(),
            session.catalog.institutions(),
            self,
            existing=selected,
            tags=self._tag_records,
            allow_tags=session.ledger.supports_tags,
            allow_splits=session.ledger.supports_splits,
            allow_refunds=session.ledger.supports_refunds,
            refund_candidates=session.ledger.refund_candidates(
                excluding_refund_id=selected.id
                if selected.draft.kind == OperationKind.REFUND
                else None,
            )
            if session.ledger.supports_refunds
            else [],
        )
        ledger = session.ledger

        def completed(result: int) -> None:
            draft = dialog.result_draft
            if (
                result != QDialog.DialogCode.Accepted
                or draft is None
                or self.session is not session
            ):
                return
            command_id = str(uuid4())
            self._panel_job(
                panel,
                lambda: ledger.replace(
                    selected.id, selected.revision_id, draft, command_id=command_id
                ),
                lambda _: self.refresh(),
                "Сохранение новой версии операции…",
            )

        present_form(dialog, panel, completed)

    @Slot()
    def delete_operation(self, *, panel: InlineForms | None = None) -> None:
        session, selected = self.session, self._selected_operation()
        if session is None or session.ledger is None or selected is None or selected.is_deleted:
            return
        ledger = session.ledger
        title = "Удалить финансовую операцию"
        question = "Убрать операцию из расчёта остатков? Её прежние версии останутся в истории."

        def remove() -> None:
            if self.session is not session:
                return
            command_id = str(uuid4())
            self._panel_job(
                panel,
                lambda: ledger.delete(selected.id, selected.revision_id, command_id=command_id),
                lambda _: self.refresh(),
                "Удаление операции с сохранением истории…",
            )

        if panel is None:
            answer = QMessageBox.question(
                self,
                title,
                question,
                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                QMessageBox.StandardButton.No,
            )
            if answer == QMessageBox.StandardButton.Yes:
                remove()
        else:
            confirm_form(panel, self, title, question, "Удалить", remove)

    @Slot()
    def operation_history(self, *, panel: InlineForms | None = None) -> None:
        session, selected = self.session, self._selected_operation()
        if session is None or session.ledger is None or selected is None:
            return
        try:
            versions = session.ledger.history(selected.id)
            related_versions = []
            for identifier in {
                version.draft.refund_of
                for version in versions
                if version.draft.refund_of is not None
            }:
                related_versions.extend(session.ledger.history(identifier))
        except FinanceError as exc:
            self._panel_notice(panel, "Действие не выполнено", str(exc))
            return
        dialog = OperationHistoryDialog(
            versions,
            self,
            accounts=self._account_records,
            categories=session.catalog.categories(),
            related_versions=related_versions,
            tags=self._tag_records,
        )
        present_form(dialog, panel)

    @Slot()
    def edit_query(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.ledger is None:
            return
        dialog = QueryDialog(
            self._active_query,
            self._account_records,
            session.catalog.categories(),
            session.catalog.institutions(),
            self._tag_records,
            self,
        )

        def completed(result: int) -> None:
            if (
                result == QDialog.DialogCode.Accepted
                and dialog.result_query is not None
                and self.session is session
            ):
                self._set_query(dialog.result_query)

        present_form(dialog, panel, completed)

    def _panel_notice(self, panel: InlineForms | None, title: str, message: str) -> None:
        if panel is None:
            QMessageBox.information(self, title, message)
        else:
            panel.message(message)

    def _panel_job(
        self,
        panel: InlineForms | None,
        action: Callable[[], object],
        success: Callable[[Any], object],
        message: str,
    ) -> None:
        if panel is not None:
            panel.message("")
        self._job(
            action,
            success,
            message,
            defer_success=True,
            on_error=panel.message if panel is not None else None,
        )

    def _set_query(self, query: OperationQuery) -> None:
        self._active_query = query
        self.show_deleted.blockSignals(True)
        self.show_deleted.setChecked(query.include_deleted)
        self.show_deleted.blockSignals(False)
        self.refresh()

    @Slot()
    def reset_query(self) -> None:
        self._set_query(OperationQuery())

    def _selected_saved_filter(self) -> SavedFilter | None:
        identifier = self.saved_filter_combo.currentData()
        return next((value for value in self._saved_filters if value.id == identifier), None)

    @Slot()
    def _update_saved_filter_actions(self) -> None:
        available = self.session is not None and self.session.organization is not None
        selected = self._selected_saved_filter() is not None
        self.apply_filter_button.setEnabled(available and selected)
        self.update_filter_button.setEnabled(available and selected)
        self.save_filter_button.setEnabled(available)

    @Slot()
    def apply_saved_filter(self) -> None:
        selected = self._selected_saved_filter()
        if selected is not None:
            self._set_query(selected.query)

    @Slot()
    def save_query(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.organization is None:
            return
        dialog = NameDialog(self)
        dialog.setWindowTitle("Сохранить фильтр")
        dialog.setLabelText("Название фильтра")
        dialog.setOkButtonText("Сохранить")
        dialog.setCancelButtonText("Отмена")
        organization, query = session.organization, self._active_query

        def completed(result: int) -> None:
            if result != QDialog.DialogCode.Accepted or self.session is not session:
                return
            name, command = dialog.textValue(), str(uuid4())
            self._panel_job(
                panel,
                lambda: organization.save_filter(name, query, command_id=command),
                lambda _: self.refresh(),
                "Сохранение фильтра…",
            )

        present_form(dialog, panel, completed)

    @Slot()
    def update_saved_filter(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        selected = self._selected_saved_filter()
        if session is None or session.organization is None or selected is None:
            return
        organization, query, command = session.organization, self._active_query, str(uuid4())
        self._panel_job(
            panel,
            lambda: organization.save_filter(
                selected.name,
                query,
                identifier=selected.id,
                expected_revision_id=selected.revision_id,
                command_id=command,
            ),
            lambda _: self.refresh(),
            "Сохранение новой версии фильтра…",
        )

    def definition_action(
        self, kind: str, action: str, *, panel: InlineForms | None = None
    ) -> None:
        session = self.session
        if session is None or session.organization is None:
            return
        selected = (
            self.organization_page.selected_tag()
            if kind == "tag"
            else self.organization_page.selected_filter()
        )
        if action != "add" and selected is None:
            return
        organization = session.organization
        if action == "history":
            assert selected is not None
            dialog = DefinitionHistoryDialog(
                organization.history(kind, selected.id),
                self,
                accounts=self._account_records,
                categories=session.catalog.categories(),
                institutions=session.catalog.institutions(),
                tags=self._tag_records,
            )
            present_form(dialog, panel)
            return

        def apply(name: str = "") -> None:
            if self.session is not session:
                return
            command = str(uuid4())

            def save() -> object:
                if kind == "tag":
                    if action == "add":
                        return organization.add_tag(name, command_id=command)
                    assert selected is not None
                    if action == "rename":
                        return organization.rename_tag(
                            selected.id, selected.revision_id, name, command_id=command
                        )
                    return organization.archive_tag(
                        selected.id,
                        selected.revision_id,
                        archived=action == "archive",
                        command_id=command,
                    )
                assert selected is not None
                if action == "rename":
                    return organization.rename_filter(
                        selected.id, selected.revision_id, name, command_id=command
                    )
                return organization.archive_filter(
                    selected.id,
                    selected.revision_id,
                    archived=action == "archive",
                    command_id=command,
                )

            self._panel_job(panel, save, lambda _: self.refresh(), "Сохранение тега или фильтра…")

        if action in ("add", "rename"):
            dialog_name = NameDialog(self)
            dialog_name.setWindowTitle("Создать тег" if action == "add" else "Переименовать")
            dialog_name.setLabelText("Название")
            dialog_name.setOkButtonText("Сохранить")
            dialog_name.setCancelButtonText("Отмена")
            if selected is not None:
                dialog_name.setTextValue(selected.name)

            def completed(result: int) -> None:
                if result == QDialog.DialogCode.Accepted:
                    apply(dialog_name.textValue())

            present_form(dialog_name, panel, completed)
            return
        if action == "archive":
            title = "Переместить в архив"
            question = "Убрать запись из активного списка? История и прежние назначения сохранятся."
            if panel is not None:
                confirm_form(panel, self, title, question, "В архив", apply)
                return
            answer = QMessageBox.question(
                self,
                title,
                question,
                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                QMessageBox.StandardButton.No,
            )
            if answer != QMessageBox.StandardButton.Yes:
                return
        apply()

    @Slot()
    def close_period(self) -> None:
        self._change_period(True)

    @Slot()
    def reopen_period(self) -> None:
        self._change_period(False)

    def _change_period(self, is_closed: bool, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.periods is None:
            return
        month = self.period_page.month()
        current = self.period_page.selected_state()
        periods = session.periods
        expected = current.revision_id if current is not None else None
        if not is_closed and expected is None:
            return
        dialog = PeriodChangeDialog(month, is_closed, self)

        def completed(result: int) -> None:
            reason = dialog.result_reason
            if (
                result != QDialog.DialogCode.Accepted
                or reason is None
                or self.session is not session
            ):
                return
            command = str(uuid4())

            def save() -> object:
                if is_closed:
                    return periods.close(
                        month, expected_revision_id=expected, reason=reason, command_id=command
                    )
                assert expected is not None
                return periods.reopen(month, expected, reason=reason, command_id=command)

            self._panel_job(panel, save, lambda _: self.refresh(), "Сохранение состояния периода…")

        present_form(dialog, panel, completed)

    @Slot()
    def period_history(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None or session.periods is None:
            return
        try:
            versions = session.periods.history(self.period_page.month())
        except FinanceError as exc:
            if panel is not None:
                panel.message(str(exc))
            else:
                QMessageBox.warning(self, "Действие не выполнено", str(exc))
            return
        present_form(PeriodHistoryDialog(versions, self), panel)

    def _categories(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 20, 0, 0)
        row = QHBoxLayout()
        row.addWidget(label("Доходы, расходы и подкатегории", "muted"), 1)
        row.addWidget(
            button(
                "Добавить категорию",
                lambda: self.add_category(panel=self._category_forms),
                primary=True,
            )
        )
        layout.addLayout(row)
        self.category_tree = QTreeWidget()
        self.category_tree.setObjectName("catalog")
        self.category_tree.setAlternatingRowColors(True)
        self.category_tree.setHeaderLabels(["Категория", "Тип"])
        self.category_tree.header().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        layout.addWidget(self.category_tree, 1)
        return page

    def _security(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(0, 20, 0, 0)
        password_row = QHBoxLayout()
        password_row.addWidget(label("Доступ к книге", "sectionTitle"), 1)
        password_row.addWidget(button("Сменить парольную фразу…", self.change_book_password))
        layout.addLayout(password_row)
        self.idle_lock_combo = QComboBox()
        self.idle_lock_combo.setAccessibleName("Закрывать книгу после бездействия")
        self.idle_lock_combo.setToolTip("При закрытии книги незаписанные формы закрываются.")
        for minutes, title in (
            (0, "Никогда"),
            (5, "Через 5 минут"),
            (15, "Через 15 минут"),
            (30, "Через 30 минут"),
            (60, "Через час"),
        ):
            self.idle_lock_combo.addItem(title, minutes)
        stored = self._idle_lock_settings.value("idle_lock_minutes", 0, type=int)
        self.idle_lock_combo.setCurrentIndex(max(0, self.idle_lock_combo.findData(stored)))
        self._idle_lock_ms = int(self.idle_lock_combo.currentData()) * 60_000
        self.idle_lock_combo.currentIndexChanged.connect(self._idle_lock_changed)
        locking = QFormLayout()
        locking.addRow("Закрывать книгу после бездействия", self.idle_lock_combo)
        layout.addLayout(locking)
        layout.addSpacing(14)
        layout.addWidget(label("Резервные копии и проверка", "sectionTitle"))
        layout.addWidget(
            label(
                "Копия имеет собственную парольную фразу. Для восстановления "
                "не нужен исходный компьютер. Храните хотя бы одну копию на другом носителе."
            )
        )
        layout.addSpacing(8)
        backup_actions = QGridLayout()
        backup_actions.addWidget(
            button(
                "Создать зашифрованную копию",
                lambda: self.backup_book(panel=self._settings_forms),
                primary=True,
            ),
            0,
            0,
        )
        backup_actions.addWidget(
            button(
                "Проверить резервную копию", lambda: self.verify_copy(panel=self._settings_forms)
            ),
            0,
            1,
        )
        backup_actions.addWidget(
            button(
                "Восстановить в новую папку", lambda: self.restore_book(panel=self._settings_forms)
            ),
            1,
            0,
        )
        backup_actions.addWidget(
            button(
                "Проверить целостность книги", lambda: self.check_book(panel=self._settings_forms)
            ),
            1,
            1,
        )
        backup_actions.setColumnStretch(0, 1)
        backup_actions.setColumnStretch(1, 1)
        layout.addLayout(backup_actions)
        self.backup_status = label(self.last_backup, "muted")
        layout.addWidget(self.backup_status)
        layout.addSpacing(12)
        layout.addWidget(label("На этом компьютере", "sectionTitle"))
        self.remember_book_check = QCheckBox("Показывать эту книгу в недавних на этом компьютере")
        self.remember_book_check.setToolTip(
            "Сохраняются название и путь. Пароль и код восстановления не сохраняются. "
            "Отключение убирает книгу из списка и запрещает её запоминание."
        )
        self.remember_book_check.toggled.connect(self._remember_book_changed)
        layout.addWidget(self.remember_book_check)
        directory_row = QHBoxLayout()
        self.book_directory_label = label(f"Папка для книг: {self._book_directory()}")
        directory_row.addWidget(self.book_directory_label, 1)
        directory_row.addWidget(button("Изменить папку…", self._choose_book_directory))
        layout.addLayout(directory_row)
        layout.addStretch()
        return page

    @Slot()
    def _idle_lock_changed(self) -> None:
        minutes = int(self.idle_lock_combo.currentData())
        self._idle_lock_settings.setValue("idle_lock_minutes", minutes)
        self._idle_lock_settings.sync()
        self._idle_lock_ms = minutes * 60_000
        self._restart_idle_lock()
        if self._idle_lock_settings.status() is not QSettings.Status.NoError:
            self._settings_forms.message(
                "Не удалось сохранить таймер на этом компьютере. "
                "Настройка действует до закрытия приложения."
            )

    @Slot()
    def _restart_idle_lock(self) -> None:
        if self.session is not None and self.root_stack.currentIndex() == 1 and self._idle_lock_ms:
            self._idle_lock_timer.start(self._idle_lock_ms)
        else:
            self._idle_lock_timer.stop()

    @Slot()
    def _lock_when_idle(self) -> None:
        if self.session is None or not self._idle_lock_ms:
            return
        if self._busy or QApplication.activeModalWidget() is not None:
            self._idle_lock_timer.start(250)
            return
        self.lock_book()
        self._welcome_forms.message("Книга закрыта после бездействия. Откройте её снова.")

    def _job(
        self,
        action: Callable[[], object],
        success: Callable[[Any], object],
        message: str,
        *,
        defer_success: bool = False,
        on_error: Callable[[str], None] | None = None,
    ) -> None:
        if self._busy:
            return
        self._busy = True
        self._update_report_action()
        self.root_stack.setEnabled(False)
        for ocr_action in self._ocr_actions:
            ocr_action.setEnabled(False)
        self.statusBar().showMessage(message)
        job = Job(action, self)
        self._jobs.add(job)
        self._job_callbacks[job.signals] = success
        if on_error is not None:
            self._job_errors[job.signals] = on_error
        if defer_success:
            self._job_deferred.add(job.signals)
        # Только QObject-слоты принимают сигналы рабочего потока. Пользовательские
        # callback вызываются уже в GUI, без циклов Job -> closure -> Job/window.
        job.signals.success.connect(self._job_succeeded)
        job.signals.failure.connect(self._job_failed)
        job.signals.finished.connect(self._job_finished)
        self._pool.start(job)

    @Slot(object)
    def _job_succeeded(self, result: object) -> None:
        signals = self.sender()
        if isinstance(signals, JobSignals):
            callback = self._job_callbacks.get(signals)
            if callback is not None:
                if signals in self._job_deferred:
                    self._job_results[signals] = result
                else:
                    callback(result)

    @Slot(str)
    def _job_failed(self, message: str) -> None:
        signals = self.sender()
        handler = self._job_errors.get(signals) if isinstance(signals, JobSignals) else None
        if handler is not None:
            handler(message)
        else:
            QMessageBox.warning(self, "Действие не выполнено", message)

    @Slot()
    def _job_finished(self) -> None:
        signals = self.sender()
        if not isinstance(signals, JobSignals):
            return
        # finished — последняя команда run(). Дождаться выхода QRunnable до
        # удаления его сигналов; ожидание Qt освобождает GIL.
        self._pool.waitForDone()
        callback = self._job_callbacks.pop(signals, None)
        self._job_errors.pop(signals, None)
        has_result = signals in self._job_results
        result = self._job_results.pop(signals, None)
        self._job_deferred.discard(signals)
        for job in tuple(self._jobs):
            if job.signals is signals:
                self._jobs.discard(job)
        signals.success.disconnect(self._job_succeeded)
        signals.failure.disconnect(self._job_failed)
        signals.finished.disconnect(self._job_finished)
        signals.deleteLater()
        self._busy = False
        self._update_report_action()
        self.root_stack.setEnabled(True)
        for ocr_action in self._ocr_actions:
            ocr_action.setEnabled(True)
        state = "Книга открыта" if self.session else "Книга закрыта"
        self.statusBar().showMessage(f"Работает без интернета · {state}")
        if has_result and callback is not None:
            callback(result)
        self._calendar_reminders.refresh()

    def activate_session(self, session: VaultSession, *, show_workspace: bool = True) -> None:
        self._finish_intro()
        self._calendar_reminders.clear()
        self._clear_action_panels()
        self.ocr_input.reset()
        if self.session and self.session is not session:
            self.session.close()
        self.session = session
        try:
            self._recent_books.remember(session.root, session.book_id, session.name)
        except ValidationError:
            self.statusBar().showMessage("Не удалось обновить список недавних книг.")
        self.remember_book_check.blockSignals(True)
        self.remember_book_check.setChecked(self._recent_books.enabled(session.book_id))
        self.remember_book_check.blockSignals(False)
        self._refresh_recent_books()
        self._update_report_action()
        stored = session.ocr_settings.load()[0] if session.ocr_settings is not None else None
        self._ocr_preferences = stored or self._local_ocr_preferences.load()
        self.last_backup = "Резервная копия ещё не создана в этом сеансе"
        self.book_title.setText(session.name)
        self.refresh()
        self.navigation.go(0)
        self.root_stack.setCurrentIndex(1 if show_workspace else 0)
        self._restart_idle_lock()
        self._record_section()
        self._update_navigation()
        self.statusBar().showMessage("Работает без интернета · Книга открыта")
        self._calendar_reminders.refresh()

    def _created(
        self, result: tuple[VaultSession, str], *, inline: bool = False, new_book: bool = False
    ) -> None:
        session, recovery = result
        self.activate_session(session, show_workspace=False)
        dialog = RecoveryDialog(recovery, self, new_book=new_book)

        def completed(code: int) -> None:
            if code == QDialog.DialogCode.Accepted and self.session is session:
                self.root_stack.setCurrentIndex(1)
                self._history.reset()
                self._record_section()
                if new_book:
                    self.tour.start(0)
            elif self.session is session:
                self.lock_book()

        present_form(dialog, self._welcome_forms if inline else None, completed)

    def _book_directory(self) -> Path:
        return self._recent_books.book_directory() or library_directory()

    def _choose_book_directory(self) -> None:
        current = self._book_directory()
        selected = QFileDialog.getExistingDirectory(
            self, "Папка для новых и восстановленных книг", str(current) if current.is_dir() else ""
        )
        if not selected:
            return
        try:
            self._recent_books.set_book_directory(Path(selected))
        except ValidationError as error:
            self._settings_forms.message(str(error))
            return
        self.book_directory_label.setText(f"Папка для книг: {self._book_directory()}")
        self._settings_forms.message("Папка для книг сохранена.")

    def create_book(self, *, panel: InlineForms | None = None) -> None:
        dialog = CreateDialog(self, directory=self._book_directory())

        def completed(code: int) -> None:
            if code != QDialog.DialogCode.Accepted:
                return
            path, name, password = (
                Path(dialog.path.text()),
                dialog.name.text(),
                dialog.password.text(),
            )

            def create() -> tuple[VaultSession, str]:
                path.parent.mkdir(parents=True, exist_ok=True)
                return create_vault(path, name, password)

            self._panel_job(
                panel,
                create,
                lambda result: self._created(result, inline=panel is not None, new_book=True),
                "Создание защищённой книги…",
            )

        present_form(dialog, panel, completed)

    def open_book(self, *, panel: InlineForms | None = None) -> None:
        root = self._book_directory()
        path = QFileDialog.getExistingDirectory(
            self, "Выберите папку книги (.pfvault)", str(root) if root.is_dir() else ""
        )
        if path:
            self._open_book_path(Path(path), panel=panel)

    def _open_book_path(self, path: Path, *, panel: InlineForms | None = None) -> None:
        if self._busy:
            return
        dialog = OpenDialog(path, self)

        def completed(code: int) -> None:
            if code != QDialog.DialogCode.Accepted:
                return
            credential, recovery = dialog.credential.text(), dialog.recovery.isChecked()
            if recovery:
                credential = credential.strip()
            self._panel_job(
                panel,
                lambda: open_vault(path, credential, recovery=recovery),
                self.activate_session,
                "Открытие и проверка книги…",
            )

        present_form(dialog, panel, completed)

    def _refresh_recent_books(self) -> None:
        self.recent_books_list.clear()
        for record in self._recent_books.items():
            item = QListWidgetItem(record.name + " · " + record.path)
            item.setData(Qt.ItemDataRole.UserRole, record.path)
            item.setToolTip(record.path)
            self.recent_books_list.addItem(item)
        count = self.recent_books_list.count()
        self.recent_section.setVisible(count > 0)
        if count:
            self.recent_books_list.setFixedHeight(
                min(count, 3) * self.recent_books_list.sizeHintForRow(0) + 6
            )
        self._recent_selection()

    def _recent_selection(self) -> None:
        selected = bool(self.recent_books_list.selectedItems())
        self.open_recent_button.setEnabled(selected)
        self.forget_recent_button.setEnabled(selected)

    def _open_recent_item(self, item: QListWidgetItem) -> None:
        self.open_recent_book(panel=self._welcome_forms)

    def open_recent_book(self, *, panel: InlineForms | None = None) -> None:
        if self._busy:
            return
        items = self.recent_books_list.selectedItems()
        if len(items) != 1:
            return
        path = Path(items[0].data(Qt.ItemDataRole.UserRole))
        if not path.is_dir():
            self._panel_notice(
                panel,
                "Книга недоступна",
                "Папка книги недоступна. Выберите её через «Открыть книгу» "
                "или уберите запись из списка.",
            )
            return
        self._open_book_path(path, panel=panel)

    def forget_recent_book(self) -> None:
        items = self.recent_books_list.selectedItems()
        if self._busy or len(items) != 1:
            return
        try:
            self._recent_books.forget(items[0].data(Qt.ItemDataRole.UserRole))
        except ValidationError as error:
            self._welcome_forms.message(str(error))
        self._refresh_recent_books()

    def _remember_book_changed(self, checked: bool) -> None:
        session = self.session
        if self._busy or session is None:
            return
        try:
            self._recent_books.set_enabled(session.book_id, checked)
            if checked:
                self._recent_books.remember(session.root, session.book_id, session.name)
        except ValidationError as error:
            self._settings_forms.message(str(error))
        self._refresh_recent_books()

    def restore_book(self, *, panel: InlineForms | None = None) -> None:
        source, _ = QFileDialog.getOpenFileName(self, "Резервная копия", "", "Копия (*.pfbackup)")
        if not source:
            return
        session = self.session
        dialog = CreateDialog(self, restoring=True, directory=self._book_directory())

        def completed(code: int) -> None:
            if code != QDialog.DialogCode.Accepted or self.session is not session:
                return
            target = Path(dialog.path.text())
            backup_password, new_password = dialog.backup_password.text(), dialog.password.text()

            def restore() -> tuple[VaultSession, str]:
                target.parent.mkdir(parents=True, exist_ok=True)
                return restore_backup(Path(source), target, backup_password, new_password)

            self._panel_job(
                panel,
                restore,
                lambda result: self._created(result, inline=panel is not None),
                "Проверка и восстановление в новую папку…",
            )

        present_form(dialog, panel, completed)

    def lock_book(self) -> None:
        self.welcome_pairing.reset()
        self.pairing_pane.reset()
        self.pairing_pane.set_book_review("")
        self.pairing_pane.set_pending_review("")
        self._idle_lock_timer.stop()
        self._calendar_reminders.clear()
        self._clear_action_panels()
        self.ocr_input.reset()
        if self.session:
            self.session.close()
            self.session = None
        self._update_report_action()
        self._ocr_preferences = self._local_ocr_preferences.load()
        self.account_model = replace_table(self.account_table, ACCOUNT_HEADERS, [])
        self.operation_model = replace_table(self.operation_table, JOURNAL_HEADERS, [])
        self._journal_operations = []
        self._account_records = []
        self.reconcile_button.setEnabled(False)
        self._refund_candidates = []
        self._closed_months = set()
        self._active_query = OperationQuery()
        self._tag_records = []
        self._saved_filters = []
        self.show_deleted.blockSignals(True)
        self.show_deleted.setChecked(False)
        self.show_deleted.blockSignals(False)
        self.saved_filter_combo.clear()
        self.saved_filter_combo.addItem("Сохранённые фильтры", None)
        self.query_status.setText("Все действующие операции")
        self.journal_count.clear()
        for widget in (
            self.filter_button,
            self.reset_filter_button,
            self.apply_filter_button,
            self.save_filter_button,
            self.update_filter_button,
        ):
            widget.setEnabled(False)
        self.organization_page.set_records([], [], False)
        self.rule_page.set_records([], False, [], [])
        self.period_page.set_states([], False)
        self._update_journal_actions()
        self.category_tree.clear()
        self.book_title.clear()
        self.last_backup = "Резервная копия ещё не создана в этом сеансе"
        self.backup_status.setText(self.last_backup)
        self.root_stack.setCurrentIndex(0)
        self.menuBar().hide()
        self.statusBar().showMessage("Работает без интернета · Книга закрыта")

    @Slot()
    def refresh(self) -> None:
        if not self.session:
            return
        session = self.session
        institutions = {bank.id: bank.name for bank in session.catalog.institutions()}
        accounts = session.catalog.accounts()
        self._account_records = accounts
        categories = session.catalog.categories()
        ledger = session.ledger
        self.balance_date.setEnabled(ledger is not None)
        self.opening_button.setEnabled(ledger is not None)
        self.reconcile_button.setEnabled(ledger is not None and bool(accounts))
        amounts = {}
        if ledger is not None:
            qdate = self.balance_date.date()
            amounts = {
                balance.account_id: format_money(balance.amount, include_currency=False)
                for balance in ledger.balances(date(qdate.year(), qdate.month(), qdate.day()))
            }
        self.account_empty.setVisible(not accounts)
        self.balance_notice.setText(
            "Остаток включает начальную позицию и принятые операции по выбранную дату включительно."
            if ledger is not None
            else "Для остатков создайте копию в «Защита и копии» и восстановите её в новую папку."
        )
        account_rows = [
            [
                account.name,
                ACCOUNT_LABELS[account.kind],
                institutions.get(account.institution_id or "", "—"),
                account.currency,
                amounts.get(account.id, "—"),
            ]
            for account in accounts
        ]
        self.account_model = replace_table(
            self.account_table,
            ACCOUNT_HEADERS,
            account_rows,
            right_columns=(4,),
        )
        self.category_tree.clear()
        nodes = {
            category.id: QTreeWidgetItem(
                [category.name, "Расход" if category.kind == CategoryKind.EXPENSE else "Доход"]
            )
            for category in categories
        }
        for category in categories:
            node = nodes[category.id]
            if category.parent_id in nodes:
                nodes[category.parent_id].addChild(node)
            else:
                self.category_tree.addTopLevelItem(node)
        self.category_tree.expandAll()
        period_states = session.periods.states() if session.periods is not None else []
        self._closed_months = {value.month for value in period_states if value.is_closed}
        self.period_page.set_states(period_states, session.periods is not None)
        self._tag_records = (
            session.organization.tags(include_archived=True) if session.organization else []
        )
        all_filters = (
            session.organization.filters(include_archived=True) if session.organization else []
        )
        self._saved_filters = [value for value in all_filters if not value.is_deleted]
        archived = self.organization_page.archived.isChecked()
        self.organization_page.set_records(
            [value for value in self._tag_records if archived or not value.is_deleted],
            [value for value in all_filters if archived or not value.is_deleted],
            session.organization is not None,
        )
        all_rules = (
            session.classification.rules(include_disabled=True) if session.classification else []
        )
        self.rule_page.set_records(
            [
                value
                for value in all_rules
                if self.rule_page.disabled.isChecked() or value.rule.enabled
            ],
            session.classification is not None,
            accounts,
            categories,
        )
        current_filter = self.saved_filter_combo.currentData()
        self.saved_filter_combo.blockSignals(True)
        self.saved_filter_combo.clear()
        self.saved_filter_combo.addItem("Сохранённые фильтры", None)
        for value in self._saved_filters:
            self.saved_filter_combo.addItem(value.name, value.id)
        self.saved_filter_combo.setCurrentIndex(
            max(0, self.saved_filter_combo.findData(current_filter))
        )
        self.saved_filter_combo.blockSignals(False)
        for widget in (self.filter_button, self.reset_filter_button):
            widget.setEnabled(ledger is not None)
        self.saved_filter_combo.setEnabled(session.organization is not None)
        for widget in (
            self.save_filter_button,
            self.update_filter_button,
            self.apply_filter_button,
        ):
            widget.setEnabled(session.organization is not None)
        self._update_saved_filter_actions()
        self._active_query = replace(
            self._active_query, include_deleted=self.show_deleted.isChecked()
        )
        query_description = describe_query(
            self._active_query,
            accounts,
            categories,
            session.catalog.institutions(),
            self._tag_records,
        )
        query_summary = query_description.replace("\n", " · ")
        self.query_status.setText(
            query_summary if len(query_summary) <= 220 else query_summary[:217] + "…"
        )
        self.query_status.setToolTip(
            "<p>" + escape(query_description).replace("\n", "<br>") + "</p>"
        )
        self._journal_operations = ledger.search(self._active_query) if ledger is not None else []
        self._refund_candidates = (
            ledger.refund_candidates() if ledger is not None and ledger.supports_refunds else []
        )
        account_names = {account.id: account.name for account in accounts}
        category_names = {
            category.id: category_title(category, categories) for category in categories
        }
        tag_names = {
            tag.id: tag.name + (" (архив)" if tag.is_deleted else "") for tag in self._tag_records
        }
        journal_rows = []
        for operation in self._journal_operations:
            draft = operation.draft
            target = (
                account_names.get(draft.destination_account_id or "", "—")
                if draft.kind == OperationKind.TRANSFER
                else category_names.get(draft.category_id or "", "Начальный остаток")
            )
            if draft.parts:
                target = "; ".join(
                    f"{category_names.get(part.category_id, '—')}: {format_money(part.amount)}"
                    for part in draft.parts
                )
            journal_rows.append(
                [
                    draft.occurred_on.strftime("%d.%m.%Y"),
                    OPERATION_LABELS[draft.kind],
                    account_names.get(draft.account_id, "—"),
                    target,
                    format_money(draft.amount),
                    format_money(draft.fee) if draft.fee.minor else "—",
                    draft.note,
                    "Удалена" if operation.is_deleted else "Учтена",
                    "; ".join(
                        tag_names.get(identifier, "Тег недоступен") for identifier in draft.tag_ids
                    ),
                ]
            )
        self.operation_model = replace_table(
            self.operation_table,
            JOURNAL_HEADERS,
            journal_rows,
            right_columns=(4, 5),
            selection_changed=self._update_journal_actions,
        )
        self.operation_table.setColumnHidden(
            5, not any(op.draft.fee.minor for op in self._journal_operations)
        )
        self.operation_table.setColumnHidden(
            8, not any(op.draft.tag_ids for op in self._journal_operations)
        )
        self.operation_table.setVisible(bool(journal_rows))
        self.operation_table.fit_columns()
        self.journal_empty.setVisible(not journal_rows)
        self.journal_empty.setText(
            "Эта книга открыта со справочниками. Для операций создайте копию и восстановите "
            "её в новую папку через «Защита и копии». Исходная книга сохранится."
            if ledger is None
            else "Добавьте первый счёт, чтобы записать операцию или загрузить выписку."
            if not accounts
            else "По выбранному фильтру операций нет. Измените или сбросьте фильтр."
            if self._active_query != OperationQuery()
            else "Добавьте первую операцию или выберите «Импорт и экспорт» → «Импорт выписки»."
        )
        self.journal_notice.setText(
            (
                "Переводы исключены из доходов и расходов; комиссия — расход. "
                "Возврат уменьшает расходы."
                + (
                    " Для новых функций восстановите копию этой книги в новую папку."
                    if not ledger.supports_refunds
                    else ""
                )
            )
            if ledger is not None
            else "Для журнала создайте резервную копию и восстановите её в новую папку. "
            "Исходная книга сохранится."
        )
        self.journal_more.setToolTip(self.journal_notice.text())
        self.journal_notice.setVisible(ledger is None or not ledger.supports_refunds)
        self._update_journal_menu()
        self._update_journal_actions()
        self.backup_status.setText(self.last_backup)

    def add_bank(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if not session:
            return
        dialog = NameDialog(self)
        dialog.setWindowTitle("Добавить банк")
        dialog.setLabelText("Название банка или организации")
        dialog.setOkButtonText("Добавить")
        dialog.setCancelButtonText("Отмена")

        def completed(result: int) -> None:
            if result == QDialog.DialogCode.Accepted and self.session is session:
                name = dialog.textValue()
                self._panel_job(
                    panel,
                    lambda: session.catalog.add_institution(name),
                    lambda _: self.refresh(),
                    "Сохранение банка…",
                )

        present_form(dialog, panel, completed)

    def add_account(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if not session:
            return
        dialog = QDialog(self)
        dialog.setWindowTitle("Добавить счёт")
        dialog.setMinimumWidth(470)
        form = QFormLayout(dialog)
        name = QLineEdit()
        kind = QComboBox()
        for value, title in ACCOUNT_LABELS.items():
            kind.addItem(title, value.value)
        institution = QComboBox()
        institution.addItem("Без банка", None)
        for bank in session.catalog.institutions():
            institution.addItem(bank.name, bank.id)
        kind.currentIndexChanged.connect(
            lambda _: institution.setEnabled(kind.currentData() != AccountKind.CASH.value)
        )
        form.addRow("Название", name)
        form.addRow("Тип", kind)
        form.addRow("Банк", institution)
        form.addRow("Валюта", label("RUB"))
        compatibility = label(
            "После сохранения этого типа счёта для открытия книги потребуется "
            "Crown для Windows dev153 или новее.",
            "accountCompatibility",
        )
        form.addRow(compatibility)
        compatibility.hide()
        kind.currentIndexChanged.connect(
            lambda _: compatibility.setVisible(kind.currentData() in EXTENDED_ACCOUNT_KINDS)
        )
        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Save | QDialogButtonBox.StandardButton.Cancel
        )
        buttons.button(QDialogButtonBox.StandardButton.Save).setText("Сохранить")
        buttons.button(QDialogButtonBox.StandardButton.Cancel).setText("Отмена")
        buttons.accepted.connect(lambda: accept_named_form(dialog, name))
        buttons.rejected.connect(dialog.reject)
        form.addRow(buttons)

        def completed(result: int) -> None:
            if result == QDialog.DialogCode.Accepted and self.session is session:
                title, account_kind = name.text(), AccountKind(kind.currentData())
                bank_id = None if account_kind == AccountKind.CASH else institution.currentData()
                self._panel_job(
                    panel,
                    lambda: session.catalog.add_account(title, account_kind, bank_id),
                    lambda _: self.refresh(),
                    "Сохранение счёта…",
                )

        present_form(dialog, panel, completed)

    def add_category(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if not session:
            return
        dialog = QDialog(self)
        dialog.setWindowTitle("Добавить категорию")
        dialog.setMinimumWidth(470)
        form = QFormLayout(dialog)
        name, kind, parent = QLineEdit(), QComboBox(), QComboBox()
        kind.addItem("Расход", CategoryKind.EXPENSE.value)
        kind.addItem("Доход", CategoryKind.INCOME.value)
        categories = session.catalog.categories()

        def update_parents() -> None:
            parent.clear()
            parent.addItem("Без родительской категории", None)
            for category in categories:
                if category.kind.value == kind.currentData():
                    parent.addItem(category.name, category.id)

        kind.currentIndexChanged.connect(update_parents)
        update_parents()
        form.addRow("Название", name)
        form.addRow("Тип", kind)
        form.addRow("Родительская категория", parent)
        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Save | QDialogButtonBox.StandardButton.Cancel
        )
        buttons.button(QDialogButtonBox.StandardButton.Save).setText("Сохранить")
        buttons.button(QDialogButtonBox.StandardButton.Cancel).setText("Отмена")
        buttons.accepted.connect(lambda: accept_named_form(dialog, name))
        buttons.rejected.connect(dialog.reject)
        form.addRow(buttons)

        def completed(result: int) -> None:
            if result == QDialog.DialogCode.Accepted and self.session is session:
                title, category_kind, parent_id = (
                    name.text(),
                    CategoryKind(kind.currentData()),
                    parent.currentData(),
                )
                self._panel_job(
                    panel,
                    lambda: session.catalog.add_category(title, category_kind, parent_id),
                    lambda _: self.refresh(),
                    "Сохранение категории…",
                )

        present_form(dialog, panel, completed)

    def change_book_password(self) -> None:
        session = self.session
        if session is None:
            return
        panel = self._settings_forms
        dialog = ChangePasswordDialog(self)

        def saved(_: object) -> None:
            dialog.accept()
            panel.message("Парольная фраза заменена.")

        def submit(current: str, replacement: str) -> None:
            if self.session is session:
                self._panel_job(
                    panel,
                    lambda: session.change_password(current, replacement),
                    saved,
                    "Смена парольной фразы…",
                )

        dialog.submitted.connect(submit)
        present_form(dialog, panel)

    def backup_book(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session is None:
            return
        stamp = datetime.now(UTC).strftime("%Y%m%d-%H%M%S")
        folder = Path(user_data_dir("PersonalFinance", appauthor=False)) / "backups"
        path, _ = QFileDialog.getSaveFileName(
            self,
            "Новая резервная копия",
            str(folder / f"copy-{stamp}-{uuid4().hex[:4]}.pfbackup"),
            "Защищённая копия (*.pfbackup)",
        )
        if not path:
            return
        destination = Path(path)
        dialog = PasswordDialog(self)
        dialog.setWindowTitle("Пароль новой резервной копии")

        def submit(result: int) -> None:
            if result != QDialog.DialogCode.Accepted or self.session is not session:
                return
            password = dialog.password.text()

            def backup() -> Path:
                destination.parent.mkdir(parents=True, exist_ok=True)
                return create_backup(session, destination, password)

            def completed(saved: Path) -> None:
                self.last_backup = f"Копия создана и проверена: {saved.name}"
                self.refresh()
                self._panel_notice(panel, "Копия готова", f"Создана и проверена копия:\n{saved}")

            self._panel_job(panel, backup, completed, "Создание и полная проверка копии…")

        present_form(dialog, panel, submit)

    def verify_copy(self, *, panel: InlineForms | None = None) -> None:
        source, _ = QFileDialog.getOpenFileName(self, "Проверить копию", "", "Копия (*.pfbackup)")
        if not source:
            return
        dialog = PasswordDialog(self, confirm=False)
        dialog.setWindowTitle("Пароль резервной копии")

        def completed(result: int) -> None:
            if result != QDialog.DialogCode.Accepted:
                return
            password = dialog.password.text()
            self._panel_job(
                panel,
                lambda: inspect_backup(Path(source), password),
                lambda contents: present_form(BackupContentsDialog(contents, self), panel),
                "Проверка резервной копии…",
            )

        present_form(dialog, panel, completed)

    def check_book(self, *, panel: InlineForms | None = None) -> None:
        session = self.session
        if session:
            self._panel_job(
                panel,
                session.check_integrity,
                lambda _: self._panel_notice(
                    panel, "Проверка завершена", "Целостность базы, связей и истории подтверждена."
                ),
                "Проверка книги…",
            )

    def showEvent(self, event: QShowEvent) -> None:
        super().showEvent(event)
        if not self._fit_on_first_show or event.spontaneous():
            return
        self._fit_on_first_show = False
        available = self.screen().availableGeometry()
        frame = self.frameGeometry()
        max_width = max(1, available.width() - (frame.width() - self.width()))
        max_height = max(1, available.height() - (frame.height() - self.height()))
        self.setMinimumSize(
            min(self.minimumWidth(), max_width), min(self.minimumHeight(), max_height)
        )
        self.resize(min(self.width(), max_width), min(self.height(), max_height))

    def closeEvent(self, event: QCloseEvent) -> None:
        if self._busy:
            self.statusBar().showMessage("Дождитесь завершения текущего действия перед закрытием.")
            event.ignore()
            return
        self.lock_book()
        self._pool.waitForDone()
        event.accept()
