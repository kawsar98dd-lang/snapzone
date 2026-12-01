import pathlib, sys, tempfile, unittest
ROOT=pathlib.Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'worker-engine'))
from worker_engine.personal_auth import LocalVault, AuthError
from worker_engine.personal_disconnect import disconnect

class FakeLogout:
    def __init__(self,vault,actual='1234',ack=True,fail=False):self.vault=vault;self.actual=actual;self.ack=ack;self.fail=fail;self.logged_out=False;self.closed=False
    async def identity(self):
        assert (self.vault.root/'personal-session.quarantine').exists()
        if self.fail:raise OSError('fake network failure')
        return self.actual
    async def logout(self):self.logged_out=True;return self.ack
    async def close(self):self.closed=True

class DisconnectTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.v=LocalVault(pathlib.Path(self.temp.name)/'vault','owner-test',b'x'*32);self.v.save('1234','fake-session')
    async def test_logout_ack_clears_file_and_blocks_reconnect(self):
        f=FakeLogout(self.v);r=await disconnect(self.v,'1234',lambda s:f);self.assertTrue(r['remote_acknowledged']);self.assertTrue(r['local_session_removed']);self.assertTrue(r['edge_revocation_required']);self.assertTrue(f.closed);self.assertFalse(self.v.path.exists());
        with self.assertRaises(AuthError):self.v.save('1234','new')
    async def test_wrong_configured_identity_never_connects(self):
        r=await disconnect(self.v,'9999',lambda s:self.fail('unexpected connection'));self.assertEqual(r['state'],'identity_mismatch');self.assertTrue(self.v.path.exists())
    async def test_remote_identity_mismatch_never_logs_out(self):
        f=FakeLogout(self.v,actual='9999');r=await disconnect(self.v,'1234',lambda s:f);self.assertEqual(r['state'],'identity_mismatch');self.assertFalse(f.logged_out);self.assertTrue(self.v.path.exists());self.assertTrue(f.closed)
    async def test_network_failure_and_negative_ack_preserve_quarantine(self):
        f=FakeLogout(self.v,fail=True);r=await disconnect(self.v,'1234',lambda s:f);self.assertEqual(r['state'],'manual_review');self.assertTrue(self.v.path.exists());self.assertTrue(r['quarantined']);self.assertTrue(f.closed)
        r=await disconnect(self.v,'1234',lambda s:self.fail('unexpected retry'));self.assertEqual(r['state'],'manual_review')
    async def test_negative_ack(self):
        f=FakeLogout(self.v,ack=False);r=await disconnect(self.v,'1234',lambda s:f);self.assertFalse(r['remote_acknowledged']);self.assertTrue(f.logged_out);self.assertTrue(self.v.path.exists());self.assertTrue((self.v.root/'personal-session.quarantine').exists())
    async def test_already_unauthorized(self):
        f=FakeLogout(self.v,actual=None);r=await disconnect(self.v,'1234',lambda s:f);self.assertEqual(r['state'],'already_unauthorized');self.assertFalse(f.logged_out);self.assertFalse(r['remote_acknowledged']);self.assertFalse(self.v.path.exists())
    async def test_missing_session(self):
        self.v.delete();r=await disconnect(self.v,'1234',lambda s:self.fail('unexpected connection'));self.assertEqual(r['state'],'no_local_session');self.assertTrue((self.v.root/'personal-session.quarantine').exists())
