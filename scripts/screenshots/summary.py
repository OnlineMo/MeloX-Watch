#!/usr/bin/env python3
"""给当前 Actions 结果添加直接下载入口，不发送通知或创建仓库留言。"""

import os
from pathlib import Path
import re

url = os.environ.get("VIEWER_URL", "")
run = os.environ.get("GITHUB_RUN_ID", "")
if not re.fullmatch(r"[1-9][0-9]{0,19}", run) or not re.fullmatch(
        r"https://github\.com/OnlineMo/MeloX-Watch/actions/runs/" + run + r"/artifacts/[1-9][0-9]*", url):
    raise SystemExit("viewer_url_invalid")
with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as stream:
    stream.write("[下载界面对照](" + url + ") · 打开归档内的 `index.html`，点击场景即可切换。\n")
