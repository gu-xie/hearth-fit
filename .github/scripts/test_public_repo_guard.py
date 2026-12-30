import importlib.util
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

SCRIPT_PATH = Path(__file__).resolve().with_name("public-repo-guard.py")
WORKFLOW_PATH = Path(__file__).resolve().parents[1] / "workflows" / "public-repo-guard.yml"


def _load_guard():
    spec = importlib.util.spec_from_file_location("public_repo_guard", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _extract_yaml_block(lines: list[str], key: str, indent: int) -> list[str]:
    prefix = " " * indent + f"{key}:"
    start = None
    for idx, line in enumerate(lines):
        if line.rstrip() == prefix or line.startswith(prefix + " "):
            start = idx
            break
    if start is None:
        return []
    block = [lines[start]]
    for line in lines[start + 1 :]:
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            block.append(line)
            continue
        leading = len(line) - len(line.lstrip(" "))
        if leading <= indent:
            break
        block.append(line)
    return block


guard = _load_guard()


class PublicRepoGuardTests(unittest.TestCase):
    def test_banned_agent_files_any_case_and_folder(self) -> None:
        banned = [
            "AGENTS.md",
            "CLAUDE.md",
            "GEMINI.md",
            "docs/agents.md",
            "nested/dir/ClAuDe.Md",
            "a/b/c/gemini.MD",
        ]
        for path in banned:
            with self.subTest(path=path):
                self.assertTrue(guard.is_banned_agent_path(path))

        allowed = [
            "README.md",
            "docs/LIVE_COACH.md",
            "HearthFit/Live/GeminiSocket.swift",
            "docs/my-agents-guide.md",
        ]
        for path in allowed:
            with self.subTest(path=path):
                self.assertFalse(guard.is_banned_agent_path(path))

    def test_personal_email_detection_and_allowlist(self) -> None:
        personal = [
            "alice" + "@" + "gmail.com",
            "contact: " + "owner" + "@" + "hearthfit.app",
            "mailto:" + "dev" + "@" + "company.io",
        ]
        for line in personal:
            with self.subTest(line=line):
                self.assertEqual(len(guard.find_personal_emails(line)), 1)

        allowed = [
            "user@example.com",
            "tester@example.org",
            "qa@sub.example.com",
            "122074761+gu-xie@users.noreply.github.com",
            "noreply@hearthfit.app",
            "no-reply@hearthfit.app",
            "icon@2x.png",
            "hero@3x.jpg",
            "wrangler@3.99.0",
            "@MainActor",
        ]
        for line in allowed:
            with self.subTest(line=line):
                self.assertEqual(guard.find_personal_emails(line), [])

    def test_private_ipv4_detection_and_boundaries(self) -> None:
        private_ips = [
            ".".join(["10", "0", "0", "1"]),
            ".".join(["10", "255", "255", "254"]),
            ".".join(["172", "16", "0", "1"]),
            ".".join(["172", "31", "255", "254"]),
            ".".join(["192", "168", "0", "1"]),
            "http://" + ".".join(["192", "168", "1", "42"]) + ":8080/api",
        ]
        for line in private_ips:
            with self.subTest(line=line):
                self.assertEqual(len(guard.find_private_ipv4s(line)), 1)

        public_or_non_rfc1918 = [
            "8.8.8.8",
            "1.1.1.1",
            "127.0.0.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.167.1.1",
            "192.169.1.1",
            "11.0.0.1",
            "256.168.1.1",
        ]
        for line in public_or_non_rfc1918:
            with self.subTest(line=line):
                self.assertEqual(guard.find_private_ipv4s(line), [])

    def test_scan_repository_catches_all_violation_classes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            subprocess.run(["git", "init", "-q"], cwd=repo, check=True)
            (repo / "nested").mkdir()
            (repo / "nested" / "ClAuDe.Md").write_text("# notes\n", encoding="utf-8")
            (repo / "config.txt").write_text(
                "host=" + ".".join(["192", "168", "1", "10"]) + "\n"
                "email=" + "person" + "@" + "gmail.com" + "\n"
                "ok=user@example.com\n"
                "ok2=122074761+gu-xie@users.noreply.github.com\n",
                encoding="utf-8",
            )
            subprocess.run(
                ["git", "add", "-f", "nested/ClAuDe.Md", "config.txt"],
                cwd=repo,
                check=True,
            )

            violations = guard.scan_repository(repo)
            self.assertTrue(any(v.startswith("tracked-agent-file:") for v in violations))
            self.assertTrue(any(v.startswith("personal-email:") for v in violations))
            self.assertTrue(any(v.startswith("private-ipv4:") for v in violations))
            self.assertEqual(len(violations), 3)

    def test_cli_repo_root_clean_repository(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = tmp_path / "external-repo"
            caller_cwd = tmp_path / "caller-cwd"
            repo.mkdir()
            caller_cwd.mkdir()

            subprocess.run(["git", "init", "-q"], cwd=repo, check=True)
            (repo / "README.md").write_text("# Clean Repo\n", encoding="utf-8")
            (repo / "config.txt").write_text(
                "contact=user@example.com\n"
                "bot=122074761+gu-xie@users.noreply.github.com\n"
                "dns=8.8.8.8\n",
                encoding="utf-8",
            )
            subprocess.run(["git", "add", "README.md", "config.txt"], cwd=repo, check=True)

            result = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "--repo-root", str(repo)],
                cwd=caller_cwd,
                capture_output=True,
                text=True,
            )
            self.assertEqual(result.returncode, 0, msg=result.stderr)
            self.assertIn("0 violations", result.stdout)

    def test_cli_repo_root_detects_violations(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            repo = tmp_path / "dirty-repo"
            caller_cwd = tmp_path / "caller-cwd"
            repo.mkdir()
            caller_cwd.mkdir()

            subprocess.run(["git", "init", "-q"], cwd=repo, check=True)
            (repo / "AGENTS.md").write_text("# internal\n", encoding="utf-8")
            (repo / "notes.txt").write_text(
                "owner=" + "dev" + "@" + "gmail.com" + "\n"
                "lan=" + ".".join(["10", "0", "0", "42"]) + "\n",
                encoding="utf-8",
            )
            subprocess.run(["git", "add", "-f", "AGENTS.md", "notes.txt"], cwd=repo, check=True)

            result = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "--repo-root", str(repo)],
                cwd=caller_cwd,
                capture_output=True,
                text=True,
            )
            self.assertEqual(result.returncode, 1)
            self.assertIn("tracked-agent-file: AGENTS.md", result.stderr)
            self.assertIn("personal-email: notes.txt:1:", result.stderr)
            self.assertIn("private-ipv4: notes.txt:2:", result.stderr)

    def test_cli_repo_root_missing_directory_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            missing = Path(tmp) / "does-not-exist"
            result = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "--repo-root", str(missing)],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("does not exist", result.stderr)


