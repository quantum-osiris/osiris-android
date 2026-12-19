#!/usr/bin/env python3
"""
Dual-Substrate Hardware-Aware Gradle Verification Wrapper.
Probes Node Alpha (300.0s) vs Node Beta (1800.0s), configures JDK/Android SDK paths dynamically
via Path.home(), runs './gradlew test assembleDebug --no-daemon', and executes verify_acceptance_suite.py.
"""
import os
import platform
import subprocess
import sys
from pathlib import Path


def resolve_java_home(environ: dict[str, str], home: Path) -> Path | None:
    """The first JDK that has `bin/java`: $JAVA_HOME, ~/.jdks/temurin-17, the distro's OpenJDK 17."""
    candidates = [
        Path(environ["JAVA_HOME"]) if environ.get("JAVA_HOME") else None,
        home / ".jdks" / "temurin-17",
        Path("/usr/lib/jvm/java-17-openjdk-amd64"),
    ]
    for candidate in candidates:
        if candidate is not None and (candidate / "bin" / "java").is_file():
            return candidate
    return None


def main() -> int:
    arch = platform.machine().lower()
    is_alpha = arch in ("aarch64", "arm64") or "com.termux" in os.environ.get("PREFIX", "")
    node_name = "Alpha" if is_alpha else "Beta"
    timeout_limit = 300.0 if is_alpha else 1800.0
    print(f"[Node {node_name}] Initializing OSIRIS Android Gradle build & test suite with {timeout_limit}s horizon...")

    home = Path.home()
    repo_root = Path(__file__).resolve().parents[2]
    env = os.environ.copy()
    env["PYTHONUNBUFFERED"] = "1"
    env["PYTHONIOENCODING"] = "utf-8"
    java_home = resolve_java_home(env, home)
    if java_home is None:
        print(f"[Node {node_name}] No JDK found: set JAVA_HOME, or install one at ~/.jdks/temurin-17 "
              "or /usr/lib/jvm/java-17-openjdk-amd64. Nothing was run.")
        return 2
    if env.get("JAVA_HOME") and Path(env["JAVA_HOME"]) != java_home:
        print(f"[Node {node_name}] JAVA_HOME={env['JAVA_HOME']} has no bin/java; using {java_home}.")
    env["JAVA_HOME"] = str(java_home)
    env["ANDROID_HOME"] = str(home / "Android" / "Sdk")
    env["PATH"] = f"{home / '.local' / 'bin'}:{java_home / 'bin'}:{env.get('PATH', '')}"

    gradle_cmd = [str(repo_root / "gradlew"), "test", "assembleDebug", "--no-daemon"]
    try:
        res = subprocess.run(gradle_cmd, cwd=repo_root, env=env, timeout=timeout_limit)
        if res.returncode != 0:
            return res.returncode
        verify_cmd = [sys.executable, str(repo_root / "devops" / "release-gates" / "verify_acceptance_suite.py")]
        vres = subprocess.run(verify_cmd, cwd=repo_root, env=env, timeout=timeout_limit)
        return vres.returncode
    except subprocess.TimeoutExpired:
        print(f"\n[Node {node_name}] Execution halted: {timeout_limit}s thermal/temporal horizon reached.")
        return 124


if __name__ == "__main__":
    sys.exit(main())
