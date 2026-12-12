#!/usr/bin/env python3
"""将已校验的页面截图生成可独立打开的离线对比页。"""

import argparse
import base64
import hashlib
import html
import json
import math
import os
from pathlib import Path
import re
import stat
import struct
import sys
import zlib


MAX_JSON, MAX_PNG, MAX_TOTAL = 128 * 1024, 4 * 1024 * 1024, 50 * 1024 * 1024
SIDES = ("before", "after")
ID = re.compile(r"[a-z0-9]+(?:-[a-z0-9]+)*")
BASE_KEYS = {"schema", "scene", "status", "timing_ms", "apk_sha256", "source_sha",
             "run_id", "attempt", "side", "layout"}


class GalleryError(Exception):
    """错误只使用公开错误码，不回显输入路径或原始内容。"""


def require(condition, code):
    if not condition:
        raise GalleryError(code)


def closed(value, keys):
    require(type(value) is dict and set(value) == set(keys), "json_keys_invalid")


def identifier(value):
    require(type(value) is str and len(value) <= 48 and ID.fullmatch(value), "id_invalid")


def text(value, maximum):
    require(type(value) is str and 0 < len(value) <= maximum and value.strip(), "text_invalid")
    require(not any(ord(c) < 32 or ord(c) == 127 or 0xD800 <= ord(c) <= 0xDFFF for c in value),
            "text_invalid")


def number(value, low, high, integer=False):
    require(type(value) is int if integer else type(value) in (int, float), "number_invalid")
    require(math.isfinite(value) and low <= value <= high, "number_invalid")


def safe_path(value):
    path = Path(value).absolute()
    require(".." not in path.parts, "path_invalid")
    current = Path(path.anchor)
    for part in path.parts[1:]:
        current /= part
        if current.exists() or current.is_symlink():
            details = current.lstat()
            require(not stat.S_ISLNK(details.st_mode) and not
                    getattr(details, "st_file_attributes", 0) & 0x400, "path_link_invalid")
    require(path.resolve() == path, "path_escape")
    return path


def read_file(path, maximum):
    path = safe_path(path)
    before = path.lstat()
    require(stat.S_ISREG(before.st_mode) and before.st_nlink == 1, "input_not_regular")
    require(0 < before.st_size <= maximum, "input_size_invalid")
    flags = os.O_RDONLY | getattr(os, "O_BINARY", 0) | getattr(os, "O_NOFOLLOW", 0)
    with os.fdopen(os.open(path, flags), "rb") as stream:
        opened = os.fstat(stream.fileno())
        raw = stream.read(maximum + 1)
    after = path.lstat()
    identity = lambda value: (value.st_dev, value.st_ino, value.st_size, value.st_mtime_ns, value.st_nlink)
    require(identity(before) == identity(opened) == identity(after), "input_changed")
    require(len(raw) == before.st_size and len(raw) <= maximum, "input_size_invalid")
    safe_path(path)
    return raw


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def load_json(path, maximum=MAX_JSON):
    raw = read_file(path, maximum)
    def unique(pairs):
        value = {}
        for key, item in pairs:
            require(key not in value, "json_duplicate_key")
            value[key] = item
        return value
    def invalid_constant(_):
        raise GalleryError("number_invalid")
    try:
        return json.loads(raw.decode("utf-8"), object_pairs_hook=unique,
                          parse_constant=invalid_constant), digest(raw)
    except (ValueError, UnicodeError, RecursionError):
        raise GalleryError("json_invalid") from None


