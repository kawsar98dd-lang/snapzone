import os,sys,tempfile,unittest
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'worker-engine'))
from worker_engine.personal_auth import LocalVault,AuthError
from worker_engine.personal_status import PersonalMonitor

class Client:
    def __init__(self,identity='12345',owned=True,error=None):self.value=identity;self.owned=owned;self.error=error;self.closed=False;self.targets=[]
    async def identity(self):
        if self.error:raise self.error
        return self.value
    async def owns_target(self,target):self.targets.append(target);return self.owned
    async def close(self):self.closed=True

class PersonalStatusTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.v=LocalVault(self.tmp.name,'test',b'x'*32)
    def make(self,client,target=None):return PersonalMonitor(self.v,lambda session:client,target)
    async def test_missing_and_restart(self):
        c=Client();m=self.make(c);self.assertEqual((await m.check())['state'],'missing');self.assertFalse(c.closed)
        self.v.save('12345','fake-session');v=LocalVault(self.tmp.name,'test',b'x'*32);seen=[]
        def factory(session):seen.append(session);return c
        self.assertEqual(await PersonalMonitor(v,factory).check(),{'state':'verified','target_state':'not_checked'});self.assertEqual(seen,['fake-session']);self.assertTrue(c.closed)
    async def test_owned_target_only(self):
        self.v.save('12345','fake');c=Client(owned=False);m=self.make(c,'-100123456');self.assertEqual((await m.check())['target_state'],'not_confirmed');self.assertEqual(c.targets,['-100123456']);c.owned=True;self.assertEqual((await m.check())['target_state'],'owned')
    async def test_identity_mismatch_quarantines_across_restart(self):
        self.v.save('12345','fake');c=Client(identity='999');self.assertEqual((await self.make(c).check())['state'],'identity_mismatch');self.assertTrue(c.closed);self.assertEqual(c.targets,[]);self.assertEqual((await self.make(Client()).check())['state'],'quarantined');
        with self.assertRaises(AuthError):self.v.load()
        self.v.delete()
        with self.assertRaises(AuthError):self.v.save('12345','fake')
    async def test_unauthorized_quarantine(self):
        self.v.save('12345','fake');c=Client(identity=None);self.assertEqual((await self.make(c).check())['state'],'unauthorized');self.assertTrue(c.closed);self.assertEqual((await self.make(c).check())['state'],'quarantined')
    async def test_provider_cooldown_and_no_private_error(self):
        self.v.save('12345','fake');err=RuntimeError('private diagnostic');err.seconds=60;c=Client(error=err);m=self.make(c);self.assertEqual(await m.check(),{'state':'unavailable','target_state':'not_checked'});self.assertTrue(c.closed);c.closed=False;self.assertEqual((await m.check())['state'],'unavailable');self.assertFalse(c.closed)
    async def test_corrupt_vault_no_connection(self):
        self.v.save('12345','fake');self.v.path.write_text('{}');c=Client();self.assertEqual((await self.make(c).check())['state'],'unavailable');self.assertFalse(c.closed)
    def test_disabled_default_and_target_validation(self):
        with patch.dict(os.environ,{},clear=True):self.assertIsNone(PersonalMonitor.from_env())
        with self.assertRaises(ValueError):self.make(Client(),'https://example.test')
    async def test_vault_rejects_world_readable_and_symlink(self):
        self.v.save('12345','fake');c=Client();self.v.path.chmod(0o644)
        self.assertEqual((await self.make(c).check())['state'],'unavailable');self.assertFalse(c.closed)
        copy=self.v.root/'copy';self.v.path.rename(copy);copy.chmod(0o600);self.v.path.symlink_to(copy)
        self.assertEqual((await self.make(c).check())['state'],'unavailable');self.assertFalse(c.closed)
