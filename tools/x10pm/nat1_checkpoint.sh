#!/bin/bash
# nat1_checkpoint.sh "message" : commit the nat1 worktree, refresh the bundle. Drive upload is done separately
# (drive_sync.sh needs Google credentials on the shell call).
set -e
cd /workspace/work/wt/nat1
git add -A
GIT_AUTHOR_NAME=nat1 GIT_AUTHOR_EMAIL=nat1@x10pm.local GIT_COMMITTER_NAME=nat1 GIT_COMMITTER_EMAIL=nat1@x10pm.local \
  git commit -qm "$1" || true
mkdir -p /workspace/work/re/bundles
git bundle create /workspace/work/re/bundles/nat1.bundle x10pm-port..x10pm-nat1
