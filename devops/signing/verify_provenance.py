#!/usr/bin/env python3
"""
OSIRIS Android Provenance, Secret Scanner, APK Sig Block v2/v3/v3.1/PQC Inspector & CycloneDX SBOM Generator.
Dynamically detects Node Alpha (300.0s) vs Node Beta (1800.0s) substrate without hardcoded paths.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import re
import struct
import sys
from pathlib import Path

APK_SIG_BLOCK_MAGIC = b"APK Sig Block 42"
APK_SCHEME_IDS = {
    0x7109871A: "v2",
    0xF05368C0: "v3",
    0x1B93AD61: "v3.1",
    0x504B4453: "pqc_mldsa_experimental",
}


def detect_substrate() -> dict:
    arch = platform.machine().lower()
    is_alpha = arch in ("aarch64", "arm64") or "com.termux" in os.environ.get("PREFIX", "")
    return {
        "node_role": "Alpha" if is_alpha else "Beta",
        "arch": arch,
        "timeout_horizon_sec": 300.0 if is_alpha else 1800.0,
    }


SECRET_PATTERNS = [
    re.compile(r"AIza[0-9A-Za-z\-_]{35}"),
    re.compile(r"ghp_[0-9A-Za-z]{36}"),
    re.compile(r"-----BEGIN (?:RSA |EC )?PRIVATE KEY-----"),
    re.compile(r"sk-[0-9A-Za-z]{40,}"),
]

PROHIBITED_PERMISSIONS = [
    "READ_SMS",
    "RECEIVE_SMS",
    "READ_CONTACTS",
    "READ_CALL_LOG",
    "ACCESS_FINE_LOCATION",
    "SYSTEM_ALERT_WINDOW",
    "WRITE_EXTERNAL_STORAGE",
]


def inspect_apk_signing_block(apk_path: Path) -> dict:
    """Inspects ZIP Central Directory predecessor for APK Signing Block v2/v3/v3.1 & PQC IDs."""
    data = apk_path.read_bytes()
    eocd_idx = data.rfind(b"\x50\x4b\x05\x06")
    if eocd_idx < 0 or eocd_idx + 20 > len(data):
        return {"present": False, "schemes": [], "block_ids_hex": []}
    cd_offset = struct.unpack_from("<I", data, eocd_idx + 16)[0]
    if cd_offset < 32 or data[cd_offset - 16 : cd_offset] != APK_SIG_BLOCK_MAGIC:
        return {"present": False, "schemes": [], "block_ids_hex": []}
    block_size_footer = struct.unpack_from("<Q", data, cd_offset - 24)[0]
    block_start = cd_offset - 8 - block_size_footer
    if block_start < 0:
        return {"present": False, "schemes": [], "block_ids_hex": []}
    pairs_end = cd_offset - 24
    pos = block_start + 8
    found_ids = []
    schemes = []
    while pos + 12 <= pairs_end:
        pair_len = struct.unpack_from("<Q", data, pos)[0]
        if pair_len < 4 or pos + 8 + pair_len > pairs_end:
            break
        block_id = struct.unpack_from("<I", data, pos + 8)[0]
        found_ids.append(f"0x{block_id:08x}")
        if block_id in APK_SCHEME_IDS:
            schemes.append(APK_SCHEME_IDS[block_id])
        pos += 8 + pair_len
    return {
        "present": True,
        "schemes": sorted(set(schemes)),
        "block_ids_hex": found_ids,
        "pqc_ready_v3_plus": any(s in schemes for s in ("v3", "v3.1", "pqc_mldsa_experimental")),
    }


def generate_cyclonedx_sbom(repo_root: Path, apk_sha256: str | None) -> dict:
    toml_path = repo_root / "gradle" / "libs.versions.toml"
    versions: dict[str, str] = {}
    components: list[dict] = []
    if toml_path.exists():
        section = ""
        for raw in toml_path.read_text(encoding="utf-8").splitlines():
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("[") and line.endswith("]"):
                section = line[1:-1]
                continue
            if section == "versions" and "=" in line:
                k, v = [x.strip().strip('"') for x in line.split("=", 1)]
                versions[k] = v
            elif section == "libraries" and "=" in line:
                k, rhs = [x.strip() for x in line.split("=", 1)]
                mod_m = re.search(r'module\s*=\s*"([^"]+)"', rhs)
                grp_m = re.search(r'group\s*=\s*"([^"]+)"', rhs)
                nam_m = re.search(r'name\s*=\s*"([^"]+)"', rhs)
                ver_ref = re.search(r'version\.ref\s*=\s*"([^"]+)"', rhs)
                ver_lit = re.search(r'version\s*=\s*"([^"]+)"', rhs)
                coord = mod_m.group(1) if mod_m else (f"{grp_m.group(1)}:{nam_m.group(1)}" if (grp_m and nam_m) else k)
                grp, name = coord.split(":", 1) if ":" in coord else ("org.osiris.dep", coord)
                ver = versions.get(ver_ref.group(1), "bom") if ver_ref else (ver_lit.group(1) if ver_lit else "bom")
                components.append(
                    {
                        "type": "library",
                        "group": grp,
                        "name": name,
                        "version": ver,
                        "purl": f"pkg:maven/{grp}/{name}@{ver}",
                    }
                )
    metadata_comp: dict = {
        "type": "application",
        "group": "org.osiris.android",
        "name": "osiris-nexus-ime",
        "version": "3.1.0-nexus",
    }
    if apk_sha256:
        metadata_comp["hashes"] = [{"alg": "SHA-256", "content": apk_sha256}]
    return {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {"component": metadata_comp},
        "components": sorted(components, key=lambda c: (c["group"], c["name"])),
    }


def scan_repository(repo_root: Path) -> dict:
    findings = []
    scanned_files = 0
    for path in repo_root.rglob("*"):
        if not path.is_file():
            continue
        rel = path.relative_to(repo_root).as_posix()
        if any(part.startswith(".") or part in ("build", ".gradle") for part in path.parts):
            continue
        if path.suffix in (".kt", ".kts", ".xml", ".json", ".yml", ".yaml", ".properties", ".md"):
            scanned_files += 1
            text = path.read_text(encoding="utf-8", errors="ignore")
            for pat in SECRET_PATTERNS:
                if pat.search(text):
                    findings.append(f"Secret pattern {pat.pattern} matched in {rel}")

    manifest_path = repo_root / "app" / "src" / "main" / "AndroidManifest.xml"
    manifest_text = manifest_path.read_text(encoding="utf-8") if manifest_path.exists() else ""
    for perm in PROHIBITED_PERMISSIONS:
        if perm in manifest_text:
            findings.append(f"Prohibited permission {perm} present in AndroidManifest.xml")

    apk_path = repo_root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    apk_sha256 = None
    sig_info = None
    if apk_path.exists():
        apk_sha256 = hashlib.sha256(apk_path.read_bytes()).hexdigest()
        sig_info = inspect_apk_signing_block(apk_path)

    return {
        "substrate": detect_substrate(),
        "scanned_files": scanned_files,
        "findings": findings,
        "apk_exists": apk_path.exists(),
        "apk_sha256": apk_sha256,
        "apk_signing_block": sig_info,
        "passed": len(findings) == 0,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="OSIRIS Android Provenance & SBOM Gate")
    parser.add_argument("--write-sbom", type=Path, default=None, help="Optional CycloneDX 1.5 JSON output path")
    args = parser.parse_args()

    root = Path(__file__).resolve().parents[2]
    report = scan_repository(root)
    if args.write_sbom is not None:
        sbom = generate_cyclonedx_sbom(root, report["apk_sha256"])
        args.write_sbom.parent.mkdir(parents=True, exist_ok=True)
        args.write_sbom.write_text(json.dumps(sbom, indent=2) + "\n", encoding="utf-8", newline="\n")
        report["sbom_path"] = str(args.write_sbom)
        report["sbom_components"] = len(sbom["components"])
    print(json.dumps(report, indent=2))
    sys.exit(0 if report["passed"] else 1)
