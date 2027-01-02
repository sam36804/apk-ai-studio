#!/usr/bin/env bash
# 可复跑测试：JS 行为测试 + 进程树桌面模拟 + Java 编译与桌面逻辑测试
# 用法: bash tests_v272/run_all.sh [index.html 路径]
#   无参：先跑 tools/assemble.py 拼最新前端，再测 app/assets/index.html
#         （不拼前端会测到旧 bundle 假绿）；拼装失败直接 FAIL 退出。
#   带参：测指定 HTML（不拼装，调用方自负其新旧）。
# 夹具 APK 固定选择（不再任意挑 output/ 里第一个旧包）：
#   FIXTURE_APK 环境变量 > output/APK_AI工坊_v<build.sh 版本>.apk
#   > 同版 CI-temp 产物；都没有直接 FAIL（先 bash build.sh 或设 FIXTURE_APK）。
# Java 工具链缺失 = FAIL（旧版 SKIP 还报绿）；设 JAVAC/JAVA/ANDROID_JAR 覆盖路径。
set -u
cd "$(dirname "$0")/.."
ROOT="$PWD"
export LANG="${LANG:-C.UTF-8}" LC_ALL="${LC_ALL:-C.UTF-8}"
fail=0
note_fail(){ echo "FAIL $*"; fail=1; }

command -v node >/dev/null 2>&1 || { echo "FAIL 缺 node，JS 测试无法运行（不 SKIP）"; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "FAIL 缺 python3，无法拼前端/验夹具（不 SKIP）"; exit 1; }

