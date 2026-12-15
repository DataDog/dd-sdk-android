#!/usr/bin/env python3
"""Group the symbol sizes of an unstripped .so by Rust crate (like
`cargo bloat --crates`). cargo bloat refuses crates that are also rlibs.

Usage: size-by-crate.py <llvm-nm> <lib.so> [top_n]
"""
import collections
import re
import subprocess
import sys

nm, lib = sys.argv[1], sys.argv[2]
top = int(sys.argv[3]) if len(sys.argv) > 3 else 20
out = subprocess.run([nm, "--print-size", "--size-sort", "-C", lib], capture_output=True, text=True, check=True).stdout

crates = collections.Counter()
symbols = []
for line in out.splitlines():
    parts = line.split(None, 3)
    if len(parts) < 4 or parts[2].lower() not in "tdrbw":
        continue
    size, name = int(parts[1], 16), parts[3]
    symbols.append((size, name))
    # `<T as crate::Trait>::f` -> crate of T; `crate::a::b` -> crate.
    m = re.match(r"^<?(?:&|\*const |\*mut |dyn )?([A-Za-z_][A-Za-z0-9_]*)::", name)
    if m:
        crate = m.group(1)
    elif name.startswith(("aws_lc", "ring_core", "GFp", "p256_", "ecp_nistz", "bn_", "sha256_block", "aes_", "OPENSSL", "BN_", "EC_", "EVP_")):
        crate = "[C/asm crypto]"
    elif name.startswith("Java_"):
        crate = "ddrcverify (JNI)"
    else:
        crate = "[other]"
    crates[crate] += size

total = sum(crates.values())
print(f"symbol bytes: {total} ({total / 1024:.0f} KiB)")
print(f"{'KiB':>8} {'%':>6}  crate")
for crate, size in crates.most_common(top):
    print(f"{size / 1024:8.1f} {100 * size / total:5.1f}%  {crate}")
print()
print("largest symbols:")
for size, name in sorted(symbols, reverse=True)[:top]:
    print(f"{size / 1024:8.1f}  {name[:110]}")
