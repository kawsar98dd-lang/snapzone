import json,pathlib,subprocess,sys,unittest
ROOT=pathlib.Path(__file__).resolve().parents[1]
class ReleaseGateTests(unittest.TestCase):
 def test_production_is_blocked_and_all_original_gates_reported(self):
  p=subprocess.run([sys.executable,str(ROOT/'scripts/release_gate.py')],capture_output=True,text=True)
  self.assertEqual(p.returncode,1);r=json.loads(p.stdout)
  self.assertFalse(r['production_ready']);self.assertFalse(r['live_telegram'])
  self.assertEqual({x['id'] for x in r['gates']},{f'A{i:02}' for i in range(1,13)})
  self.assertTrue(all(x['status']=='BLOCKED' for x in r['gates']))
