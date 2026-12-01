"""Offline owner-only license ledger and P-256 issuer. Never enables delivery."""
import argparse, base64, getpass, json, os, pathlib, re, sqlite3, time, uuid
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, utils

SCHEMA='''CREATE TABLE IF NOT EXISTS customers(id TEXT PRIMARY KEY,plan TEXT NOT NULL,expires INTEGER NOT NULL DEFAULT 0,version INTEGER NOT NULL DEFAULT 0,revoked INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS credits(channel TEXT NOT NULL,reference TEXT NOT NULL,customer TEXT NOT NULL REFERENCES customers(id),amount INTEGER NOT NULL,days INTEGER NOT NULL,created INTEGER NOT NULL,PRIMARY KEY(channel,reference));
CREATE TABLE IF NOT EXISTS events(id TEXT PRIMARY KEY,customer TEXT NOT NULL,action TEXT NOT NULL,created INTEGER NOT NULL);'''
def b64(b):return base64.urlsafe_b64encode(b).rstrip(b'=').decode()
def valid(s,pattern):
    if not isinstance(s,str) or not re.fullmatch(pattern,s):raise ValueError('Invalid value')
    return s
def create_private(path,data):
    with os.fdopen(os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'wb') as f:f.write(data)
def generate_key(path,password):
    if len(password)<16:raise ValueError('Use a password of at least 16 characters')
    key=ec.generate_private_key(ec.SECP256R1())
    create_private(path,key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,serialization.BestAvailableEncryption(password)))
    return b64(key.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo))
def load_key(path,password):
    key=serialization.load_pem_private_key(pathlib.Path(path).read_bytes(),password)
    if not isinstance(key,ec.EllipticCurvePrivateKey) or not isinstance(key.curve,ec.SECP256R1):raise ValueError('Wrong key type')
    return key
class Ledger:
    def __init__(self,path):
        if not pathlib.Path(path).exists():
            with os.fdopen(os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'wb'):pass
        self.db=sqlite3.connect(path,isolation_level=None);self.db.execute('PRAGMA foreign_keys=ON');self.db.executescript(SCHEMA)
    def close(self):self.db.close()
    def tx(self,fn):
        self.db.execute('BEGIN IMMEDIATE')
        try:r=fn();self.db.execute('COMMIT');return r
        except BaseException:self.db.execute('ROLLBACK');raise
    def event(self,c,a,t):self.db.execute('INSERT INTO events VALUES(?,?,?,?)',(str(uuid.uuid4()),c,a,t))
    def register(self,c,plan):
        valid(c,r'[a-z][a-z0-9-]{2,30}');valid(plan,r'[a-z0-9_-]{1,32}')
        def op():self.db.execute('INSERT INTO customers(id,plan) VALUES(?,?)',(c,plan));self.event(c,'register',int(time.time()))
        self.tx(op)
    def credit(self,c,channel,reference,amount,days,*,now=None):
        valid(channel,r'[a-z0-9_-]{1,40}');valid(reference,r'[A-Za-z0-9_-]{1,100}')
        if type(amount)!=int or not 1<=amount<=100_000_000 or type(days)!=int or not 1<=days<=366:raise ValueError('Invalid amount/term')
        t=int(time.time()) if now is None else now
        def op():
            row=self.db.execute('SELECT expires,revoked FROM customers WHERE id=?',(c,)).fetchone()
            if not row or row[1]:raise ValueError('Unavailable customer')
            expires=max(t,row[0])+days*86400
            self.db.execute('INSERT INTO credits VALUES(?,?,?,?,?,?)',(channel,reference,c,amount,days,t))
            self.db.execute('UPDATE customers SET expires=? WHERE id=?',(expires,c));self.event(c,'credit',t);return expires
        return self.tx(op)
    def issue(self,c,key,*,now=None):
        t=int(time.time()) if now is None else now
        def op():
            row=self.db.execute('SELECT plan,expires,version,revoked FROM customers WHERE id=?',(c,)).fetchone()
            if not row or row[3] or row[1]<=t:raise ValueError('No active subscription')
            plan,expiry,version,_=row;version+=1
            x=dict(format=1,deployment_id=c,plan=plan,version=version,issued_at=t,expires_at=min(expiry,t+86400),subscription_expires_at=expiry)
            payload=b64(json.dumps(x,sort_keys=True,separators=(',',':')).encode());r,s=utils.decode_dss_signature(key.sign(payload.encode(),ec.ECDSA(hashes.SHA256())))
            token=payload+'.'+b64(r.to_bytes(32,'big')+s.to_bytes(32,'big'))
            self.db.execute('UPDATE customers SET version=? WHERE id=?',(version,c));self.event(c,'issue',t);return token
        return self.tx(op)
    def revoke(self,c):
        def op():
            r=self.db.execute('UPDATE customers SET revoked=1,version=version+1 WHERE id=? AND revoked=0 RETURNING version',(c,)).fetchone()
            if not r:raise ValueError('Unavailable customer')
            self.event(c,'revoke',int(time.time()));return r[0]
        return self.tx(op)
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--db',default='owner-ledger.sqlite');sub=p.add_subparsers(dest='action',required=True)
    k=sub.add_parser('keygen');k.add_argument('key');r=sub.add_parser('register');r.add_argument('customer');r.add_argument('plan');c=sub.add_parser('credit');c.add_argument('customer');c.add_argument('channel');c.add_argument('reference');c.add_argument('amount',type=int);c.add_argument('days',type=int);c.add_argument('--verified',action='store_true',required=True);i=sub.add_parser('issue');i.add_argument('customer');i.add_argument('key');i.add_argument('output');v=sub.add_parser('revoke');v.add_argument('customer')
    a=p.parse_args()
    if a.action=='keygen':
        pw=getpass.getpass('Key password: ');confirm=getpass.getpass('Confirm: ')
        if pw!=confirm:raise SystemExit('Passwords differ')
        print('LICENSE_PUBLIC_KEY='+generate_key(a.key,pw.encode()));return
    ledger=Ledger(a.db)
    try:
        if a.action=='register':ledger.register(a.customer,a.plan)
        elif a.action=='credit':print(ledger.credit(a.customer,a.channel,a.reference,a.amount,a.days))
        elif a.action=='issue':
            key=load_key(a.key,getpass.getpass('Key password: ').encode());create_private(a.output,ledger.issue(a.customer,key).encode())
        elif a.action=='revoke':print(ledger.revoke(a.customer))
    finally:ledger.close()
if __name__=='__main__':main()
