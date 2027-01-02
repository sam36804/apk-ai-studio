#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export LANG=C.UTF-8 LC_ALL=C.UTF-8
die(){ echo "ERROR: $*" >&2; exit 1; }
warn(){ echo "WARNING: $*" >&2; }

# ---- 版本（单一来源；界面 APP_VERSION 在 app/web/core.js，必须同步）----
VERSION_NAME="${VERSION_NAME:-10.0.0}"
VERSION_CODE="${VERSION_CODE:-186}"
# 环境变量覆盖必须校验：防路径穿越（../、/）与畸形版本写进产物名/Manifest
if ! printf '%s' "$VERSION_NAME" | grep -Eq '^[0-9]+\.[0-9]+(\.[0-9]+)?([.-][0-9A-Za-z]+)*$'; then
  die "VERSION_NAME 非法: '$VERSION_NAME'（只允许 x.y、x.y.z 或带后缀，不许 / 与 ..）"
fi
if ! printf '%s' "$VERSION_CODE" | grep -Eq '^[1-9][0-9]*$' \
   || [ "$VERSION_CODE" -gt 2100000000 ]; then
  die "VERSION_CODE 非法: '$VERSION_CODE'（只允许 1..2100000000 整数）"
fi
# CI 中禁止放行口：ALLOW_* 任一设置即失败，防假绿
if [ "${CI:-}" = "true" ]; then
  for v in ALLOW_UNPINNED_CERT ALLOW_VERSION_MISMATCH ALLOW_OVERWRITE; do
    if [ -n "${!v:-}" ]; then die "CI 禁止设置 $v（放行口仅本地演练）"; fi
  done
fi
EXPECTED_PACKAGE="com.lvmancang.apkaistudio"
# 正式证书 SHA-256 指纹钉死（v2.8.4 正式包实测）。local/secret 签名后必须
# 逐字相等，否则失败——secret 配错钥匙不再静默产出不可覆盖升级的包。
# 换正式钥匙时：改这里的默认值（并知晓旧版将不能覆盖升级），不要靠环境变量绕过。
# ALLOW_UNPINNED_CERT=1 仅供换钥匙演练，正式构建/CI 不要设置。
EXPECTED_CERT_SHA256="b8967ac6f5be6344df2a0259cbdffac76cd6dd12cd336a8fa721f29e9104c9aa"

# ---- 工具链钉版：JDK 17 / build-tools 35.0.0 / android-34 ----
# 优先环境变量 TOOLS / JAVA_HOME / BT / ANDROID_JAR；其次工程内 toolchain/；
# 最后才借用别工程 kaiadan_apk 的工具链（大字警告，版本仍逐项校验）。
if [ -z "${TOOLS:-}" ]; then
  if [ -d "$PWD/toolchain" ]; then
    TOOLS="$PWD/toolchain"
  else
    TOOLS="$HOME/workspace/kaiadan_apk/tools"
    warn "未设 TOOLS 且无工程内 toolchain/，借用别工程工具链 $TOOLS（版本仍校验；建议设 TOOLS/JAVA_HOME/BT/ANDROID_JAR 或放 toolchain/）"
  fi
fi
export JAVA_HOME="${JAVA_HOME:-$TOOLS/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="${BT:-$TOOLS/android-sdk/build-tools/35.0.0}"
ANDROID_JAR="${ANDROID_JAR:-$TOOLS/android-sdk/platforms/android-34/android.jar}"
APP="$PWD/app"; BUILD="$PWD/build"

for cmd in python3 zip; do
  command -v "$cmd" >/dev/null 2>&1 || die "缺命令 $cmd"
done
for tool in "$JAVA_HOME/bin/java" "$JAVA_HOME/bin/javac" "$JAVA_HOME/bin/keytool" \
            "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner"; do
  [ -x "$tool" ] || die "工具链缺失或不可执行: $tool（检查 JAVA_HOME/BT）"
