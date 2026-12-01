#!/bin/bash
# checkpoint.sh "<commit message>"  : commit the cfg worktree, refresh the bundle, upload bundle + report to Drive.
# The shell call needs Google credentials (provider google, eevialeading2100@gmail.com) for drive_sync.sh.
set -e
WT=/workspace/work/wt/cfg
cd "$WT"
git add -A
git diff --cached --quiet || git commit -q -m "$1"
mkdir -p /workspace/work/re/bundles
git bundle create /workspace/work/re/bundles/cfg.bundle x10pm-port..x10pm-cfg 2>&1 | tail -1
(cd /workspace/work/re/bundles && /workspace/work/re/drive_sync.sh cfg.bundle)
(cd /workspace/work/re/drive && /workspace/work/re/drive_sync.sh report_cfg.md)
git log --oneline -1
