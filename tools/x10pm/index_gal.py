"""Gallery index for spec replay, third-party packages excluded (full index OOMs on the 7 GB box).
python3 index_gal.py <apk> <out.pkl> [first_dex last_dex]  -- with a dex range writes a partial <out>.partN; merge with --merge.
Same schema as tools/symbols/index_apk.py."""
import sys, zipfile, pickle, re, os, glob
SKIP = ("Landroidx/", "Landroid/support/", "Lkotlin/", "Lkotlinx/", "Lcom/google/", "Lokhttp3/", "Lokio/", "Lio/", "Lorg/",
        "Lcom/bumptech/", "Lcom/tencent/", "Lcom/alibaba/", "Lcom/facebook/", "Lcom/airbnb/", "Lcom/squareup/", "Lretrofit2/",
        "Ljavax/", "Lj$/", "Lcom/caverock/", "Lcom/github/", "Lcom/meicam/", "Lcom/cdv/", "Lcom/baidu/", "Lcom/huawei/",
        "Lcom/amap/", "Lcom/autonavi/", "Lnet/", "Lch/", "Lcom/heytap/nearx/", "Lcom/sensetime/", "Lcom/arcsoft/")
if sys.argv[1] == "--merge":
    out = sys.argv[2]; classes = {}
    for p in sorted(glob.glob(out + ".part*"), key=lambda p: int(p.rsplit("part", 1)[1])):
        for k, v in pickle.load(open(p, "rb")).items(): classes.setdefault(k, v)
    pickle.dump(classes, open(out + ".tmp", "wb"), protocol=4); os.replace(out + ".tmp", out); print("merged", len(classes)); sys.exit()
from androguard.core.dex import DEX
from loguru import logger
logger.remove()
apk, out = sys.argv[1], sys.argv[2]
z = zipfile.ZipFile(apk)
names = sorted([n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)], key=lambda n: int(re.sub(r"\D", "", n) or 1))
a, b = (int(sys.argv[3]), int(sys.argv[4])) if len(sys.argv) > 4 else (1, len(names))
INV = re.compile(r"(L[^;]+;|\[[^-]+)->([^(]+)(\(.*\).*)$")
FLD = re.compile(r"(L[^;]+;)->(\S+) (\S+)$")
INT_RX = re.compile(r"^const(/4|/16|/high16)?$")
for i, dn in enumerate(names, 1):
    if not a <= i <= b or os.path.exists(f"{out}.part{i}"): continue
    classes = {}
    d = DEX(z.read(dn))
    for c in d.get_classes():
        if c.get_name().startswith(SKIP): continue
        cur = {"super": c.get_superclassname() or None, "ifaces": list(c.get_interfaces() or []), "sfields": [], "ifields": [], "methods": [], "dex": dn}
        for f in c.get_fields():
            ent = {"name": f.get_name(), "type": f.get_descriptor(), "access": f.get_access_flags()}
            (cur["sfields"] if f.get_access_flags() & 0x8 else cur["ifields"]).append(ent)
        for m in c.get_methods():
            me = {"name": m.get_name(), "type": m.get_descriptor().replace(" ", ""), "access": m.get_access_flags(),
                  "strings": [], "calls": [], "fields": [], "ints": [], "direct": None}
            code = m.get_code()
            if code:
                for ins in code.get_bc().get_instructions():
                    op = ins.get_name()
                    try:
                        if op.startswith("const-string"): me["strings"].append(ins.get_raw_string())
                        elif op.startswith("invoke-"):
                            mm = INV.search(ins.get_output())
                            if mm: me["calls"].append((mm.group(1), mm.group(2), mm.group(3).replace(" ", "")))
                        elif re.match(r"^[is](get|put)", op):
                            mm = FLD.search(ins.get_output())
                            if mm: me["fields"].append((op, mm.group(1), mm.group(2), mm.group(3)))
                        elif INT_RX.match(op):
                            lit = ins.get_literals()
                            if lit: me["ints"].append(int(lit[-1]))
                    except Exception: pass
            cur["methods"].append(me)
        classes.setdefault(c.get_name(), cur)
    pickle.dump(classes, open(f"{out}.part{i}.tmp", "wb"), protocol=4); os.replace(f"{out}.part{i}.tmp", f"{out}.part{i}")
    print(dn, len(classes), flush=True)
    del d, classes
