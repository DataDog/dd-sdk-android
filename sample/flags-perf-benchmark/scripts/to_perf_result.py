#!/usr/bin/env python3
# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.
"""Converts the raw files of flags_perf.py into perf-result JSONL (performance-suites/perf-result.schema.json).

The schema allows no extra fields. The host snapshots, the per-run data and the edge cache headers
go into a `<name>.host.json` file next to each result file.
"""

import argparse
import json
import platform
import statistics
import subprocess
from pathlib import Path

SDK_COMMIT = {"3.17.0": "b12c10b466109157cfc666765f7c19ff27e8a4a3"}
ENDPOINT = "preview.ff-cdn.datad0g.com"


def pct(values, p):
    s = sorted(values)
    return s[min(len(s) - 1, int(round((len(s) - 1) * p)))]


def median(values):
    values = [v for v in values if v is not None]
    return round(max(0.0, statistics.median(values)), 3) if values else None


def host_info(snap):
    return {
        "model": subprocess.run(["sysctl", "-n", "hw.model"], capture_output=True, text=True).stdout.strip(),
        "cpu": snap["cpu"],
        "cores": snap["ncpu"],
        "memory_gb": round(snap["memsize_bytes"] / 2**30, 1),
        "os": f"macOS {platform.mac_ver()[0]}",
    }


def base(raw, sdk_version, measurement, workflow=None, exposure=True):
    dev = raw["device"]
    return {
        "sdk": "android",
        "sdk_version": sdk_version,
        "sdk_commit": SDK_COMMIT.get(sdk_version, "0000000"),
        "host": host_info(raw["host_before"]),
        "runtime": {
            "kind": "emulator",
            "name": f"Android emulator {dev['ro.product.model']} API {dev['ro.build.version.sdk']} "
                    f"{dev['ro.product.cpu.abi']} (AVD flags_e2e_api36, release R8 build)",
            "cpu_limit": float(dev["nproc"]),
            "memory_limit_mb": 4096,
        },
        "network": {"kind": "staging-cdn", "endpoint": ENDPOINT, "rtt_ms": None, "throttle": None},
        "profile": raw["profile"],
        "measurement": measurement,
        "workflow": workflow,
        "exposure_logging": exposure,
        "started_at": raw["started_at"],
        "load_avg_before": round(raw["host_before"]["load_1m"], 2),
        "load_avg_after": round(raw["host_after"]["load_1m"], 2),
    }


def first(run, name):
    return run.get("marks", {}).get("first_ms", {}).get(name)


def first_prefix(run, prefix):
    marks = run.get("marks", {}).get("first_ms", {})
    hits = [v for k, v in marks.items() if k.startswith(prefix) and k.endswith("flags-state-default")]
    return min(hits) if hits else None


def diff(run, a, b):
    va = a(run) if callable(a) else first(run, a)
    vb = b(run) if callable(b) else first(run, b)
    return None if va is None or vb is None else vb - va


def sent(run):
    return first(run, "net_request_sent") or first(run, "net_request_headers_sent")


def startup_phases(runs):
    write_start = lambda r: first_prefix(r, "cache_write_start:")  # noqa: E731
    written = lambda r: first_prefix(r, "cache_written:")  # noqa: E731
    phases = {
        "setup_datadog_initialize": median([r["setup_ms"]["datadog_initialize"] for r in runs]),
        "setup_flags_enable_and_client_build": median(
            [r["setup_ms"]["flags_enable"] + r["setup_ms"]["flags_client_build"] for r in runs]),
        "init_to_request_start": median([diff(r, "init_call", "net_call_start") for r in runs]),
        "dns": median([diff(r, "net_dns_start", "net_dns_end") for r in runs]),
        "tcp_connect": median([diff(r, "net_connect_start", "net_tls_start") for r in runs]),
        "tls": median([diff(r, "net_tls_start", "net_tls_end") for r in runs]),
        "connect_and_tls": median([diff(r, "net_connect_start", "net_tls_end") for r in runs]),
        "request_sent": median([diff(r, "init_call", sent) for r in runs]),
        "server_wait": median([diff(r, sent, "net_response_first_byte") for r in runs]),
        "download": median([diff(r, "net_response_first_byte", "net_response_received") for r in runs]),
        "fetch": median([diff(r, "init_call", "net_response_received") for r in runs]),
        "parse": median([diff(r, "net_response_received", write_start) for r in runs]),
        "store": median([diff(r, write_start, written) for r in runs]),
        "ready_event": median([diff(r, write_start, "provider_ready_returned") for r in runs]),
    }
    return {k: v for k, v in phases.items() if v is not None}


def summary(values, unit):
    return {"n": len(values), "p50": round(pct(values, 0.5), 3), "p90": round(pct(values, 0.9), 3),
            "p99": round(pct(values, 0.99), 3), "unit": unit}


def ok_runs(raw):
    return [r for r in raw["runs"] if "error" not in r and r.get("provider_status") == "READY"]


def cold(raw, version):
    runs = ok_runs(raw)
    rec = base(raw, version, "time_to_ready_cold")
    rec["phases"] = startup_phases(runs)
    rec.update(summary([r["time_to_ready_ms"] for r in runs], "ms"))
    return [rec]


