#!/bin/bash
# Wraps every x86-64 ELF executable in the given directories so it runs on an aarch64 Linux host through qemu-user.
#   foo  ->  foo.x86_64-elf (the real binary) + foo (shell wrapper: qemu-x86_64 -L /usr/x86_64-linux-gnu)
# Symlinks are left alone (clang++ -> clang -> clang-21): the wrapper passes the invoked name as argv[0] (qemu -0),
# so multi-call binaries (clang/clang++, lld/ld.lld, llvm-objcopy/llvm-strip) still see the name they were called by.
# Idempotent. Deps (apt): qemu-user libc6-amd64-cross libstdc++6-amd64-cross.
set -euo pipefail
is_x86_64_elf() {  # ELF magic + e_machine == 0x3e (EM_X86_64)
  [ -f "$1" ] && [ ! -L "$1" ] || return 1
  [ "$(head -c4 "$1" | od -An -tx1 | tr -d ' ')" = "7f454c46" ] || return 1
  [ "$(dd if="$1" bs=1 skip=18 count=2 2>/dev/null | od -An -tx1 | tr -d ' ')" = "3e00" ]
}
n=0
for d in "$@"; do
  for f in "$d"/*; do
    case "$f" in *.x86_64-elf) continue;; esac
    if [ -f "$f.x86_64-elf" ]; then :          # already wrapped: refresh the wrapper
    elif is_x86_64_elf "$f"; then mv "$f" "$f.x86_64-elf"
    else continue; fi
    cat > "$f" <<'W'
#!/bin/sh
self=$(readlink -f "$0")
# clang re-executes itself for -cc1 (/proc/self/exe = the x86-64 ELF, which the host kernel cannot exec without
# binfmt_misc): keep cc1 in-process.
case "${self##*/}" in clang-[0-9]*) case "$1" in -cc1*) ;; *) set -- -fintegrated-cc1 "$@";; esac;; esac
exec qemu-x86_64 -L /usr/x86_64-linux-gnu -0 "$0" "$self.x86_64-elf" "$@"
W
    chmod 755 "$f" "$f.x86_64-elf"; n=$((n+1))
  done
done
echo "wrapped $n binaries"
