"""Validate release-like APK metadata from Android SDK tools; no production approval."""
import argparse, hashlib, json, re
from pathlib import Path

def fingerprint(value):
    value = value.replace(':', '').strip().lower()
    if not re.fullmatch(r'[0-9a-f]{64}', value):
        raise ValueError('Invalid SHA-256 certificate fingerprint')
    return value

def validate(badging, certificates, expected_package, expected_fingerprint):
    package = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    if not package or package.group(1) != expected_package or int(package.group(2)) <= 0:
        raise ValueError('Unexpected package or version')
    if re.search(r'^application-debuggable\b', badging, re.M):
        raise ValueError('Debuggable APK rejected')
    for field, expected in [('sdkVersion', 26), ('targetSdkVersion', 35)]:
        if re.findall(rf"^{field}:'([0-9]+)'[ \t]*$", badging, re.M) != [str(expected)]:
            raise ValueError(f'Unexpected {field}')
    signers = re.findall(r'^Signer #(\d+) certificate SHA-256 digest:[ \t]*([0-9a-fA-F:]+)[ \t]*$', certificates, re.M)
    expected = fingerprint(expected_fingerprint)
    if len(signers) != 1 or signers[0][0] != '1' or fingerprint(signers[0][1]) != expected:
        raise ValueError('Unexpected signer')
    if not re.search(r'^Verified using v2 scheme .*: true[ \t]*$', certificates, re.M):
        raise ValueError('APK v2 signature required')
    return {'package': package.group(1), 'version_code': int(package.group(2)), 'version_name': package.group(3), 'min_sdk': 26, 'target_sdk': 35, 'certificate_sha256': expected, 'debuggable': False}

def main():
    p = argparse.ArgumentParser()
    for name in ('apk', 'badging', 'certificates', 'package', 'fingerprint'):
        p.add_argument('--'+name, required=True)
    a = p.parse_args()
    report = validate(Path(a.badging).read_text(), Path(a.certificates).read_text(), a.package, a.fingerprint)
    with Path(a.apk).open('rb') as f:
        report['apk_sha256'] = hashlib.file_digest(f, 'sha256').hexdigest()
    report['production_acceptance_verified'] = False
    print(json.dumps(report, indent=2))
if __name__ == '__main__': main()
