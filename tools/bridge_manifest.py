#!/usr/bin/env python3
"""生成/校验 bridge_api_manifest.json（v9.1.3 阶段1）。

口径：
- JS 暴露方法 = Bridge 继承链各层中带 @JavascriptInterface 的 public 方法
  （反射 Bridge.class.getMethods() 可发现，含 javac 为 package-private
  中间层生成的 public synthetic bridge 转发方法，注解随之复制）。
- dispatchOnly = public 但无注解、只能经 callAsync->dispatch 进入的方法
  （过 InjectGuard/取消登记，JS 直达会绕过闸门，故不加注解）。
用法: python3 tools/bridge_manifest.py [--check] [--out PATH]
默认写 releases/<build.sh版本>/bridge_api_manifest.json；--check 只比对不写。
"""
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app/src/com/lvmancang/apkaistudio")
WEB = os.path.join(ROOT, "app/web")
_bs = read(os.path.join(ROOT, "build.sh")) if False else open(os.path.join(ROOT, "build.sh"), encoding="utf-8").read()
_m = re.search(r"VERSION_NAME:-([0-9.]+)", _bs)
VERSION = _m.group(1) if _m else "unknown"
DEFAULT_OUT = os.path.join(ROOT, "releases/%s/bridge_api_manifest.json" % VERSION)

CATEGORY_BY_CLASS = {
    "BridgeCore": "任务取消/查询",
    "BridgeMcpHttp": "MCP/HTTP",
    "BridgeDevice": "应用信息",
    "BridgeWorkspaceOpen": "工作区",
    "BridgeWorkspaceFiles": "文件读写",
    "BridgePack": "构建控制",
    "BridgeSearchFiles": "文件读写",
    "BridgePlugin": "应用信息",
    "BridgeCapture": "抓包控制",
    "BridgeBundle": "抓包控制",
    "BridgeShellSandbox": "文件读写",
    "BridgeManifestDexEdit": "APK/DEX分析",
    "BridgeInstall": "构建控制",
    "BridgeSnapshot": "工作区",
    "BridgeDexTools": "APK/DEX分析",
    "BridgeAnalysis": "APK/DEX分析",
    "BridgeMiscUpdate": "MCP/HTTP",
    "Bridge": "任务取消/查询",
}
CATEGORY_OVERRIDE = {
    "httpPost": "MCP/HTTP", "deviceInfo": "应用信息",
    "listApps": "应用信息", "appIconInfo": "应用信息",
    "readFile": "文件读写", "writeFile": "文件读写",
    "readFileRange": "文件读写", "readHex": "文件读写",
    "openWorkspace": "工作区", "listDir": "工作区",
    "searchWorkspace": "工作区", "packApk": "构建控制",
    "packVersion": "构建控制", "installApk": "构建控制",
    "cancelCall": "任务取消/查询", "cancelAgentCalls": "任务取消/查询",
    "taskOp": "任务取消/查询", "callAsync": "任务取消/查询",
    "callAsyncMode": "任务取消/查询",
}


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def chain():
    order, cur = [], "Bridge"
    while cur and cur != "Object":
        order.append(cur)
        text = read(os.path.join(SRC, cur + ".java"))
        m = re.search(r"\bclass\s+" + cur + r"\s+extends\s+(\w+)", text)
        cur = m.group(1) if m else None
    return order


def parse_params(raw):
    raw = raw.strip()
    if not raw:
        return [], []
    types, names = [], []
    for part in raw.split(","):
        part = " ".join(part.strip().split())
        if not part:
            continue
        toks = [t for t in part.split(" ") if t != "final"]
        types.append(" ".join(toks[:-1]))
        names.append(toks[-1])
    return types, names


