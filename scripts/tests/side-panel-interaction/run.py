"""Legacy child-click/drag entry for the replacement negative-one screen suites.

The old recursive View long-click binder was removed. Production Compose editing
and real Host/Drawer child-gesture arbitration now own those interaction contracts.
Every delegated suite must exit successfully; no source-string PASS substitute.
"""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts'))
from test_sidebar_weather_refresh import run_production_suite


def main():
    run_production_suite('test_home_side_panel_1970.py')
    run_production_suite('test_panel_editor.py')
    print('PASS legacy interaction entry redirects to production Host/Drawer and panel editor behavior/SDK suites')


if __name__ == '__main__':
    main()
