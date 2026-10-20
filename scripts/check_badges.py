#!/usr/bin/env python3
"""Fail if the README's measured claims have drifted from what the build produced.

The badges in this README are static shields rather than a live badge service, which is a
deliberate trade: a live badge needs a gist, a token and a third party that can go down. The cost
of a static badge is that it rots silently, and a coverage number nobody checks is worth nothing.
This script is the other half of that trade. CI recomputes every figure from the JaCoCo CSV, the
PIT XML and the surefire XML, and fails the build if the README disagrees.

Same principle as the golden digests in §9: a claim that is not checked is not a claim.

    python scripts/check_badges.py                  # check everything the reports can measure
    python scripts/check_badges.py --fix            # rewrite the numbers after a deliberate change
    python scripts/check_badges.py --only mutation  # only the claims whose label matches

`--only` exists because CI measures these figures in two different jobs: the integration job has
the coverage reports and the whole test run, the mutation job has the PIT report and only the
domain's tests. Each job checks what it is actually in a position to measure.
"""

from __future__ import annotations

import glob
import re
import sys
import xml.etree.ElementTree as ElementTree
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
README = ROOT / "README.md"


# --- measuring the build -------------------------------------------------------------------------

def line_coverage(csv_path: Path) -> str | None:
    """JaCoCo writes one row per class; the module ratio is what the coverage gate checks."""
    if not csv_path.is_file():
        return None
    missed = covered = 0
    with csv_path.open(encoding="utf-8") as handle:
        header = handle.readline().rstrip("\n").split(",")
        missed_at, covered_at = header.index("LINE_MISSED"), header.index("LINE_COVERED")
        for line in handle:
            columns = line.rstrip("\n").split(",")
            missed += int(columns[missed_at])
            covered += int(columns[covered_at])
    total = missed + covered
    return f"{covered * 100 / total:.1f}" if total else None


class ReportUnreadable(Exception):
    """A report exists but cannot be parsed — usually a run still writing it."""


def mutation_score(xml_path: Path) -> str | None:
    """KILLED and TIMED_OUT both count as detected, as PIT's own report does."""
    if not xml_path.is_file():
        return None
    try:
        root = ElementTree.parse(xml_path).getroot()
    except ElementTree.ParseError as cause:
        # A half-written report is a run in progress, not a passing check. Saying so beats both a
        # traceback and a silent skip that would let the mutation badge rot unnoticed.
        raise ReportUnreadable(f"{xml_path} is incomplete ({cause}); is PIT still running?") from cause
    detected = total = 0
    for mutation in root.iter("mutation"):
        total += 1
        if mutation.get("status") in ("KILLED", "TIMED_OUT"):
            detected += 1
    return f"{detected * 100 / total:.0f}" if total else None


def test_count(module: str = "*") -> str | None:
    """Surefire's XML is the only honest source: it is what actually ran."""
    total = 0
    found = False
    for path in glob.glob(str(ROOT / module / "target" / "surefire-reports" / "TEST-*.xml")):
        try:
            root = ElementTree.parse(path).getroot()
        except ElementTree.ParseError:
            continue
        found = True
        total += int(root.get("tests") or 0)
    return str(total) if found and total else None


# --- comparing against the README ------------------------------------------------------------------

@dataclass(frozen=True)
class Claim:
    """
    One number in the README, located by a regex whose group 1 is the number itself.

    `tolerance` exists for figures that are not bit-reproducible across machines. A PIT run is the
    honest example: mutants that time out on a slow shared runner are scored differently from the
    same mutants on a fast laptop, so demanding an exact match there fails the build for a reason
    that has nothing to do with the code.
    """

    label: str
    pattern: str
    measured: str | None
    tolerance: float = 0.0


