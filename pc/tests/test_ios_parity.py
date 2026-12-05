"""Die iPhone-Logik (ios/Core) nutzt erzeugte Prompts, Branchendaten und Vergleichsfälle aus dem PC-Programm.
Ändert sich pc/pkpc, müssen sie neu erzeugt werden (scripts/ios/gen_core.py, scripts/ios/gen_fixtures.py),
sonst rechnet das iPhone anders als PC und Android."""
import subprocess
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]


@pytest.mark.parametrize("script", ["gen_core.py", "gen_fixtures.py"])
def test_ios_generated_files_current(script):
    r = subprocess.run([sys.executable, str(ROOT / "scripts/ios" / script), "--check"], capture_output=True, text=True)
    assert r.returncode == 0, f"{script}: {r.stdout}{r.stderr} — bitte `python scripts/ios/{script}` ausführen"
