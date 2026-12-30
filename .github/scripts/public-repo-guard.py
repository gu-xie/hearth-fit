#!/usr/bin/env python3
"""Public repository guard for Hearth Fit.

Checks tracked repository files for:
1. Tracked agent instruction files (any case, any directory).
2. Personal email addresses (allows @example.com, @example.org, and noreply addresses).
3. RFC 1918 private IPv4 addresses (10/8, 172.16/12, 192.168/16).
"""

from __future__ import annotations

import argparse
import ipaddress
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Sequence

BANNED_AGENT_FILE_RE = re.compile(r"(?i)(?:^|/)(?:agents|claude|gemini)\.md$")

EMAIL_RE = re.compile(
    r"(?<![A-Za-z0-9._%+-])"
    r"([A-Za-z0-9._%+-]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,})"
    r"(?![A-Za-z0-9._%+-])"
)

RETINA_ASSET_DOMAIN_RE = re.compile(r"(?i)^[123]x\.(?:png|jpg|jpeg|pdf|webp|svg)$")

IPV4_CANDIDATE_RE = re.compile(r"(?<![0-9.])(\d{1,3}(?:\.\d{1,3}){3})(?![0-9.])")

# Construct RFC 1918 networks from integer addresses so this script can scan itself.
PRIVATE_IPV4_NETWORKS = (
    ipaddress.IPv4Network((0x0A000000, 8)),
    ipaddress.IPv4Network((0xAC100000, 12)),
    ipaddress.IPv4Network((0xC0A80000, 16)),
)

BINARY_EXTENSIONS = frozenset(
    {
        ".png",
        ".jpg",
        ".jpeg",
        ".gif",
        ".ico",
        ".webp",
        ".mov",
        ".mp4",
        ".pdf",
        ".zip",
        ".gz",
        ".tar",
        ".woff",
        ".woff2",
        ".ttf",
        ".otf",
    }
)


def is_banned_agent_path(rel_path: str) -> bool:
    normalized = rel_path.replace("\\", "/")
    return BANNED_AGENT_FILE_RE.search(normalized) is not None


def is_allowed_email(local: str, domain: str) -> bool:
    local_l = local.lower()
    domain_l = domain.lower()

    if RETINA_ASSET_DOMAIN_RE.match(domain_l):
        return True

    if domain_l in ("example.com", "example.org") or domain_l.endswith(
        (".example.com", ".example.org")
    ):
        return True

    if "noreply" in local_l or "no-reply" in local_l:
        return True

    if domain_l == "noreply.github.com" or domain_l.endswith(".noreply.github.com"):
        return True

    return False


def find_personal_emails(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for lineno, line in enumerate(text.splitlines(), 1):
        for match in EMAIL_RE.finditer(line):
            local, domain = match.group(1), match.group(2)
            if not is_allowed_email(local, domain):
                findings.append((lineno, f"{local}@{domain}"))
    return findings


def is_private_ipv4(candidate: str) -> bool:
    try:
        addr = ipaddress.IPv4Address(candidate)
    except ValueError:
        return False
    return any(addr in net for net in PRIVATE_IPV4_NETWORKS)


def find_private_ipv4s(text: str) -> list[tuple[int, str]]:
    findings: list[tuple[int, str]] = []
    for lineno, line in enumerate(text.splitlines(), 1):
        for match in IPV4_CANDIDATE_RE.finditer(line):
            candidate = match.group(1)
            if is_private_ipv4(candidate):
                findings.append((lineno, candidate))
    return findings


def is_probably_binary(rel_path: str, data: bytes) -> bool:
    if Path(rel_path).suffix.lower() in BINARY_EXTENSIONS:
        return True
    return b"\x00" in data[:8192]


def list_tracked_files(repo_root: Path) -> list[str]:
    out = subprocess.check_output(
        ["git", "-C", str(repo_root.resolve()), "ls-files", "-z"]
    )
    return [entry for entry in out.decode("utf-8", errors="surrogateescape").split("\0") if entry]


def scan_repository(repo_root: Path) -> list[str]:
    resolved_root = repo_root.resolve()
    violations: list[str] = []

    for rel_path in list_tracked_files(resolved_root):
        if is_banned_agent_path(rel_path):
            violations.append(f"tracked-agent-file: {rel_path}")

        full_path = resolved_root / rel_path
        if not full_path.is_file() or full_path.is_symlink():
            continue

        try:
            full_path.resolve().relative_to(resolved_root)
        except ValueError:
            continue

        data = full_path.read_bytes()
        if is_probably_binary(rel_path, data):
            continue

        text = data.decode("utf-8", errors="replace")

        for lineno, email in find_personal_emails(text):
            violations.append(f"personal-email: {rel_path}:{lineno}: {email}")

        for lineno, ip in find_private_ipv4s(text):
            violations.append(f"private-ipv4: {rel_path}:{lineno}: {ip}")

    return violations


def resolve_default_repo_root() -> Path:
    try:
        top = (
            subprocess.check_output(
                ["git", "rev-parse", "--show-toplevel"],
                stderr=subprocess.DEVNULL,
            )
            .decode("utf-8", errors="surrogateescape")
            .strip()
        )
        if top:
            return Path(top)
    except (subprocess.CalledProcessError, FileNotFoundError):
        pass
    return Path(os.getcwd())


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Scan tracked repository files for banned agent files, personal emails, and private IPv4 ranges."
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=None,
        help="Path to the git repository root to scan (defaults to the current repository root).",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = parse_args(argv)
    repo_root = (
        args.repo_root.resolve()
        if args.repo_root is not None
        else resolve_default_repo_root()
    )
    if not repo_root.is_dir():
        print(f"Public repository guard error: repo root does not exist: {repo_root}", file=sys.stderr)
        return 1

    violations = scan_repository(repo_root)

    if violations:
        print("Public repository guard failed:", file=sys.stderr)
        for item in violations:
            print(f"  - {item}", file=sys.stderr)
        return 1

    print("Public repository guard passed (0 violations).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