done
[ -f "$ANDROID_JAR" ] || die "ANDROID_JAR 不存在: $ANDROID_JAR"
JAVA_VER="$("$JAVA_HOME/bin/java" -version 2>&1 | head -n 1 || true)"
JAVA_MAJOR="$(printf '%s' "$JAVA_VER" | sed -n 's/.*version "\([0-9]*\).*/\1/p')"
[ "$JAVA_MAJOR" = "17" ] || die "JDK 必须钉 17（CI temurin 17），当前: $JAVA_VER（JAVA_HOME=$JAVA_HOME）"
if [ -f "$BT/source.properties" ]; then
  BT_REV="$(sed -n 's/^Pkg\.Revision=//p' "$BT/source.properties" | head -n 1)"
  [ "$BT_REV" = "35.0.0" ] || die "build-tools 必须钉 35.0.0，当前 $BT 为 ${BT_REV:-未知}"
else
  warn "$BT 无 source.properties，无法核 build-tools 版本（期望 35.0.0）"
fi
ANDROID_PROPS="$(dirname "$ANDROID_JAR")/source.properties"
if [ -f "$ANDROID_PROPS" ]; then
  API_LEVEL="$(sed -n 's/^AndroidVersion\.ApiLevel=//p' "$ANDROID_PROPS" | head -n 1)"
  [ "$API_LEVEL" = "34" ] || die "android.jar 必须钉 android-34，当前 $ANDROID_JAR ApiLevel=${API_LEVEL:-未知}"
fi
# 纯克隆缺 libs 二进制（连接器只推文本）：缺任一受管依赖时先按 sha256 拉取，
# 校验不过 fetch_libs 直接失败，绝不带缺件继续构建。本地齐全时零网络。
for jar in libs/dexlib2-2.5.2.jar libs/guava-27.1-android.jar libs/jadx-core-1.5.6.jar \
           libs/dexkit-2.3.1.aar libs/dexkit-2.3.1-classes.jar app/lib/arm64-v8a/libdexkit.so; do
  if [ ! -f "$PWD/$jar" ]; then
    echo "缺 $jar，运行 tools/fetch_libs.py 拉取钉版依赖"
    python3 tools/fetch_libs.py || die "fetch_libs 拉取依赖失败"
    break
  fi
done
# libs/apksigner.jar 是编译/d8 依赖，必须是真 jar；libs/apksig.jar 是历史
# 404 HTML（未被任何构建引用），只警告不失败，待从仓库删除（见 README）。
python3 tools/verify_apk.py --jar "$PWD/libs/apksigner.jar" >/dev/null \
  || die "libs/apksigner.jar 不是合法 jar，拒绝构建"
if [ -f "$PWD/libs/apksig.jar" ] \
   && ! python3 tools/verify_apk.py --jar "$PWD/libs/apksig.jar" >/dev/null 2>&1; then
  warn "libs/apksig.jar 不是合法 jar（历史 404 HTML，未被构建引用）；请删除该文件并 git rm --cached libs/apksig.jar，勿再提交"
fi

# 前端 APP_VERSION 与包版本必须一致（并行改版 interim 试构建可用
# ALLOW_VERSION_MISMATCH=1 显式放行，正式构建不要设置）
APP_VERSION_JS="$(sed -n "s/.*APP_VERSION[[:space:]]*=[[:space:]]*'\([^']*\)'.*/\1/p" "$APP/web/core.js" | head -n 1)"
[ -n "$APP_VERSION_JS" ] || die "app/web/core.js 找不到 APP_VERSION 定义"
if [ "$APP_VERSION_JS" != "$VERSION_NAME" ]; then
  if [ "${ALLOW_VERSION_MISMATCH:-}" = "1" ]; then
    warn "APP_VERSION($APP_VERSION_JS) != VERSION_NAME($VERSION_NAME)，ALLOW_VERSION_MISMATCH=1 显式放行（仅试构建）"
  else
    die "APP_VERSION($APP_VERSION_JS) != VERSION_NAME($VERSION_NAME)：先同步 app/web/core.js 的 APP_VERSION 再构建（试构建可 ALLOW_VERSION_MISMATCH=1）"
  fi
