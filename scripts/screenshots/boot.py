#!/usr/bin/env python3
"""只配置新建的 Actions AVD；真实设备与既有本地虚拟机不进入此流程。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

from capture import load_config, require


def environment():
    return {key: value for key, value in os.environ.items() if key in
            ("PATH", "HOME", "JAVA_HOME", "ANDROID_HOME", "ANDROID_SDK_ROOT", "TMPDIR", "LANG")}


def command(argv, env, timeout=15, input_bytes=None):
    result = subprocess.run(argv, input=input_bytes, env=env, capture_output=True, timeout=timeout)
    require(result.returncode == 0 and len(result.stdout) <= 2 * 1024 * 1024 and len(result.stderr) <= 2 * 1024 * 1024,
            "emulator_command_failed")
    return result.stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--display", required=True)
    parser.add_argument("--image", required=True)
    parser.add_argument("--avdmanager", required=True)
    args = parser.parse_args()
    require(os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("GITHUB_REPOSITORY") == "OnlineMo/MeloX-Watch" and
            os.environ.get("GITHUB_ACTOR_ID") == "143324986", "cloud_owner_only")
    config = load_config(Path(args.config))
    display = next((row for row in config["displays"] if row["id"] == args.display), None)
    require(display is not None, "display_missing")
    require(args.image == "system-images;android-37.0;android-wear-signed;x86_64", "image_invalid")
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve()
    avds = workspace / ".capture-avd"
    require(not avds.exists(), "fresh_avd_required")
    avds.mkdir()
    env = environment()
    env["ANDROID_AVD_HOME"] = str(avds)
    name = "melox-capture"
    command([args.avdmanager, "create", "avd", "--name", name, "--package", args.image,
             "--device", "wearos_large_round" if display["round"] else "pixel_2"], env, 90, b"no\n")
    config_file = avds / (name + ".avd") / "config.ini"
    require(config_file.is_file() and not config_file.is_symlink(), "avd_config_missing")
    settings = dict(line.split("=", 1) for line in config_file.read_text().splitlines() if "=" in line)
    settings.update({"hw.lcd.width": str(display["width"]), "hw.lcd.height": str(display["height"]),
                     "hw.lcd.density": str(display["density"]), "hw.lcd.circular": "yes" if display["round"] else "no",
                     "hw.ramSize": "2048", "hw.cpu.ncore": "2", "hw.camera.back": "none", "hw.camera.front": "none"})
    config_file.write_text("".join(key + "=" + value + "\n" for key, value in sorted(settings.items())))
    adb, emulator = shutil.which("adb", path=env["PATH"]), shutil.which("emulator", path=env["PATH"])
    require(adb and emulator, "emulator_tools_missing")
    log = workspace / ".capture-emulator.private.log"
    with log.open("xb") as stream:
        process = subprocess.Popen([emulator, "-avd", name, "-port", "5554", "-no-window", "-no-audio",
                                    "-no-boot-anim", "-no-snapshot", "-gpu", "swiftshader_indirect", "-memory", "2048"],
                                   env=env, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
    deadline = time.monotonic() + 600
    while time.monotonic() < deadline:
        require(process.poll() is None, "emulator_boot_failed")
        reply = subprocess.run([adb, "-s", "emulator-5554", "shell", "getprop", "sys.boot_completed"],
                               env=env, capture_output=True, timeout=10)
        if reply.returncode == 0 and reply.stdout.strip() == b"1":
            break
        time.sleep(3)
    else:
        process.terminate()
        raise ValueError("emulator_boot_deadline")
    prefix = [adb, "-s", "emulator-5554", "shell"]
    require(command(prefix + ["getprop", "ro.kernel.qemu"], env).strip() == b"1", "emulator_required")
    command(prefix + ["wm", "size", str(display["width"]) + "x" + str(display["height"])], env)
    command(prefix + ["wm", "density", str(display["density"])], env)
    command(prefix + ["settings", "put", "system", "font_scale", str(display["font_scale"])], env)
    command(prefix + ["svc", "power", "stayon", "true"], env)
    command(prefix + ["settings", "put", "system", "screen_off_timeout", "1800000"], env)
    command(prefix + ["input", "keyevent", "WAKEUP"], env)
    actual = command(prefix + ["am", "get-config"], env).decode("utf-8", "strict")
    lines = [line for line in actual.splitlines() if line.startswith("config:")]
    require(len(lines) == 1 and ("-round-" in lines[0]) == display["round"], "window_shape_mismatch")
    result = {"schema": 1, "layout": display["id"], "width": display["width"], "height": display["height"],
              "density": display["density"], "font_scale": display["font_scale"], "round": display["round"],
              "configuration_sha256": hashlib.sha256(actual.encode()).hexdigest(), "environment": "fresh-cloud-avd"}
    (workspace / "capture-environment.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        print('{"status":"failed","error":"cloud_emulator_setup_failed"}')
        raise SystemExit(1) from None
