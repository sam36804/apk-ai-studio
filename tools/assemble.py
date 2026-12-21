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

EXPECTED = ["style.css", "core.js", "task.js", "chat.js", "agent.js", "loop.js"]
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
    if len(out) < 10000:
        fail(f"拼接结果异常小（{len(out)} 字符），疑似源文件截断")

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
