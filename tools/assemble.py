#!/usr/bin/env python3
"""把 app/web/ 源码拼成 app/assets/index.html。

校验（任一不过直接失败，不写半成品）：
- index.tpl.html 中的 /*@文件*/ 占位符必须恰好是 EXPECTED 集合、各出现一次；
- 被引用的 web 源文件必须存在且非空；
- 拼接结果不得残留任何 /*@...*/ 占位符（源文件里嵌套占位符也会被抓到）；
- 结果必须含 APP_VERSION 定义（前端版本单一来源，build.sh 再与包版本比对）。
写入走同目录临时文件 + os.replace 原子替换，失败不截断旧 index.html。
"""
import os
import pathlib
import re
import sys
import tempfile

EXPECTED = ["style.css", "core.js", "task.js", "policy.js", "request.js",
            "chat.js", "agent.js", "closedloop.js", "delivery.js",
            "longtask.js", "v900.js", "v901.js", "v902.js", "v903.js", "v904.js", "v905.js", "v906.js", "v907.js", "v908.js", "v909.js", "v9015.js", "v9013.js", "v9014.js", "v9016.js", "v9017.js", "v9018.js", "v910.js", "v913.js", "v916.js", "v917.js", "v918.js", "v919.js", "v1000.js", "loop.js"]
PLACEHOLDER = re.compile(r"/\*@([\w.]+)\*/")


def fail(msg):
    print(f"ERROR assemble: {msg}", file=sys.stderr)
    sys.exit(1)


def main():
    app = pathlib.Path(__file__).resolve().parent.parent / "app"
    web = app / "web"
    tpl_path = web / "index.tpl.html"
    if not tpl_path.is_file():
        fail(f"模板不存在: {tpl_path}")
    tpl = tpl_path.read_text(encoding="utf-8")

    found = PLACEHOLDER.findall(tpl)
    if sorted(found) != sorted(EXPECTED):
        fail(f"占位符集合不对: 模板里是 {found}，期望恰好 {EXPECTED} 各一次"
             "（改前端结构时同步改 tools/assemble.py 的 EXPECTED）")

    sources = {}
    for name in EXPECTED:
        p = web / name
        if not p.is_file():
            fail(f"占位符引用的源文件不存在: {p}")
        text = p.read_text(encoding="utf-8")
        if not text.strip():
            fail(f"源文件为空: {p}")
        sources[name] = text

    out = PLACEHOLDER.sub(lambda m: sources[m[1]], tpl)

    leftover = PLACEHOLDER.findall(out)
    if leftover:
        fail(f"拼接结果残留未展开占位符 {leftover}（源文件里嵌套了 /*@...*/?）")
    m = re.search(r"APP_VERSION\s*=\s*'([^']+)'", out)
    if not m:
        fail("拼接结果找不到 APP_VERSION 定义（core.js 版本单一来源丢了？）")
    for marker in ("checkUpdate", "updateDot", "updateBox",
                   "downloadUpdate", "installUpdate", "TaskEngine",
                   "task_plan", "page-task", "Loop34"):
        if marker not in out:
            fail(f"拼接结果缺功能标记 {marker}"
                 "（app/web 源与产物分叉？先把产物改动回灌 web 源）")
    if len(out) < 10000:
        fail(f"拼接结果异常小（{len(out)} 字符），疑似源文件截断")

    if "--check" in sys.argv:
        cur = app / "assets" / "index.html"
        if not cur.is_file():
            fail("--check: app/assets/index.html 不存在")
        if cur.read_text(encoding="utf-8") != out:
            fail("--check: app/assets/index.html 与 app/web/ 源拼接结果不一致"
                 "（只改了产物或只改了源；请改 app/web/ 后重跑 assemble）")
        print(f"ASSEMBLE_CHECK_OK {len(out.encode('utf-8'))} bytes APP_VERSION={m[1]}")
        return
    assets = app / "assets"
    assets.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=str(assets), prefix=".index-", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(out)
        os.replace(tmp, assets / "index.html")
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    print(f"ASSEMBLE_OK app/assets/index.html {len(out.encode('utf-8'))} bytes "
          f"APP_VERSION={m[1]}")


if __name__ == "__main__":
    main()
