#!/usr/bin/env python3
"""Extract the Markdown body of a specific version section from CHANGELOG.md."""

import re
import sys
from pathlib import Path


def extract(version: str, changelog_path: Path) -> str:
    normalized = version.removeprefix("v").strip()
    if not normalized:
        raise ValueError("Version must not be blank")
    text = changelog_path.read_text(encoding="utf-8")
    pattern = rf"(?ms)^## \[{re.escape(normalized)}\][^\n]*\n(.*?)(?=^## \[|^\[[^\]]+\]:\s|\Z)"
    match = re.search(pattern, text)
    body = match.group(1).strip() if match else ""
    if not body:
        raise ValueError(f"Missing or empty section '## [{normalized}]' in {changelog_path}")
    return body


def main(argv: list[str]) -> int:
    if len(argv) not in (2, 3):
        print(f"Usage: {argv[0]} <version> [changelog_path]", file=sys.stderr)
        return 2
    path = Path(argv[2]) if len(argv) == 3 else Path("CHANGELOG.md")
    try:
        print(extract(argv[1], path))
    except (OSError, ValueError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
