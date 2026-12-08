# Основа сборки каталога приложения. Windows EXE собирается только на Windows.
from pathlib import Path

from PyInstaller.utils.hooks import copy_metadata

root = Path(SPECPATH).parents[1]
source = root / "src"
migrations = source / "personal_finance" / "infrastructure" / "persistence" / "migrations"
datas = [(str(path), str(path.parent.relative_to(source))) for path in migrations.rglob("*.py")]
icons = source / "personal_finance" / "presentation" / "icons"
datas += [(str(path), str(path.parent.relative_to(source))) for path in icons.rglob("*.svg")]
datas += [(str(root / "THIRD_PARTY_NOTICES.md"), ".")]
datas += copy_metadata("pypdf")
datas += [(str(root / "packaging" / "ocr" / "runtime-candidate.json"), "ocr")]
legal = root / "docs" / "legal"
if legal.is_dir():
    datas += [
        (str(path), "legal/" + path.parent.relative_to(legal).as_posix())
        for path in legal.rglob("*")
        if path.is_file() and path.name != ".gitattributes"
    ]

analysis = Analysis(
    [str(source / "personal_finance" / "bootstrap" / "main.py")],
    pathex=[str(source)],
    binaries=[],
    datas=datas,
    hiddenimports=[
        "sqlalchemy.dialects.sqlite.pysqlite", "sqlcipher3.dbapi2", "alembic.ddl.sqlite",
        "alembic.ddl.impl", "nacl.bindings", "_cffi_backend",
    ],
    hooksconfig={"matplotlib": {"backends": ["QtAgg"]}},
    hookspath=[],
    runtime_hooks=[],
    excludes=["tkinter", "PySide6.QtNetwork", "PySide6.QtQml", "PySide6.QtQuick"],
    noarchive=False,
)
# Хук PyInstaller для QtGui собирает плагин TUIO. Crown использует платформенный
# ввод Windows. В закреплённой Qt только TUIO импортирует Qt6Network.dll.
excluded_binaries = {"qtuiotouchplugin.dll", "qt6network.dll"}
analysis.binaries = [
    entry for entry in analysis.binaries if Path(entry[0]).name.lower() not in excluded_binaries
]

pyz = PYZ(analysis.pure)
exe = EXE(
    pyz, analysis.scripts, [], exclude_binaries=True,
    name="PersonalFinance", debug=False, bootloader_ignore_signals=False,
    strip=False, upx=False, console=False,
)
collection = COLLECT(
    exe, analysis.binaries, analysis.datas, strip=False, upx=False, name="PersonalFinance",
)
