#!/usr/bin/env python3
"""APK 产物结构断言（build.sh 签前/签后、run_all 夹具校验共用）。

用法:
  verify_apk.py [--strict] <apk>  --strict 另查阶段3 .so/许可证/jadx/DexKit 标记（build.sh 用）
  verify_apk.py <apk>            断言必需条目齐全、dex 魔数、index 无残留占位符
  verify_apk.py --jar <jar>      断言文件是合法 zip/jar（抓 404 HTML 冒充 jar）

只查结构，不查签名（签名由 apksigner verify + 证书指纹钉死负责）、
不查对齐（zipalign -c 负责）、不查包名/版本（aapt2 dump badging 负责）。
任一断言不过打印全部问题并以非零退出。
"""
import re
import sys
import zipfile

REQUIRED = ["classes.dex", "AndroidManifest.xml", "resources.arsc",
            "assets/index.html", "META-INF/xposed/module.prop",
            "META-INF/xposed/java_init.list",
            "META-INF/xposed/scope.list"]
# 阶段3 起新构建必需（--strict，build.sh 用）；run_all 夹具是旧版
# v5.1.1 包无这些条目，默认模式不查，避免夹具校验假失败
STRICT_REQUIRED = [
            # DexKit native（只 arm64）+ 第三方许可证随包
            "lib/arm64-v8a/libdexkit.so",
            "assets/licenses/LICENSE-jadx.txt",
            "assets/licenses/LICENSE-dexkit.txt",
            "assets/licenses/LICENSE-gson.txt",
            "assets/licenses/LICENSE-slf4j.txt",
            "assets/licenses/LICENSE-flatbuffers.txt",
            "assets/licenses/LICENSE-kotlin.txt",
            "assets/licenses/LICENSE-dexlib2.txt"]


def check_jar(path):
    if not zipfile.is_zipfile(path):
        print(f"ERROR verify_apk: {path} 不是合法 zip/jar"
              "（可能是下载失败的 HTML 错误页）", file=sys.stderr)
        return 1
    with zipfile.ZipFile(path) as z:
        bad = z.testzip()
        if bad is not None:
            print(f"ERROR verify_apk: {path} 内条目损坏: {bad}", file=sys.stderr)
            return 1
        print(f"JAR_OK {path} {len(z.namelist())} entries")
    return 0


