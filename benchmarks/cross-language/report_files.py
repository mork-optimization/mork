# SPDX-License-Identifier: MIT
"""Publish generated reports only after all files have been written successfully."""

from contextlib import contextmanager, ExitStack
from pathlib import Path
import shutil
import tempfile


@contextmanager
def staged_reports(*targets: Path):
    """Stage files or directory trees beside each target, preserving unrelated files."""
    if len({path.resolve() for path in targets}) != len(targets):
        raise ValueError("Report output paths must be distinct")

    with ExitStack() as stack:
        staged = []
        for target in targets:
            target.parent.mkdir(parents=True, exist_ok=True)
            directory = stack.enter_context(tempfile.TemporaryDirectory(dir=target.parent, prefix=".mork-report-"))
            staged.append(Path(directory) / "new")
        yield staged

        # Keep backups until every replacement succeeds, even across output directories.
        published = []
        try:
            for source, target in zip(staged, targets, strict=True):
                files = source.rglob("*") if source.is_dir() else [source]
                for path in files:
                    if path.is_dir():
                        continue
                    dest = target / path.relative_to(source) if path != source else target
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    if dest.is_symlink() or (dest.exists() and not dest.is_file()):
                        raise FileExistsError(f"Refusing to overwrite {dest}")
                    backup = None
                    if dest.exists():
                        backup = source.parent / f"previous-{len(published)}"
                        shutil.copy2(dest, backup)
                    path.replace(dest)
                    published.append((dest, backup))
        except BaseException:
            for dest, backup in reversed(published):
                if backup is None:
                    dest.unlink(missing_ok=True)
                else:
                    backup.replace(dest)
            raise