fi

# ---- CI 判定：CI=true 或 GITHUB_ACTIONS=true（大小写不敏感）----
is_ci(){
  local v
  for v in "${CI:-}" "${GITHUB_ACTIONS:-}"; do
    case "$(printf '%s' "$v" | tr '[:upper:]' '[:lower:]')" in
      true) return 0 ;;
    esac
  done
  return 1
}

# ---- 签名模式（绝不冒充正式签名）----
# 1) 本地有 release.keystore：正式签名，签后指纹必须等于钉死值。
# 2) 无 keystore 但注入 RELEASE_KEYSTORE_B64(+RELEASE_KS_PASS，RELEASE_KEY_PASS
#    缺省同 KS_PASS，RELEASE_ALIAS 缺省 apkstudio)：解码到临时文件签名，
#    用完即删，B64 解码后立即 unset；签后指纹必须等于钉死值（配错 secret 直接失败）。
# 3) CI 且无上述 secret：一次性临时钥匙，产物名带
#    CI-temp-signed-NOT-upgradeable 标记 + 大字警告，不能覆盖升级。
# 4) 本地无 keystore 非 CI：首次构建生成 release.keystore（新证书，
#    签后打印其指纹，须把 EXPECTED_CERT_SHA256 改成新值后后续构建才放行）。
# 只配了一部分 secret 直接失败，不静默降级成临时签名冒充。
SIGN_MODE="local"; KS_FILE="$PWD/release.keystore"; KS_TMP=""
cleanup_ks_tmp(){ if [ -n "$KS_TMP" ]; then rm -f "$KS_TMP"; fi; }
trap cleanup_ks_tmp EXIT
if [ -f "$PWD/release.keystore" ]; then
  SIGN_MODE="local"
  if [ -n "${RELEASE_KEYSTORE_B64:-}${RELEASE_KS_PASS:-}${RELEASE_KEY_PASS:-}${RELEASE_ALIAS:-}" ]; then
    warn "本地已有 release.keystore，忽略注入的 RELEASE_* secret 环境变量（用本地钥匙签名）"
    unset RELEASE_KEYSTORE_B64 RELEASE_KS_PASS RELEASE_KEY_PASS RELEASE_ALIAS || true
  fi
  if is_ci; then
    warn "CI 环境却存在本地 release.keystore（本不应入库），按本地正式签名构建"
  fi
elif [ -n "${RELEASE_KEYSTORE_B64:-}" ]; then
  [ -n "${RELEASE_KS_PASS:-}" ] \
    || die "已注入 RELEASE_KEYSTORE_B64 但缺 RELEASE_KS_PASS，拒绝构建（不降级临时签名）"
  SIGN_MODE="secret"
  KS_TMP="$(mktemp "${TMPDIR:-/tmp}/apkstudio-release-XXXXXX.keystore")"
  chmod 600 "$KS_TMP"
  if ! printf '%s' "$RELEASE_KEYSTORE_B64" | base64 -d > "$KS_TMP" 2>/dev/null \
     || [ ! -s "$KS_TMP" ]; then
    die "RELEASE_KEYSTORE_B64 不是合法 base64 或解码为空，拒绝构建"
  fi
  unset RELEASE_KEYSTORE_B64
  KS_FILE="$KS_TMP"
  export RELEASE_KEY_PASS="${RELEASE_KEY_PASS:-$RELEASE_KS_PASS}"
  RELEASE_ALIAS="${RELEASE_ALIAS:-apkstudio}"
