#!/usr/bin/env python3
"""Checks that every text of the desktop app has a translation in each lang/*.txt, and that none is left over."""
import pathlib
import re
import sys

source = pathlib.Path(__file__).parent.parent / "src/app/sumopilot/desktop"
literal = r'"(?:[^"\\]|\\.)*"'
wanted = set()
for file in source.glob("*.java"):
    for call in re.finditer(r'(?<![\w.])t\(\s*(' + literal + r'(?:\s*\+\s*' + literal + r')*)', file.read_text("utf-8")):
        wanted.add("".join(part[1:-1].replace('\\"', '"') for part in re.findall(literal, call[1])))

bad = 0
for file in sorted((source / "lang").glob("*.txt")):
    lines = file.read_text("utf-8").splitlines()
    pairs = dict(zip(lines[::2], lines[1::2]))
    problems = [f"no translation: {text}" for text in wanted - pairs.keys()]
    problems += [f"not used any more: {text}" for text in pairs.keys() - wanted]
    problems += [f"lines out of order at: {a}" for a, b in pairs.items() if a.startswith("= ") or not b.startswith("= ")]
    problems += [f"different {{}} in: {a}" for a, b in pairs.items() if set(re.findall(r"{\d}", a)) != set(re.findall(r"{\d}", b))]
    print(f"{file.name}: {len(pairs)} texts, {len(problems)} problems", *sorted(problems), sep="\n  ")
    bad += len(problems)
sys.exit(bad > 0)
