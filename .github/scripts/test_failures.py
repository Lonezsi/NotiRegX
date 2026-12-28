"""Prints each failing unit test as a GitHub ::error:: line.

Gradle only says "exit code 1" in the check-run annotations, and the job log needs a token.
Annotations are public (api.github.com/repos/.../check-runs/<job id>/annotations), so this
makes a red run name the test that failed. Usage: test_failures.py <test-results dir>.
Never fails itself.
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def esc(text, prop=False):
    text = text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return text.replace(":", "%3A").replace(",", "%2C") if prop else text


def main(root):
    files = sorted(Path(root).rglob("*.xml"))
    if not files:
        print("No test results found")
        return
    for f in files:
        try:
            cases = ET.parse(f).getroot().iter("testcase")
        except ET.ParseError:
            continue
        for case in cases:
            for bad in list(case.findall("failure")) + list(case.findall("error")):
                msg = (bad.get("message") or bad.text or "").strip()[:300]
                title = f"{case.get('classname')}.{case.get('name')}"
                print(f"::error title={esc(title, True)}::{esc(msg)}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "app/build/test-results")
