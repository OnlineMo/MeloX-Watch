#!/usr/bin/env python3
"""校验截图场景；只在 Actions 的临时模拟器中采集精确 APK 的页面证据。"""

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import stat
import struct
import subprocess
import sys
import threading
import time
import uuid
import xml.etree.ElementTree as ET
import zipfile
import zlib


PACKAGE = "io.github.onlinemo.meloxwatch.dev"
ACTIVITY = PACKAGE + "/io.github.onlinemo.meloxwatch.ui.MainActivity"
MAX_CONFIG = 128 * 1024
MAX_APK = 128 * 1024 * 1024
MAX_XML = 2 * 1024 * 1024
MAX_PNG = 4 * 1024 * 1024
CAPTURE_SECONDS = 360
UI_XML = "/sdcard/meloxwatch-scenes.xml"
ID = re.compile(r"[a-z0-9]+(?:-[a-z0-9]+)*")
BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
ROLE_LABELS = {
    "back": ["Back", "Back to home", "返回", "返回首页"],
    "open_menu": ["Open menu", "打开菜单"],
    "no_crown": ["No crown", "无表冠"],
    "music": ["Music", "Music menu", "音乐", "音乐菜单"],
    "playback": ["Playback", "播放"],
    "library": ["Library", "资料库"],
    "local_music": ["Local music", "本地音乐"],
    "settings": ["Settings", "设置"],
    "all_songs": ["All songs", "全部歌曲", "所有歌曲"],
}


class SceneError(Exception):
    """错误码不包含路径、设备标识、原始 XML 或子进程输出。"""


def require(condition, code):
    if not condition:
        raise SceneError(code)


def closed(value, keys):
    require(type(value) is dict and set(value) == set(keys), "config_keys_invalid")


def text_value(value, limit):
    require(type(value) is str and 0 < len(value) <= limit and value.strip(), "config_text_invalid")
    require(not any(ord(char) < 32 or ord(char) == 127 or 0xD800 <= ord(char) <= 0xDFFF
                    for char in value), "config_text_invalid")


def identifier(value):
    require(type(value) is str and len(value) <= 48 and ID.fullmatch(value), "config_id_invalid")


def number(value, low, high, integer=False):
    valid_type = type(value) is int if integer else type(value) in (int, float)
    require(valid_type, "config_number_invalid")
    require(math.isfinite(value) and low <= value <= high, "config_number_invalid")


def labels(value):
    values = [value] if type(value) is str else value
    require(type(values) is list and 1 <= len(values) <= 4, "config_label_invalid")
    for label in values:
        text_value(label, 160)
    require(len(set(values)) == len(values), "config_label_invalid")
    return values


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "config_duplicate_key")
        result[key] = value
    return result


def reject_constant(value):
    raise SceneError("config_number_invalid")


def regular_file(path, maximum):
    require(not path.is_symlink(), "input_not_regular")
    details = path.stat()
    require(stat.S_ISREG(details.st_mode) and 0 < details.st_size <= maximum, "input_size_invalid")
    return details


