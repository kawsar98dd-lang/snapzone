"""Write a private one-time Android setup code for an already approved owner lab.

No credential is printed, uploaded or passed as a CLI argument.
Existing TLS trust, invitation lifecycle and server authorization remain mandatory.
"""
import argparse
import hashlib
import os
import re
import ssl
from pathlib import Path
from urllib.parse import urlsplit

def build_code(origin, certificate_pem, invite):
    if len(origin)>250 or not origin.isascii() or any(ord(c)<=32 or c in '|\\' for c in origin):
        raise ValueError('Invalid HTTPS origin')
    u=urlsplit(origin)
    if u.scheme!='https' or not u.hostname or u.username is not None or u.password is not None or u.query or u.fragment or u.path not in ('','/') or (u.port is not None and not 1<=u.port<=65535):
        raise ValueError('Invalid HTTPS origin')
    if not re.fullmatch(r'[A-Za-z0-9_-]{43,128}',invite):
        raise ValueError('Invalid invitation')
    leaf=re.search(r'-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----',certificate_pem,re.S)
    if not leaf:
        raise ValueError('Certificate required')
    pin=hashlib.sha256(ssl.PEM_cert_to_DER_cert(leaf.group())).hexdigest()
    return '|'.join(('AP1',origin.rstrip('/'),pin,invite))

def write_private(path, code):
    fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
    with os.fdopen(fd,'w',encoding='ascii') as out:
        out.write(code+'\n')
        out.flush()
        os.fsync(out.fileno())

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--origin',required=True)
    p.add_argument('--output',required=True,type=Path)
    a=p.parse_args()
    try:
        if os.environ.get('OWNER_PERSONAL_AUTH')!='explicit-owner-test':
            raise ValueError('Owner test is not enabled')
        code=build_code(a.origin,Path(os.environ['OWNER_TLS_CERT']).read_text(),os.environ['OWNER_INVITATION'])
        write_private(a.output,code)
    except (OSError,ValueError,KeyError):
        p.exit(2,'Setup code not created; check owner configuration and private output path.\n')
    print('Private setup code file created. Transfer privately; do not print or share.')

if __name__=='__main__':
    main()
