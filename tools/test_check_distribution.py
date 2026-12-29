import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from check_distribution import forbidden


SCRIPT = Path(__file__).with_name("check_distribution.py").resolve()


class DistributionPathsTest(unittest.TestCase):
    def test_private_paths_are_rejected(self):
        paths = [
            "AGENTS.md", "nested/AGENTS.md", "nested/claude.MD", "nested/GEMINI.md",
            "nested/.cursorrules", "nested/ARCHITECTURE.md", "nested/ROADMAP.md",
            "nested/SERVER_CHAT.md", "nested/PAPER.md", "nested/Main_archive.md",
            "nested/compact-backup.txt", ".cursor/rules/test.mdc",
            ".github/copilot-instructions.md", "docs/DECISIONS.md", "reports/audit.txt",
            "build/tmp/profile/world/level.dat", "config/messenger.yml", "mods/mod.jar",
            "secret/.env", "secret/.env.production", "database.sqlite", "java.hprof",
            "plan.md", "todo.txt", "notes/arbitrary-name.md", "notes/sprint.txt",
            "development.pdf", "meeting.docx", "nested/README.md",
        ]
        for path in paths:
            with self.subTest(path=path):
                self.assertTrue(forbidden(path))

    def test_sources_and_licenses_are_kept(self):
        paths = [
            "README.md", "CHANGELOG.md", "src/main/java/example/Main.java",
            "LICENSE", "LICENSE.md", "LICENSE.txt", "NOTICE.txt",
            "src/main/java/dmmessenger/config/ConfigLoader.java",
            "dm-core/src/main/resources/defaults/messenger.yml",
            "dm-core/src/main/resources/defaults/ru/messenger.yml",
            "gradle/wrapper/gradle-wrapper.jar", ".env.example", ".env.sample",
            "module/src/main/resources/META-INF/licenses/NOTICE.txt",
            "module/src/main/resources/META-INF/licenses/upstream-index.md",
            "module/src/main/resources/META-INF/licenses/sources/library-sources.jar",
        ]
        for path in paths:
            with self.subTest(path=path):
                self.assertFalse(forbidden(path))

    def test_removed_private_file_is_still_found_in_history(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)

            def git(*args):
                subprocess.run(["git", *args], cwd=root, check=True, capture_output=True)

            def commit(message):
                git("-c", "user.name=Distribution test", "-c", "user.email=test@example.invalid",
                    "-c", "core.hooksPath=.no-hooks", "commit", "-m", message)

            git("init")
            private = root / "AGENTS.md"
            private.write_text("Private fixture", encoding="utf-8")
            git("add", "AGENTS.md")
            commit("Add fixture")
            private.unlink()
            (root / "README.md").write_text("Public fixture", encoding="utf-8")
            git("add", "-A")
            commit("Remove private fixture")
            for mode in ([], ["--archive"]):
                result = subprocess.run([sys.executable, str(SCRIPT), *mode], cwd=root, capture_output=True)
                self.assertEqual(0, result.returncode, result.stderr)
            result = subprocess.run([sys.executable, str(SCRIPT), "--history"], cwd=root, capture_output=True)
            self.assertEqual(1, result.returncode)
            self.assertIn(b"AGENTS.md", result.stderr)


if __name__ == "__main__":
    unittest.main()