def load_config(path):
    regular_file(path, MAX_CONFIG)
    with path.open("rb") as stream:
        raw = stream.read(MAX_CONFIG + 1)
    require(len(raw) <= MAX_CONFIG, "config_size_invalid")
    try:
        config = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_object, parse_constant=reject_constant)
    except (UnicodeError, ValueError, RecursionError):
        raise SceneError("config_json_invalid") from None
    closed(config, ("schema", "displays", "scenes"))
    require(type(config["schema"]) is int and config["schema"] == 1, "config_schema_invalid")
    displays, scenes = config["displays"], config["scenes"]
    require(type(displays) is list and 1 <= len(displays) <= 3, "config_displays_invalid")
    require(type(scenes) is list and 1 <= len(scenes) <= 24, "config_scenes_invalid")
    for display in displays:
        closed(display, ("id", "name", "width", "height", "density", "font_scale", "round"))
        identifier(display["id"])
        text_value(display["name"], 80)
        number(display["width"], 160, 1280, True)
        number(display["height"], 160, 1280, True)
        number(display["density"], 120, 640, True)
        number(display["font_scale"], 0.75, 2)
        require(type(display["round"]) is bool, "config_round_invalid")
        require(not display["round"] or display["width"] == display["height"], "config_round_invalid")
    for scene in scenes:
        closed(scene, ("id", "title", "group", "steps", "expect"))
        identifier(scene["id"])
        identifier(scene["group"])
        text_value(scene["title"], 100)
        require(type(scene["steps"]) is list and len(scene["steps"]) <= 24, "config_steps_invalid")
        require(type(scene["expect"]) is list and 1 <= len(scene["expect"]) <= 8, "config_expect_invalid")
        for expected in scene["expect"]:
            labels(expected)
        for step in scene["steps"]:
            require(type(step) is dict, "config_step_invalid")
            action = step.get("action")
            if action in ("tap_label", "wait_label", "optional_label"):
                closed(step, ("action", "label"))
                labels(step["label"])
            elif action == "tap":
                closed(step, ("action", "x", "y"))
                number(step["x"], 0, 1)
                number(step["y"], 0, 1)
            elif action == "swipe":
                closed(step, ("action", "x1", "y1", "x2", "y2", "duration_ms"))
                for key in ("x1", "y1", "x2", "y2"):
                    number(step[key], 0, 1)
                number(step["duration_ms"], 300, 2000, True)
            elif action == "back":
                closed(step, ("action",))
            else:
                raise SceneError("config_action_invalid")
    scene_ids = {scene["id"] for scene in scenes}
    require(len(scene_ids) == len(scenes), "config_id_duplicate")
    require(len({display["id"] for display in displays}) == len(displays), "config_id_duplicate")
    require(not scene_ids.intersection(scene["group"] for scene in scenes), "config_id_ambiguous")
    return config


def select_scenes(config, only):
    selected = {part for value in (only or []) for part in value.split()}
    known = {scene[key] for scene in config["scenes"] for key in ("id", "group")}
    require(selected <= known, "selection_unknown")
    return [scene for scene in config["scenes"]
            if not selected or scene["id"] in selected or scene["group"] in selected]


def plan(config, scenes):
    require(len(scenes) * len(config["displays"]) * 2 <= 96, "plan_image_limit")
    scene_ids = [scene["id"] for scene in scenes]
    return {"schema": 1, "package": PACKAGE, "scenes": scene_ids,
            "groups": sorted({scene["group"] for scene in config["scenes"]}),
            "matrix": {"include": [dict(display=display["id"],
                **{key: value for key, value in display.items() if key != "id"},
                scenes=",".join(scene_ids)) for display in config["displays"]]}}


def manifest_package(raw):
    """只读二进制清单中的包标识；证书和完整产物身份由采集器独立核验。"""
    require(len(raw) >= 8 and struct.unpack_from("<HHI", raw) == (3, 8, len(raw)), "apk_manifest_invalid")
    strings, offset = [], 8
    while offset < len(raw):
        require(offset + 8 <= len(raw), "apk_manifest_invalid")
        kind, header, size = struct.unpack_from("<HHI", raw, offset)
        require(8 <= header <= size and offset + size <= len(raw), "apk_manifest_invalid")
        if kind == 1:
            require(header >= 28, "apk_manifest_invalid")
            count, _, flags, start, _ = struct.unpack_from("<IIIII", raw, offset + 8)
            require(count <= 8192 and header + count * 4 <= size, "apk_manifest_invalid")
            strings = []
            for index in range(count):
                position = offset + start + struct.unpack_from("<I", raw, offset + header + index * 4)[0]
                require(offset + header <= position < offset + size, "apk_manifest_invalid")
                def length(at, utf8):
                    require(at + (1 if utf8 else 2) <= offset + size, "apk_manifest_invalid")
                    first = raw[at] if utf8 else struct.unpack_from("<H", raw, at)[0]
                    bit, unit = (0x80, 1) if utf8 else (0x8000, 2)
                    if first & bit:
                        require(at + unit * 2 <= offset + size, "apk_manifest_invalid")
                        second = raw[at + unit] if utf8 else struct.unpack_from("<H", raw, at + unit)[0]
                        return ((first & (bit - 1)) << (7 if utf8 else 16)) | second, at + unit * 2
                    return first, at + unit
                utf8 = bool(flags & 0x100)
                units, position = length(position, utf8)
                if utf8:
                    units, position = length(position, True)
                length_bytes = units if utf8 else units * 2
                require(length_bytes <= 16384 and position + length_bytes + (1 if utf8 else 2) <= offset + size,
                        "apk_manifest_invalid")
                strings.append(raw[position:position + length_bytes].decode("utf-8" if utf8 else "utf-16-le"))
        elif kind == 0x102:
            require(header == 16 and size >= 36 and strings, "apk_manifest_invalid")
            name = struct.unpack_from("<I", raw, offset + 20)[0]
            require(name < len(strings), "apk_manifest_invalid")
            if strings[name] == "manifest":
                start, width, count = struct.unpack_from("<HHH", raw, offset + 24)
                require(width >= 20 and count <= 64 and 16 + start + width * count <= size, "apk_manifest_invalid")
                package = None
                for index in range(count):
                    position = offset + 16 + start + width * index
                    namespace, attribute, value = struct.unpack_from("<III", raw, position)
                    require(attribute < len(strings), "apk_manifest_invalid")
                    if namespace == 0xFFFFFFFF and strings[attribute] == "package":
                        require(package is None, "apk_package_invalid")
                        value_size, reserved, value_type, data = struct.unpack_from("<HBBI", raw, position + 12)
                        require(value_size == 8 and reserved == 0 and value_type == 3 and data < len(strings),
                                "apk_manifest_invalid")
                        require(value == 0xFFFFFFFF or value < len(strings) and strings[value] == strings[data],
                                "apk_package_invalid")
                        package = strings[data]
                require(package is not None, "apk_package_invalid")
                return package
        offset += size
    raise SceneError("apk_manifest_invalid")