if [ $# -ge 1 ]; then
  HTML="$1"
  echo "---- 使用指定 HTML（未拼装）: $HTML ----"
else
  echo "---- 校验前端源码/产物一致 tools/assemble.py --check ----"
  if ! python3 tools/assemble.py --check; then
    echo "FAIL 前端源码与产物分叉，终止（改 app/web 后先 python3 tools/assemble.py 重新生成）"
    exit 1
  fi
  # task.js 纯逻辑测试（新功能核心逻辑）
  if [ -f tests_v272/task_engine_test.js ]; then
    node tests_v272/task_engine_test.js || note_fail "[js] task_engine_test.js"
  fi
  HTML="app/assets/index.html"
fi
[ -f "$HTML" ] || { echo "FAIL HTML 不存在: $HTML"; exit 1; }

node tests_v272/run_tests.js "$HTML" || note_fail "[js] run_tests.js"
if [ -f tests_v272/merge_v380_test.js ]; then
  node tests_v272/merge_v380_test.js || note_fail "[js] merge_v380_test.js"
fi
node tests_v272/process_tree_test.js || note_fail "[js] process_tree_test.js"
node tests_v272/loop_test.js || note_fail "[js] loop_test.js"
node tests_v272/v421_frontend_test.js || note_fail "[js] v421_frontend_test.js"
node tests_v272/v422_frontend_test.js || note_fail "[js] v422_frontend_test.js"
node tests_v272/v740_frontend_test.js || note_fail "[js] v740_frontend_test.js"
node tests_v272/v750_frontend_test.js || note_fail "[js] v750_frontend_test.js"
node tests_v272/v750_ui_perf_test.js || note_fail "[js] v750_ui_perf_test.js"
node tests_v272/v770_request_test.js || note_fail "[js] v770_request_test.js"
node tests_v272/v780_longtask_test.js || note_fail "[js] v780_longtask_test.js"
node tests_v272/v790_edits_test.js || note_fail "[js] v790_edits_test.js"
node tests_v272/v800_closedloop_test.js || note_fail "[js] v800_closedloop_test.js"
node tests_v272/v900_engine_test.js || note_fail "[js] v900_engine_test.js"
node tests_v272/v901_test.js || note_fail "[js] v901_test.js"
node tests_v272/v902_test.js || note_fail "[js] v902_test.js"
node tests_v272/v903_test.js || note_fail "[js] v903_test.js"
node tests_v272/v904_test.js || note_fail "[js] v904_test.js"
node tests_v272/v905_test.js || note_fail "[js] v905_test.js"
node tests_v272/v906_test.js || note_fail "[js] v906_test.js"
node tests_v272/v907_test.js || note_fail "[js] v907_test.js"
node tests_v272/v908_test.js || note_fail "[js] v908_test.js"
node tests_v272/v909_test.js || note_fail "[js] v909_test.js"
node tests_v272/v9010_test.js || note_fail "[js] v9010_test.js"
node tests_v272/v9011_test.js || note_fail "[js] v9011_test.js"
node tests_v272/v9012_test.js || note_fail "[js] v9012_test.js"
node tests_v272/v9013_test.js || note_fail "[js] v9013_test.js"
node tests_v272/v9014_test.js || note_fail "[js] v9014_test.js"
node tests_v272/v9015_test.js || note_fail "[js] v9015_test.js"
node tests_v272/v9016_test.js || note_fail "[js] v9016_test.js"
node tests_v272/v9017_test.js || note_fail "[js] v9017_test.js"
node tests_v272/v9018_test.js || note_fail "[js] v9018_test.js"
node tests_v272/v910_test.js || note_fail "[js] v910_test.js"
node tests_v272/v911_test.js || note_fail "[js] v911_test.js"
node tests_v272/v912_test.js || note_fail "[js] v912_test.js"
node tests_v272/v912_race_test.js || note_fail "[js] v912_race_test.js"
node tests_v272/v912_magpie_test.js || note_fail "[js] v912_magpie_test.js"
node tests_v272/v913_test.js || note_fail "[js] v913_test.js"
node tests_v272/v914_test.js || note_fail "[js] v914_test.js"
node tests_v272/v915_test.js || note_fail "[js] v915_test.js"
node tests_v272/v916_test.js || note_fail "[js] v916_test.js"
node tests_v272/v917_test.js || note_fail "[js] v917_test.js"
node tests_v272/v918_test.js || note_fail "[js] v918_test.js"
node tests_v272/v919_test.js || note_fail "[js] v919_test.js"
node tests_v272/v1000_test.js || note_fail "[js] v1000_test.js"
python3 tests_v272/v912_mcp_client_test.py || note_fail "[py] v912_mcp_client_test.py"
node tests_v272/web_iter6_10_test.js "$HTML" || note_fail "[js] web_iter6_10_test.js"

echo "---- 固定夹具 APK ----"
VERSION_NAME="$(sed -n 's/^VERSION_NAME="${VERSION_NAME:-\([^}]*\)}".*/\1/p' build.sh | head -n 1)"
FIXTURE=""
if [ -n "${FIXTURE_APK:-}" ]; then
  FIXTURE="$FIXTURE_APK"
elif [ -n "$VERSION_NAME" ] && [ -f "output/APK_AI工坊_v${VERSION_NAME}.apk" ]; then
  FIXTURE="output/APK_AI工坊_v${VERSION_NAME}.apk"
elif [ -n "$VERSION_NAME" ] \
     && [ -f "output/APK_AI工坊_v${VERSION_NAME}_CI-temp-signed-NOT-upgradeable.apk" ]; then
  FIXTURE="output/APK_AI工坊_v${VERSION_NAME}_CI-temp-signed-NOT-upgradeable.apk"
fi
if [ -z "$FIXTURE" ] || [ ! -f "$FIXTURE" ]; then
  echo "FAIL 找不到固定夹具 APK（期望 output/APK_AI工坊_v${VERSION_NAME:-?}.apk 或其 CI-temp 版；先 bash build.sh，或 FIXTURE_APK=<路径> 指定）"
  exit 1
