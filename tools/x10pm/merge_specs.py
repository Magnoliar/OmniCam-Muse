"""merge_specs.py <app> <specs.json>: put specs into assets/symbols.json (replace in place; new ids go after the id they
are inserted near: the first existing id sharing the prefix before '.', else at the end). Keeps the file's formatting."""
import json, sys, os
P = os.path.join(os.path.dirname(__file__), "..", "..", "app/src/main/assets/symbols.json")
app, new = sys.argv[1], json.load(open(sys.argv[2], encoding="utf-8"))
d = json.load(open(P, encoding="utf-8"))
sec = d[app]
for k, v in new.items():
    if k in sec:
        sec[k] = v; continue
    items = list(sec.items()); pref = k.split(".")[0]
    pos = max([i for i, (kk, _) in enumerate(items) if kk.split(".")[0] == pref], default=len(items) - 1)
    items.insert(pos + 1, (k, v)); sec.clear(); sec.update(items)
open(P, "w", encoding="utf-8").write(json.dumps(d, indent=1, ensure_ascii=False))
print("ok", len(sec))
