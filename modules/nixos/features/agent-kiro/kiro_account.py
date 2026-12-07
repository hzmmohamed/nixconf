#!/usr/bin/env python3
"""kiro-account: run kiro-cli as one Kiro account.

Usage: kiro-account --home-dir REL [--data-dir REL] -- KIRO_BIN [ARGS...]

Kiro keeps its config in $KIRO_HOME (default ~/.kiro) and its sign-in in
$XDG_DATA_HOME/kiro-cli/data.sqlite3; it has no other knob for the data dir.
A second account therefore needs its own XDG_DATA_HOME, which every command
Kiro runs inherits (direnv's allow list lives there, for one). So --data-dir
is a link farm: one symlink per entry of ~/.local/share except kiro-cli,
refreshed at every start, plus the account's own real kiro-cli/.

Never fails closed: a farm error is reported and KIRO_BIN still runs.
"""
import argparse
import os
import sys
from pathlib import Path

OWN = "kiro-cli"


def sync_farm(share: Path, farm: Path) -> None:
    (farm / OWN).mkdir(parents=True, exist_ok=True)
    wanted = set()
    if share.is_dir():
        me = farm.resolve()
        wanted = {e.name for e in share.iterdir() if e.name != OWN and e.resolve() != me}
    for name in wanted:
        link = farm / name
        target = str(share / name)
        if link.is_symlink():
            if os.readlink(link) == target:
                continue
            link.unlink()
        elif os.path.lexists(link):
            continue  # a real entry: never touch it
        link.symlink_to(target)
    for entry in farm.iterdir():
        if entry.is_symlink() and not entry.exists():
            entry.unlink()


def main(argv: list[str]) -> None:
    if "--" not in argv:
        sys.exit("usage: kiro-account --home-dir REL [--data-dir REL] -- KIRO_BIN [ARGS...]")
    split = argv.index("--")
    parser = argparse.ArgumentParser(prog="kiro-account")
    parser.add_argument("--home-dir", required=True)
    parser.add_argument("--data-dir")
    opts = parser.parse_args(argv[:split])
    cmd = argv[split + 1:]
    if not cmd:
        sys.exit("kiro-account: missing KIRO_BIN")

    home = Path(os.environ["HOME"])
    os.environ["KIRO_HOME"] = str(home / opts.home_dir)
    if opts.data_dir:
        farm = home / opts.data_dir
        share = home / ".local" / "share"
        try:
            sync_farm(share, farm)
        except OSError as e:
            print(f"kiro-account: link farm {farm}: {e}", file=sys.stderr)
        os.environ["XDG_DATA_HOME"] = str(farm)
    os.execvp(cmd[0], cmd)


if __name__ == "__main__":
    main(sys.argv[1:])