def load_config(path):
    config, checksum = load_json(path)
    closed(config, ("schema", "displays", "scenes"))
    require(type(config["schema"]) is int and config["schema"] == 1, "schema_invalid")
    require(type(config["displays"]) is list and 1 <= len(config["displays"]) <= 3, "displays_invalid")
    require(type(config["scenes"]) is list and 1 <= len(config["scenes"]) <= 24, "scenes_invalid")
    for display in config["displays"]:
        closed(display, ("id", "name", "width", "height", "density", "font_scale", "round"))
        identifier(display["id"])
        text(display["name"], 80)
        for key in ("width", "height"):
            number(display[key], 160, 1280, True)
        number(display["density"], 120, 640, True)
        number(display["font_scale"], 0.75, 2)
        require(type(display["round"]) is bool and (not display["round"] or
                display["width"] == display["height"]), "round_invalid")
    def labels(value):
        values = [value] if type(value) is str else value
        require(type(values) is list and 1 <= len(values) <= 4, "labels_invalid")
        for label in values:
            text(label, 160)
        require(len(set(values)) == len(values), "labels_invalid")
    for scene in config["scenes"]:
        closed(scene, ("id", "title", "group", "steps", "expect"))
        identifier(scene["id"])
        identifier(scene["group"])
        text(scene["title"], 100)
        require(type(scene["steps"]) is list and len(scene["steps"]) <= 24, "steps_invalid")
        require(type(scene["expect"]) is list and 1 <= len(scene["expect"]) <= 8, "expect_invalid")
        for expected in scene["expect"]:
            labels(expected)
        for step in scene["steps"]:
            require(type(step) is dict, "step_invalid")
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
            else:
                require(action == "back", "action_invalid")
                closed(step, ("action",))
    for key in ("displays", "scenes"):
        require(len({item["id"] for item in config[key]}) == len(config[key]), "id_duplicate")
    require(not {s["id"] for s in config["scenes"]}.intersection(s["group"] for s in config["scenes"]),
            "id_ambiguous")
    return config, checksum


def validate_record(record, side, layout, scene):
    require(type(record) is dict, "evidence_invalid")
    status = record.get("status")
    require(status in ("passed", "failed"), "evidence_status_invalid")
    closed(record, BASE_KEYS | {"png_sha256" if status == "passed" else "error"})
    require(type(record["schema"]) is int and record["schema"] == 1 and
            (record["side"], record["layout"], record["scene"]) == (side, layout, scene), "evidence_identity_invalid")
    number(record["timing_ms"], 0, 3600000, True)
    number(record["attempt"], 1, 1000, True)
    for key, pattern in (("apk_sha256", r"[0-9a-f]{64}"), ("source_sha", r"[0-9a-f]{40}"),
                         ("run_id", r"[1-9][0-9]{0,19}")):
        require(type(record[key]) is str and re.fullmatch(pattern, record[key]), "evidence_source_invalid")
    key, pattern = ("png_sha256", r"[0-9a-f]{64}") if status == "passed" else ("error", r"[a-z][a-z0-9_]{0,79}")
    require(type(record[key]) is str and re.fullmatch(pattern, record[key]), "evidence_result_invalid")


def validate_png(raw, display, checksum):
    require(digest(raw) == checksum, "png_hash_invalid")
    require(raw[:8] == b"\x89PNG\r\n\x1a\n", "png_invalid")
    offset, first, pixels, finished = 8, True, False, False
    while offset < len(raw):
        require(offset + 12 <= len(raw), "png_invalid")
        size = struct.unpack_from(">I", raw, offset)[0]
        kind = raw[offset + 4:offset + 8]
        require(offset + size + 12 <= len(raw), "png_invalid")
        payload = raw[offset + 8:offset + 8 + size]
        require(zlib.crc32(kind + payload) & 0xFFFFFFFF ==
                struct.unpack_from(">I", raw, offset + 8 + size)[0], "png_invalid")
        if first:
            require(kind == b"IHDR" and size == 13, "png_invalid")
            require(struct.unpack_from(">II", payload) == (display["width"], display["height"]), "png_dimensions_invalid")
            first = False
        else:
            require(kind != b"IHDR", "png_invalid")
        pixels = pixels or (kind == b"IDAT" and size > 0)
        if kind == b"IEND":
            require(size == 0 and offset + 12 == len(raw), "png_invalid")
            finished = True
        offset += size + 12
    require(pixels and finished, "png_invalid")


