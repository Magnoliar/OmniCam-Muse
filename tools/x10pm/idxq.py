"""Query a symbol index: python3 idxq.py <tag> <class java name> [field-or-method name] -- dumps members / field accessors."""
import sys,os,pickle
sys.path.insert(0,os.path.join(os.path.dirname(__file__),'..','symbols'))
os.environ.setdefault('SYMBOLS_WORK','/workspace/work/symidx')
import dx
C=dx.load(sys.argv[1]); d=dx.D(sys.argv[2]); c=C[d]
want=sys.argv[3] if len(sys.argv)>3 else None
print('super',c['super'],'ifaces',c['ifaces'])
for f in c['sfields']+c['ifields']:
    if want and f['name']!=want: continue
    fd=f"{d}->{f['name']}:{f['type']}"
    acc=[]
    for od,oc in C.items():
        for m in oc['methods']:
            for op,o,n,t in m['fields']:
                if f"{o}->{n}:{t}"==fd: acc.append((op,od.split('/')[-1]+'->'+m['name']+m['type']))
    print('F',f['name'],f['type'],sorted(set(acc)) if want or len(acc)<12 else len(acc))
if not want:
    for m in c['methods']: print('M',m['name'],m['type'],m['strings'][:3])
