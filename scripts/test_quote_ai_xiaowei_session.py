"""Compile/run the production XiaoweiHostSession against a deterministic JVM host ABI.

Session, contracts and the result coordinator are production code. Host JNI,
Xposed, Android's Handler and protobuf codec are controllable doubles. No live service.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/t/mma/hooks/items/quoteai/xiaowei'
FIXTURES = ROOT / 'scripts/fixtures/quote_ai_xiaowei_session'


def main() -> None:
    java, libs, stdlib = compiler_tools()
    report = ROOT / 'build/reports/quote-ai-xiaowei-session'
    report.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix='run-', dir=report))
    sources = []
    for name in ('XiaoweiHostSession.kt', 'XiaoweiContracts.kt', 'XiaoweiRequestCoordinator.kt'):
        target = work / 'production' / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(BASE / name, target)
        sources.append(target)
    sources += sorted(FIXTURES.glob('*.kt'))
    classes = work / 'classes'
    command = [java, '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-jvm-target', '1.8', '-no-stdlib', '-no-reflect', '-classpath', str(stdlib),
               '-d', str(classes)] + [str(path) for path in sources]
    compiled = subprocess.run(command, text=True, encoding='utf-8', errors='replace', capture_output=True)
    (work / 'compile.log').write_text(compiled.stdout + compiled.stderr, encoding='utf-8')
    if compiled.returncode:
        raise RuntimeError(f'Kotlin session compilation failed:\n{compiled.stdout}{compiled.stderr}')
    run = subprocess.run([java, '-cp', os.pathsep.join((str(classes), str(stdlib))),
                          't.mma.hooks.items.quoteai.xiaowei.SessionFixtureKt'],
                         text=True, encoding='utf-8', errors='replace', capture_output=True)
    (work / 'run.log').write_text(run.stdout + run.stderr, encoding='utf-8')
    (work / 'result.json').write_text(json.dumps({'compile': compiled.returncode,
        'runtime': run.returncode, 'scope': 'production session + fake JVM ABI; no JNI/service'},
        ensure_ascii=False, indent=2), encoding='utf-8')
    print(run.stdout, end='')
    if run.returncode:
        raise RuntimeError(f'Session regression failed:\n{run.stderr}')
    print(f'Evidence: {work.relative_to(ROOT)}')


if __name__ == '__main__':
    main()
