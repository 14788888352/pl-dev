"""回归小微后台接管的真实生产 Kotlin 会话链。

该脚本不调用 Gradle、不连接设备、不请求小微服务，复用项目已有 JVM fixture。
它额外验证 API 102 构造回调 receiver=null、同线程嵌套 host observer 以及跨线程
foreign observer 均不会抢走本请求的 c3/d3 生命周期；失败时保留每个子测试输出。
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
PYTHON = Path(os.environ.get("PYTHON", sys.executable))
JAVA = os.environ.get("JAVA")
KOTLIN = os.environ.get("KOTLIN_LIB_DIR")


def main() -> int:
    if not JAVA or not KOTLIN:
        raise RuntimeError("请设置 JAVA 和 KOTLIN_LIB_DIR；本脚本不会运行 Gradle")
    report = ROOT / "build/reports/quote-ai-xiaowei-recovery"
    report.mkdir(parents=True, exist_ok=True)
    started = time.monotonic()
    commands = [
        [PYTHON, "-B", "scripts/test_quote_ai_xiaowei_session.py"],
        [PYTHON, "-B", "scripts/test_quote_ai_xiaowei_wire.py"],
        [PYTHON, "-B", "scripts/test_quote_ai_xiaowei_store.py"],
        [PYTHON, "-B", "scripts/test_quote_ai_xiaowei_coordinator.py"],
    ]
    env = dict(os.environ, JAVA=JAVA, KOTLIN_LIB_DIR=KOTLIN,
               PYTHONDONTWRITEBYTECODE="1", PYTHONUTF8="1", PYTHONIOENCODING="utf-8")
    results = []
    for index, command in enumerate(commands, 1):
        label = " ".join(map(str, command))
        completed = subprocess.run(command, cwd=ROOT, env=env, text=True,
                                   encoding="utf-8", errors="replace", capture_output=True,
                                   timeout=240)
        log = report / f"{index:02d}.log"
        log.write_text(completed.stdout + completed.stderr, encoding="utf-8")
        item = {"command": label, "exit_code": completed.returncode,
                "log": str(log.relative_to(ROOT))}
        results.append(item)
        print(f"[{index}/{len(commands)}] {label}: {completed.returncode}")
        print(completed.stdout, end="")
        if completed.stderr:
            print(completed.stderr, file=sys.stderr, end="")
        if completed.returncode:
            break
    payload = {
        "passed": len(results) == len(commands) and all(item["exit_code"] == 0 for item in results),
        "suite": "xiaowei-backend-recovery",
        "duration_seconds": round(time.monotonic() - started, 2),
        "local_gradle_invoked": False,
        "device_or_live_service": False,
        "constructor_receiver_case": "API102 constructor callback receiver=null",
        "nested_observer_case": "same-thread and cross-thread foreign c3 observers preserved",
        "commands": results,
    }
    output = report / "result.json"
    output.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Evidence: {output.relative_to(ROOT)}")
    return 0 if payload["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
