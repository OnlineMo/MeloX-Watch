#!/usr/bin/env python3
"""将明确的原构建选择与场景计划封入一次截图任务；不触发 Android 构建。"""

import argparse
import json
import os
from pathlib import Path
import re
import sys

from capture import load_config, plan, require, select_scenes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--request-file")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    require(os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("GITHUB_REPOSITORY") == "OnlineMo/MeloX-Watch" and
            os.environ.get("GITHUB_ACTOR_ID") == "143324986", "cloud_owner_only")
    if args.request_file:
        raw = Path(args.request_file).read_bytes()
        require(len(raw) <= 16384, "request_size_invalid")
        def unique(pairs):
            result = {}
            for key, value in pairs:
                require(key not in result, "request_duplicate_key")
                result[key] = value
            return result
        selection = json.loads(raw, object_pairs_hook=unique)
        required = {"schema", "before", "after", "only", "pr"}
        require(type(selection) is dict and required <= set(selection) <= required | {"displays"} and
                type(selection["schema"]) is int and selection["schema"] == 1, "request_schema_invalid")
    else:
        selection = {"schema": 1, "only": os.environ.get("SCENES", "core settings"),
                     "pr": int(os.environ.get("PR_NUMBER", "0"))}
        for side in ("before", "after"):
            selection[side] = {"source": os.environ.get(side.upper() + "_SOURCE", ""),
                               "run": int(os.environ.get(side.upper() + "_RUN", "0")), "attempt": 1}
        displays = os.environ.get("DISPLAYS", "")
        require(len(displays) <= 1024, "request_displays_invalid")
        if displays.strip():
            selection["displays"] = displays.split()
    for side in ("before", "after"):
        value = selection[side]
        require(type(value) is dict and set(value) == {"source", "run", "attempt"} and
                type(value["source"]) is str and re.fullmatch(r"[0-9a-f]{40}", value["source"]) and
                type(value["run"]) is int and 0 < value["run"] < 10**20 and
                type(value["attempt"]) is int and 1 <= value["attempt"] <= 1000, "request_source_invalid")
    require(type(selection["only"]) is str and len(selection["only"]) <= 1024 and
            type(selection["pr"]) is int and 0 <= selection["pr"] < 10**9, "request_selection_invalid")
    config = load_config(Path(args.config))
    if "displays" in selection:
        displays = selection["displays"]
        require(type(displays) is list and 1 <= len(displays) <= 3 and
                all(type(value) is str for value in displays), "request_displays_invalid")
        require(len(set(displays)) == len(displays) and
                set(displays) <= {value["id"] for value in config["displays"]}, "request_displays_invalid")
        config = dict(config, displays=[value for value in config["displays"] if value["id"] in displays])
    result = plan(config, select_scenes(config, selection["only"].split() or None))
    output = Path(args.output)
    require(not output.exists(), "request_output_exists")
    output.mkdir(parents=True)
    (output / "request.json").write_text(json.dumps(selection, indent=2) + "\n", encoding="utf-8")
    (output / "plan.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
        stream.write("matrix=" + json.dumps(result["matrix"], separators=(",", ":")) + "\n")
    print(json.dumps({"schema": 1, "scenes": result["scenes"], "layouts": len(result["matrix"]["include"])}))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        print('{"status":"failed","error":"screenshot_request_invalid"}')
        raise SystemExit(1) from None
