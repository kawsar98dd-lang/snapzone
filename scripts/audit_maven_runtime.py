"""Query OSV for resolved Maven runtime versions. A failed query is not a clean scan."""
import json
import sys
import urllib.request
from pathlib import Path


def audit(source, destination):
    coordinates = sorted(set(tuple(line.split('\t')) for line in source.read_text().splitlines() if line.strip()))
    if not coordinates or any(len(x) != 2 or not all(x) for x in coordinates):
        raise ValueError('Invalid or empty Maven inventory')
    findings = []
    for offset in range(0, len(coordinates), 100):
        batch = coordinates[offset:offset + 100]
        payload = {'queries': [{'package': {'ecosystem': 'Maven', 'name': name}, 'version': version} for name, version in batch]}
        request = urllib.request.Request('https://api.osv.dev/v1/querybatch', data=json.dumps(payload).encode(), headers={'Content-Type': 'application/json'})
        with urllib.request.urlopen(request, timeout=60) as response:
            result = json.load(response)
        rows = result['results']
        if len(rows) != len(batch):
            raise RuntimeError('Incomplete OSV response')
        for (name, version), row in zip(batch, rows):
            findings.append({'name': name, 'version': version, 'vulnerabilities': row.get('vulns', [])})
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps({'scope': 'resolved Maven runtime dependencies; database coverage is limited', 'results': findings}, indent=2) + '\n')
    count = sum(bool(row['vulnerabilities']) for row in findings)
    print(f'OSV queried {len(findings)} versions; {count} with known advisories')
    return 1 if count else 0


if __name__ == '__main__':
    sys.exit(audit(Path(sys.argv[1]), Path(sys.argv[2])))
