#!/usr/bin/env python3
"""Reject private documents and runtime data in a Git distribution tree."""

import argparse
import fnmatch
import io
import re
import subprocess
import sys
import tarfile
from pathlib import PurePosixPath


PRIVATE_NAMES = {
    "agents.md", "claude.md", "gemini.md", ".cursorrules", "architecture.md",
    "roadmap.md", "server_chat.md", "paper.md",
}
PRIVATE_NOTES = re.compile(r"(?:main|compact)(?:[_-].*)?\.(?:md|txt)")
PRIVATE_ROOT_DIRS = {
    "docs", "reports", "checkpoints", ".agents", ".codex", ".cursor", "config", "mods", "dist",
}
RUNTIME_DIRS = {
    "build", "run", "runs", "backups", ".gradle", ".idea", "logs", "crash-reports",
    "screenshots", "__pycache__",
}
RUNTIME_PATTERNS = (
    "*.db", "*.db-wal", "*.db-shm", "*.sqlite", "*.sqlite3", "*.sqlite-wal",
    "*.sqlite-shm", "*.hprof", "hs_err_pid*", "replay_pid*", "*.log", "*.pyc",
)
PUBLIC_DOCUMENTS = {"readme.md", "changelog.md", "license", "license.md", "license.txt", "notice", "notice.txt"}
PRIVATE_DOCUMENT_SUFFIXES = {".md", ".txt", ".pdf", ".doc", ".docx", ".odt", ".rtf"}


def forbidden(path):
    path = path.replace("\\", "/").lower()
    parts = PurePosixPath(path).parts
    if not parts:
        return False
    name = parts[-1]
    if parts[0] in PRIVATE_ROOT_DIRS or any(part in RUNTIME_DIRS for part in parts[:-1]):
        return True
    if name in PRIVATE_NAMES or PRIVATE_NOTES.fullmatch(name):
        return True
    if path in {"tools/chat_load_probe.py", ".github/copilot-instructions.md"} or name == "local.properties":
        return True
    if name == ".env" or (name.startswith(".env.") and name not in {".env.example", ".env.sample"}):
        return True
    if PurePosixPath(name).suffix in PRIVATE_DOCUMENT_SUFFIXES:
        public_document = len(parts) == 1 and name in PUBLIC_DOCUMENTS
        library_notice = "/src/main/resources/meta-inf/licenses/" in "/" + path
        if not public_document and not library_notice:
            return True
    return any(fnmatch.fnmatchcase(name, pattern) for pattern in RUNTIME_PATTERNS)


def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.PIPE)


def git_paths(*args):
    return [path for path in git(*args).decode("utf-8", errors="surrogateescape").split("\0") if path]


def distribution_paths(args):
    if args.stdin:
        return sys.stdin.read().splitlines()
    if args.index:
        return git_paths("ls-files", "-z")
    if args.archive:
        with tarfile.open(fileobj=io.BytesIO(git("archive", "--format=tar", args.ref))) as archive:
            return [member.name for member in archive.getmembers() if not member.isdir()]
    if args.history:
        if git("rev-parse", "--is-shallow-repository").strip() == b"true":
            raise ValueError("History check requires a complete clone; fetch with depth 0.")
        trees = set(git("log", "--format=%T", args.ref).decode("ascii").splitlines())
        paths = set()
        for tree in trees:
            paths.update(git_paths("ls-tree", "-rz", "--name-only", tree))
        return sorted(paths)
    return git_paths("ls-tree", "-rz", "--name-only", args.ref)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ref", default="HEAD", help="Git revision to inspect (default: HEAD)")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--index", action="store_true", help="Inspect paths in the staged Git index")
    source.add_argument("--stdin", action="store_true", help="Read newline-separated paths from stdin")
    source.add_argument("--archive", action="store_true", help="Inspect the actual git archive output")
    source.add_argument("--history", action="store_true", help="Inspect all ancestor commit trees")
    args = parser.parse_args()
    try:
        paths = distribution_paths(args)
    except subprocess.CalledProcessError as error:
        sys.stderr.write(error.stderr.decode("utf-8", errors="replace"))
        return error.returncode
    except ValueError as error:
        print(str(error), file=sys.stderr)
        return 2
    blocked = sorted(path for path in paths if path and forbidden(path))
    if blocked:
        print("Distribution contains forbidden paths:", file=sys.stderr)
        for path in blocked:
            print(f"  {path}", file=sys.stderr)
        return 1
    print(f"Distribution paths checked: {sum(bool(path) for path in paths)}; no forbidden paths.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
