"""gdis.py <apk> <dexname> <class descriptor> <method> [grep]: smali-like dump of one method (androguard, one dex only)."""
import sys, zipfile
from androguard.core.dex import DEX
from loguru import logger; logger.remove()
apk, dn, cls, name = sys.argv[1:5]
d = DEX(zipfile.ZipFile(apk).read(dn))
for c in d.get_classes():
    if c.get_name() != cls: continue
    for m in c.get_methods():
        if m.get_name() != name: continue
        print('---', name, m.get_descriptor()); off = 0
        for ins in (m.get_code().get_bc().get_instructions() if m.get_code() else []):
            print(f'  {off:04x} {ins.get_name()} {ins.get_output()}'); off += ins.get_length()
