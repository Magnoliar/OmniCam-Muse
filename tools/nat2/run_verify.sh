#!/bin/bash
# Build and run the nat2 hook checks on the host, plus an Android compile of every nat2 file.
set -e
cd "$(dirname "$0")/../.."
W=${NAT2_WORK:-/workspace/work}
clang++ -std=c++17 -O1 -Wall -DNAT2_HOST_DL -I app/src/main/cpp tools/nat2/verify_hooks.cpp -o /tmp/nat2_verify_hooks -ldl
/tmp/nat2_verify_hooks "$W/re/x9" "$W/dump/x/odm/lib64" "$W/dump/x/odm/etc/camera" app/src/main/cpp/ccm_dump_source_x10pm.h
SYSROOT=${NDK_SYSROOT:-$W/tools/ndk-sysroot}
for f in soft_light.cpp raw_dump.cpp ccm_dump.cpp hdrt_dump.cpp capture_dump.cpp pop_path_remap.cpp unlock25mp.cpp face200m.cpp; do
  clang --target=aarch64-linux-android35 --sysroot="$SYSROOT" -std=c++17 -fPIC -O2 -Wall -c app/src/main/cpp/$f -o /tmp/nat2_$f.o
  echo "compiled $f"
done
# OpenCL C syntax check of both ccm_dump programs (clang's OpenCL front end, SPIR target).
for v in ccm_dump_source.h:kCcmDumpSource:QCOM ccm_dump_source_x10pm.h:kCcmDumpSourceX10pm:MTK; do
  IFS=: read -r h n p <<<"$v"
  python3 -c "import sys;s=open('app/src/main/cpp/$h').read();sys.stdout.write(s[s.index('R\"muse_cl(')+10:s.rindex(')muse_cl\"')])" > /tmp/nat2_$n.cl
  clang -cc1 -triple spir64-unknown-unknown -cl-std=CL2.0 -finclude-default-header -cl-ext=+cl_khr_fp16 \
    -DCL_KHR_FP16_ENABLE=1 -DCL_PLATFORM_$p -fsyntax-only -w /tmp/nat2_$n.cl
  echo "OpenCL syntax ok: $h ($p)"
done
