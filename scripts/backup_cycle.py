"""One maintenance-window backup cycle: export, audit, replicate and verify.
Does not stop or resume the live deployment, install a timer, or delete old archives.
"""
import argparse, json, os
from cloud_backup import Cloudflare, run_cloud_backup
from replicate_backup import replicate
from verified_backup import read_key, private_directory
import pathlib


def cycle(client, source, replica, deployment, key, *, sleep=None, require_distinct_device=True):
    root=private_directory(source)
    # Validate storage before a costly provider export.
    if not pathlib.Path(replica).is_dir():raise ValueError('Replica mount missing')
    dst=private_directory(replica)
    if root==dst or root in dst.parents or dst in root.parents:raise ValueError('Replica storage overlaps')
    if require_distinct_device and root.stat().st_dev==dst.stat().st_dev:raise ValueError('Replica mount required')
    args={} if sleep is None else {'sleep':sleep}
    result=run_cloud_backup(client,root,deployment,key,require_paused=True,**args)
    # Preserve the original when replication fails; do not claim a successful cycle.
    try:copy=replicate(root,dst,result['backup_id'],deployment,key,require_distinct_device=require_distinct_device)
    except Exception:return {'cycle_complete':False,'backup_id':result['backup_id'],'local_verified':True,'replica_verified':False,'live_restore':False,'error':'REPLICA_FAILED'}
    return {'cycle_complete':True,'backup_id':result['backup_id'],'local_verified':True,'replica_verified':True,'distinct_filesystem':copy['distinct_filesystem'],'live_restore':False,'sha256':copy['sha256']}


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--source',required=True);p.add_argument('--replica',required=True);p.add_argument('--deployment',required=True);p.add_argument('--key',required=True);p.add_argument('--maintenance-window-confirmed',action='store_true',required=True);a=p.parse_args()
    try:
        e=os.environ;client=Cloudflare(e['CF_BACKUP_ACCOUNT_ID'],e['CF_BACKUP_DATABASE_ID'],e['CF_BACKUP_BUCKET'],e['CF_BACKUP_D1_TOKEN'],e['CF_BACKUP_R2_TOKEN'],e['CF_BACKUP_DOWNLOAD_HOST'])
        result=cycle(client,a.source,a.replica,a.deployment,read_key(a.key));print(json.dumps(result,sort_keys=True));return 0 if result['cycle_complete'] else 1
    except Exception:
        print(json.dumps({'cycle_complete':False,'error':'BACKUP_CYCLE_FAILED','live_restore':False}));return 1

if __name__=='__main__':raise SystemExit(main())
