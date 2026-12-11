#!/usr/bin/env python3
# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.
"""Host driver for the Android Flags performance benchmark.

It installs the release APK on the emulator, starts one benchmark per process launch,
and collects one raw JSON file per measurement. See ../README.md.

The inputs file holds the client tokens. Keep it outside git. The script never prints it.
"""

import argparse
import base64
import json
import os
import platform
import random
import shutil
import subprocess
import sys
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path

PKG = "com.datadog.flagsperf"
ACTIVITY = f"{PKG}/.BenchActivity"
LOCK_DIR = Path("/tmp/ffe-perf-mac.lock")
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
ADB = str(SDK / "platform-tools/adb")
EMULATOR = str(SDK / "emulator/emulator")
APK = Path(__file__).resolve().parent.parent / "app/build/outputs/apk/release/app-release.apk"
DEVICE_DIR = f"/sdcard/Android/data/{PKG}/files"


def sh(*args, check=True, capture=True, timeout=None):
    res = subprocess.run(args, capture_output=capture, text=True, timeout=timeout)
    if check and res.returncode != 0:
        raise RuntimeError(f"command failed ({res.returncode}): {args[0]} {args[1] if len(args) > 1 else ''}\n{res.stderr}")
    return res.stdout


def adb(*args, **kw):
    return sh(ADB, *args, **kw)


# ---------------------------------------------------------------- environment

