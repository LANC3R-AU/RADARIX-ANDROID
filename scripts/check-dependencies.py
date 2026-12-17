"""Query public Maven coordinates only. Fail closed on incomplete OSV results."""
import json
import pathlib
import urllib.request

queries = []
for line in pathlib.Path("app/build/runtime.txt").read_text().splitlines():
    name, version = line.rsplit(":", 1)
    queries.append({"package": {"ecosystem": "Maven", "name": name}, "version": version})
if not queries:
    raise SystemExit("Empty release inventory")
issues = []
for start in range(0, len(queries), 100):
    batch = queries[start:start + 100]
    req = urllib.request.Request("https://api.osv.dev/v1/querybatch",
                                 data=json.dumps({"queries": batch}).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as response:
        results = json.load(response)["results"]
    if len(results) != len(batch):
        raise SystemExit("Incomplete OSV response")
    for query, result in zip(batch, results):
        for advisory in result.get("vulns", []):
            issues.append((query["package"]["name"], query["version"], advisory["id"]))
print("Checked", len(queries), "runtime dependencies")
for issue in issues:
    print(*issue)
if issues:
    raise SystemExit("Resolve advisories before release")
