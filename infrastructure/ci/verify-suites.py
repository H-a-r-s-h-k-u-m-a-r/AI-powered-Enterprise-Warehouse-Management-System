"""Fail if an integration suite ran zero tests or skipped required coverage."""
from pathlib import Path
import sys
import xml.etree.ElementTree as xml

reports = {suite.get("name"): suite for report in Path(sys.argv[1]).glob("TEST-*.xml")
           if (suite := xml.parse(report).getroot()) is not None}
required = {
    "com.warehouseos.MasterMigrationUpgradeTest",
    "com.warehouseos.InboundAcceptanceTest",
    "com.warehouseos.operations.ConsoleAcceptanceTest",
}
if required - reports.keys():
    raise SystemExit("Required PostgreSQL or migration suites are missing.")

tests = 0
for name, suite in reports.items():
    tests += int(suite.get("tests", "0"))
    for test in suite.findall("testcase"):
        if test.find("skipped") is not None and "gemini" not in test.get("name", "").lower():
            raise SystemExit(f"Required regression skipped: {name}.{test.get('name')}")

if not tests:
    raise SystemExit("No Java tests executed.")
print(f"{tests} Java test cases reported. Live Gemini checks use the separately authorized sandbox.")