elif [ -n "${RELEASE_KS_PASS:-}${RELEASE_KEY_PASS:-}${RELEASE_ALIAS:-}" ]; then
  die "只配了 RELEASE_KS_PASS/RELEASE_KEY_PASS/RELEASE_ALIAS 却缺 RELEASE_KEYSTORE_B64，拒绝构建（不降级临时签名）"
elif is_ci; then
  SIGN_MODE="ci-temp"
  KS_TMP="$(mktemp "${TMPDIR:-/tmp}/apkstudio-ci-temp-XXXXXX.keystore")"
  rm -f "$KS_TMP"  # keytool 要求目标不存在；路径仍由 mktemp 随机生成
  KS_FILE="$KS_TMP"
else
  SIGN_MODE="local-new"
fi
if [ "$SIGN_MODE" = "ci-temp" ]; then
  OUT="$PWD/output/APK_AI工坊_v${VERSION_NAME}_CI-temp-signed-NOT-upgradeable.apk"
else
  OUT="$PWD/output/APK_AI工坊_v${VERSION_NAME}.apk"
fi
# 同版不覆盖已有好包（重打同版须显式 ALLOW_OVERWRITE=1）
if [ -e "$OUT" ] && [ "${ALLOW_OVERWRITE:-}" != "1" ]; then
  die "产物已存在，拒绝同版覆盖: $OUT（确认要重打同版请 ALLOW_OVERWRITE=1 bash build.sh）"
