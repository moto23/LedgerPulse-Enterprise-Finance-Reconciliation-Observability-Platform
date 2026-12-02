"""Report current OSV matches for a Maven dependency:list runtime inventory."""

import argparse
import json
from pathlib import Path
from urllib.request import Request, urlopen


def scan(inventory):
    coordinates = set()
    for line in inventory.read_text(encoding="utf-8-sig").splitlines():
        fields = line.strip().split(" -- ", 1)[0].split(":")
        if len(fields) >= 5 and fields[2] == "jar":
            coordinates.add((fields[0] + ":" + fields[1], fields[-2]))
    if not coordinates:
        raise ValueError("Empty runtime inventory")
    entries = sorted(coordinates)
    findings = {}
    for start in range(0, len(entries), 100):
        batch = entries[start:start + 100]
        queries = [{"package": {"name": name, "ecosystem": "Maven"}, "version": version}
                   for name, version in batch]
        request = Request("https://api.osv.dev/v1/querybatch", json.dumps({"queries": queries}).encode(),
                          headers={"Content-Type": "application/json"})
        with urlopen(request, timeout=45) as response:
            results = json.load(response)["results"]
        for (name, version), result in zip(batch, results, strict=True):
            if result.get("vulns"):
                findings[f"{name}:{version}"] = sorted(v["id"] for v in result["vulns"])
    return {"coordinates": len(entries), "flagged": len(findings), "advisories": findings}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inventory", type=Path)
    print(json.dumps(scan(parser.parse_args().inventory), indent=2))
