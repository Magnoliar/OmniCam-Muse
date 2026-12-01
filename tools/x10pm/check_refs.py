"""check_refs.py: string references of the Java hooks (class names, XposedHelpers member names) against the X10PM
stock code: camera unit SDK jar + camera 7.013.60 + gallery (names_*.pkl from names.py). Prints what is missing."""
import re, os, sys, pickle, glob
ROOT = os.path.join(os.path.dirname(__file__), '..', '..', 'app/src/main/java')
U = {}
for s in ('sdk', 'cam', 'gal'):
    for k, v in pickle.load(open('/workspace/work/symidx/names_%s.pkl' % s, 'rb')).items():
        if k in U: U[k]['m'] |= v['m']; U[k]['f'] |= v['f']
        else: U[k] = v
ALLF = set(); ALLM = set()
for v in U.values(): ALLF |= v['f']; ALLM |= v['m']
def members(c, kind):
    out = set(); seen = 0
    while c in U and seen < 30: out |= U[c][kind]; c = U[c]['super']; seen += 1
    return out
CLS = re.compile(r'^(com\.(oplus|coloros|heytap|oppo)\.[\w.$]+)$')
for path in sorted(glob.glob(ROOT + '/**/*.java', recursive=True)):
    src = open(path, encoding='utf-8').read()
    consts = dict(re.findall(r'static final String (\w+)\s*=\s*"([^"]*)"\s*;', src))
    def expr(e):
        e = e.strip(); parts = [p.strip() for p in e.split('+')]; out = ''
        for p in parts:
            if p.startswith('"') and p.endswith('"'): out += p[1:-1]
            elif p in consts: out += consts[p]
            else: return None
        return out
    rel = os.path.relpath(path, ROOT)
    vars_ = {}
    for m in re.finditer(r'(\w+)\s*=\s*XposedHelpers\.findClass\(([^,]+),', src):
        n = expr(m.group(2)); 
        if n: vars_[m.group(1)] = n
    # class literals
    for m in re.finditer(r'findClass\(([^,]+),|findAndHookMethod\(([^,]+),|findAndHookConstructor\(([^,]+),|getStaticObjectField\(XposedHelpers\.findClass\(([^,]+),', src):
        e = next(g for g in m.groups() if g)
        n = expr(e)
        if n and CLS.match(n) and n not in U: print(f'{rel}: class missing {n}')
    # members with a resolvable class
    for m in re.finditer(r'(findAndHookMethod|hookAllMethods|getStaticObjectField|setStaticObjectField|callStaticMethod|findMethodExact|findField|findMethodBestMatch)\(\s*(XposedHelpers\.findClass\(([^,]+),[^)]*\)|[^,()]+)\s*,\s*(?:(?:classLoader|\w*[Ll]oader\w*|null)\s*,\s*)?"(\w+)"', src):
        fn, clsexpr, inner, name = m.groups()
        cname = expr(inner) if inner else (vars_.get(clsexpr.strip()) or expr(clsexpr))
        if not cname or not CLS.match(cname) or cname not in U: continue
        kind = 'f' if 'Field' in fn else 'm'
        if name not in members(cname, kind) and name not in members(cname, 'm' if kind == 'f' else 'f'):
            print(f'{rel}: {cname}.{name} missing ({fn})')
    # instance members by name only
    for m in re.finditer(r'(getObjectField|setObjectField|getIntField|setIntField|getBooleanField|setBooleanField|getFloatField|setFloatField|getLongField|callMethod)\([^,]+,\s*"(\w+)"', src):
        fn, name = m.groups()
        pool = ALLM if fn == 'callMethod' else ALLF
        if name not in pool: print(f'{rel}: {name} not found anywhere ({fn})')
