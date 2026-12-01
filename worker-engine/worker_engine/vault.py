"""Isolated encryption primitive; no authentication secret acquisition."""
import os, json
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

def aad(deployment,account,version=1):
    return json.dumps([deployment,account,version],separators=(',',':')).encode()
def encrypt(key,deployment,account,plaintext):
    if len(key)!=32: raise ValueError('AES-256 key required')
    nonce=os.urandom(12)
    return nonce,AESGCM(key).encrypt(nonce,plaintext,aad(deployment,account))
def decrypt(key,deployment,account,nonce,ciphertext):
    if len(key)!=32: raise ValueError('AES-256 key required')
    return AESGCM(key).decrypt(nonce,ciphertext,aad(deployment,account))

# Versioned authenticated envelope for offline mock tests. No live session import path.
from dataclasses import dataclass
from types import MappingProxyType
import re

@dataclass(frozen=True)
class Envelope:
    key_id: str
    nonce: bytes
    ciphertext: bytes
    version: int = 2

class Keyring:
    def __init__(self, keys, active):
        copied = dict(keys)
        if active not in copied or not copied or any(not isinstance(k,str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}',k) or not isinstance(v,bytes) or len(v)!=32 for k,v in copied.items()):
            raise ValueError('Invalid key configuration')
        if len(set(copied.values()))!=len(copied):
            raise ValueError('Keys must be unique')
        self._keys=MappingProxyType(copied)
        self.active=active
    @staticmethod
    def _context(deployment,account,key_id):
        if not all(isinstance(x,str) and 0<len(x)<=128 for x in (deployment,account)):
            raise ValueError('Invalid context')
        return json.dumps(['autoposter-vault',2,deployment,account,key_id],separators=(',',':')).encode()
    def seal(self,deployment,account,plaintext,*,revoked=False):
        if revoked: raise ValueError('Account revoked')
        if not isinstance(plaintext,bytes) or not 0<len(plaintext)<=65536: raise ValueError('Invalid vault payload')
        n=os.urandom(12)
        return Envelope(self.active,n,AESGCM(self._keys[self.active]).encrypt(n,plaintext,self._context(deployment,account,self.active)))
    def open(self,deployment,account,envelope,*,revoked=False):
        if revoked: raise ValueError('Account revoked')
        if envelope.version!=2 or envelope.key_id not in self._keys or len(envelope.nonce)!=12 or not 16<len(envelope.ciphertext)<=65552: raise ValueError('Invalid vault envelope')
        return AESGCM(self._keys[envelope.key_id]).decrypt(envelope.nonce,envelope.ciphertext,self._context(deployment,account,envelope.key_id))
    def rotate(self,deployment,account,envelope,*,revoked=False):
        plaintext=self.open(deployment,account,envelope,revoked=revoked)
        return self.seal(deployment,account,plaintext,revoked=revoked)