def check_apk(path, strict=False):
    problems = []
    if not zipfile.is_zipfile(path):
        print(f"ERROR verify_apk: {path} 不是合法 zip/APK", file=sys.stderr)
        return 1
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        name_set = set(names)
        if len(names) != len(name_set):
            problems.append("zip 内有重名条目")
        for req in REQUIRED + (STRICT_REQUIRED if strict else []):
            if req not in name_set:
                problems.append(f"缺必需条目 {req}")
            elif z.getinfo(req).file_size == 0:
                problems.append(f"必需条目为空 {req}")
        if "classes.dex" in name_set:
            with z.open("classes.dex") as f:
                magic = f.read(8)
            if not magic.startswith(b"dex\n"):
                problems.append(f"classes.dex 魔数不对: {magic!r}")
        if "assets/index.html" in name_set:
            index = z.read("assets/index.html").decode("utf-8", "replace")
            leftover = re.findall(r"/\*@([\w.]+)\*/", index)
            if leftover:
                problems.append(f"assets/index.html 残留未展开占位符 {leftover}")
            if not re.search(r"APP_VERSION\s*=\s*'[^']+'", index):
                problems.append("assets/index.html 找不到 APP_VERSION 定义")
            for marker in ("checkUpdate", "updateDot", "updateBox",
                           "downloadUpdate", "installUpdate", "TaskEngine",
                           "task_plan", "page-task"):
                if marker not in index:
                    problems.append(
                        f"assets/index.html 缺功能标记 {marker}（前端源码/产物分叉？）")
        # 现代 LSPosed 完整性：模块坏了不能 BUILD_OK 假绿
        if "assets/xposed_init" in name_set:
            problems.append("残留 legacy assets/xposed_init（会显示 legacy）")
        if "META-INF/xposed/java_init.list" in name_set:
            init = z.read("META-INF/xposed/java_init.list").decode(
                "utf-8", "replace").strip()
            if init != "com.lvmancang.apkaistudio.HookEntry":
                problems.append(f"java_init.list 入口不对: {init!r}")
        if "META-INF/xposed/module.prop" in name_set:
            prop = z.read("META-INF/xposed/module.prop").decode(
                "utf-8", "replace")
            for kv in ("minApiVersion=101", "targetApiVersion=102",
                       "staticScope=false"):
                if kv not in prop:
                    problems.append(f"module.prop 缺 {kv}")
        if "AndroidManifest.xml" in name_set:
            man = z.read("AndroidManifest.xml")
            for key in ("XposedProvider", "XposedService",
                        "PluginConfigProvider"):
                if key.encode("utf-16le") not in man and key.encode() not in man:
                    problems.append(f"AndroidManifest 缺声明 {key}")
            for key in ("xposedmodule", "xposedminversion", "xposedscope"):
                if key.encode("utf-16le") in man or key.encode() in man:
                    problems.append(f"AndroidManifest 残留 legacy 声明 {key}")
        # 阶段3 多 dex：标记在任一 classes*.dex 中即可（d8 分 dex
        # 不保证 app 类都在主 dex），每个 dex 魔数逐个验
        dex_names = sorted(
            (n for n in names if re.fullmatch(r"classes\d*\.dex", n)),
            key=lambda n: (len(n), n))
        if dex_names:
            all_dex = b""
            for dn in dex_names:
                data = z.read(dn)
                if not data.startswith(b"dex\n"):
                    problems.append(f"{dn} 魔数不对: {data[:8]!r}")
                all_dex += data
            for key in (b"HookEntry", b"PluginConfigProvider", b"INJECTED",
                        b"io/github/libxposed/api/XposedModule",
                        b"io/github/libxposed/service/XposedProvider") + (
                        (b"JadxBackend", b"DexKitBackend",
                         b"jadx/api/JadxDecompiler",
                         b"org/luckypray/dexkit/DexKitBridge")
                        if strict else ()):
                if key not in all_dex:
                    problems.append(f"全部 dex 缺类/标记 {key.decode()}")
            if b"de/robv/android/xposed" in all_dex:
                problems.append("dex 残留 legacy de.robv API 引用")
        # DexKit .so 必须存储不压缩（extractNativeLibs=false 直接
        # mmap）且为 ELF；对齐由 zipalign -c -P 16 负责
        if "lib/arm64-v8a/libdexkit.so" in name_set:
            info = z.getinfo("lib/arm64-v8a/libdexkit.so")
            if info.compress_type != zipfile.ZIP_STORED:
                problems.append("libdexkit.so 未存储不压缩入包"
                                "（extractNativeLibs=false 无法 mmap）")
            with z.open("lib/arm64-v8a/libdexkit.so") as f:
                if f.read(4) != b"\x7fELF":
                    problems.append("libdexkit.so 不是 ELF 文件")
        dex_entries = [n for n in names
                       if re.fullmatch(r"classes\d*\.dex", n)]
        info = (f"{path}: {len(names)} entries, dex={dex_entries}, "
                f"classes.dex={z.getinfo('classes.dex').file_size if 'classes.dex' in name_set else 0} bytes")
    if problems:
        for p in problems:
            print(f"ERROR verify_apk: {p}", file=sys.stderr)
        print(f"APK_STRUCTURE_FAIL {info}", file=sys.stderr)
        return 1
    print(f"APK_STRUCTURE_OK {info}")
    return 0


def main(argv):
    if len(argv) == 3 and argv[1] == "--jar":
        return check_jar(argv[2])
    if len(argv) == 2 and not argv[1].startswith("--"):
        return check_apk(argv[1])
    if len(argv) == 3 and argv[1] == "--strict":
        return check_apk(argv[2], strict=True)
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