def warm(raw, version):
    runs = ok_runs(raw)
    rec = base(raw, version, "time_to_ready_warm")
    phases = startup_phases(runs)
    phases["first_cached_value_from_init"] = median([first(r, "first_flags_probe_read") for r in runs])
    phases["first_cached_value_from_client_build"] = median(
        [diff(r, lambda x: x["client_build_start_ms"], "first_flags_probe_read") for r in runs])
    phases["refreshed_values"] = median([r["time_to_ready_ms"] for r in runs])
    rec["phases"] = {k: v for k, v in phases.items() if v is not None}
    rec.update(summary([r["time_to_ready_ms"] for r in runs], "ms"))
    return [rec]


def loop_summary(stats):
    us = lambda v: round(v / 1000.0, 4)  # noqa: E731
    return {"n": stats["iterations"], "p50": us(stats["p50"]), "p90": us(stats["p90"]),
            "p99": us(stats["p99"]), "unit": "us"}


def lookups(raw, version):
    lookup, evaluation, skipped = [], [], []
    for exposure_key, exposure in [("exposures_on", True), ("exposures_off", False)]:
        run = raw[exposure_key]
        by_type = {}
        for t in run.get("types", []):
            if not t.get("correct"):
                skipped.append(f"{exposure_key} {t['type']} {t['flag']}: {t['check']}")
                continue
            by_type.setdefault(t["type"], []).append(t)
        # One series per type: the flag with the median p50. The first timed flag also carries JIT warmup.
        for kind in ["boolean", "string", "integer", "double", "object"]:
            flags = sorted(by_type.get(kind, []), key=lambda t: t["openfeature"]["p50"])
            if not flags:
                continue
            rec = base(raw, version, "lookup", exposure=exposure)
            rec["phases"] = {}
            rec.update(loop_summary(flags[(len(flags) - 1) // 2]["openfeature"]))
            lookup.append(rec)
        for wf in run.get("workflows", []):
            if wf["name"].endswith(":non_matching"):
                continue
            if not wf.get("correct"):
                skipped.append(f"{exposure_key} {wf['name']}: {wf['mismatches']}")
                continue
            rec = base(raw, version, "evaluation", workflow=wf["flag"], exposure=exposure)
            rec["phases"] = {"context_switch_ms": round(wf["context_switch_ms"], 3)}
            rec.update(loop_summary(wf["openfeature"]))
            evaluation.append(rec)
    return lookup, evaluation, skipped


def write(out_dir, name, records, raw, extra=None):
    path = out_dir / f"{name}.jsonl"
    path.write_text("".join(json.dumps(r) + "\n" for r in records))
    host = {"host_before": raw["host_before"], "host_after": raw["host_after"], "device": raw["device"]}
    if extra:
        host.update(extra)
    (out_dir / f"{name}.host.json").write_text(json.dumps(host, indent=1))
    print(f"wrote {path} ({len(records)} records)")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--profile", required=True)
    ap.add_argument("--sdk-version", default="3.17.0")
    args = ap.parse_args()
    raw_dir, out_dir = Path(args.raw), Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    p = args.profile
    for m, fn in [("cold", cold), ("warm", warm)]:
        f = raw_dir / f"raw-{p}-{m}.json"
        if f.exists():
            raw = json.loads(f.read_text())
            runs = raw["runs"]
            extra = {"runs": [{k: r.get(k) for k in ["key_kind", "time_to_ready_ms", "provider_status", "error",
                                                     "setup_ms", "process_start_to_activity_create_ms"]}
                              | {"marks": r.get("marks", {}).get("first_ms"),
                                 "info": r.get("marks", {}).get("info")} for r in runs],
                     "failed_runs": len(runs) - len(ok_runs(raw))}
            if m == "cold":
                for kind in ["new", "repeated"]:
                    ttr = [r["time_to_ready_ms"] for r in ok_runs(raw) if r.get("key_kind") == kind]
                    if ttr:
                        extra[f"time_to_ready_{kind}_key_ms"] = summary(ttr, "ms")
            write(out_dir, f"{p}-time_to_ready_{m}", fn(raw, args.sdk_version), raw, extra)
    f = raw_dir / f"raw-{p}-lookup.json"
    if f.exists():
        raw = json.loads(f.read_text())
        lookup, evaluation, skipped = lookups(raw, args.sdk_version)
        flags_client = {k: [{"type": t["type"], "flag": t["flag"], "flags_client": t.get("flags_client"),
                             "openfeature": t.get("openfeature")} for t in raw[k].get("types", [])]
                        for k in ["exposures_on", "exposures_off"]}
        order = ("Per exposure setting, one record per type present in the profile, in this order: boolean, string, "
                 "integer, double, object. Each record is the flag with the median p50 of its type.")
        write(out_dir, f"{p}-lookup", lookup, raw, {"not_timed": skipped, "per_flag": flags_client, "record_order": order})
        wfs = {k: raw[k].get("workflows") for k in ["exposures_on", "exposures_off"]}
        write(out_dir, f"{p}-evaluation", evaluation, raw, {"not_timed": skipped, "workflows": wfs})


if __name__ == "__main__":
    main()