def verify_apk(path, expected, deadline=None):
    before = regular_file(path, MAX_APK)
    digest, total = hashlib.sha256(), 0
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            total += len(chunk)
            require(total <= MAX_APK, "apk_size_invalid")
            require(deadline is None or time.monotonic() < deadline, "capture_timeout")
            digest.update(chunk)
    require(digest.hexdigest() == expected, "apk_hash_invalid")
    with zipfile.ZipFile(path) as archive:
        require(len(archive.infolist()) <= 100000, "apk_entry_limit")
        entries = [entry for entry in archive.infolist() if entry.filename == "AndroidManifest.xml"]
        require(len(entries) == 1 and 0 < entries[0].file_size <= 256 * 1024, "apk_manifest_invalid")
        require(manifest_package(archive.read(entries[0])) == PACKAGE, "apk_package_invalid")
    after = regular_file(path, MAX_APK)
    require((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) ==
            (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns), "apk_changed")
    require(deadline is None or time.monotonic() < deadline, "capture_timeout")


def workspace_path(root, path):
    target = path if path.is_absolute() else root / path
    require(".." not in target.parts and target.resolve().is_relative_to(root), "output_path_invalid")
    current = root
    for part in target.relative_to(root).parts:
        current = current / part
        require(not current.is_symlink(), "output_link_invalid")
    return target


def open_directory(root, path, create=False):
    directory = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        for part in path.relative_to(root).parts:
            if create:
                try:
                    os.mkdir(part, dir_fd=directory)
                except FileExistsError:
                    pass
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory)
            os.close(directory)
            directory = child
        return directory
    except Exception:
        os.close(directory)
        raise


def make_directory(root, path):
    path = workspace_path(root, path)
    os.close(open_directory(root, path, create=True))
    return path


def atomic_write(root, path, data):
    path = workspace_path(root, path)
    directory = open_directory(root, path.parent)
    temporary = ".scene-" + uuid.uuid4().hex
    try:
        descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                             0o600, dir_fd=directory)
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        # 同目录硬链接原子发布且拒绝覆盖；目录描述符不会跟随被替换的链接。
        os.link(temporary, path.name, src_dir_fd=directory, dst_dir_fd=directory, follow_symlinks=False)
        os.fsync(directory)
    finally:
        try:
            os.unlink(temporary, dir_fd=directory)
        except FileNotFoundError:
            pass
        os.close(directory)


def discard_png(root, path):
    directory = open_directory(root, path.parent)
    try:
        try:
            os.unlink(path.name, dir_fd=directory)
        except FileNotFoundError:
            pass
    finally:
        os.close(directory)


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8")


