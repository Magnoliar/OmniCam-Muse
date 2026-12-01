#!/bin/bash
# Commit (message $1), bundle x10pm-port..x10pm-nat2 and upload the bundle and the nat2 report to Drive.
# Needs Google credentials on the shell call.
set -e
WT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$WT"; git add -A; git diff --cached --quiet || git commit -qm "$1"
git bundle create /workspace/work/re/bundles/nat2.bundle x10pm-port..x10pm-nat2 2>/dev/null
(cd /workspace/work/re/bundles && /workspace/work/re/drive_sync.sh nat2.bundle)
(cd /workspace/work/re/drive && /workspace/work/re/drive_sync.sh report_nat2.md)
git log --oneline -1
