#!/usr/bin/env python3
"""Give this checkout the version of a fork release, or print the next one.

    stamp-version.py next           0.3.4002 when v0.3.4001 is out
    stamp-version.py set 0.3.4002   write it to Cargo.toml and both lockfiles

A release is upstream's X.Y.Z with two digits added to Z: the fork's second
build on upstream 0.3.40 is 0.3.4002, and its first on 0.3.41 is 0.3.4101. That
is newer than the upstream version it contains, and the updaters, which only
take plain X.Y.Z, accept it. Cargo.toml keeps upstream's number in git, so
merging a new upstream version never conflicts on it.
"""

import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
MANIFEST = ROOT / "Cargo.toml"
WORKSPACE_VERSION = re.compile(r'^(version = ")(\d+\.\d+\.\d+)(")$', re.M)


def upstream_version():
    return WORKSPACE_VERSION.search(MANIFEST.read_text())[2]


def next_version():
    base = upstream_version()
    tags = subprocess.run(
        ["git", "ls-remote", "--tags", "--refs", "origin", f"v{base}[0-9][0-9]"],
        cwd=ROOT, check=True, capture_output=True, text=True,
    ).stdout
    used = [int(n) for n in re.findall(rf"refs/tags/v{re.escape(base)}(\d\d)$", tags, re.M)]
    number = max(used, default=0) + 1
    if number > 99:
        sys.exit(f"99 releases on upstream {base} already: merge a newer upstream release")
    return f"{base}{number:02d}"


def set_version(new):
    if not re.fullmatch(r"\d+\.\d+\.\d+", new):
        sys.exit(f"not X.Y.Z: {new}")
    old = upstream_version()
    MANIFEST.write_text(WORKSPACE_VERSION.sub(rf"\g<1>{new}\g<3>", MANIFEST.read_text(), count=1))
    for lock in (ROOT / "Cargo.lock", ROOT / "apps/zgx/Cargo.lock"):
        packages = lock.read_text().split("\n[[package]]\n")
        for i, package in enumerate(packages):
            # Packages from a registry or git have a source; ours don't.
            if "\nsource = " not in package:
                packages[i] = package.replace(f'\nversion = "{old}"\n', f'\nversion = "{new}"\n', 1)
        lock.write_text("\n[[package]]\n".join(packages))


match sys.argv[1:]:
    case ["next"]:
        print(next_version())
    case ["set", version]:
        set_version(version)
    case _:
        sys.exit(__doc__)
