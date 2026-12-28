"""Fail unless every @Test in the given sources ran and passed on the managed device.

Gradle also succeeds when tests are skipped or never started.
"""

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# Class declarations start a line; the annotations and modifiers of a test may precede `fun`.
DECLARATION = re.compile(r"^(?:\w+ )*class (\w+)|@(?:org\.junit\.)?Test\b[^{}]*?\bfun (\w+)", re.MULTILINE)


def declared(sources):
    tests = set()
    for source in sources:
        for path in source.rglob("*.kt") if source.is_dir() else [source]:
            text = path.read_text(encoding="utf-8")
            package = re.search(r"^package (\S+)", text, re.MULTILINE)[1]
            for class_name, test in DECLARATION.findall(text):
                if class_name:
                    current = f"{package}.{class_name}"
                else:
                    tests.add((current, test))
    return tests


def passed(results):
    return {
        (case.get("classname"), case.get("name"))
        for report in results.rglob("TEST-*.xml")
        for case in ET.parse(report).iter("testcase")
        if not any(case.find(tag) is not None for tag in ("failure", "error", "skipped"))
    }


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results", type=Path)
    parser.add_argument("sources", type=Path, nargs="+")
    parser.add_argument("--except", dest="excluded", action="append", default=[], metavar="CLASS")
    options = parser.parse_args(arguments)

    expected = {
        test
        for test in declared(options.sources)
        if test[0].rpartition(".")[2] not in options.excluded
    }
    if not expected:
        sys.exit("::error::No tests found in the sources")
    if missing := expected - passed(options.results):
        names = ", ".join(sorted(f"{cls.rpartition('.')[2]}.{name}" for cls, name in missing))
        sys.exit(f"::error::{len(missing)} of {len(expected)} tests did not run and pass: {names}")
    print(f"All {len(expected)} tests ran and passed")


if __name__ == "__main__":
    main()
