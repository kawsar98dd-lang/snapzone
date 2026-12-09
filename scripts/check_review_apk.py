"""Development-only review APK verification; never grants production acceptance."""
import argparse
import hashlib
import json
import re
from pathlib import Path

def validate(badging, certificates, expected):
    if not re.fullmatch(r'[a-f0-9]{64}', expected):
        raise ValueError('Invalid expected certificate')
    package = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    if not package or package.group(1) != 'com.nativeautoposter.pro.review' or int(package.group(2)) < 23 or not package.group(3).endswith('-review'):
        raise ValueError('Unexpected review package/version')
    if not re.search(r'^application-debuggable\b', badging, re.M):
        raise ValueError('Expected development review build')
    for field, value in [('sdkVersion', 26), ('targetSdkVersion', 35)]:
        if re.findall(rf"^{field}:'([0-9]+)'[ \t]*$", badging, re.M) != [str(value)]:
            raise ValueError('Unexpected '+field)
    signers = re.findall(r'^Signer #(\d+) certificate SHA-256 digest:[ \t]*([a-fA-F0-9:]+)[ \t]*$', certificates, re.M)
    if len(signers) != 1 or signers[0][0] != '1' or signers[0][1].replace(':','').lower() != expected:
        raise ValueError('Unexpected review signer')
    if not re.search(r'^Verified using v2 scheme .*: true[ \t]*$', certificates, re.M):
        raise ValueError('APK v2 signature required')
    return {'package': package.group(1), 'version_code': int(package.group(2)), 'version_name': package.group(3), 'certificate_sha256': expected, 'debuggable': True, 'production_acceptance_verified': False}

def main():
    p = argparse.ArgumentParser()
    for name in ('apk', 'badging', 'certificates', 'fingerprint'):
        p.add_argument('--'+name, required=True)
    a = p.parse_args()
    report = validate(Path(a.badging).read_text(), Path(a.certificates).read_text(), a.fingerprint)
    with Path(a.apk).open('rb') as f:
        report['apk_sha256'] = hashlib.file_digest(f, 'sha256').hexdigest()
    print(json.dumps(report, indent=2))

if __name__ == '__main__':
    main()