class Adb:
    def __init__(self, serial, deadline):
        require(os.environ.get("GITHUB_ACTIONS") == "true", "capture_cloud_only")
        require(os.name == "posix", "capture_platform_invalid")
        require(re.fullmatch(r"emulator-[0-9]{1,6}", serial), "capture_emulator_only")
        # 仅传运行工具所需环境，云端 token 和自定义 ADB 远端设置均不进入子进程。
        allowed = {"PATH", "HOME", "USERPROFILE", "SYSTEMROOT", "WINDIR", "TMP", "TEMP",
                   "ANDROID_HOME", "ANDROID_SDK_ROOT", "JAVA_HOME", "LANG", "LC_ALL", "TZ"}
        self.env = {key: value for key, value in os.environ.items() if key.upper() in allowed}
        executable = shutil.which("adb", path=self.env.get("PATH", ""))
        require(executable is not None, "adb_missing")
        self.command = [executable, "-s", serial]
        self.deadline = deadline
        self.guarded = False

    def call(self, *arguments, timeout=15, maximum=64 * 1024, failure="adb_failed"):
        started = time.monotonic()
        end = min(started + timeout, self.deadline)
        remaining = end - started
        require(remaining > 0.25, "capture_timeout")
        output, overflow, read_error = bytearray(), threading.Event(), threading.Event()
        process = subprocess.Popen(self.command + list(arguments), stdin=subprocess.DEVNULL,
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                   env=self.env, shell=False)
        def consume():
            try:
                while chunk := process.stdout.read(64 * 1024):
                    if len(output) + len(chunk) > maximum:
                        overflow.set()
                        process.kill()
                        break
                    output.extend(chunk)
            except OSError:
                read_error.set()
            finally:
                process.stdout.close()
        reader = threading.Thread(target=consume, daemon=True)
        reader.start()
        try:
            process.wait(timeout=max(0.01, end - time.monotonic() - 0.2))
        except subprocess.TimeoutExpired:
            process.kill()
            try:
                process.wait(timeout=max(0.01, end - time.monotonic()))
            except subprocess.TimeoutExpired:
                pass
            raise SceneError("adb_timeout") from None
        reader.join(timeout=max(0, end - time.monotonic()))
        require(not reader.is_alive(), "adb_timeout")
        require(not overflow.is_set(), "adb_output_limit")
        require(not read_error.is_set() and process.returncode == 0, failure)
        return bytes(output)

    def guard(self):
        require(self.call("get-state").strip() == b"device", "emulator_unavailable")
        require(self.call("shell", "getprop", "ro.kernel.qemu").strip() == b"1", "emulator_guard_failed")
        self.guarded = True

    def verify_display(self, display):
        size = re.findall(rb"(?:Physical|Override) size: ([0-9]+)x([0-9]+)", self.call("shell", "wm", "size"))
        density = re.findall(rb"(?:Physical|Override) density: ([0-9]+)", self.call("shell", "wm", "density"))
        require(size and tuple(map(int, size[-1])) == (display["width"], display["height"]), "display_size_mismatch")
        require(density and int(density[-1]) == display["density"], "display_density_mismatch")
        scale = self.call("shell", "settings", "get", "system", "font_scale").strip()
        value = 1.0 if scale == b"null" else float(scale)
        require(math.isfinite(value) and abs(value - display["font_scale"]) <= 0.001, "display_font_mismatch")

    def pause(self, seconds):
        require(time.monotonic() + seconds < self.deadline, "capture_timeout")
        time.sleep(seconds)

    def input(self, *arguments):
        require(self.guarded, "emulator_guard_required")
        self.call("shell", "input", *[str(value) for value in arguments])
        self.pause(0.4)

    def install(self, path):
        require(self.guarded, "emulator_guard_required")
        # 包列表把新 AVD 中尚未安装的包表示为空，不把缺包误判为命令失败。
        packages = self.call("shell", "pm", "list", "packages", PACKAGE,
                             failure="apk_package_query_failed").splitlines()
        if ("package:" + PACKAGE).encode() in packages:
            require(self.call("uninstall", PACKAGE, failure="apk_uninstall_command_failed").strip() == b"Success",
                    "apk_uninstall_failed")
        require(b"Success" in self.call("install", "-t", "--no-streaming", str(path), timeout=45,
                                       failure="apk_install_command_failed"), "apk_install_failed")