def collect(config, shots):
    shots = safe_path(shots)
    require(shots.is_dir(), "shots_invalid")
    displays = {d["id"]: d for d in config["displays"]}
    scenes = {s["id"] for s in config["scenes"]}
    allowed = {Path(side) for side in SIDES}
    allowed |= {Path(side, layout) for side in SIDES for layout in displays}
    allowed |= {Path(side, layout, name) for side in SIDES for layout in displays for name in
                ["results.json"] + [scene + suffix for scene in scenes for suffix in (".json", ".png")]}
    def walk_error(_):
        raise GalleryError("shots_unreadable")
    for directory, directories, files in os.walk(shots, followlinks=False, onerror=walk_error):
        for name in directories + files:
            path = safe_path(Path(directory, name))
            require(path.is_relative_to(shots) and path.relative_to(shots) in allowed, "shots_entry_invalid")
            details = path.lstat()
            require((len(path.relative_to(shots).parts) <= 2) == (name in directories), "shots_entry_invalid")
            require(stat.S_ISDIR(details.st_mode) if name in directories else
                    stat.S_ISREG(details.st_mode) and details.st_nlink == 1, "shots_entry_invalid")
    rows, summaries, image_count, image_bytes = [], [], 0, 0
    for side in SIDES:
        for layout, display in displays.items():
            folder = shots / side / layout
            summary_path = folder / "results.json"
            summary_rows = {}
            summary_hash = None
            if summary_path.exists():
                summary, summary_hash = load_json(summary_path, 256 * 1024)
                closed(summary, ("schema", "side", "layout", "results"))
                require(type(summary["schema"]) is int and summary["schema"] == 1 and
                        (summary["side"], summary["layout"]) == (side, layout), "summary_identity_invalid")
                require(type(summary["results"]) is list and len(summary["results"]) <= len(scenes), "summary_invalid")
                for record in summary["results"]:
                    require(type(record) is dict and type(record.get("scene")) is str and
                            record["scene"] in scenes and record["scene"] not in summary_rows, "summary_scene_invalid")
                    validate_record(record, side, layout, record["scene"])
                    summary_rows[record["scene"]] = record
            summaries.append({"side": side, "layout": layout, "sha256": summary_hash})
            for scene in config["scenes"]:
                scene_id = scene["id"]
                evidence_path, png_path = folder / (scene_id + ".json"), folder / (scene_id + ".png")
                row = {"schema": 1, "side": side, "layout": layout, "scene": scene_id, "status": "missing"}
                if evidence_path.exists():
                    record, evidence_hash = load_json(evidence_path)
                    validate_record(record, side, layout, scene_id)
                    require(record == summary_rows.pop(scene_id, None), "summary_record_mismatch")
                    row = dict(record, evidence_sha256=evidence_hash)
                    if record["status"] == "passed":
                        require(png_path.exists(), "png_missing")
                        raw = read_file(png_path, MAX_PNG)
                        validate_png(raw, display, record["png_sha256"])
                        image_count, image_bytes = image_count + 1, image_bytes + len(raw)
                        require(image_count <= 96, "screenshot_limit")
                        require(image_bytes <= MAX_TOTAL * 3 // 4, "output_size_limit")
                        row["image"] = "data:image/png;base64," + base64.b64encode(raw).decode("ascii")
                    else:
                        require(not png_path.exists(), "failed_png_present")
                else:
                    require(not png_path.exists() and scene_id not in summary_rows, "evidence_missing")
                rows.append(row)
            require(not summary_rows, "summary_record_mismatch")
    return rows, summaries


CSS = """*{box-sizing:border-box}body{margin:0;background:#f5f5f7;color:#1d1d1f;font:16px system-ui,sans-serif}header{max-width:1200px;margin:auto;padding:28px 24px 16px}h1{font-size:28px;margin:0 0 20px;letter-spacing:-.7px}.bar{display:flex;gap:16px;align-items:center;flex-wrap:wrap}select,button{font:inherit;border:1px solid #c7c7cc;background:#fff;border-radius:12px;padding:10px 16px;color:inherit;cursor:pointer}button[aria-pressed=true]{background:#1d1d1f;border-color:#1d1d1f;color:white}button:focus-visible,select:focus-visible,summary:focus-visible{outline:3px solid #007aff;outline-offset:3px}.modes{display:flex;gap:6px}main{max-width:1200px;margin:auto;display:grid;grid-template-columns:190px 1fr;gap:24px;padding:8px 24px 24px}nav{display:flex;flex-direction:column;gap:8px}nav button{text-align:left}.stage{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:20px}.stage.single{grid-template-columns:1fr}figure{margin:0;min-width:0;background:#fff;border-radius:24px;padding:18px;box-shadow:0 6px 24px #00000008;text-align:center}figcaption{font-weight:600;margin-bottom:16px}.screen{min-height:280px;display:flex;align-items:center;justify-content:center}img{display:block;max-width:100%;max-height:70vh;width:auto;height:auto;background:#000;box-shadow:0 6px 24px #0002}.round{border-radius:50%}.empty{color:#6e6e73;line-height:1.7}.failed{color:#a21922}details{grid-column:2;background:#fff;border-radius:16px;padding:16px}summary{cursor:pointer;font-weight:600}pre{white-space:pre-wrap;overflow-wrap:anywhere;font:13px/1.7 ui-monospace,monospace;margin-bottom:0}@media(max-width:700px){header{padding:24px 16px 12px}main{display:block;padding:8px 16px 20px}nav{flex-direction:row;overflow:auto;margin-bottom:18px}nav button{white-space:nowrap}.stage{gap:10px}figure{padding:12px;border-radius:18px}.screen{min-height:180px}details{margin-top:18px}.modes button{padding:9px 12px}}"""

JS = """const $=id=>document.getElementById(id), state={scene:data.scenes[0].id,layout:data.displays[0].id,mode:'compare'};
const sides={before:'更新前',after:'更新后'}, modes={before:'更新前',after:'更新后',compare:'并排'};
const element=(tag,content)=>{const node=document.createElement(tag);if(content!==undefined)node.textContent=content;return node};
for(const scene of data.scenes){const button=element('button',scene.title);button.type='button';button.dataset.scene=scene.id;button.onclick=()=>select({scene:scene.id});$('scenes').append(button)}
for(const display of data.displays){const option=element('option',display.name);option.value=display.id;$('layout').append(option)}
for(const [id,label] of Object.entries(modes)){const button=element('button',label);button.type='button';button.dataset.mode=id;button.onclick=()=>select({mode:id});$('modes').append(button)}
$('layout').onchange=()=>select({layout:$('layout').value});
function select(next){Object.assign(state,next);history.replaceState(null,'','#'+new URLSearchParams(state));render()}
function route(){const route=new URLSearchParams(location.hash.slice(1));for(const key of ['scene','layout','mode']){const value=route.get(key);const known=key==='scene'?data.scenes.map(s=>s.id):key==='layout'?data.displays.map(d=>d.id):Object.keys(modes);if(known.includes(value))state[key]=value}render()}
function render(){const scene=data.scenes.find(s=>s.id===state.scene),display=data.displays.find(d=>d.id===state.layout);document.title=scene.title+' · MeloX Watch';$('layout').value=state.layout;for(const button of $('scenes').children)button.setAttribute('aria-pressed',String(button.dataset.scene===state.scene));for(const button of $('modes').children)button.setAttribute('aria-pressed',String(button.dataset.mode===state.mode));const stage=$('stage');stage.replaceChildren();stage.className='stage'+(state.mode==='compare'?'':' single');const metadata=[];
for(const side of state.mode==='compare'?['before','after']:[state.mode]){const row=data.rows.find(r=>r.scene===state.scene&&r.layout===state.layout&&r.side===side),figure=element('figure'),screen=element('div');figure.append(element('figcaption',sides[side]));screen.className='screen';if(row.status==='passed'){const image=element('img');image.src=row.image;image.alt=scene.title+' · '+sides[side];image.width=display.width;image.height=display.height;if(display.round)image.className='round';screen.append(image)}else{const message=element('p',row.status==='failed'?'采集失败 · '+row.error:'未采集');message.className='empty'+(row.status==='failed'?' failed':'');screen.append(message)}figure.append(screen);stage.append(figure);const {image,...source}=row;metadata.push(source)}
$('source').textContent=JSON.stringify({layout:{id:display.id,width:display.width,height:display.height,density:display.density,font_scale:display.font_scale,round:display.round},mask:display.round?'CSS 圆形遮罩；真实圆屏与设备验收待验证':'无圆形遮罩',config_sha256:data.config_sha256,sources:metadata},null,2)}
window.addEventListener('hashchange',route);route();
"""


def page(config, checksum, rows):
    public = {"scenes": [{"id": s["id"], "title": s["title"]} for s in config["scenes"]],
              "displays": config["displays"], "config_sha256": checksum, "rows": rows}
    payload = json.dumps(public, ensure_ascii=False, separators=(",", ":"))
    for character in ("<", ">", "&", "\u2028", "\u2029"):
        payload = payload.replace(character, "\\u%04x" % ord(character))
    script = "const data=" + payload + ";\n" + JS
    hash_value = lambda value: base64.b64encode(hashlib.sha256(value.encode("utf-8")).digest()).decode("ascii")
    policy = ("default-src 'none'; script-src 'sha256-" + hash_value(script) + "'; style-src 'sha256-" +
              hash_value(CSS) + "'; img-src data:; connect-src 'none'; font-src 'none'; object-src 'none'; "
              "base-uri 'none'; form-action 'none'; frame-src 'none'; media-src 'none'")
    return ("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            "<meta http-equiv=\"Content-Security-Policy\" content=\"" + html.escape(policy, quote=True) + "\">"
            "<title>MeloX Watch · 截图对比</title><style>" + CSS + "</style></head><body>"
            "<header><h1>MeloX Watch · 截图对比</h1><div class=\"bar\"><label>布局 <select id=\"layout\"></select>"
            "</label><div class=\"modes\" id=\"modes\" aria-label=\"对比方式\"></div></div></header>"
            "<main><nav id=\"scenes\" aria-label=\"场景\"></nav><section id=\"stage\" class=\"stage\" "
            "aria-label=\"截图\"></section><details><summary>来源</summary><pre id=\"source\"></pre></details>"
            "</main><script>" + script + "</script></body></html>\n").encode("utf-8")


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise GalleryError("arguments_invalid")


def main():
    parser = Parser(description=__doc__)
    for name in ("config", "shots", "output"):
        parser.add_argument("--" + name, required=True)
    try:
        args = parser.parse_args()
        output = safe_path(args.output)
        require(not output.exists(), "output_exists")
        config, checksum = load_config(args.config)
        rows, summaries = collect(config, args.shots)
        index = page(config, checksum, rows)
        manifest = {"schema": 1, "config_sha256": checksum, "gallery_sha256": digest(read_file(Path(__file__), MAX_JSON)),
                    "index_sha256": digest(index), "index_bytes": len(index), "summaries": summaries,
                    "screenshots": [{key: value for key, value in row.items() if key != "image"} for row in rows]}
        raw_manifest = (json.dumps(manifest, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8")
        require(len(index) + len(raw_manifest) <= MAX_TOTAL, "output_size_limit")
        output.mkdir(parents=True, exist_ok=False)
        safe_path(output)
        for name, raw in (("index.html", index), ("manifest.json", raw_manifest)):
            with (output / name).open("xb") as stream:
                stream.write(raw)
        counts = {status: sum(row["status"] == status for row in rows) for status in ("passed", "failed", "missing")}
        print(json.dumps({"status": "passed", "screenshots": counts, "output_bytes": len(index) + len(raw_manifest),
                          "index_sha256": digest(index), "manifest_sha256": digest(raw_manifest)}, sort_keys=True))
        return 0
    except GalleryError as error:
        print(json.dumps({"status": "failed", "error": str(error)}), file=sys.stderr)
        return 2
    except (OSError, ValueError, UnicodeError, RecursionError, struct.error):
        print('{"status":"failed","error":"input_io_invalid"}', file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print('{"status":"failed","error":"gallery_interrupted"}', file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
