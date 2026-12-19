#!/usr/bin/env python3
"""
Sprint 6 Transactional Builder, CycloneDX 1.5 SBOM Generator, SHA-256 Manifest Builder,
and osiris.sync.v1 Physical Galaxy Z Fold8 Deployment & Instrumentation Verifier.
"""

from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

REPO_ROOT = Path(__file__).resolve().parents[2]
GOV_SRC = REPO_ROOT.parent / "osiris-governance" / "src"
if str(GOV_SRC) not in sys.path:
    sys.path.insert(0, str(GOV_SRC))

from osiris_governance.alpha_beta_sync import (  # noqa: E402
    DataClass,
    DeploymentTransaction,
    LocalAlphaReceipt,
    ObservedAdbTransport,
    SyncLedger,
    SyncOperation,
    TransportKind,
    resolve_node_alpha_transport,
    SyncIdentityMismatchError,
    verify_sync_ledger,
)
from osiris_governance.canonical import canonical_sha256, canonicalize_json, strict_parse_json  # noqa: E402


SYNC_ROOT = Path(os.environ.get("OSIRIS_SYNC_ROOT", str(Path.home() / "OSIRIS")))
ADB_EXE = os.environ.get("OSIRIS_ADB_BIN") or shutil.which("adb.exe") or shutil.which("adb") or "adb"
IME_COMPONENT_ID = "org.osiris.android/.ime.OsirisSmartKeyboardService"
NODE_ALPHA_MODEL = "SM-F971U1"


def load_existing_ledger(lines: list[str]) -> SyncLedger:
    verify_sync_ledger(lines)
    ledger = SyncLedger()
    for raw in lines:
        rec = strict_parse_json(raw)
        if rec["record_type"] == "intent":
            ledger.record_intent(
                run_id=rec["run_id"],
                source_node=rec["source_node"],
                target_node=rec["target_node"],
                data_class=DataClass(rec["data_class"]),
                artifact_path=rec["artifact_path"],
                artifact_sha256=rec["artifact_sha256"],
                source_revision=rec["source_revision"],
                build_id=rec["build_id"],
                transport=TransportKind(rec["transport"]),
                operation=SyncOperation(rec["operation"]),
                timestamp_utc=rec["timestamp_utc"],
                expected_result=rec["expected_result"],
                source_dirty=rec["source_dirty"],
                dirty_state_digest=rec["dirty_state_digest"],
                explicit_export_approved=rec["explicit_export_approved"],
            )
        else:
            ledger.append_completion(
                run_id=rec["run_id"],
                intent_manifest_hash=rec["intent_manifest_hash"],
                transport=TransportKind(rec["transport"]),
                operation=SyncOperation(rec["operation"]),
                timestamp_utc=rec["timestamp_utc"],
                actual_result=rec["actual_result"],
                exit_status=rec["exit_status"],
                device_observation_hash=rec["device_observation_hash"],
                log_hash=rec["log_hash"],
                receipt_hash=rec["receipt_hash"],
                source_node=rec["source_node"],
                target_node=rec["target_node"],
            )
    return ledger


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while chunk := fh.read(1 << 20):
            h.update(chunk)
    return f"sha256:{h.hexdigest()}"


def collect_junit_summary(repo: Path) -> dict:
    total_tests = 0
    total_failures = 0
    total_errors = 0
    suites = []
    for xml_file in sorted(repo.glob("*/build/test-results/**/TEST-*.xml")):
        root = ET.parse(xml_file).getroot()
        t = int(root.attrib.get("tests", "0"))
        f = int(root.attrib.get("failures", "0"))
        e = int(root.attrib.get("errors", "0"))
        total_tests += t
        total_failures += f
        total_errors += e
        suites.append({
            "suite": root.attrib.get("name", xml_file.stem),
            "tests": t,
            "failures": f,
            "errors": e,
        })
    return {
        "total_tests": total_tests,
        "total_failures": total_failures,
        "total_errors": total_errors,
        "suites": suites,
    }