class Navigator:
    def __init__(self, adb, display):
        self.adb, self.display = adb, display
        self.width, self.height = display["width"], display["height"]

    def inside(self, x, y):
        if not (2 <= x < self.width - 2 and 2 <= y < self.height - 2):
            return False
        return not self.display["round"] or ((x - (self.width - 1) / 2) ** 2 +
            (y - (self.height - 1) / 2) ** 2 <= (min(self.width, self.height) / 2 - 2) ** 2)

    def point(self, x, y):
        result = round(x * (self.width - 1)), round(y * (self.height - 1))
        require(self.inside(*result), "gesture_outside_display")
        return result

    def nodes(self):
        require(self.adb.guarded, "emulator_guard_required")
        self.adb.call("shell", "rm", "-f", UI_XML, failure="ui_dump_cleanup_failed")
        reply = self.adb.call("shell", "uiautomator", "dump", UI_XML, failure="ui_dump_failed").strip()
        # 每次先移除固定旧文件，且仅接受本次 dump 的明确成功回执。
        require(reply.endswith((b"UI hierchary dumped to: " + UI_XML.encode(),
                                b"UI hierarchy dumped to: " + UI_XML.encode())), "ui_dump_failed")
        raw = self.adb.call("exec-out", "cat", UI_XML, maximum=MAX_XML, failure="ui_dump_read_failed")
        require(b"<!doctype" not in raw.lower() and b"<!entity" not in raw.lower(), "ui_xml_invalid")
        try:
            tree = ET.fromstring(raw)
        except ET.ParseError:
            raise SceneError("ui_xml_invalid") from None
        require(sum(1 for _ in tree.iter()) <= 4096, "ui_node_limit")
        result, pending = [], [(tree, True, (2, 2, self.width - 2, self.height - 2))]
        while pending:
            node, enabled, clip = pending.pop()
            enabled = enabled and node.get("enabled") != "false" and node.get("visible-to-user") != "false"
            match = BOUNDS.fullmatch(node.get("bounds", ""))
            if match:
                left, top, right, bottom = map(int, match.groups())
                clip = max(clip[0], left), max(clip[1], top), min(clip[2], right), min(clip[3], bottom)
                left, top, right, bottom = clip
                enabled = enabled and right > left and bottom > top
                if enabled and node.get("package") == PACKAGE:
                    center = round((left + right - 1) / 2), round((top + bottom - 1) / 2)
                    closest = (min(right - 1, max(left, round((self.width - 1) / 2))),
                               min(bottom - 1, max(top, round((self.height - 1) / 2))))
                    for point in (center, closest):
                        if self.inside(*point):
                            result.append((node.get("text", ""), node.get("content-desc", ""), point,
                                           node.get("clickable") == "true"))
                            break
            pending.extend((child, enabled, clip) for child in reversed(node))
        return result

    def find(self, wanted, nodes=None, interactive=False):
        nodes = self.nodes() if nodes is None else nodes
        for label in labels(wanted):
            for text, description, point, clickable in nodes:
                # Compose 合并主副文案时以换行分隔；只匹配完整语义行，不做正则或模糊匹配。
                if (not interactive or clickable) and (label in text.splitlines() or label in description.splitlines()):
                    return point
        return None

    def diagnose_missing(self, nodes):
        roles = []
        for role, wanted in ROLE_LABELS.items():
            visible = self.find(wanted, nodes)
            clickable = self.find(wanted, nodes, interactive=True)
            record = {"role": role, "visible": visible is not None, "clickable": clickable is not None}
            point = clickable if clickable is not None else visible
            if point is not None:
                record.update(x=point[0], y=point[1])
            roles.append(record)
        # 只输出固定角色和有界几何；场景标签、节点正文及标识不进入诊断。
        print(json.dumps({"event": "label_missing", "roles": roles}, sort_keys=True), flush=True)

    def tap_label(self, wanted, optional=False):
        for scroll in range(1 if optional else 6):
            nodes = self.nodes()
            point = self.find(wanted, nodes, interactive=True)
            if point is not None:
                self.adb.input("tap", *point)
                return
            if not optional and scroll < 5:
                self.adb.input("swipe", *self.point(0.5, 0.72), *self.point(0.5, 0.28), 700)
        if not optional:
            self.diagnose_missing(nodes)
            raise SceneError("label_missing")

    def wait(self, expected, seconds=8):
        end = min(self.adb.deadline, time.monotonic() + seconds)
        while True:
            nodes = self.nodes()
            if all(self.find(wanted, nodes) is not None for wanted in expected):
                return
            require(time.monotonic() + 0.5 < end, "expectation_missing")
            self.adb.pause(0.5)

    def reset(self):
        self.adb.call("shell", "am", "force-stop", PACKAGE)
        started = self.adb.call("shell", "am", "start", "-W", "-n", ACTIVITY, timeout=45)
        require(b"Status: ok" in started and b"Error:" not in started, "activity_start_failed")
        end = min(self.adb.deadline, time.monotonic() + 12)
        nodes, scrolls = [], 0
        while time.monotonic() < end:
            nodes = self.nodes()
            if (self.find(ROLE_LABELS["back"], nodes, interactive=True) is not None and
                    self.find(ROLE_LABELS["music"], nodes) is not None and
                    self.find(ROLE_LABELS["playback"], nodes) is not None and
                    self.find(ROLE_LABELS["open_menu"], nodes) is None):
                return
            crown = self.find(ROLE_LABELS["no_crown"], nodes, interactive=True)
            menu = self.find(ROLE_LABELS["open_menu"], nodes, interactive=True)
            # 首次点按可能只唤醒；保存期间的禁用节点不准入，仍可交互时才再次选择。
            if crown is not None:
                self.adb.input("tap", *crown)
            elif menu is not None:
                self.adb.input("tap", *menu)
            elif scrolls < 5:
                # 首问说明或首次指南可能将入口移出首屏；沿既有列表手势有界查找。
                self.adb.input("swipe", *self.point(0.5, 0.72), *self.point(0.5, 0.28), 700)
                scrolls += 1
            self.adb.pause(0.4)
        self.diagnose_missing(nodes)
        raise SceneError("menu_start_missing")

    def execute(self, step):
        action = step["action"]
        if action in ("tap_label", "optional_label"):
            self.tap_label(step["label"], optional=action == "optional_label")
        elif action == "wait_label":
            self.wait([step["label"]])
        elif action == "tap":
            self.adb.input("tap", *self.point(step["x"], step["y"]))
        elif action == "swipe":
            self.adb.input("swipe", *self.point(step["x1"], step["y1"]),
                           *self.point(step["x2"], step["y2"]), step["duration_ms"])
        elif action == "back":
            self.adb.input("keyevent", 4)