class PublicRepoGuardWorkflowInvariantsTests(unittest.TestCase):
    def setUp(self) -> None:
        self.workflow_text = WORKFLOW_PATH.read_text(encoding="utf-8")
        self.workflow_lines = self.workflow_text.splitlines()

    def test_triggers_cover_all_prs_and_guard_self_checks(self) -> None:
        on_block = _extract_yaml_block(self.workflow_lines, "on", indent=0)
        self.assertTrue(on_block, "workflow must define an 'on:' section")

        prt_block = _extract_yaml_block(on_block, "pull_request_target", indent=2)
        self.assertTrue(prt_block, "workflow must trigger on pull_request_target")
        prt_text = "\n".join(prt_block)
        for event_type in ("opened", "synchronize", "reopened", "edited"):
            self.assertRegex(
                prt_text,
                rf"\b{event_type}\b",
                f"pull_request_target must include type '{event_type}'",
            )
        self.assertNotRegex(
            prt_text,
            r"(?m)^\s*branches(?:-ignore)?:",
            "pull_request_target must not filter branches so stacked PRs are always scanned",
        )

        pr_block = _extract_yaml_block(on_block, "pull_request", indent=2)
        self.assertTrue(pr_block, "workflow must include path-filtered pull_request trigger")
        pr_text = "\n".join(pr_block)
        self.assertRegex(pr_text, r"(?m)^\s*paths:")
        for expected_path in (
            ".github/workflows/public-repo-guard.yml",
            ".github/scripts/**",
            ".gitleaks.toml",
        ):
            self.assertIn(expected_path, pr_text)

        self.assertTrue(_extract_yaml_block(on_block, "push", indent=2))
        self.assertTrue(_extract_yaml_block(on_block, "workflow_dispatch", indent=2))

    def test_permissions_and_runner_invariants(self) -> None:
        perm_block = _extract_yaml_block(self.workflow_lines, "permissions", indent=0)
        self.assertTrue(perm_block, "workflow must declare top-level permissions")
        perm_entries = [
            line.strip()
            for line in perm_block[1:]
            if line.strip() and not line.strip().startswith("#")
        ]
        self.assertEqual(perm_entries, ["contents: read"])

        # Ensure no job-level permission escalation exists anywhere in the file.
        perm_headers = re.findall(r"(?m)^\s*permissions:", self.workflow_text)
        self.assertEqual(len(perm_headers), 1)
        self.assertNotRegex(self.workflow_text, r":\s*write\b")

        runners = re.findall(r"(?m)^\s*runs-on:\s*(\S+)", self.workflow_text)
        self.assertTrue(runners, "workflow must specify runs-on")
        self.assertEqual(set(runners), {"ubuntu-latest"})

    def test_pull_request_target_never_executes_untrusted_pr_code(self) -> None:
        # PR head checkout must be isolated into pr-head with persist-credentials: false.
        self.assertIn("repository: ${{ github.event.pull_request.head.repo.full_name }}", self.workflow_text)
        self.assertIn("ref: ${{ github.event.pull_request.head.sha }}", self.workflow_text)
        self.assertIn("path: pr-head", self.workflow_text)
        self.assertIn("persist-credentials: false", self.workflow_text)

        # Every checkout step must disable credential persistence.
        checkout_count = len(re.findall(r"uses:\s*actions/checkout@", self.workflow_text))
        persist_false_count = len(re.findall(r"persist-credentials:\s*false", self.workflow_text))
        self.assertGreaterEqual(checkout_count, 2)
        self.assertEqual(checkout_count, persist_false_count)

        # Trusted scripts and config must be used to scan pr-head as data only.
        self.assertIn("python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v", self.workflow_text)
        self.assertIn("python3 .github/scripts/public-repo-guard.py --repo-root pr-head", self.workflow_text)
        self.assertIn("gitleaks dir pr-head --config .gitleaks.toml --redact --verbose", self.workflow_text)
        self.assertIn(
            'gitleaks git pr-head --config .gitleaks.toml --redact --verbose --log-opts="HEAD"',
            self.workflow_text,
        )
        self.assertIn(
            'gitleaks git . --config .gitleaks.toml --redact --verbose --log-opts="HEAD"',
            self.workflow_text,
        )

        # Never switch working-directory into pr-head or execute/load anything from pr-head.
        self.assertNotRegex(self.workflow_text, r"working-directory:\s*pr-head")
        self.assertNotRegex(self.workflow_text, r"python3?\s+.*pr-head/")
        self.assertNotRegex(self.workflow_text, r"(?:bash|sh)\s+.*pr-head/")
        self.assertNotRegex(self.workflow_text, r"--config\s+pr-head/")
        self.assertNotRegex(self.workflow_text, r"-s\s+pr-head/")


if __name__ == "__main__":
    unittest.main()