fi
# v5.5.0 debug.p12 隔离闸门：随包测试钥匙只供 Packer 重打包测试签名，
# 绝不参与工坊自身正式签名。签名钥匙路径/别名一旦指向 debug 资产直接失败。
case "$KS_FILE" in
  *debug.p12|*/assets/*) die "签名钥匙指向测试资产 $KS_FILE，拒绝构建（debug.p12 不参与正式签名）" ;;
esac
if grep -E 'apksigner" sign' build.sh | grep -v 'grep -q' | grep -q 'debug'; then
  die "build.sh 引用 debug.p12 作签名钥匙，拒绝构建"
fi
echo "SIGN_MODE=$SIGN_MODE VERSION_NAME=$VERSION_NAME VERSION_CODE=$VERSION_CODE"

python3 tools/assemble.py --check \
  || die "app/web 源码与 app/assets/index.html 分叉，先回灌/重新 assemble 再构建"
python3 tools/assemble.py
rm -rf "$BUILD"; mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$PWD/output"
"$BT/aapt2" compile --dir "$APP/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" -A "$APP/assets" \
  --java "$BUILD/gen" --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$BUILD/res.zip"
find "$APP/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
[ -s "$BUILD/sources.txt" ] || die "没找到 Java 源文件"
# libxposed API 102 compileOnly（框架运行时提供，绝不进 dex）；
# service/interface 102 官方 jar 进 dex（Apache-2.0；须 build-tools 35，34 的 d8 处理其 Java17 class 会 NPE）。
for jar in libs/libxposed-api-102.jar libs/libxposed-service-102.jar libs/libxposed-interface-102.jar; do
  python3 tools/verify_apk.py --jar "$PWD/$jar" >/dev/null \
    || die "$jar 不是合法 jar，拒绝构建"
done
# dexlib2 结构级后端（org.smali:dexlib2:2.5.2 BSD-3 + guava 27.1-android
# Apache-2.0 + jsr305 3.0.2 Apache-2.0，均 Maven Central 官方源）：
# 三 jar 编译+d8 进 dex；许可证随包 app/assets/licenses/ + 源码 libs/。
# 阶段3 jadx 只读反编译（io.github.skylot:jadx-core/jadx-dex-input/
# jadx-input-api/jadx-zip 1.5.6 Apache-2.0 + slf4j-api 2.0.18 MIT +
# gson 2.14.0 Apache-2.0）与 DexKit 混淆定位（org.luckypray:dexkit
# 2.3.1，非 Core Apache-2.0/Core LGPL-3.0 + flatbuffers-java 23.5.26
# + kotlin-stdlib 1.5.0，均 Maven Central 官方源）：jar 编译+d8 进
# dex（方法数超 64K 走多 dex，见下）；DexKit 只打包 arm64-v8a 的
# libdexkit.so（app/lib/，存储不压缩入包 + zipalign -P 16 对齐，
# Manifest extractNativeLibs=false 直接 mmap，4K/16K 页均可）。
# dexkit-2.3.1.aar 原件留 libs/ 溯源，classes.jar 抽为
# dexkit-2.3.1-classes.jar 进 dex。许可证缺一拒绝构建。
for jar in libs/dexlib2-2.5.2.jar libs/guava-27.1-android.jar libs/jsr305-3.0.2.jar libs/jadx-core-1.5.6.jar libs/jadx-dex-input-1.5.6.jar libs/jadx-input-api-1.5.6.jar libs/jadx-zip-1.5.6.jar libs/slf4j-api-2.0.18.jar libs/gson-2.14.0.jar libs/dexkit-2.3.1-classes.jar libs/flatbuffers-java-23.5.26.jar libs/kotlin-stdlib-1.5.0.jar; do
  python3 tools/verify_apk.py --jar "$PWD/$jar" >/dev/null \
    || die "$jar 不是合法 jar，拒绝构建"
done
python3 tools/verify_apk.py --jar "$PWD/libs/dexkit-2.3.1.aar" >/dev/null \
  || die "libs/dexkit-2.3.1.aar 不是合法 AAR(zip)，拒绝构建"
[ -s "$PWD/app/lib/arm64-v8a/libdexkit.so" ] \
  || die "缺 app/lib/arm64-v8a/libdexkit.so，拒绝构建（DexKit native 须随包）"
for lic in app/assets/licenses/LICENSE-dexlib2.txt app/assets/licenses/LICENSE-guava.txt app/assets/licenses/LICENSE-jsr305.txt app/assets/licenses/LICENSE-jadx.txt app/assets/licenses/LICENSE-gson.txt app/assets/licenses/LICENSE-slf4j.txt app/assets/licenses/LICENSE-dexkit.txt app/assets/licenses/LICENSE-flatbuffers.txt app/assets/licenses/LICENSE-kotlin.txt; do
  [ -s "$PWD/$lic" ] || die "缺许可证文件 $lic，拒绝构建（第三方署名须随包）"
  [ -s "$PWD/libs/$(basename "$lic")" ] || die "缺源码侧许可证 libs/$(basename "$lic")，拒绝构建"
done
javac -encoding UTF-8 --release 8 -cp "$ANDROID_JAR:$PWD/libs/apksigner.jar:$PWD/libs/libxposed-api-102.jar:$PWD/libs/libxposed-service-102.jar:$PWD/libs/libxposed-interface-102.jar:$PWD/libs/dexlib2-2.5.2.jar:$PWD/libs/guava-27.1-android.jar:$PWD/libs/jsr305-3.0.2.jar:$PWD/libs/jadx-core-1.5.6.jar:$PWD/libs/jadx-dex-input-1.5.6.jar:$PWD/libs/jadx-input-api-1.5.6.jar:$PWD/libs/jadx-zip-1.5.6.jar:$PWD/libs/slf4j-api-2.0.18.jar:$PWD/libs/gson-2.14.0.jar:$PWD/libs/dexkit-2.3.1-classes.jar:$PWD/libs/flatbuffers-java-23.5.26.jar:$PWD/libs/kotlin-stdlib-1.5.0.jar" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"
if find "$BUILD/classes" -path '*io/github/libxposed/api*' -o -path '*de/robv*' | grep -q .; then
  die "libxposed API/legacy 类混进了 app classes，拒绝构建（API 只能 compileOnly）"
fi
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
[ -s "$BUILD/classes.txt" ] || die "javac 未产出任何 .class"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$BUILD/dex" \
  @"$BUILD/classes.txt" "$PWD/libs/apksigner.jar" "$PWD/libs/libxposed-service-102.jar" "$PWD/libs/libxposed-interface-102.jar" "$PWD/libs/dexlib2-2.5.2.jar" "$PWD/libs/guava-27.1-android.jar" "$PWD/libs/jsr305-3.0.2.jar" "$PWD/libs/jadx-core-1.5.6.jar" "$PWD/libs/jadx-dex-input-1.5.6.jar" "$PWD/libs/jadx-input-api-1.5.6.jar" "$PWD/libs/jadx-zip-1.5.6.jar" "$PWD/libs/slf4j-api-2.0.18.jar" "$PWD/libs/gson-2.14.0.jar" "$PWD/libs/dexkit-2.3.1-classes.jar" "$PWD/libs/flatbuffers-java-23.5.26.jar" "$PWD/libs/kotlin-stdlib-1.5.0.jar"
# dex 入包逐项判错：阶段3 起 jadx+DexKit+kotlin 方法数超单 dex
# 64K 上限，d8 产物为多 dex（classes.dex+classes2.dex+...，min-api
# 26 原生多 dex 加载）；必须至少一个且 classes.dex 非空，全部入包，
# zip 失败直接退出，入包后断言 unsigned.apk 结构杜绝无 dex 空壳假绿
DEX_COUNT="$(find "$BUILD/dex" -maxdepth 1 -name 'classes*.dex' | wc -l | tr -d ' ')"
[ "$DEX_COUNT" -ge 1 ] && [ -s "$BUILD/dex/classes.dex" ] \
  || die "d8 产物异常: classes*.dex 共 $DEX_COUNT 个（期望至少 classes.dex），拒绝入包"
echo "DEX_COUNT=$DEX_COUNT（多 dex 原生加载，min-api 26）"
if ! (cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes*.dex); then
  die "classes*.dex 入包 zip 失败，拒绝继续签名"
fi
# DexKit native 入包：只 arm64-v8a，存储不压缩（extractNativeLibs=
# false 直接 mmap，zipalign -P 16 做 16KB 页对齐，4K 页设备同样可载）
if ! (cd "$APP" && zip -0 -q "$BUILD/unsigned.apk" lib/arm64-v8a/libdexkit.so); then
  die "libdexkit.so 入包 zip 失败，拒绝继续签名"
fi
# jadx 运行时从 APK 根读这两个资源；d8 只转 class，不带 jar 里的资源
if ! (cd "$BUILD" && unzip -qo "$PWD/../libs/jadx-core-1.5.6.jar" clst/core.jcst android/res-map.txt \
    && zip -q unsigned.apk clst/core.jcst android/res-map.txt); then
  die "jadx 资源入包失败，拒绝继续签名"
fi
# 现代 LSPosed 元数据入包 META-INF/xposed/
for f in module.prop java_init.list scope.list; do
  [ -s "$APP/resources/META-INF/xposed/$f" ] || die "缺 META-INF/xposed/$f"
done
if ! (cd "$APP/resources" && zip -q "$BUILD/unsigned.apk" META-INF/xposed/module.prop META-INF/xposed/java_init.list META-INF/xposed/scope.list); then
  die "META-INF/xposed 入包失败，拒绝继续签名"
fi
python3 tools/verify_apk.py --strict "$BUILD/unsigned.apk" \
  || die "unsigned.apk 结构断言失败（见上），拒绝继续签名"

if [ "$SIGN_MODE" = "local-new" ]; then
  keytool -genkeypair -keystore "$PWD/release.keystore" -alias apkstudio \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass android -keypass android \
    -dname "CN=LvManCang, O=GreenRiceShop, C=CN"
  echo "已生成新的 release.keystore（新证书，与旧正式版不同则不能覆盖升级，请妥善保管、勿提交仓库）"
elif [ "$SIGN_MODE" = "ci-temp" ]; then
  keytool -genkeypair -keystore "$KS_FILE" -alias apkstudio \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass android -keypass android \
    -dname "CN=CI-Temp-Signing, O=APK-AI-Studio-CI, C=CN" >/dev/null 2>&1
fi
"$BT/zipalign" -P 16 -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
# 先签到临时产物，全部断言通过才落到 OUT；失败不留坏包、不毁已有好包
TMP_OUT="$BUILD/signed-tmp.apk"
if [ "$SIGN_MODE" = "secret" ]; then
  # 密码走 env: 不进命令行参数；签完立即 unset
  "$BT/apksigner" sign --ks "$KS_FILE" --ks-key-alias "$RELEASE_ALIAS" \
    --ks-pass env:RELEASE_KS_PASS --key-pass env:RELEASE_KEY_PASS \
    --out "$TMP_OUT" "$BUILD/aligned.apk"
  unset RELEASE_KS_PASS RELEASE_KEY_PASS RELEASE_ALIAS || true
else
  "$BT/apksigner" sign --ks "$KS_FILE" \
    --ks-pass pass:android --key-pass pass:android \
    --out "$TMP_OUT" "$BUILD/aligned.apk"
fi

# ---- 签后断言（任一失败独立退出，绝不 BUILD_OK）----
# 1) apksigner verify 独立判错（旧写法 verify && echo 在 set -e 下失败不退出）
if ! "$BT/apksigner" verify --verbose --print-certs "$TMP_OUT" \
     > "$BUILD/verify.log" 2>&1; then
  cat "$BUILD/verify.log" >&2
  die "apksigner verify 失败，产物不落盘: $OUT 未生成/未覆盖"
fi
grep -q '^Verifies' "$BUILD/verify.log" \
  || { cat "$BUILD/verify.log" >&2; die "apksigner verify 未报告 Verifies"; }
if ! grep -Eq 'Verified using v[23] scheme.*: true' "$BUILD/verify.log"; then
  cat "$BUILD/verify.log" >&2
  die "签名方案异常: v2/v3 均未通过"
fi
SIGNER_COUNT="$(sed -n 's/^Number of signers: //p' "$BUILD/verify.log" | head -n 1)"
[ "$SIGNER_COUNT" = "1" ] \
  || die "签名者数量异常: ${SIGNER_COUNT:-未知}（期望 1）"
CERT_SHA256="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$BUILD/verify.log" \
  | head -n 1 | tr '[:upper:]' '[:lower:]' | tr -d '[:space:]:')"
printf '%s' "$CERT_SHA256" | grep -Eq '^[0-9a-f]{64}$' \
  || die "无法解析签名证书 SHA-256 指纹（verify 输出见 $BUILD/verify.log）"
echo "CERT_SHA256=$CERT_SHA256"
case "$SIGN_MODE" in
  local|secret)
    if [ "$CERT_SHA256" != "$EXPECTED_CERT_SHA256" ]; then
      if [ "${ALLOW_UNPINNED_CERT:-}" = "1" ]; then
        warn "证书指纹与钉死值不符，ALLOW_UNPINNED_CERT=1 显式放行（仅换钥匙演练）: 实际 $CERT_SHA256 期望 $EXPECTED_CERT_SHA256"
      else
        die "证书指纹与钉死值不符（secret/本地钥匙配错？此包不能覆盖升级正式版）: 实际 $CERT_SHA256 期望 $EXPECTED_CERT_SHA256。换正式钥匙须改 build.sh 的 EXPECTED_CERT_SHA256"
      fi
    fi
    ;;
  local-new)
    warn "新生成钥匙的证书指纹 $CERT_SHA256 与钉死值 $EXPECTED_CERT_SHA256 不同；若这是新的正式钥匙，把 build.sh 的 EXPECTED_CERT_SHA256 改为新值，否则下次构建会被指纹闸门拦下"
    ;;
  ci-temp)
    warn "CI 临时签名证书指纹 $CERT_SHA256（一次性，不与钉死值比对，不能覆盖升级正式版）"
    ;;
esac
# 2) 结构断言：classes.dex/魔数、AndroidManifest、resources.arsc、index 无占位符
python3 tools/verify_apk.py --strict "$TMP_OUT" \
  || die "签后 APK 结构断言失败，产物不落盘"
# 3) 对齐断言
if ! "$BT/zipalign" -c -P 16 4 "$TMP_OUT" > "$BUILD/zipalign.log" 2>&1; then
  cat "$BUILD/zipalign.log" >&2
  die "zipalign -c 对齐校验失败，产物不落盘"
fi
# 4) 包名/版本断言
if ! "$BT/aapt2" dump badging "$TMP_OUT" > "$BUILD/badging.log" 2>&1; then
  cat "$BUILD/badging.log" >&2
  die "aapt2 dump badging 失败，产物不落盘"
fi
BADGING_LINE="$(grep -m 1 '^package:' "$BUILD/badging.log" || true)"
PKG_GOT="$(printf '%s' "$BADGING_LINE" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
CODE_GOT="$(printf '%s' "$BADGING_LINE" | sed -n "s/.* versionCode='\([^']*\)'.*/\1/p")"
NAME_GOT="$(printf '%s' "$BADGING_LINE" | sed -n "s/.* versionName='\([^']*\)'.*/\1/p")"
if [ "$PKG_GOT" != "$EXPECTED_PACKAGE" ] \
   || [ "$CODE_GOT" != "$VERSION_CODE" ] \
   || [ "$NAME_GOT" != "$VERSION_NAME" ]; then
  die "包名/版本断言失败: 实际 package=$PKG_GOT versionCode=$CODE_GOT versionName=$NAME_GOT，期望 $EXPECTED_PACKAGE/$VERSION_CODE/$VERSION_NAME"
