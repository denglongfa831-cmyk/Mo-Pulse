#!/usr/bin/env python3
"""Archive the MoPulse build inputs and release documentation using an explicit allowlist."""

from argparse import ArgumentParser
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

parser = ArgumentParser(description=__doc__)
parser.add_argument("zip_file", type=Path)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
paths = (
    ".gitignore", "AGENTS.md", "README.md", "PROGRESS.md", "ROADMAP.md", "RELEASE-NOTES.md",
    "STAGE1-TEST.md", "STAGE1-UI-PROGRESS.md", "STAGE2-TEST.md", "STAGE2-UI-TEST.md", "STAGE3-TEST.md",
    "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
    "gradle/wrapper", "app/build.gradle.kts", "app/gradle.lockfile", "app/proguard-rules.pro", "app/src",
    "third-party/glasmio-maven", "tools/prepare-glasmio.py", "tools/archive-source.py",
    "tools/verify-display-guard.py", "tools/verify-ui-stability.py", "tools/verify-predictive-back.py", "tools/verify-refresh-policy.py", "docs",
)
args.zip_file.parent.mkdir(parents=True, exist_ok=True)
with ZipFile(args.zip_file, "w", ZIP_DEFLATED, compresslevel=6) as archive:
    for entry in paths:
        path = root / entry
        files = sorted(path.rglob("*")) if path.is_dir() else [path]
        for source in files:
            if source.is_symlink() or (not source.exists()):
                raise ValueError(f"Unexpected source file: {source}")
            if source.is_file():
                archive.write(source, Path("MoPulse-1.000") / source.relative_to(root))
with ZipFile(args.zip_file) as archive:
    if bad_entry := archive.testzip():
        raise RuntimeError(f"Corrupt archive member: {bad_entry}")
