#!/usr/bin/env python3
"""为临时模拟器取得成功云端构建的原始 Watch APK；不构建、不签名。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

REPOSITORY = "OnlineMo/MeloX-Watch"
OWNER = ("OnlineMo", 143324986)
PACKAGE = "io.github.onlinemo.meloxwatch.dev"
MAX_ARCHIVE = 128 * 1024 * 1024
MAX_EXPANDED = 256 * 1024 * 1024
HEX = re.compile(r"[0-9a-f]{64}")


class FetchError(Exception):
    pass


def require(value, code):
    if not value:
        raise FetchError(code)


def unique(pairs):
    value = {}
    for key, item in pairs:
        require(key not in value, "duplicate_json_key")
        value[key] = item
    return value


def decode(raw, limit):
    require(len(raw) <= limit, "json_limit")
    return json.loads(raw, object_pairs_hook=unique)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


class GitHub:
    def __init__(self):
        self.token = os.environ.get("GITHUB_TOKEN", "")
        require(self.token and "\n" not in self.token and "\r" not in self.token, "token_missing")
        self.deadline = time.monotonic() + 600
        self.opener = urllib.request.build_opener(NoRedirect)

    def timeout(self):
        remaining = self.deadline - time.monotonic()
        require(remaining > 0, "download_deadline")
        return min(30, remaining)

    def open(self, route, artifact=False):
        require(route.startswith("/repos/" + REPOSITORY + "/"), "repository_invalid")
        request = urllib.request.Request("https://api.github.com" + route, headers={
            "Authorization": "Bearer " + self.token, "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28"})
        try:
            return self.opener.open(request, timeout=self.timeout())
        except urllib.error.HTTPError as error:
            location = error.headers.get("Location", "")
            status = error.code
            error.close()
            require(artifact and status == 302, "github_read_failed")
            parsed = urllib.parse.urlsplit(location)
            require(len(location) <= 16384 and parsed.scheme == "https" and parsed.hostname and
                    re.fullmatch(r"[a-z0-9-]+\.blob\.core\.windows\.net", parsed.hostname) and
                    parsed.port in (None, 443) and parsed.username is None and parsed.password is None and
                    not parsed.fragment, "artifact_redirect_invalid")
            # 存储请求不携带 GitHub 凭据；临时地址只存在内存中。
            return self.opener.open(location, timeout=self.timeout())

    def get(self, route):
        with self.open("/repos/" + REPOSITORY + route) as stream:
            return decode(stream.read(4 * 1024 * 1024 + 1), 4 * 1024 * 1024)

    def download(self, artifact, path):
        digest = hashlib.sha256()
        size = 0
        with self.open("/repos/" + REPOSITORY + "/actions/artifacts/" + str(artifact["id"]) + "/zip", True) as source:
            with path.open("xb") as target:
                while True:
                    self.timeout()
                    block = source.read(min(1024 * 1024, artifact["size_in_bytes"] - size + 1))
                    if not block:
                        break
                    size += len(block)
                    require(size <= artifact["size_in_bytes"] <= MAX_ARCHIVE, "archive_limit")
                    digest.update(block)
                    target.write(block)
        require(size == artifact["size_in_bytes"] and artifact["digest"] == "sha256:" + digest.hexdigest(), "archive_hash_invalid")
        return digest.hexdigest()


def output_directory(value):
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve()
    output = Path(value).absolute()
    require(output.resolve().is_relative_to(workspace) and output.resolve() != workspace and not output.exists(), "output_invalid")
    for path in (output, *output.parents):
        require(not path.is_symlink(), "output_link_invalid")
        if path == workspace:
            break
    output.mkdir(parents=True)
    return output


def verify_run(client, source, run_id, attempt):
    run = client.get("/actions/runs/" + str(run_id))
    require(run["run_attempt"] == attempt and run["head_sha"] == source and run["status"] == "completed" and
            run["conclusion"] == "success" and run["event"] == "push" and run["head_branch"] in ("main", "contribution") and
            run["path"] == ".github/workflows/cloud-build.yml" and run["repository"]["full_name"] == REPOSITORY,
            "producing_run_invalid")
    require(all((run[key]["login"], run[key]["id"]) == OWNER for key in ("actor", "triggering_actor")), "producing_owner_invalid")
    page = client.get("/actions/runs/" + str(run_id) + "/attempts/" + str(attempt) + "/jobs?per_page=100")
    require(type(page["total_count"]) is int and page["total_count"] == len(page["jobs"]) == 4, "job_page_invalid")
    expected = {"preflight", "android-compile", "sign-debug", "cloud-gate"}
    require({job["name"] for job in page["jobs"]} == expected and all(job["run_id"] == run_id and
            job["run_attempt"] == attempt and job["head_sha"] == source and job["status"] == "completed" and
            job["conclusion"] == "success" for job in page["jobs"]), "producing_jobs_invalid")
    page = client.get("/actions/runs/" + str(run_id) + "/artifacts?per_page=100")
    require(type(page["total_count"]) is int and page["total_count"] == len(page["artifacts"]) < 100, "artifact_page_invalid")
    matches = [a for a in page["artifacts"] if a["name"] == "watch-debug-" + str(run_id) + "-" + str(attempt)]
    require(len(matches) == 1, "signed_artifact_missing")
    artifact = matches[0]
    require(artifact["expired"] is False and type(artifact["size_in_bytes"]) is int and
            0 < artifact["size_in_bytes"] <= MAX_ARCHIVE and re.fullmatch(r"sha256:[0-9a-f]{64}", artifact["digest"]) and
            artifact["workflow_run"]["id"] == run_id and artifact["workflow_run"]["head_sha"] == source and
            artifact["workflow_run"]["head_branch"] == run["head_branch"], "signed_artifact_invalid")
    return run, artifact


def extract(archive, output, source, run, artifact, pin):
    with zipfile.ZipFile(archive) as bundle:
        members = bundle.infolist()
        names = [member.filename for member in members]
        require(1 <= len(members) <= 16 and len(set(names)) == len(names) and
                sum(member.file_size for member in members) <= MAX_EXPANDED, "zip_limits_invalid")
        for member in members:
            require(member.filename == Path(member.filename).name and not member.is_dir() and
                    not stat.S_ISLNK(member.external_attr >> 16) and 0 <= member.file_size <= MAX_ARCHIVE,
                    "zip_member_invalid")
        require(bundle.getinfo("build-manifest.json").file_size <= 2 * 1024 * 1024, "manifest_limit")
        manifest = decode(bundle.read("build-manifest.json"), 2 * 1024 * 1024)
        require(manifest["schema_version"] == 2 and manifest["repository"] == REPOSITORY and
                manifest["source_sha"] == manifest["build_sha"] == source and manifest["run_id"] == run["id"] and
                manifest["run_attempt"] == run["run_attempt"] and manifest["mode"] == "debug" and manifest["event"] == "push" and
                manifest["ref"] == "refs/heads/" + run["head_branch"], "manifest_source_invalid")
        records = [row for row in manifest["artifacts"] if row["role"] == "watch" and row["kind"] == "application"]
        require(len(records) == 1, "watch_record_invalid")
        record = records[0]
        require(record["file"] == "watch-debug.apk" and record["package"] == PACKAGE and record["debuggable"] is True and
                record["signing"] == "stable" and record["certificate_sha256"] == pin and HEX.fullmatch(record["sha256"]),
                "watch_identity_invalid")
        apk = bundle.read(record["file"])
        require(0 < len(apk) <= MAX_ARCHIVE and hashlib.sha256(apk).hexdigest() == record["sha256"], "apk_hash_invalid")
        filename = "watch-" + output.name + ".apk"
        with (output / filename).open("xb") as target:
            target.write(apk)
    return record, output / filename


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--run-id", type=int, required=True)
    parser.add_argument("--attempt", type=int, required=True)
    parser.add_argument("--side", choices=("before", "after"), required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--apksigner", required=True)
    args = parser.parse_args()
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == REPOSITORY and
            os.environ.get("GITHUB_ACTOR_ID") == str(OWNER[1]), "cloud_owner_only")
    require(re.fullmatch(r"[0-9a-f]{40}", args.source_sha) and args.run_id > 0 and 1 <= args.attempt <= 1000, "selection_invalid")
    output = output_directory(args.output)
    require(output.name == args.side, "side_directory_invalid")
    pin = decode(Path(".ci/signing-certificates.json").read_bytes(), 65536)["debug"]
    require(HEX.fullmatch(pin), "certificate_pin_invalid")
    client = GitHub()
    run, artifact = verify_run(client, args.source_sha, args.run_id, args.attempt)
    archive = output / "signed.original.zip"
    archive_hash = client.download(artifact, archive)
    record, apk = extract(archive, output, args.source_sha, run, artifact, pin)
    environment = {key: value for key, value in os.environ.items() if key in
                   ("PATH", "JAVA_HOME", "ANDROID_HOME", "ANDROID_SDK_ROOT", "HOME", "TMPDIR", "LANG")}
    signed = subprocess.run([args.apksigner, "verify", "--verbose", "--print-certs", str(apk)],
                            env=environment, capture_output=True, timeout=45)
    require(signed.returncode == 0 and len(signed.stdout) <= 65536 and len(signed.stderr) <= 65536, "apk_signature_invalid")
    certificates = re.findall(r"certificate SHA-256 digest:\s*([0-9a-f]{64})", signed.stdout.decode("utf-8", "strict"))
    require(certificates == [pin], "apk_certificate_invalid")
    badging = subprocess.run([str(Path(args.apksigner).with_name("aapt")), "dump", "badging", str(apk)],
                            env=environment, capture_output=True, timeout=45)
    require(badging.returncode == 0 and len(badging.stdout) <= 1024 * 1024 and len(badging.stderr) <= 65536,
            "apk_badging_invalid")
    text = badging.stdout.decode("utf-8", "strict")
    identity = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']*)'", text, re.MULTILINE)
    require(identity is not None and identity.groups() ==
            (PACKAGE, str(record["version_code"]), record["version_name"]) and
            "application-debuggable" in text.splitlines(), "apk_identity_invalid")
    result = {"schema": 1, "side": args.side, "source_sha": args.source_sha, "run_id": args.run_id,
              "attempt": args.attempt, "artifact_id": artifact["id"], "archive_sha256": archive_hash,
              "apk": apk.name, "apk_sha256": record["sha256"], "package": PACKAGE, "certificate_sha256": pin,
              "version_name": record["version_name"], "version_code": record["version_code"],
              "scope": "cloud-emulator-screenshots"}
    with (output / "artifact.json").open("x", encoding="utf-8") as target:
        json.dump(result, target, ensure_ascii=True, indent=2)
        target.write("\n")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(json.dumps({"status": "failed", "error": str(error) if isinstance(error, FetchError) else "artifact_fetch_failed"}))
        raise SystemExit(1) from None