def main():
    check = "--check" in sys.argv
    out = DEFAULT_OUT
    if "--out" in sys.argv:
        out = sys.argv[sys.argv.index("--out") + 1]
    classes = chain()
    methods, dispatch_only, stray = [], [], []
    text_occurrences = 0
    for cls in classes:
        text = read(os.path.join(SRC, cls + ".java"))
        text_occurrences += text.count("@JavascriptInterface")
        ann_spans = []
        for m in re.finditer(
                r"@JavascriptInterface\s*\n\s*public\s+([\w<>\[\].]+)\s+(\w+)\s*\(([^)]*)\)",
                text, re.S):
            ann_spans.append(m.span())
            ptypes, pnames = parse_params(m.group(3))
            name = m.group(2)
            methods.append({
                "jsName": name,
                "signature": "%s(%s)" % (name, ",".join(ptypes)),
                "declaringClass": cls,
                "returnType": m.group(1),
                "parameterTypes": ptypes,
                "parameterNames": pnames,
                "annotation": "@JavascriptInterface",
                "public": True,
                "category": CATEGORY_OVERRIDE.get(
                    name, CATEGORY_BY_CLASS.get(cls, "其他")),
            })
        # 错位注解：注解行之后跳过注释/空行，下一行不是 public 方法
        lines = text.split("\n")
        for i, line in enumerate(lines):
            if line.strip() != "@JavascriptInterface":
                continue
            j = i + 1
            while j < len(lines) and (
                    not lines[j].strip()
                    or lines[j].strip().startswith(("/*", "*", "//"))):
                j += 1
            nxt = lines[j].strip() if j < len(lines) else ""
            if not nxt.startswith("public "):
                stray.append({"declaringClass": cls, "line": i + 1,
                              "nextDeclaration": nxt[:120]})
        # dispatchOnly：public 非 abstract 方法且无注解（排除构造器/抽象声明）
        for m in re.finditer(
                r"^[ ]{4}public\s+(?!abstract\b)([\w<>\[\].]+)\s+(\w+)\s*\(([^)]*)\)\s*(?:throws[^{;]*)?\{",
                text, re.M | re.S):
            if any(s <= m.start() <= e for s, e in ann_spans):
                continue
            # 注解紧贴在声明上一行才算已注解
            before = text[:m.start()].rstrip()
            if before.endswith("@JavascriptInterface"):
                continue
            ptypes, pnames = parse_params(m.group(3))
            dispatch_only.append({
                "jsName": m.group(2),
                "dispatchSignature": "%s(%s)" % (m.group(2), ",".join(ptypes)),
                "declaringClass": cls,
                "returnType": m.group(1),
                "parameterTypes": ptypes,
                "parameterNames": pnames,
                "annotation": None,
                "public": True,
                "access": "callAsync dispatch only（无 @JavascriptInterface，JS 不可直达）",
            })
    methods.sort(key=lambda x: (x["jsName"], x["signature"]))
    dispatch_only.sort(key=lambda x: (x["jsName"], x["dispatchSignature"]))

    bridge_text = read(os.path.join(SRC, "Bridge.java"))
    handled = sorted(set(re.findall(r'"(\w+)"\.equals\(m\)', bridge_text)))
    disp_text = read(os.path.join(SRC, "BridgeDispatch.java"))
    known = sorted(set(re.findall(
        r'"(\w+)"', disp_text.split("KNOWN", 1)[1].split("));", 1)[0])))
    direct_js, bridge_call_js = set(), set()
    for path in sorted(glob.glob(os.path.join(WEB, "*.js"))):
        t = read(path)
        direct_js |= set(re.findall(r"\bB\.(\w+)", t))
        bridge_call_js |= set(re.findall(r"bridgeCall\('(\w+)'", t))
    ann_names = sorted(set(m["jsName"] for m in methods))
    manifest = {
        "schemaVersion": 1,
        "generatedBy": "tools/bridge_manifest.py",
        "bridgeObjectName": "AndroidBridge",
        "entryClass": "com.lvmancang.apkaistudio.Bridge",
        "inheritanceChain": classes,
        "counts": {
            "jsExposedSignatures": len(methods),
            "jsExposedUniqueNames": len(ann_names),
            "overloadNames": sorted(
                n for n in ann_names
                if sum(1 for m in methods if m["jsName"] == n) > 1),
            "dispatchOnlySignatures": len(dispatch_only),
            "dispatchHandledNames": len(handled),
            "dispatchKnownNames": len(known),
            "directJsNames": len(direct_js),
            "bridgeCallJsNames": len(bridge_call_js),
            "annotationTextOccurrencesInChain": text_occurrences,
            "strayAnnotations": len(stray),
        },
        "countExplanation139vs142": (
            "139 = 带 @JavascriptInterface 的 public 方法签名数（含 callAsync "
            "两个重载，唯一名 138），反射 Bridge.getMethods() 实测一致。"
            "142 = v9.1.0 MainActivity.java 中 '@JavascriptInterface' 文本"
            "出现次数：139 个真注解 + 1 个错位注解（曾落在包私有 "
            "confirmSandboxTreeDead(Process,...) 上，非 public、参数不可 "
            "JS 转换，WebView 本就不暴露，v9.1.3 已移除）+ 2 处注释提及。"
            "v9.1.1 拆分后文本出现 143（BridgeCore 类头注释多 1 处提及）。"
            "runShellSandboxed 两重载历来无注解、只走 dispatch，不是差异项。"),
        "methods": methods,
        "dispatchOnly": dispatch_only,
        "strayAnnotations": stray,
        "dispatch": {
            "handledNames": handled,
            "knownNames": known,
            "handledNotKnown": sorted(set(handled) - set(known)),
            "knownNotHandled": sorted(set(known) - set(handled)),
            "directJsNames": sorted(direct_js),
            "directJsNotExposed": sorted(direct_js - set(ann_names)),
            "bridgeCallJsNames": sorted(bridge_call_js),
            "bridgeCallJsNotKnown": sorted(bridge_call_js - set(known)),
        },
    }
    payload = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    if check:
        old = read(out) if os.path.exists(out) else ""
        if old != payload:
            print("BRIDGE_MANIFEST_STALE %s（重跑 tools/bridge_manifest.py）" % out)
            return 1
        print("BRIDGE_MANIFEST_OK signatures=%d unique=%d dispatchOnly=%d"
              % (len(methods), len(ann_names), len(dispatch_only)))
        return 0
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, "w", encoding="utf-8") as f:
        f.write(payload)
    print("BRIDGE_MANIFEST_WRITTEN %s signatures=%d unique=%d dispatchOnly=%d stray=%d"
          % (out, len(methods), len(ann_names), len(dispatch_only), len(stray)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