def generate_cyclonedx_sbom(repo: Path) -> dict:
    toml_text = (repo / "gradle/libs.versions.toml").read_text(encoding="utf-8")
    versions: dict[str, str] = {}
    in_versions = False
    in_libs = False
    components = []

    for raw_line in toml_text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line == "[versions]":
            in_versions, in_libs = True, False
            continue
        if line == "[libraries]":
            in_versions, in_libs = False, True
            continue
        if line.startswith("["):
            in_versions, in_libs = False, False
            continue
        if in_versions and "=" in line:
            k, v = line.split("=", 1)
            versions[k.strip()] = v.strip().strip('"')
        elif in_libs and "=" in line:
            alias, rhs = line.split("=", 1)
            m_mod = re.search(r'module\s*=\s*"([^"]+)"', rhs)
            m_grp = re.search(r'group\s*=\s*"([^"]+)"', rhs)
            m_nam = re.search(r'name\s*=\s*"([^"]+)"', rhs)
            m_ref = re.search(r'version\.ref\s*=\s*"([^"]+)"', rhs)
            ver = versions.get(m_ref.group(1), "unspecified") if m_ref else "bom-managed"
            if m_mod:
                grp, nam = m_mod.group(1).split(":", 1)
            elif m_grp and m_nam:
                grp, nam = m_grp.group(1), m_nam.group(1)
            else:
                continue
            components.append({
                "type": "library",
                "group": grp,
                "name": nam,
                "version": ver,
                "purl": f"pkg:maven/{grp}/{nam}@{ver}",
            })

    for mod in ("sdk", "dnalang-adapter", "governance", "evidence", "evaluation", "runtime-bridge", "execution", "keyboard", "app", "demo"):
        components.append({
            "type": "application" if mod == "app" else "library",
            "group": "org.osiris.android",
            "name": mod,
            "version": "2.0.0-nexus",
            "purl": f"pkg:generic/org.osiris.android/{mod}@2.0.0-nexus",
        })

    return {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {
            "component": {
                "type": "application",
                "group": "org.osiris.android",
                "name": "osiris-nexus-ime",
                "version": "2.0.0-nexus",
            },
            "tools": [
                {"vendor": "Eclipse Adoptium", "name": "Temurin-OpenJDK", "version": "17.0.21.1+2"},
                {"vendor": "Gradle", "name": "Gradle", "version": "9.1.0"},
                {"vendor": "JetBrains", "name": "Kotlin", "version": "2.3.20"},
                {"vendor": "Google", "name": "Android-Gradle-Plugin", "version": "9.0.1"},
            ],
        },
        "components": sorted(components, key=lambda c: (c["group"], c["name"])),
    }


class ForbiddenAdbOperation(RuntimeError):
    """Raised before any adb call that could delete an installed app or its data (roadmap C02/C03)."""


class SigningPreflightError(RuntimeError):
    """Raised when signing compatibility with the installed package cannot be established (roadmap C04)."""


_FORBIDDEN_ADB_VERBS = frozenset({"uninstall", "clear", "reset-permissions"})
_UNSCOPED_ALLOWED = ({"devices"}, {"version"})


def assert_adb_policy(args: list[str]) -> None:
    """C02: device commands must be serial-scoped. C03: no uninstall or data clearing, ever."""
    lowered = [a.lower() for a in args]
    if any(a in _FORBIDDEN_ADB_VERBS for a in lowered):
        raise ForbiddenAdbOperation(f"adb {' '.join(args)}: uninstall/data-clear is never automated")
    if "install" in lowered or "install-multiple" in lowered:
        if "-r" not in lowered:
            raise ForbiddenAdbOperation("adb install without -r is refused; OSIRIS packages upgrade in place only")
    if not lowered or lowered[0] != "-s":
        if not any(set(lowered[:1]) == allowed for allowed in _UNSCOPED_ALLOWED):
            raise ForbiddenAdbOperation(f"unscoped adb call refused (C02): adb {' '.join(args)}")