def verify_png(raw, display):
    require(0 < len(raw) <= MAX_PNG and raw[:8] == b"\x89PNG\r\n\x1a\n", "screenshot_png_invalid")
    offset, first, pixels, finished = 8, True, False, False
    while offset < len(raw):
        require(offset + 12 <= len(raw), "screenshot_png_invalid")
        size = struct.unpack_from(">I", raw, offset)[0]
        kind = raw[offset + 4:offset + 8]
        require(offset + size + 12 <= len(raw), "screenshot_png_invalid")
        payload = raw[offset + 8:offset + 8 + size]
        require(zlib.crc32(kind + payload) & 0xFFFFFFFF == struct.unpack_from(">I", raw, offset + 8 + size)[0],
                "screenshot_png_invalid")
        if first:
            require(kind == b"IHDR" and size == 13, "screenshot_png_invalid")
            require(struct.unpack_from(">II", payload) == (display["width"], display["height"]),
                    "screenshot_dimensions_invalid")
            first = False
        if kind == b"IDAT":
            pixels = pixels or size > 0
        if kind == b"IEND":
            require(size == 0 and offset + 12 == len(raw), "screenshot_png_invalid")
            finished = True
        offset += size + 12
    require(pixels and finished, "screenshot_png_invalid")


def capture(args, config, scenes):
    deadline = time.monotonic() + CAPTURE_SECONDS
    adb = Adb(args.serial, deadline)
    require(re.fullmatch(r"[0-9a-f]{64}", args.apk_sha256), "apk_hash_invalid")
    require(re.fullmatch(r"[0-9a-f]{40}", args.source_sha), "source_sha_invalid")
    require(re.fullmatch(r"[1-9][0-9]{0,19}", args.run_id), "run_id_invalid")
    require(1 <= args.attempt <= 1000, "attempt_invalid")
    display = next((item for item in config["displays"] if item["id"] == args.display), None)
    require(display is not None, "display_unknown")
    root_value = os.environ.get("GITHUB_WORKSPACE", "")
    require(root_value, "workspace_missing")
    root = Path(root_value).absolute()
    require(root.is_dir() and root.resolve() == root, "workspace_invalid")
    apk = workspace_path(root, Path(args.apk)).absolute()
    verify_apk(apk, args.apk_sha256, deadline)
    adb.guard()
    adb.verify_display(display)
    output = make_directory(root, Path(args.output) / args.side / display["id"])
    require(not any(output.iterdir()), "output_exists")
    navigator, setup_error = Navigator(adb, display), None
    try:
        adb.install(apk)
    except SceneError as error:
        setup_error = str(error)
    except Exception:
        setup_error = "emulator_setup_invalid"
    results = []
    for scene in scenes:
        started, png_path = time.monotonic(), output / (scene["id"] + ".png")
        result = {"schema": 1, "scene": scene["id"], "status": "failed", "apk_sha256": args.apk_sha256,
                  "source_sha": args.source_sha, "run_id": args.run_id, "attempt": args.attempt,
                  "side": args.side, "layout": display["id"]}
        try:
            require(setup_error is None, setup_error)
            navigator.reset()
            for step in scene["steps"]:
                navigator.execute(step)
            navigator.wait(scene["expect"])
            raw = adb.call("exec-out", "screencap", "-p", maximum=MAX_PNG)
            verify_png(raw, display)
            atomic_write(root, png_path, raw)
            result.update(status="passed", png_sha256=hashlib.sha256(raw).hexdigest())
        except SceneError as error:
            result["error"] = str(error)
        except (OSError, ValueError, zipfile.BadZipFile, struct.error, UnicodeError):
            result["error"] = "capture_io_invalid"
        except Exception:
            result["error"] = "scene_internal_invalid"
        if result["status"] != "passed":
            discard_png(root, png_path)
        result["timing_ms"] = round((time.monotonic() - started) * 1000)
        try:
            atomic_write(root, output / (scene["id"] + ".json"), json_bytes(result))
        except Exception:
            if result["status"] == "passed":
                discard_png(root, png_path)
            raise
        results.append(result)
    summary = {"schema": 1, "side": args.side, "layout": display["id"], "results": results}
    atomic_write(root, output / "results.json", json_bytes(summary))
    print(json.dumps(summary, ensure_ascii=False, sort_keys=True))
    return int(any(result["status"] != "passed" for result in results))


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise SceneError("arguments_invalid")


