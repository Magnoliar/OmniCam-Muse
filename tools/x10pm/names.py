"""names.py: per source (sdk jar, camera, gallery index) -> {java class name: set(member names)} pickled to
/workspace/work/symidx/names_<src>.pkl, for checking the hooks' string references (check_refs.py)."""
import sys, pickle, zipfile
OUT = '/workspace/work/symidx/names_%s.pkl'
def J(d): return d[1:-1].replace('/', '.')
src = sys.argv[1]
res = {}
if src == 'sdk':
    from androguard.core.dex import DEX
    from loguru import logger; logger.remove()
    z = zipfile.ZipFile('/workspace/work/dump/x/product/framework/com.oplus.camera.unit.sdk.jar')
    for n in z.namelist():
        if n.endswith('.dex'):
            for c in DEX(z.read(n)).get_classes():
                res[J(c.get_name())] = {'super': J(c.get_superclassname()) if c.get_superclassname() else None,
                    'm': {m.get_name() for m in c.get_methods()}, 'f': {f.get_name() for f in c.get_fields()}}
else:
    C = pickle.load(open('/workspace/work/symidx/idx_new_%s.pkl' % src, 'rb'))
    for d, c in C.items():
        res[J(d)] = {'super': J(c['super']) if c['super'] else None, 'm': {m['name'] for m in c['methods']},
                     'f': {f['name'] for f in c['sfields'] + c['ifields']}}
pickle.dump(res, open(OUT % src, 'wb')); print(src, len(res))
