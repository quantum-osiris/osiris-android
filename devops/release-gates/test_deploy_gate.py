"""Regression and adversarial tests for the NEXUS IME deploy gate (roadmap C02/C03/C04).

Runs offline: adb and apksigner are replaced by recording fakes. Proves that a signing
mismatch can never reach `adb uninstall`, `pm clear`, or an install attempt.
"""

from __future__ import annotations

import importlib.util
import subprocess
import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("deploy_gate", HERE / "deploy_and_attest_nexus_ime.py")
gate = importlib.util.module_from_spec(spec)
assert spec and spec.loader
sys.modules["deploy_gate"] = gate
spec.loader.exec_module(gate)

CERT_DEBUG_BETA = "a" * 64
CERT_DEBUG_OLD = "c" * 64
EP = "RFGLA2L296N"


class RecordingAdb:
    def __init__(self, install_rc: int = 0, install_out: str = "Success") -> None:
        self.calls: list[list[str]] = []
        self.install_rc = install_rc
        self.install_out = install_out

    def __call__(self, args: list[str], timeout: int = 60) -> subprocess.CompletedProcess[str]:
        gate.assert_adb_policy(args)  # same policy as the real runner
        self.calls.append(list(args))
        rc, out = (self.install_rc, self.install_out) if "install" in args else (0, "")
        return subprocess.CompletedProcess(args, rc, out, "")

    def verbs(self) -> list[str]:
        return [a for call in self.calls for a in call]


# --- pure decision ------------------------------------------------------------------------

@pytest.mark.parametrize(
    "local,installed,expected",
    [
        ([CERT_DEBUG_BETA], None, (True, "NOT_INSTALLED")),
        ([CERT_DEBUG_BETA], [CERT_DEBUG_BETA], (True, "SIGNER_MATCH")),
        ([CERT_DEBUG_BETA], [CERT_DEBUG_OLD], (False, "SIGNER_MISMATCH")),
        ([CERT_DEBUG_BETA], [], (False, "INSTALLED_SIGNER_UNKNOWN")),
        ([], None, (False, "LOCAL_APK_SIGNER_UNKNOWN")),
        ([], [CERT_DEBUG_BETA], (False, "LOCAL_APK_SIGNER_UNKNOWN")),
    ],
)
def test_assess_signing_compatibility(local, installed, expected) -> None:
    assert gate.assess_signing_compatibility(local, installed) == expected


def test_parse_apksigner_output() -> None:
    out = (
        "Signer #1 certificate DN: C=US, O=Android, CN=Android Debug\n"
        f"Signer #1 certificate SHA-256 digest: {CERT_DEBUG_BETA.upper()}\n"
        "Signer #1 certificate SHA-1 digest: " + "b" * 40 + "\n"
    )
    assert gate.parse_apksigner_cert_digests(out) == [CERT_DEBUG_BETA]
    assert gate.parse_apksigner_cert_digests("garbage") == []


# --- end-to-end gate behaviour with fakes ---------------------------------------------------

def _install(adb: RecordingAdb, local: list[str], installed):
    return gate.install_in_place(
        EP, "org.osiris.android", Path("/tmp/app.apk"), r"\\wsl.localhost\x\app.apk",
        adb=adb, local_certs_fn=lambda _p: local, installed_certs_fn=lambda _e, _p, _a: installed,
    )


def test_signer_mismatch_never_installs_or_uninstalls() -> None:
    adb = RecordingAdb()
    with pytest.raises(gate.SigningPreflightError, match="SIGNER_MISMATCH"):
        _install(adb, [CERT_DEBUG_BETA], [CERT_DEBUG_OLD])
    assert adb.calls == []  # no install, no uninstall, no clear


def test_unknown_installed_signer_fails_closed() -> None:
    adb = RecordingAdb()
    with pytest.raises(gate.SigningPreflightError, match="INSTALLED_SIGNER_UNKNOWN"):
        _install(adb, [CERT_DEBUG_BETA], [])
    assert adb.calls == []


def test_incompatible_update_from_device_does_not_trigger_uninstall() -> None:
    """Even if preflight passes but the device still reports INSTALL_FAILED_UPDATE_INCOMPATIBLE,
    the gate raises and makes no further adb calls."""
    adb = RecordingAdb(install_rc=1, install_out="Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]")
    with pytest.raises(RuntimeError, match="no automated uninstall"):
        _install(adb, [CERT_DEBUG_BETA], [CERT_DEBUG_BETA])
    assert len(adb.calls) == 1 and adb.calls[0][:4] == ["-s", EP, "install", "-r"]
    assert "uninstall" not in adb.verbs() and "clear" not in adb.verbs()


def test_matching_signer_installs_in_place_only() -> None:
    adb = RecordingAdb()
    decision = _install(adb, [CERT_DEBUG_BETA], [CERT_DEBUG_BETA])
    assert decision["preflight"] == "SIGNER_MATCH"
    assert adb.calls == [["-s", EP, "install", "-r", r"\\wsl.localhost\x\app.apk"]]


# --- adb policy guard ------------------------------------------------------------------------

@pytest.mark.parametrize(
    "args",
    [
        ["-s", EP, "uninstall", "org.osiris.android"],
        ["-s", EP, "shell", "pm", "uninstall", "org.osiris.android"],
        ["-s", EP, "shell", "pm", "clear", "org.osiris.android"],
        ["-s", EP, "install", "app.apk"],  # missing -r
        ["install", "-r", "app.apk"],  # unscoped
        ["shell", "getprop"],  # unscoped
    ],
)
def test_adb_policy_rejects(args) -> None:
    with pytest.raises(gate.ForbiddenAdbOperation):
        gate.assert_adb_policy(args)


@pytest.mark.parametrize(
    "args",
    [["devices", "-l"], ["version"], ["-s", EP, "install", "-r", "x.apk"], ["-s", EP, "shell", "pm", "path", "org.osiris.android"]],
)
def test_adb_policy_allows(args) -> None:
    gate.assert_adb_policy(args)


def test_real_runner_enforces_policy_before_spawning(monkeypatch) -> None:
    def boom(*_a, **_k):
        raise AssertionError("subprocess must not be reached")

    monkeypatch.setattr(gate.subprocess, "run", boom)
    with pytest.raises(gate.ForbiddenAdbOperation):
        gate.run_adb(["-s", EP, "uninstall", "org.osiris.android"])