def host_snapshot():
    snap = {"taken_at": datetime.now(timezone.utc).isoformat()}
    snap["uptime"] = sh("uptime").strip()
    snap["load_1m"] = os.getloadavg()[0]
    brand, ncpu, mem = sh("sysctl", "-n", "machdep.cpu.brand_string", "hw.ncpu", "hw.memsize").strip().splitlines()
    snap.update(cpu=brand, ncpu=int(ncpu), memsize_bytes=int(mem))
    vm = sh("vm_stat")
    page = int(vm.split("page size of ")[1].split(" ")[0])
    pages = {}
    for line in vm.splitlines()[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            try:
                pages[k.strip()] = int(v.strip().rstrip("."))
            except ValueError:
                pass
    snap["free_memory_bytes"] = (pages.get("Pages free", 0) + pages.get("Pages speculative", 0)) * page
    snap["inactive_memory_bytes"] = pages.get("Pages inactive", 0) * page
    snap["power"] = sh("pmset", "-g", "batt").strip().splitlines()[0]
    snap["macos"] = platform.mac_ver()[0]
    return snap


def device_snapshot():
    props = {}
    for key in ["ro.product.model", "ro.build.version.sdk", "ro.product.cpu.abi", "ro.kernel.qemu"]:
        props[key] = adb("shell", "getprop", key).strip()
    props["nproc"] = adb("shell", "nproc").strip()
    props["meminfo_total"] = adb("shell", "grep", "MemTotal", "/proc/meminfo").strip()
    return props


def booted_emulators():
    return [l.split()[0] for l in adb("devices").splitlines()[1:] if l.startswith("emulator-")]


def booted_simulators():
    try:
        out = sh("xcrun", "simctl", "list", "devices", "booted")
    except Exception:  # noqa: BLE001 - no Xcode means no simulators
        return []
    return [l.strip() for l in out.splitlines() if "(Booted)" in l]


def check_fair(max_load):
    sims = booted_simulators()
    emus = booted_emulators()
    if sims:
        raise RuntimeError(f"iOS simulators are booted: {sims}")
    if len(emus) != 1:
        raise RuntimeError(f"expected exactly one emulator, found {emus}")
    if "AC Power" not in sh("pmset", "-g", "batt"):
        raise RuntimeError("Mac is not on AC power")
    while os.getloadavg()[0] >= max_load:
        print(f"load {os.getloadavg()[0]:.2f} >= {max_load}, waiting 30 s", flush=True)
        time.sleep(30)


# ---------------------------------------------------------------- lock

def acquire_lock(wait):
    while True:
        try:
            LOCK_DIR.mkdir()
            (LOCK_DIR / "owner").write_text(f"android-flags pid={os.getpid()} {datetime.now().isoformat()}\n")
            print("lock acquired", flush=True)
            return
        except FileExistsError:
            if not wait:
                raise RuntimeError("lock is held by another session")
            print("lock is held, retry in 60 s", flush=True)
            time.sleep(60)


def release_lock():
    # Mac rule: shut down your own emulator before you release the lock.
    for serial in booted_emulators():
        adb("-s", serial, "emu", "kill", check=False)
    if LOCK_DIR.exists() and (LOCK_DIR / "owner").read_text().startswith(f"android-flags pid={os.getpid()}"):
        shutil.rmtree(LOCK_DIR)
        print("lock released", flush=True)


# ---------------------------------------------------------------- emulator

def boot(avd):
    if booted_emulators():
        raise RuntimeError("an emulator is already running; stop it to cold boot")
    subprocess.Popen(
        [EMULATOR, "-avd", avd, "-no-snapshot", "-no-window", "-no-audio", "-no-boot-anim",
         "-cores", "4", "-memory", "4096", "-gpu", "swiftshader_indirect"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True,
    )
    adb("wait-for-device", timeout=300)
    deadline = time.time() + 300
    while adb("shell", "getprop", "sys.boot_completed", check=False).strip() != "1":
        if time.time() > deadline:
            raise RuntimeError("emulator boot timeout")
        time.sleep(2)
    # Let the post-boot work settle before any timed run.
    time.sleep(60)
    for setting in ["window_animation_scale", "transition_animation_scale", "animator_duration_scale"]:
        adb("shell", "settings", "put", "global", setting, "0")


def install():
    adb("install", "-r", str(APK))


# ---------------------------------------------------------------- one launch

def launch(cfg, clear, timeout=90):
    run_id = cfg["runId"]
    adb("shell", "am", "force-stop", PKG)
    if clear:
        adb("shell", "pm", "clear", PKG)
    payload = base64.b64encode(json.dumps(cfg).encode()).decode()
    adb("shell", "am", "start", "-n", ACTIVITY, "--es", "cfg", payload)
    path = f"{DEVICE_DIR}/{run_id}.json"
    deadline = time.time() + timeout
    while time.time() < deadline:
        out = adb("exec-out", "cat", path, check=False)
        if out.startswith("{"):
            adb("shell", "am", "force-stop", PKG)
            res = json.loads(out)
            adb("shell", "rm", "-f", path, check=False)
            return res
        time.sleep(0.5)
    adb("shell", "am", "force-stop", PKG)
    return {"runId": run_id, "error": "timeout waiting for result"}


def base_cfg(profile, mode, targeting_key, **extra):
    cfg = {
        "runId": uuid.uuid4().hex[:12],
        "mode": mode,
        "clientToken": profile["clientToken"],
        "env": profile["env"],
        "site": profile.get("site", "STAGING"),
        "service": profile.get("service", "ffe-perf-android"),
        "precomputeEndpoint": profile["precomputeEndpoint"],
        "probeFlag": profile["probeFlag"],
        "context": {"targetingKey": targeting_key, "attributes": profile.get("baseAttributes", {})},
    }
    cfg.update(extra)
    return cfg


def scrub(res):
    res.pop("clientToken", None)
    return res


# ---------------------------------------------------------------- measurements

def measure_cold(profile, runs):
    repeated_key = f"perf-android-repeated-{profile['name']}"
    # Untimed run: puts the repeated key into the edge cache before the timed "hit" runs.
    launch(base_cfg(profile, "startup", repeated_key), clear=True)
    out = []
    for i in range(runs):
        new_key = i % 2 == 0
        key = f"perf-android-{uuid.uuid4().hex}" if new_key else repeated_key
        res = scrub(launch(base_cfg(profile, "startup", key), clear=True))
        res["key_kind"] = "new" if new_key else "repeated"
        out.append(res)
        print(f"cold {i + 1}/{runs} {res['key_kind']}: {res.get('time_to_ready_ms', res.get('error'))}", flush=True)
    return out


def measure_warm(profile, runs):
    key = f"perf-android-warm-{profile['name']}"
    launch(base_cfg(profile, "startup", key), clear=True)  # untimed: fills the cache
    out = []
    for i in range(runs):
        res = scrub(launch(base_cfg(profile, "startup", key), clear=False))
        out.append(res)
        first = res.get("marks", {}).get("first_ms", {}).get("first_flags")
        print(f"warm {i + 1}/{runs}: first_flags={first} ready={res.get('time_to_ready_ms', res.get('error'))}", flush=True)
    return out


def measure_lookup(profile, track_exposures, iterations):
    cfg = base_cfg(
        profile, "lookup", f"perf-android-lookup-{profile['name']}",
        trackExposures=track_exposures, iterations=iterations, warmup=min(10_000, iterations),
        typeFlags=profile["typeFlags"], workflows=profile["workflows"],
    )
    cfg["context"] = profile.get("lookupContext", cfg["context"])
    return scrub(launch(cfg, clear=True, timeout=1800))


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--inputs", required=True, help="JSON inputs file with profiles (holds tokens, keep out of git)")
    ap.add_argument("--profiles", default="small,large")
    ap.add_argument("--measurements", default="cold,warm,lookup")
    ap.add_argument("--runs", type=int, default=50)
    ap.add_argument("--iterations", type=int, default=100_000)
    ap.add_argument("--out", required=True)
    ap.add_argument("--avd", default="flags_e2e_api36")
    ap.add_argument("--boot", action="store_true", help="cold boot the AVD after taking the lock")
    ap.add_argument("--no-lock", action="store_true", help="smoke test only: no lock, no fairness checks")
    ap.add_argument("--lock-held", action="store_true",
                    help="the caller holds the lock: do the fairness checks but do not take or release it")
    ap.add_argument("--max-load", type=float, default=6.0)
    args = ap.parse_args()

    inputs = json.loads(Path(args.inputs).read_text())
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    timed = not args.no_lock

    own_lock = timed and not args.lock_held
    if args.lock_held and not LOCK_DIR.exists():
        raise SystemExit("--lock-held, but the lock does not exist")
    if own_lock:
        acquire_lock(wait=True)
    try:
        if args.boot:
            boot(args.avd)
        if timed:
            subprocess.run(["./gradlew", "--stop"], cwd=Path(__file__).resolve().parents[3], capture_output=True)
            check_fair(args.max_load)
        install()
        device = device_snapshot()
        for name in args.profiles.split(","):
            profile = dict(inputs["profiles"][name], name=name)
            for m in args.measurements.split(","):
                before = host_snapshot()
                if timed:
                    check_fair(args.max_load)
                started = datetime.now(timezone.utc).isoformat()
                if m == "cold":
                    data = {"runs": measure_cold(profile, args.runs)}
                elif m == "warm":
                    data = {"runs": measure_warm(profile, args.runs)}
                elif m == "lookup":
                    data = {
                        "exposures_on": measure_lookup(profile, True, args.iterations),
                        "exposures_off": measure_lookup(profile, False, args.iterations),
                    }
                else:
                    raise SystemExit(f"unknown measurement {m}")
                record = {
                    "profile": name, "measurement": m, "started_at": started,
                    "finished_at": datetime.now(timezone.utc).isoformat(),
                    "timed": timed, "runtime": "emulator", "device": device,
                    "host_before": before, "host_after": host_snapshot(), **data,
                }
                path = out_dir / f"raw-{name}-{m}.json"
                path.write_text(json.dumps(record, indent=1))
                print(f"wrote {path}", flush=True)
    finally:
        if own_lock:
            release_lock()


if __name__ == "__main__":
    main()