def main():
    parser = Parser(description=__doc__)
    parser.add_argument("mode", choices=("plan", "capture"))
    parser.add_argument("--config", required=True)
    parser.add_argument("--only", nargs="+")
    for name in ("serial", "apk", "apk-sha256", "source-sha", "run-id", "display", "output"):
        parser.add_argument("--" + name)
    parser.add_argument("--attempt", type=int)
    parser.add_argument("--side", choices=("before", "after"))
    try:
        args = parser.parse_args()
        config = load_config(Path(args.config))
        scenes = select_scenes(config, args.only)
        if args.mode == "plan":
            print(json.dumps(plan(config, scenes), ensure_ascii=True, sort_keys=True))
            return 0
        require(all(getattr(args, name) is not None for name in
                    ("serial", "apk", "apk_sha256", "source_sha", "run_id", "attempt", "side", "display", "output")),
                "arguments_invalid")
        return capture(args, config, scenes)
    except SceneError as error:
        print(json.dumps({"status": "failed", "error": str(error)}), file=sys.stderr)
        return 2
    except (OSError, ValueError, zipfile.BadZipFile, struct.error, UnicodeError):
        print('{"status":"failed","error":"input_io_invalid"}', file=sys.stderr)
        return 2
    except Exception:
        print('{"status":"failed","error":"capture_internal_invalid"}', file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print('{"status":"failed","error":"capture_interrupted"}', file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