fi
case "$FIXTURE" in
  /*) FIXTURE_ABS="$FIXTURE" ;;
  *)  FIXTURE_ABS="$ROOT/$FIXTURE" ;;
esac
echo "FIXTURE_APK=$FIXTURE_ABS"
if ! python3 tools/verify_apk.py "$FIXTURE_ABS"; then
  echo "FAIL 夹具 APK 结构断言失败: $FIXTURE_ABS"
  exit 1
fi

echo "---- javac 编译全部 Java 源文件 + Java 桌面逻辑测试 ----"
# 工具链：环境变量优先，其次 JAVA_HOME，最后借用别工程（警告，缺失即 FAIL 不 SKIP）
if [ -z "${JAVAC:-}" ] && [ -n "${JAVA_HOME:-}" ]; then JAVAC="$JAVA_HOME/bin/javac"; fi
if [ -z "${JAVA:-}" ] && [ -n "${JAVA_HOME:-}" ]; then JAVA="$JAVA_HOME/bin/java"; fi
JAVAC="${JAVAC:-$HOME/workspace/kaiadan_apk/tools/jdk/bin/javac}"
JAVA="${JAVA:-$HOME/workspace/kaiadan_apk/tools/jdk/bin/java}"
ANDROID_JAR="${ANDROID_JAR:-$HOME/workspace/kaiadan_apk/tools/android-sdk/platforms/android-34/android.jar}"
missing=""
[ -x "$JAVAC" ] || missing="$missing JAVAC=$JAVAC"
[ -x "$JAVA" ] || missing="$missing JAVA=$JAVA"
[ -f "$ANDROID_JAR" ] || missing="$missing ANDROID_JAR=$ANDROID_JAR"
[ -f "$ROOT/libs/apksigner.jar" ] || missing="$missing libs/apksigner.jar"
if [ -n "$missing" ]; then
  echo "FAIL Java 工具链缺失（不 SKIP、不报绿）:$missing"
  echo "     设 JAVAC/JAVA/ANDROID_JAR 指向 JDK 17 与 android-34 后重跑"
  exit 1
fi
if ! python3 tools/verify_apk.py --jar "$ROOT/libs/apksigner.jar" >/dev/null; then
  echo "FAIL libs/apksigner.jar 不是合法 jar"
  exit 1
fi

DEPS_CP="$ROOT/libs/dexlib2-2.5.2.jar:$ROOT/libs/guava-27.1-android.jar:$ROOT/libs/jsr305-3.0.2.jar:$ROOT/libs/jadx-core-1.5.6.jar:$ROOT/libs/jadx-dex-input-1.5.6.jar:$ROOT/libs/jadx-input-api-1.5.6.jar:$ROOT/libs/jadx-zip-1.5.6.jar:$ROOT/libs/slf4j-api-2.0.18.jar:$ROOT/libs/gson-2.14.0.jar:$ROOT/libs/dexkit-2.3.1-classes.jar:$ROOT/libs/flatbuffers-java-23.5.26.jar:$ROOT/libs/kotlin-stdlib-1.5.0.jar"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
JAVA_SOURCES=("$ROOT"/app/src/com/lvmancang/apkaistudio/*.java)
for jar in libs/libxposed-api-102.jar libs/libxposed-service-102.jar libs/libxposed-interface-102.jar libs/dexlib2-2.5.2.jar libs/guava-27.1-android.jar libs/jsr305-3.0.2.jar libs/jadx-core-1.5.6.jar libs/jadx-dex-input-1.5.6.jar libs/jadx-input-api-1.5.6.jar libs/jadx-zip-1.5.6.jar libs/slf4j-api-2.0.18.jar libs/gson-2.14.0.jar libs/dexkit-2.3.1-classes.jar libs/flatbuffers-java-23.5.26.jar libs/kotlin-stdlib-1.5.0.jar libs/dexkit-2.3.1.aar; do
  python3 tools/verify_apk.py --jar "$ROOT/$jar" >/dev/null \
    || { echo "FAIL $jar 不是合法 jar"; exit 1; }
done
if "$JAVAC" -encoding UTF-8 --release 8 -cp "$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
    -d "$OUT/classes" "${JAVA_SOURCES[@]}" \
    "$ROOT/tests_v272/Step2JavaTest.java" \
    "$ROOT/tests_v272/Step3JavaTest.java" \
    "$ROOT/tests_v272/Step4JavaTest.java" \
    "$ROOT/tests_v272/LsposedJavaTest.java" \
    "$ROOT/tests_v272/InjectGuardTest.java" \
    "$ROOT/tests_v272/DexIndexTest.java" \
    "$ROOT/tests_v272/ProjectOpsTest.java" \
    "$ROOT/tests_v272/SmaliEngineTest.java" \
    "$ROOT/tests_v272/ArscV420Test.java" \
    "$ROOT/tests_v272/V421InjectSmaliTest.java" \
    "$ROOT/tests_v272/V421ArscPackTest.java" \
    "$ROOT/tests_v272/V422JavaTest.java" \
    "$ROOT/tests_v272/V440JavaTest.java" \
    "$ROOT/tests_v272/V441JavaTest.java" \
    "$ROOT/tests_v272/V442JavaTest.java" \
    "$ROOT/tests_v272/V443JavaTest.java" \
    "$ROOT/tests_v272/V444JavaTest.java" \
    "$ROOT/tests_v272/V445JavaTest.java" \
    "$ROOT/tests_v272/V446JavaTest.java" \
    "$ROOT/tests_v272/V447JavaTest.java" \
    "$ROOT/tests_v272/V448JavaTest.java" \
    "$ROOT/tests_v272/V449JavaTest.java" \
    "$ROOT/tests_v272/V4410JavaTest.java" \
    "$ROOT/tests_v272/V4411JavaTest.java" \
    "$ROOT/tests_v272/V4413JavaTest.java" \
    "$ROOT/tests_v272/V4414JavaTest.java" \
    "$ROOT/tests_v272/V4415JavaTest.java" \
    "$ROOT/tests_v272/V4416JavaTest.java" "$ROOT/tests_v272/V4417JavaTest.java" \
    "$ROOT/tests_v272/V4418JavaTest.java" \
    "$ROOT/tests_v272/V4419JavaTest.java" \
    "$ROOT/tests_v272/V4420JavaTest.java" \
    "$ROOT/tests_v272/V4421JavaTest.java" \
    "$ROOT/tests_v272/V4422JavaTest.java" \
    "$ROOT/tests_v272/V4423JavaTest.java" \
    "$ROOT/tests_v272/V4424JavaTest.java" \
    "$ROOT/tests_v272/V4425JavaTest.java" \
    "$ROOT/tests_v272/V4426JavaTest.java" \
    "$ROOT/tests_v272/V4427JavaTest.java" \
    "$ROOT/tests_v272/V4428JavaTest.java" \
    "$ROOT/tests_v272/V4430JavaTest.java" \
    "$ROOT/tests_v272/V501JavaTest.java" \
    "$ROOT/tests_v272/V502JavaTest.java" \
    "$ROOT/tests_v272/V510JavaTest.java" \
    "$ROOT/tests_v272/V511JavaTest.java" \
    "$ROOT/tests_v272/V520JavaTest.java" \
    "$ROOT/tests_v272/V520GroupPlanAskTest.java" \
    "$ROOT/tests_v272/Dexlib2BackendTest.java" \
    "$ROOT/tests_v272/JadxDexKitTest.java" \
    "$ROOT/tests_v272/V520CaptureTest.java" \
    "$ROOT/tests_v272/V521CapturePullTest.java" \
    "$ROOT/tests_v272/V530MergeCaptureTest.java" \
    "$ROOT/tests_v272/V531CaptureChannelTest.java" \
    "$ROOT/tests_v272/V532CaptureFileToolsTest.java" \
    "$ROOT/tests_v272/V533BundleTest.java" \
    "$ROOT/tests_v272/V533DeepFixTest.java" \
    "$ROOT/tests_v272/V534SecurityTest.java" \
    "$ROOT/tests_v272/V540GovernanceTest.java" \
    "$ROOT/tests_v272/V550StabilityTest.java" \
    "$ROOT/tests_v272/V560DeepAnalysisTest.java" \
    "$ROOT/tests_v272/V570ModifyTxTest.java" \
    "$ROOT/tests_v272/V580CaptureNetworkTest.java" \
    "$ROOT/tests_v272/V590HookLifecycleTest.java" \
    "$ROOT/tests_v272/V600WorkbenchTest.java" \
    "$ROOT/tests_v272/V610FinalAcceptanceTest.java" \
    "$ROOT/tests_v272/V620AcceptanceHardeningTest.java" \
    "$ROOT/tests_v272/V630FinalHardeningTest.java" \
    "$ROOT/tests_v272/V640CoreTest.java" \
    "$ROOT/tests_v272/V650ReviewFixTest.java" \
    "$ROOT/tests_v272/V660ReviewFixTest.java" \
    "$ROOT/tests_v272/V670ReviewFixTest.java" \
    "$ROOT/tests_v272/V680ReviewFixTest.java" \
    "$ROOT/tests_v272/V690McpRemoteTest.java" \
    "$ROOT/tests_v272/V700PackMcpTest.java" \
    "$ROOT/tests_v272/V720McpPerfTest.java" \
    "$ROOT/tests_v272/V730McpUploadConfirmTest.java" \
    "$ROOT/tests_v272/V740RealDeviceFixTest.java" \
    "$ROOT/tests_v272/V750McpSwitchFixTest.java" \
    "$ROOT/tests_v272/V750UiPerfJavaTest.java" \
    "$ROOT/tests_v272/V770HttpEngineTest.java" \
    "$ROOT/tests_v272/V780TaskRulesTest.java" \
    "$ROOT/tests_v272/V790FileTransactionTest.java" \
    "$ROOT/tests_v272/V790AnalysisTest.java" \
    "$ROOT/tests_v272/V9012MutationTest.java" \
    "$ROOT/tests_v272/V9013EvidenceTest.java" \
    "$ROOT/tests_v272/V9014StateTest.java" \
    "$ROOT/tests_v272/V9015BackupTest.java" \
    "$ROOT/tests_v272/V9017LedgerTest.java" \
    "$ROOT/tests_v272/V9018BuildLoopTest.java" \
    "$ROOT/tests_v272/V910IntegrationTest.java" \
    "$ROOT/tests_v272/V912BridgeCompatTest.java" \
    "$ROOT/tests_v272/V912RaceAnalysisTest.java" \
    "$ROOT/tests_v272/V912Mcp13Test.java" \
    "$ROOT/tests_v272/V912RecoveryTest.java" \
    "$ROOT/tests_v272/V913RuntimeVerifyTest.java" \
    "$ROOT/tests_v272/V914RuntimeVerifyFixTest.java" \
    "$ROOT/tests_v272/V915FinalAcceptanceTest.java" \
    "$ROOT/tests_v272/V916RecoveryTest.java" \
    "$ROOT/tests_v272/V917AiHttpTest.java" \
    "$ROOT/tests_v272/V918ApkChainTest.java" \
    "$ROOT/tests_v272/V919IntegrationTest.java" \
    "$ROOT/tests_v272/V1000FinalReleaseTest.java" 2>"$OUT/javac.log"; then
  echo "PASS [baseline] javac 编译 ${#JAVA_SOURCES[@]} 个 Java 源文件 + 3 个测试类"
  # Java 测试的 fixtureApk() 首选相对路径 gh_v271/apk-ai-studio-v2.7.1.apk，
  # 次选旧版 output 包、最后任意挑 output 第一个——为固定夹具，在临时 cwd
  # 里把首选路径软链到上面选定的夹具，杜绝任意挑旧包（不改测试 Java 源码）。
  mkdir -p "$OUT/run/gh_v271"
  ln -s "$FIXTURE_ABS" "$OUT/run/gh_v271/apk-ai-studio-v2.7.1.apk"
  (cd "$OUT/run" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" com.lvmancang.apkaistudio.Step2JavaTest) \
    || note_fail "[java] Step2JavaTest"
  (cd "$OUT/run" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" com.lvmancang.apkaistudio.Step3JavaTest) \
    || note_fail "[java] Step3JavaTest"
  (cd "$OUT/run" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.Step4JavaTest) \
    || note_fail "[java] Step4JavaTest"
  (cd "$OUT/run" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.LsposedJavaTest) \
    || note_fail "[java] LsposedJavaTest"
  (cd "$OUT/run" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.InjectGuardTest) \
    || note_fail "[java] InjectGuardTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.DexIndexTest) \
    || note_fail "[java] DexIndexTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.ProjectOpsTest) \
    || note_fail "[java] ProjectOpsTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.SmaliEngineTest) \
    || note_fail "[java] SmaliEngineTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.ArscV420Test) \
    || note_fail "[java] ArscV420Test"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V421InjectSmaliTest) \
    || note_fail "[java] V421InjectSmaliTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V421ArscPackTest) \
    || note_fail "[java] V421ArscPackTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V422JavaTest) \
    || note_fail "[java] V422JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V440JavaTest) \
    || note_fail "[java] V440JavaTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V441JavaTest) \
    || note_fail "[java] V441JavaTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V442JavaTest) \
    || note_fail "[java] V442JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V443JavaTest) \
    || note_fail "[java] V443JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V444JavaTest) \
    || note_fail "[java] V444JavaTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V445JavaTest) \
    || note_fail "[java] V445JavaTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V446JavaTest) \
    || note_fail "[java] V446JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V447JavaTest) \
    || note_fail "[java] V447JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V448JavaTest) \
    || note_fail "[java] V448JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V449JavaTest) \
    || note_fail "[java] V449JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4410JavaTest) \
    || note_fail "[java] V4410JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4411JavaTest) \
    || note_fail "[java] V4411JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4413JavaTest) \
    || note_fail "[java] V4413JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4414JavaTest) \
    || note_fail "[java] V4414JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4415JavaTest) \
    || note_fail "[java] V4415JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4416JavaTest) \
    || note_fail "[java] V4416JavaTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4417JavaTest) \
    || note_fail "[java] V4417JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4418JavaTest) \
    || note_fail "[java] V4418JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4419JavaTest) \
    || note_fail "[java] V4419JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4420JavaTest) \
    || note_fail "[java] V4420JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4421JavaTest) \
    || note_fail "[java] V4421JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4422JavaTest) \
    || note_fail "[java] V4422JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4423JavaTest) \
    || note_fail "[java] V4423JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4424JavaTest) \
    || note_fail "[java] V4424JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4425JavaTest) \
    || note_fail "[java] V4425JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4426JavaTest) \
    || note_fail "[java] V4426JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4427JavaTest) \
    || note_fail "[java] V4427JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4428JavaTest) \
    || note_fail "[java] V4428JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V4430JavaTest) \
    || note_fail "[java] V4430JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V501JavaTest) \
    || note_fail "[java] V501JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V502JavaTest) \
    || note_fail "[java] V502JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V510JavaTest) \
    || note_fail "[java] V510JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V511JavaTest) \
    || note_fail "[java] V511JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V520JavaTest) \
    || note_fail "[java] V520JavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V520GroupPlanAskTest) \
    || note_fail "[java] V520GroupPlanAskTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.Dexlib2BackendTest) \
    || note_fail "[java] Dexlib2BackendTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.JadxDexKitTest) \
    || note_fail "[java] JadxDexKitTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V520CaptureTest) \
    || note_fail "[java] V520CaptureTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V521CapturePullTest) \
    || note_fail "[java] V521CapturePullTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V530MergeCaptureTest) \
    || note_fail "[java] V530MergeCaptureTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V531CaptureChannelTest) \
    || note_fail "[java] V531CaptureChannelTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V532CaptureFileToolsTest) \
    || note_fail "[java] V532CaptureFileToolsTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V533BundleTest) \
    || note_fail "[java] V533BundleTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V533DeepFixTest) \
    || note_fail "[java] V533DeepFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V534SecurityTest) \
    || note_fail "[java] V534SecurityTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V540GovernanceTest) \
    || note_fail "[java] V540GovernanceTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V550StabilityTest) \
    || note_fail "[java] V550StabilityTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V560DeepAnalysisTest) \
    || note_fail "[java] V560DeepAnalysisTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V570ModifyTxTest) \
    || note_fail "[java] V570ModifyTxTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V580CaptureNetworkTest) \
    || note_fail "[java] V580CaptureNetworkTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V590HookLifecycleTest) \
    || note_fail "[java] V590HookLifecycleTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V600WorkbenchTest) \
    || note_fail "[java] V600WorkbenchTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V610FinalAcceptanceTest) \
    || note_fail "[java] V610FinalAcceptanceTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V620AcceptanceHardeningTest) \
    || note_fail "[java] V620AcceptanceHardeningTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V630FinalHardeningTest) \
    || note_fail "[java] V630FinalHardeningTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V640CoreTest) \
    || note_fail "[java] V640CoreTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V650ReviewFixTest) \
    || note_fail "[java] V650ReviewFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V660ReviewFixTest) \
    || note_fail "[java] V660ReviewFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V670ReviewFixTest) \
    || note_fail "[java] V670ReviewFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V680ReviewFixTest) \
    || note_fail "[java] V680ReviewFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V690McpRemoteTest) \
    || note_fail "[java] V690McpRemoteTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V700PackMcpTest) \
    || note_fail "[java] V700PackMcpTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V720McpPerfTest) \
    || note_fail "[java] V720McpPerfTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V730McpUploadConfirmTest) \
    || note_fail "[java] V730McpUploadConfirmTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V740RealDeviceFixTest) \
    || note_fail "[java] V740RealDeviceFixTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V750McpSwitchFixTest) \
    || note_fail "[java] V750McpSwitchFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V750UiPerfJavaTest) \
    || note_fail "[java] V750UiPerfJavaTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V770HttpEngineTest) \
    || note_fail "[java] V770HttpEngineTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V780TaskRulesTest) \
    || note_fail "[java] V780TaskRulesTest"
  for t in V790FileTransactionTest V790AnalysisTest V9012MutationTest V9013EvidenceTest V9014StateTest V9015BackupTest V9017LedgerTest V9018BuildLoopTest V910IntegrationTest; do
    (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
       -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/apksigner.jar:$DEPS_CP" \
       com.lvmancang.apkaistudio.$t) || note_fail "[java] $t"
  done
  # V912 反射遍历 Bridge.getMethods() 需 libxposed 接口类在 cp（声明签名引用）
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$ROOT/libs/libxposed-api-102.jar:$ROOT/libs/libxposed-service-102.jar:$ROOT/libs/libxposed-interface-102.jar:$DEPS_CP" \
     com.lvmancang.apkaistudio.V912BridgeCompatTest) \
    || note_fail "[java] V912BridgeCompatTest"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V912RaceAnalysisTest) \
    || note_fail "[java] V912RaceAnalysisTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V912Mcp13Test) \
    || note_fail "[java] V912Mcp13Test"
  (cd "$ROOT" && FIXTURE_APK="$FIXTURE_ABS" "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V912RecoveryTest) \
    || note_fail "[java] V912RecoveryTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V913RuntimeVerifyTest) \
    || note_fail "[java] V913RuntimeVerifyTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V914RuntimeVerifyFixTest) \
    || note_fail "[java] V914RuntimeVerifyFixTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V915FinalAcceptanceTest) \
    || note_fail "[java] V915FinalAcceptanceTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V916RecoveryTest) \
    || note_fail "[java] V916RecoveryTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V917AiHttpTest) \
    || note_fail "[java] V917AiHttpTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V918ApkChainTest) \
    || note_fail "[java] V918ApkChainTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V919IntegrationTest) \
    || note_fail "[java] V919IntegrationTest"
  (cd "$ROOT" && "$JAVA" -Dfile.encoding=UTF-8 \
     -cp "$OUT/classes:$ANDROID_JAR:$DEPS_CP" \
     com.lvmancang.apkaistudio.V1000FinalReleaseTest) \
    || note_fail "[java] V1000FinalReleaseTest"
else
  echo "FAIL [baseline] javac 编译"; cat "$OUT/javac.log"; fail=1
fi

if [ "$fail" -eq 0 ]; then
  echo "RUN_ALL_OK (JS + process_tree + Java，夹具 $FIXTURE_ABS)"
else
  echo "RUN_ALL_FAIL（见上 FAIL 项）"
fi
exit $fail
