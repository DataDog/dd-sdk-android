#!/usr/bin/env python3
# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.
"""Builds the flags_perf.py inputs file from ffe-system-test-data/performance-suites.

The output holds the client tokens, so it gets mode 600. Write it outside git.
Ruby converts workflows.yaml, because the macOS Python has no YAML module.
"""

import argparse
import json
import os
import subprocess
from pathlib import Path

TYPES = {"BOOLEAN": "boolean", "STRING": "string", "INTEGER": "integer", "NUMERIC": "double", "JSON": "object"}
PROBE = {"key": "bench-wf-percentage-rollout", "type": "boolean"}


def load_yaml(path):
    out = subprocess.run(
        ["ruby", "-ryaml", "-rjson", "-e", "puts JSON.generate(YAML.load_file(ARGV[0]))", str(path)],
        check=True, capture_output=True, text=True,
    ).stdout
    return json.loads(out)


def load_tokens(path):
    tokens = {}
    for line in Path(path).read_text().splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            tokens[k.strip()] = v.strip().strip('"').strip("'")
    return tokens


def type_flags(ufc_path, per_type):
    flags = json.loads(Path(ufc_path).read_text())
    flags = flags.get("flags", flags)
    out, count = [], {}
    for key in sorted(flags):
        kind = TYPES.get(flags[key].get("variationType"))
        if kind and count.get(kind, 0) < per_type:
            out.append({"key": key, "type": kind})
            count[kind] = count.get(kind, 0) + 1
    return out


def workflows(suite):
    out = []
    for flag in load_yaml(suite / "workflows.yaml")["flags"]:
        ctx = flag["contexts"]
        out.append({
            "name": flag["key"], "key": flag["key"], "type": TYPES[flag["value_type"]],
            "context": ctx["matching"], "expectedVariant": ctx["matching_variant"],
        })
        out.append({
            "name": flag["key"] + ":non_matching", "key": flag["key"], "type": TYPES[flag["value_type"]],
            "context": ctx["non_matching"], "expectedVariant": ctx["non_matching_variant"],
        })
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--suite", required=True, help="path to ffe-system-test-data/performance-suites")
    ap.add_argument("--tokens", default=str(Path.home() / ".config/ffe-bench/client-tokens.env"))
    ap.add_argument("--large-ufc", help="build/large.ufc.json from generate.py")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    suite = Path(args.suite)
    tokens = load_tokens(args.tokens)
    wfs = workflows(suite)
    profiles = {}
    for name, ufc, per_type in [("small", suite / "ufc/small.json", 15), ("large", args.large_ufc, 6)]:
        if ufc is None:
            continue
        first = json.loads((suite / f"contexts/{name}.jsonl").read_text().splitlines()[0])
        profiles[name] = {
            "env": f"bench-{name}",
            "clientToken": tokens[f"BENCH_CLIENT_TOKEN_{name.upper()}"],
            "precomputeEndpoint": "https://preview.ff-cdn.datad0g.com/precompute-assignments",
            "probeFlag": PROBE,
            "baseAttributes": first["attributes"],
            "lookupContext": first,
            "typeFlags": type_flags(ufc, per_type),
            "workflows": wfs,
        }
    out = Path(args.out)
    out.write_text(json.dumps({"profiles": profiles}))
    os.chmod(out, 0o600)
    print(f"wrote {out}: profiles {sorted(profiles)}")


if __name__ == "__main__":
    main()