def check(claims: list[Claim], fix: bool) -> int:
    """
    The gate is deliberately one-directional: it fails when the README claims **more** than the
    build delivered, and merely reports when it claims less.

    An overstatement is the thing worth stopping — a README asserting 95% coverage over an 80%
    build is a false claim, and this exists to make that impossible to merge. An understatement is
    only out of date: the build got better and nobody re-ran `--fix`. Failing CI for that would
    mean every change that adds a test or improves coverage breaks the build until the README
    catches up, which trains people to stop reading the failure.
    """
    text = README.read_text(encoding="utf-8")
    failures = 0

    for claim in claims:
        if claim.measured is None:
            print(f"  skip {claim.label:<26} no report yet; run the build that produces it")
            continue

        match = re.search(claim.pattern, text)
        if match is None:
            print(f"  FAIL {claim.label:<26} no claim in the README matching /{claim.pattern}/")
            failures += 1
            continue

        stated = match.group(1)

        if stated == claim.measured:
            print(f"  ok   {claim.label:<26} {claim.measured}")
            continue

        if fix:
            # Rewrite only the digits inside this match, never elsewhere in the file.
            start, end = match.span(1)
            text = text[:start] + claim.measured + text[end:]
            print(f"  fixed {claim.label:<25} {stated} -> {claim.measured}")
            continue

        overstated = float(stated) - float(claim.measured)
        if overstated > claim.tolerance:
            print(
                f"  FAIL {claim.label:<26} README claims {stated}, build measured "
                f"{claim.measured} — the README overstates the build"
            )
            failures += 1
        else:
            print(
                f"  stale {claim.label:<25} README says {stated}, build measured "
                f"{claim.measured} — understated, run --fix when convenient"
            )

    if fix:
        README.write_text(text, encoding="utf-8")
    return failures


def main() -> int:
    arguments = sys.argv[1:]
    fix = "--fix" in arguments
    only = None
    if "--only" in arguments:
        index = arguments.index("--only")
        if index + 1 >= len(arguments):
            print("--only needs a label substring, e.g. --only mutation", file=sys.stderr)
            return 2
        only = arguments[index + 1]

    try:
        domain = line_coverage(ROOT / "sovereign-domain/target/site/jacoco/jacoco.csv")
        app = line_coverage(ROOT / "sovereign-app/target/site/jacoco/jacoco.csv")
        mutation = mutation_score(ROOT / "sovereign-domain/target/pit-reports/mutations.xml")
        tests = test_count()
    except ReportUnreadable as cause:
        print(f"\n{cause}", file=sys.stderr)
        return 2
    domain_tests = test_count("sovereign-domain")

    claims = [
        # The badge block. Each is found by its own label, so reordering the badges is harmless.
        # Line coverage is not bit-reproducible across machines either: a different JDK patch,
        # a connection-error path taken on a slower box, a branch that only runs when a
        # container is cold. CI measured app coverage 0.1 below a laptop and failed the build
        # over it, which is noise wearing the costume of a false claim.
        Claim("badge: domain coverage", r"domain%20line%20coverage-([0-9.]+)%25", domain, 0.5),
        Claim("badge: app coverage", r"app%20line%20coverage-([0-9.]+)%25", app, 0.5),
        # PIT's score moves with machine speed, so it gets room; the others are reproducible.
        Claim("badge: mutation score", r"domain%20mutation%20score-([0-9.]+)%25", mutation, 3.0),
        Claim("badge: test count", r"badge/tests-([0-9]+)-", tests),
        # The same figures repeated in prose, where they rot just as easily.
        Claim("prose: mutation score", r"\*\*([0-9.]+)% mutation score on the domain\.?\*\*", mutation, 3.0),
        Claim("prose: domain coverage", r"domain, actual ([0-9.]+)%", domain, 0.5),
        Claim("prose: app coverage", r"app, actual ([0-9.]+)%", app, 0.5),
        Claim("prose: domain test count", r"([0-9]+) domain tests and property checks", domain_tests),
    ]

    if only is not None:
        claims = [claim for claim in claims if only in claim.label]
        if not claims:
            print(f"no claim's label contains {only!r}", file=sys.stderr)
            return 2

    print("\nChecking the README's measured claims against the build")
    failures = check(claims, fix)

    if failures and not fix:
        print(
            f"\n{failures} claim(s) overstate the build. Review the real numbers, then re-run"
            " with --fix.",
            file=sys.stderr,
        )
        return 1

    print("\nNo claim in the README overstates the build.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
