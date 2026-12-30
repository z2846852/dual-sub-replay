#!/usr/bin/env python3
"""Read-only evidence for Replay's post-package checks; never publishes an APK."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


def verify_apk(folder, version, head, tag_commit):
    if not re.fullmatch(r"[a-f0-9]{40}", head) or tag_commit != head:
        raise ValueError("Release tag is not the packaged source commit")
    apk = folder / "DualSub-Replay.apk"
    info = json.loads((folder / "update-info.json").read_text(encoding="utf-8"))
    size = apk.stat().st_size
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if (size <= 0 or info.get("apk") != apk.name or info.get("version") != version
            or info.get("size") != size or info.get("sha256") != digest
            or info.get("version_code") != 200000 + int(version.split(".")[-1])):
        raise ValueError("Published APK does not match this run's update manifest")
    return f"Packaged commit: {head}\n\nVersion: {version} | bytes: {size} | APK SHA256: {digest}"


def checked_cases(root, required):
    cases = {}
    for path in sorted(root.rglob("TEST-*.xml")):
        for row in ET.parse(path).iter("testcase"):
            key = row.get("classname", "") + "#" + row.get("name", "")
            outcome = ("failed" if row.find("failure") is not None or row.find("error") is not None
                       else "skipped" if row.find("skipped") is not None else "passed")
            cases.setdefault(key, set()).add(outcome)
    if any("failed" in status for status in cases.values()):
        raise ValueError("At least one reported case failed")
    if not cases or not any("passed" in status for status in cases.values()):
        raise ValueError("Not verified: no executed passing test case in JUnit results")
    for key in required:
        if cases.get(key) != {"passed"}:
            raise ValueError(f"Required journey missing, skipped or ambiguous: {key}")
    return f"{sum('passed' in v for v in cases.values())} distinct test IDs passed; {sum('skipped' in v for v in cases.values())} reported skipped."


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cmds = cli.add_subparsers(dest="cmd", required=True)
    cmd = cmds.add_parser("apk")
    cmd.add_argument("folder", type=Path)
    for arg in ("version", "head", "tag_commit"):
        cmd.add_argument(arg)
    cmd = cmds.add_parser("junit")
    cmd.add_argument("folder", type=Path)
    cmd.add_argument("required", nargs="*")
    args = cli.parse_args()
    if args.cmd == "apk":
        print(verify_apk(args.folder, args.version, args.head, args.tag_commit))
    else:
        print(checked_cases(args.folder, args.required))