def run_adb(args: list[str], timeout: int = 60) -> subprocess.CompletedProcess[str]:
    assert_adb_policy(args)
    return subprocess.run(
        [ADB_EXE, *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
        check=False,
    )


_CERT_LINE = re.compile(r"^Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]{64})\s*$")


def parse_apksigner_cert_digests(output: str) -> list[str]:
    """Extracts signer certificate SHA-256 digests from `apksigner verify --print-certs` output."""
    return sorted({m.group(1).lower() for line in output.splitlines() if (m := _CERT_LINE.match(line.strip()))})


def assess_signing_compatibility(local_certs: list[str], installed_certs: list[str] | None) -> tuple[bool, str]:
    """Pure decision: may `adb install -r` proceed without risking an incompatible-update path?

    installed_certs=None means the package is not installed (fresh install is safe).
    An empty list means it is installed but its signer could not be determined -> fail closed.
    """
    if not local_certs:
        return False, "LOCAL_APK_SIGNER_UNKNOWN"
    if installed_certs is None:
        return True, "NOT_INSTALLED"
    if not installed_certs:
        return False, "INSTALLED_SIGNER_UNKNOWN"
    if sorted(local_certs) == sorted(installed_certs):
        return True, "SIGNER_MATCH"
    return False, "SIGNER_MISMATCH"


def _apksigner_bin() -> str:
    sdk = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Android/Sdk")))
    candidates = sorted(sdk.glob("build-tools/*/apksigner"))
    if not candidates:
        raise SigningPreflightError(f"apksigner not found under {sdk}/build-tools")
    return str(candidates[-1])


def apk_cert_digests(apk: Path) -> list[str]:
    env = dict(os.environ)
    env.setdefault("JAVA_HOME", str(Path.home() / ".jdks/temurin-17"))
    env["PATH"] = f"{env['JAVA_HOME']}/bin:{env.get('PATH', '')}"  # apksigner execs `java` from PATH
    proc = subprocess.run([_apksigner_bin(), "verify", "--print-certs", str(apk)], capture_output=True, text=True, env=env, check=False)
    return parse_apksigner_cert_digests(proc.stdout) if proc.returncode == 0 else []


def installed_cert_digests(endpoint: str, package: str, adb=None) -> list[str] | None:
    """Pulls the installed base.apk (read-only) and returns its signer digests; None if not installed."""
    adb = adb or run_adb
    out = adb(["-s", endpoint, "shell", "pm", "path", package]).stdout.strip()
    paths = [ln.removeprefix("package:").strip() for ln in out.splitlines() if ln.startswith("package:")]
    if not paths:
        return None
    with tempfile.TemporaryDirectory() as tmp:
        local = Path(tmp) / "installed-base.apk"
        win_local = subprocess.run(["wslpath", "-w", str(local)], capture_output=True, text=True, check=False).stdout.strip() or str(local)
        pulled = adb(["-s", endpoint, "pull", paths[0], win_local], 120)
        if pulled.returncode != 0 or not local.is_file():
            return []
        return apk_cert_digests(local)


def install_in_place(endpoint: str, package: str, local_apk: Path, device_visible_apk: str, *,
                     adb=None, local_certs_fn=apk_cert_digests, installed_certs_fn=installed_cert_digests) -> dict:
    """C03/C04: verify signer compatibility BEFORE installing; then `install -r` only. Never uninstalls."""
    adb = adb or run_adb
    local_certs = local_certs_fn(local_apk)
    installed = installed_certs_fn(endpoint, package, adb)
    ok, reason = assess_signing_compatibility(local_certs, installed)
    decision = {"package": package, "local_signer_sha256": local_certs,
                "installed_signer_sha256": installed, "preflight": reason}
    if not ok:
        raise SigningPreflightError(f"{package}: signing preflight failed ({reason}); install not attempted, nothing uninstalled")
    proc = adb(["-s", endpoint, "install", "-r", device_visible_apk], 90)
    if proc.returncode != 0:
        raise RuntimeError(f"{package}: in-place install failed (no automated uninstall): {proc.stdout} {proc.stderr}")
    return decision


def expected_alpha_serial(observed: list[ObservedAdbTransport], environ: dict[str, str]) -> str:
    """The hardware serial the gate pins to; no device serial is stored in the repo.

    OSIRIS_USB_SERIAL (the variable osiris-adb reads) wins when set. Otherwise it is the one
    connected NODE_ALPHA_MODEL, and the gate stops when there is none or more than one.
    """
    pinned = environ.get("OSIRIS_USB_SERIAL", "").strip()
    if pinned:
        return pinned
    found = sorted({
        item.hardware_serial for item in observed
        if item.adb_state == "device" and item.hardware_model == NODE_ALPHA_MODEL and item.hardware_serial
    })
    if len(found) != 1:
        raise SyncIdentityMismatchError(
            f"Expected exactly one connected {NODE_ALPHA_MODEL}, found {len(found)}. Set OSIRIS_USB_SERIAL to pin one.",
            code="DEVICE_IDENTITY_MISMATCH",
        )
    return found[0]


def main() -> int:
    now = datetime.now(timezone.utc)
    ts_iso = now.strftime("%Y-%m-%dT%H:%M:%SZ")
    run_id = f"nexus-ime-fold8-{now.strftime('%Y%m%dT%H%M%SZ')}"

    debug_apk = REPO_ROOT / "app/build/outputs/apk/debug/app-debug.apk"
    test_apk = REPO_ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    rel_apk = REPO_ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"

    assert debug_apk.is_file(), f"Missing {debug_apk}"
    assert test_apk.is_file(), f"Missing {test_apk}"
    assert rel_apk.is_file(), f"Missing {rel_apk}"

    junit_summary = collect_junit_summary(REPO_ROOT)
    assert junit_summary["total_tests"] > 0 and junit_summary["total_failures"] == 0 and junit_summary["total_errors"] == 0, (
        f"Unit test failures present: {junit_summary}"
    )

    builds_dir = SYNC_ROOT / "builds"
    builds_dir.mkdir(parents=True, exist_ok=True)

    staged_debug = builds_dir / "osiris-nexus-ime-v2.0.0-debug.apk"
    staged_test = builds_dir / "osiris-nexus-ime-v2.0.0-androidTest.apk"
    staged_rel = builds_dir / "osiris-nexus-ime-v2.0.0-release-unsigned.apk"
    staged_sbom = builds_dir / "osiris-nexus-ime-v2.0.0.sbom.cdx.json"
    sha_sums_path = builds_dir / "SHA256SUMS.txt"

    shutil.copy2(debug_apk, staged_debug)
    shutil.copy2(test_apk, staged_test)
    shutil.copy2(rel_apk, staged_rel)

    sbom_bytes = canonicalize_json(generate_cyclonedx_sbom(REPO_ROOT))
    staged_sbom.write_bytes(sbom_bytes + b"\n")

    artifacts = [staged_debug, staged_test, staged_rel, staged_sbom]
    sha_lines = [f"{sha256_file(p).removeprefix('sha256:')}  {p.name}" for p in artifacts]
    sha_sums_path.write_bytes(("\n".join(sha_lines) + "\n").encode("utf-8"))

    debug_sha256 = sha256_file(staged_debug)

    # Git provenance + dirty state digest (AlphaBeta Sync Rules Section 5)
    head_rev = subprocess.run(["git", "rev-parse", "HEAD"], cwd=str(REPO_ROOT), capture_output=True, text=True, check=True).stdout.strip()
    git_status = subprocess.run(["git", "status", "--porcelain"], cwd=str(REPO_ROOT), capture_output=True, text=True, check=True).stdout
    git_diff = subprocess.run(["git", "diff"], cwd=str(REPO_ROOT), capture_output=True, text=True, check=True).stdout
    is_dirty = bool(git_status.strip())
    dirty_digest = canonical_sha256(git_status + "\n" + git_diff) if is_dirty else None

    # Load existing append-only SyncLedger if present (never overwrite prior chain entries)
    ledger_path = SYNC_ROOT / "manifests" / "nexus_ime_sync_ledger.jsonl"
    ledger_path.parent.mkdir(parents=True, exist_ok=True)
    if ledger_path.is_file():
        existing_lines = [ln for ln in ledger_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
        ledger = load_existing_ledger(existing_lines)
    else:
        ledger = SyncLedger()

    tx = DeploymentTransaction(
        run_id=run_id,
        data_class=DataClass.ANDROID_PACKAGE,
        artifact_path="builds/osiris-nexus-ime-v2.0.0-debug.apk",
        source_revision=head_rev,
        expected_result="INSTRUMENTATION_CODE: -1 (OK)",
        source_dirty=is_dirty,
        dirty_state_digest=dirty_digest,
    )
    tx.mark_build("osiris-nexus-ime-2.0.0-nexus")
    tx.mark_test_passed()
    tx.mark_artifact_hashed(debug_sha256)
    intent_hash = tx.record_manifest(ledger, transport_hint=TransportKind.ADB_USB, timestamp_utc=ts_iso)

    # Discover live Node Alpha transport
    dev_proc = run_adb(["devices", "-l"])
    observed = []
    for raw_ln in dev_proc.stdout.splitlines():
        ln = raw_ln.strip()
        if not ln or ln.startswith("List of") or ln.startswith("*"):
            continue
        parts = ln.split()
        if len(parts) >= 2 and parts[1] == "device":
            ep = parts[0]
            ser = run_adb(["-s", ep, "shell", "getprop", "ro.serialno"]).stdout.strip()
            mod = run_adb(["-s", ep, "shell", "getprop", "ro.product.model"]).stdout.strip()
            observed.append(ObservedAdbTransport(ep, "device", ser, mod))

    serial = expected_alpha_serial(observed, os.environ)
    resolution = resolve_node_alpha_transport(observed, expected_serial=serial, expected_model=NODE_ALPHA_MODEL)
    tx.select_alpha_transport(resolution)
    ep = resolution.selected_endpoint

    # Convert WSL path to Windows UNC path for Windows adb.exe install
    def to_win_path(wsl_p: Path) -> str:
        return subprocess.run(["wslpath", "-w", str(wsl_p)], capture_output=True, text=True, check=True).stdout.strip()

    win_debug_apk = to_win_path(staged_debug)
    win_test_apk = to_win_path(staged_test)

    # Roadmap C03/C04: signer preflight first, then in-place upgrade only; never uninstall.
    preflight_main = install_in_place(ep, "org.osiris.android", staged_debug, win_debug_apk)
    preflight_test = install_in_place(ep, "org.osiris.android.test", staged_test, win_test_apk)

    tx.mark_deployed()

    # Stage 7: VERIFY_INSTALLED_ARTIFACT — compute SHA-256 directly on Galaxy Z Fold8's /data/app/.../base.apk!
    pm_path_out = run_adb(["-s", ep, "shell", "pm", "path", "org.osiris.android"]).stdout.strip()
    device_apk_path = pm_path_out.splitlines()[0].removeprefix("package:").strip()
    dev_sha_out = run_adb(["-s", ep, "shell", "sha256sum", device_apk_path]).stdout.strip().split()[0].lower()
    installed_sha256 = f"sha256:{dev_sha_out}"
    tx.verify_installed_artifact(installed_sha256)

    # Enable OSIRIS NEXUS IME in InputMethodManager (preserving user's active keyboard until chosen)
    ime_enable_out = run_adb(["-s", ep, "shell", "ime", "enable", IME_COMPONENT_ID]).stdout.strip()

    # Stage 8: RUN on-device instrumentation acceptance suite on physical Galaxy Z Fold8!
    instr_proc = run_adb([
        "-s",
        ep,
        "shell",
        "am",
        "instrument",
        "-w",
        "-r",
        "-e",
        "class",
        "org.osiris.android.app.ime.NexusImePhysicalDeviceTest",
        "org.osiris.android.test/androidx.test.runner.AndroidJUnitRunner",
    ], timeout=120)
    instr_out = (instr_proc.stdout + "\n" + instr_proc.stderr).strip()
    instr_ok = instr_proc.returncode == 0 and "OK (3 tests)" in instr_out
    tx.mark_executed(
        exit_status=0 if instr_ok else 1,
        actual_result="OK (3 physical Fold8 instrumentation tests)" if instr_ok else f"FAILED: {instr_out[-160:]}",
    )
    if not instr_ok:
        raise RuntimeError(f"Physical Fold8 instrumentation failed:\n{instr_out}")

    # Stage 9 & 10: COLLECT_EVIDENCE & HASH_RESULTS into immutable per-run evidence directory
    ev_dir = SYNC_ROOT / "evidence" / "node_alpha" / run_id
    ev_dir.mkdir(parents=True, exist_ok=False)

    ime_list_out = run_adb(["-s", ep, "shell", "ime", "list", "-a"]).stdout
    pkg_dump_out = run_adb(["-s", ep, "shell", "dumpsys", "package", "org.osiris.android"]).stdout[:8000]
    obs_obj = {
        "run_id": run_id,
        "device_serial": resolution.physical_serial,
        "device_model": resolution.physical_model,
        "installed_apk_path": device_apk_path,
        "installed_apk_sha256": installed_sha256,
        "ime_enable_result": ime_enable_out,
        "ime_registered_entry_present": IME_COMPONENT_ID in ime_list_out,
        "signing_preflight": [preflight_main, preflight_test],
    }
    obs_bytes = canonicalize_json(obs_obj) + b"\n"
    log_bytes = (instr_out + "\n\n--- IME LIST ---\n" + ime_list_out + "\n--- PACKAGE DUMP ---\n" + pkg_dump_out).encode("utf-8")

    obs_file = ev_dir / "device_observation.json"
    log_file = ev_dir / "instrumentation_and_ime.log"
    obs_file.write_bytes(obs_bytes)
    log_file.write_bytes(log_bytes)

    obs_hash = sha256_file(obs_file)
    log_hash = sha256_file(log_file)
    tx.mark_evidence_collected()

    ts_done = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    alpha_receipt = LocalAlphaReceipt(
        run_id=run_id,
        intent_manifest_hash=intent_hash,
        artifact_sha256=debug_sha256,
        exit_status=0,
        actual_result="OK (3 physical Fold8 instrumentation tests)",
        device_observation_hash=obs_hash,
        log_hash=log_hash,
        executed_at_utc=ts_done,
    )
    receipt_bytes = alpha_receipt.canonical_bytes()
    receipt_hash = alpha_receipt.receipt_hash()
    receipt_path = SYNC_ROOT / "receipts" / f"{run_id}.receipt.json"
    receipt_path.write_bytes(receipt_bytes + b"\n")

    tx.hash_results(
        device_observation_hash=obs_hash,
        log_hash=log_hash,
        receipt_hash=receipt_hash,
    )
    comp_hash = tx.return_to_beta(ledger, timestamp_utc=ts_done)

    # Persist and independently verify RFC 8785 JSONL ledger
    ledger_content = "\n".join(ledger.jsonl_lines()) + "\n"
    ledger_path.write_bytes(ledger_content.encode("utf-8"))
    verified_tail = verify_sync_ledger(ledger_path.read_text(encoding="utf-8").splitlines())
    assert verified_tail == comp_hash

    summary = {
        "run_id": run_id,
        "junit_jvm_summary": junit_summary,
        "artifacts": {p.name: sha256_file(p) for p in artifacts},
        "installed_on_fold8_sha256": installed_sha256,
        "physical_instrumentation": "OK (3 tests)",
        "intent_manifest_hash": intent_hash,
        "receipt_hash": receipt_hash,
        "ledger_tail_hash": verified_tail,
        "evidence_dir": str(ev_dir),
        "receipt_path": str(receipt_path),
        "ledger_path": str(ledger_path),
    }
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
