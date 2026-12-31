#!/usr/bin/env python3
"""发布审计（v5.5.0 合并 sam 版并修：debug.p12 只查签名引用不误报闸门文案；凭据命中不回显原值）。"""
import re,sys,pathlib
ROOT=pathlib.Path(__file__).resolve().parent.parent
strict="--strict" in sys.argv;fails=[];warns=[]
manifest=(ROOT/"app/AndroidManifest.xml").read_text(encoding="utf-8",errors="ignore")
perms=re.findall(r'uses-permission[^>]*android:name="([^"]+)"',manifest)
print("权限清单:",", ".join(perms))
for p in ("MANAGE_EXTERNAL_STORAGE","QUERY_ALL_PACKAGES","REQUEST_INSTALL_PACKAGES"):
    if any(p in x for x in perms):warns.append(p+" 在用（个人版需要，公开版复核）")
if 'usesCleartextTraffic="true"' in manifest:warns.append("usesCleartextTraffic=true（局域网需要）")
if 'android:debuggable="true"' in manifest:fails.append("debuggable=true 不得进正式包")
build=(ROOT/"build.sh").read_text(encoding="utf-8",errors="ignore")
core=(ROOT/"app/web/core.js").read_text(encoding="utf-8",errors="ignore")
vn=re.search(r'VERSION_NAME="\$\{VERSION_NAME:-([^}]+)\}"',build);vc=re.search(r'VERSION_CODE="\$\{VERSION_CODE:-([^}]+)\}"',build);av=re.search(r"APP_VERSION='([^']+)'",core)
if not(vn and av and vn.group(1)==av.group(1)):fails.append("版本不一致")
else:print(f"版本一致: {vn.group(1)}/code{vc.group(1) if vc else '?'}")
if "EXPECTED_CERT_SHA256" not in build:fails.append("build.sh 缺证书钉死")
# 只拦把 debug.p12 当签名钥匙用的行，闸门/注释提及不误报
for line in build.splitlines():
    if "debug.p12" in line and re.search(r'(?i)(keystore|sign|apksigner|jarsigner|--ks\b)',line) and "die" not in line and "隔离" not in line:
        fails.append("build.sh 疑似用 debug.p12 签名")
pat=re.compile(r'(?i)(api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|client[_-]?secret|secret|password|token)\s*[:=]\s*["\'][A-Za-z0-9_\-]{16,}["\']|sk-[A-Za-z0-9_\-]{16,}|BEGIN (?:RSA |EC )?PRIVATE KEY')
for f in list((ROOT/"app/src").rglob("*.java"))+list((ROOT/"app/web").glob("*.js"))+list((ROOT/"docs").rglob("*.md")):
    t=f.read_text(encoding="utf-8",errors="ignore")
    for m in pat.finditer(t):
        if "example" in m.group(0).lower() or "test" in m.group(0).lower():continue
        fails.append(f"疑似硬编码凭据 {f.relative_to(ROOT)}（原值不回显）")

for kf in list(ROOT.rglob("*.keystore"))+list(ROOT.rglob("*.jks"))+list(ROOT.rglob("*.p12")):
    if "build" in kf.parts or "output" in kf.parts: continue
    if kf.name=="debug.p12": warns.append("debug.p12 测试钥匙随包（只供重打包测试签名，公开源码须评估）")
    else: fails.append(f"疑似签名钥匙文件 {kf.relative_to(ROOT)}")
for w in warns:print("WARN",w)
for f in fails:print("FAIL",f)
if fails or (strict and warns):print("RELEASE_AUDIT_FAIL");sys.exit(1)
print(f"RELEASE_AUDIT_OK warns={len(warns)}")
