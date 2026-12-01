"""sdkq.py <class-substring> [member-substring...]: list methods/fields of classes in the X10PM stock
com.oplus.camera.unit.sdk.jar (product/framework) matching the substrings."""
import sys, zipfile
from androguard.core.dex import DEX
from loguru import logger; logger.remove()
JAR = '/workspace/work/dump/x/product/framework/com.oplus.camera.unit.sdk.jar'
z = zipfile.ZipFile(JAR)
cls, mem = sys.argv[1], sys.argv[2:]
for n in z.namelist():
    if not n.endswith('.dex'): continue
    for c in DEX(z.read(n)).get_classes():
        if not c.get_name().endswith(cls): continue
        print(c.get_name())
        for f in c.get_fields():
            if not mem or any(m in f.get_name() for m in mem): print('  F', f.get_name(), f.get_descriptor())
        for m in c.get_methods():
            if not mem or any(x in m.get_name() for x in mem): print('  M', m.get_name(), m.get_descriptor().replace(' ', ''))