fi
echo "VERIFY_OK package=$PKG_GOT versionCode=$CODE_GOT versionName=$NAME_GOT cert=$CERT_SHA256"

# 全部断言通过才落盘（同版覆盖已在开头拦截，ALLOW_OVERWRITE 时此处替换）
mv -f "$TMP_OUT" "$OUT"
if [ -f "$TMP_OUT.idsig" ]; then mv -f "$TMP_OUT.idsig" "$OUT.idsig"; fi
ls -lh "$OUT"
if [ "$SIGN_MODE" = "ci-temp" ]; then
  {
    echo "=================================================================="
    echo "⚠️⚠️⚠️  CI 临时签名警告（不是正式签名） ⚠️⚠️⚠️"
    echo "未配置 RELEASE_KEYSTORE_B64 等 GitHub Secrets，本次 artifact 用"
    echo "一次性临时钥匙签名，证书与正式版不同：不能覆盖升级已装的正式版"
    echo "（安装会被拒；卸载重装会清空数据）。产物名已标记"
    echo "CI-temp-signed-NOT-upgradeable，只可用于验证构建/全新安装试用。"
    echo "要让 CI 产出可覆盖升级的正式包，按 README「CI 签名」配置 Secrets。"
    echo "=================================================================="
  } >&2
  echo "::warning::CI 临时签名：未配置 RELEASE_KEYSTORE_B64 secret，artifact 不能覆盖升级正式版（见 README CI 签名）"
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    printf '## ⚠️ CI 临时签名（不可覆盖升级）\n\n未配置 `RELEASE_KEYSTORE_B64` 等 Secrets，本次 artifact 用一次性临时钥匙签名，与正式版证书不同，不能覆盖升级。配置方法见 README「CI 签名」。\n' >> "$GITHUB_STEP_SUMMARY"
  fi
fi
echo "BUILD_OK $OUT (SIGN_MODE=$SIGN_MODE)"
