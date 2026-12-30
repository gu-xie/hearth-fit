import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest


def _load_guard():
    script_path = Path(__file__).with_name("public-repo-guard.py")
    spec = importlib.util.spec_from_file_location("public_repo_guard", script_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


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


if __name__ == "__main__":
    unittest.main()
