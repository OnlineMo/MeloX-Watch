#!/usr/bin/env python3
"""只收集当前截图运行和当前 attempt 的中间产物，拒绝历史结果回放。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import zipfile

from fetch import GitHub, REPOSITORY, OWNER, require


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--name")
    group.add_argument("--prefix")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == REPOSITORY and
            os.environ.get("GITHUB_ACTOR_ID") == str(OWNER[1]), "cloud_owner_only")
    run_id = os.environ.get("GITHUB_RUN_ID", "")
    attempt = os.environ.get("GITHUB_RUN_ATTEMPT", "")
    source = os.environ.get("GITHUB_SHA", "")
    require(re.fullmatch(r"[1-9][0-9]{0,19}", run_id) and re.fullmatch(r"[1-9][0-9]{0,3}", attempt) and
            re.fullmatch(r"[0-9a-f]{40}", source), "current_capture_run_invalid")
    require(args.name in (None, "capture-apks-" + attempt) and args.prefix in (None, "shots-"), "artifact_selection_invalid")
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve()
    output = Path(args.output).absolute()
    require(output.resolve().is_relative_to(workspace) and output.resolve() != workspace and
            not output.exists() and not any(path.is_symlink() for path in (output, *output.parents)), "output_invalid")
    client = GitHub()
    run = client.get("/actions/runs/" + run_id)
    require(run["run_attempt"] == int(attempt) and run["head_sha"] == source and
            run["path"] == ".github/workflows/screenshots.yml" and
            (run["actor"]["login"], run["actor"]["id"]) == OWNER, "capture_run_changed")
    page = client.get("/actions/runs/" + run_id + "/artifacts?per_page=100")
    require(page["total_count"] == len(page["artifacts"]) < 100, "artifact_page_invalid")
    selected = [row for row in page["artifacts"] if row["name"] == args.name] if args.name else [
        row for row in page["artifacts"] if re.fullmatch(r"shots-[a-z0-9-]+-" + attempt, row["name"])]
    require(1 <= len(selected) <= (1 if args.name else 3) and len({row["name"] for row in selected}) == len(selected),
            "capture_artifacts_missing")
    output.mkdir(parents=True)
    receipts, total, members = [], 0, set()
    for row in sorted(selected, key=lambda item: item["name"]):
        require(row["expired"] is False and row["workflow_run"]["id"] == int(run_id) and
                row["workflow_run"]["head_sha"] == source and 0 < row["size_in_bytes"] <= 128 * 1024 * 1024 and
                re.fullmatch(r"sha256:[0-9a-f]{64}", row["digest"]), "capture_artifact_invalid")
        archive = output / (".input-" + str(row["id"]) + ".zip")
        digest = client.download(row, archive)
        with zipfile.ZipFile(archive) as bundle:
            entries = bundle.infolist()
            require(1 <= len(entries) <= 1024 and len({entry.filename for entry in entries}) == len(entries), "zip_count_invalid")
            for entry in entries:
                name = entry.filename
                path = Path(name)
                require(name == path.as_posix() and not path.is_absolute() and "\\" not in name and all(part not in (".", "..") for part in path.parts)
                        and not stat.S_ISLNK(entry.external_attr >> 16), "zip_path_invalid")
                if entry.is_dir():
                    continue
                require(name not in members and len(members) < 1024 and
                        0 < entry.file_size <= (128 * 1024 * 1024 if args.name else 4 * 1024 * 1024), "zip_member_invalid")
                if args.name:
                    allowed = ((path.parts[0] == "capture-apks" and len(path.parts) == 3 and path.parts[1] in ("before", "after")
                                and path.name in ("watch-before.apk", "watch-after.apk", "artifact.json")) or
                               (path.parts[0] == "capture-plan" and len(path.parts) == 2 and path.name in ("request.json", "plan.json")) or
                               name == "scripts/screenshots/scenes.json")
                else:
                    allowed = (len(path.parts) == 3 and path.parts[0] in ("before", "after") and
                               re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*", path.parts[1]) and
                               re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*\.(?:png|json)", path.name))
                require(allowed, "zip_member_scope_invalid")
                total += entry.file_size
                require(total <= (256 if args.name else 50) * 1024 * 1024, "expanded_limit")
                destination = output / path
                require(destination.resolve().is_relative_to(output.resolve()), "zip_path_escape")
                destination.parent.mkdir(parents=True, exist_ok=True)
                data = bundle.read(entry)
                require(len(data) == entry.file_size, "zip_size_invalid")
                with destination.open("xb") as target:
                    target.write(data)
                members.add(name)
        # 已核验并解包的传递归档无需再进入对照归档；不删除生产运行的任何原件。
        archive.unlink()
        receipts.append({"id": row["id"], "name": row["name"], "sha256": digest})
    print(json.dumps({"schema": 1, "capture_run_id": int(run_id), "capture_attempt": int(attempt),
                      "capture_source_sha": source, "artifacts": receipts, "files": len(members)}, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        print('{"status":"failed","error":"capture_artifact_collection_failed"}')
        raise SystemExit(1) from None
