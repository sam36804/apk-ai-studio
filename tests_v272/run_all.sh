#!/usr/bin/env bash
# v2.7.2 第0/1/2/3/4步可复跑测试：JS 行为测试 + 进程树桌面模拟 + Java 编译与桌面逻辑测试
# 用法: bash run_all.sh [index.html 路径]   默认 ../app/assets/index.html
set -u
cd "$(dirname "$0")/.."
HTML="${1:-app/assets/index.html}"
fail=0
node tests_v272/run_tests.js "$HTML" || fail=1
node tests_v272/process_tree_test.js || fail=1
echo "---- javac 编译全部 Java 源文件 + 第2步桌面逻辑测试 ----"
JAVAC="${JAVAC:-$HOME/workspace/kaiadan_apk/tools/jdk/bin/javac}"
JAVA="${JAVA:-$HOME/workspace/kaiadan_apk/tools/jdk/bin/java}"
ANDROID_JAR="${ANDROID_JAR:-$HOME/workspace/kaiadan_apk/tools/android-sdk/platforms/android-34/android.jar}"
OUT="$(mktemp -d)"
if [ -x "$JAVAC" ] && [ -f "$ANDROID_JAR" ]; then
  if "$JAVAC" -encoding UTF-8 --release 8 -cp "$ANDROID_JAR:$PWD/libs/apksigner.jar" \
      -d "$OUT" app/src/com/lvmancang/apkaistudio/*.java \
      tests_v272/Step2JavaTest.java tests_v272/Step3JavaTest.java tests_v272/Step4JavaTest.java 2>"$OUT/javac.log"; then
    echo "PASS [baseline] javac 编译 7 个 Java 源文件（含第4步 Verify.java）"
    "$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT:$ANDROID_JAR" com.lvmancang.apkaistudio.Step2JavaTest || fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT:$ANDROID_JAR" com.lvmancang.apkaistudio.Step3JavaTest || fail=1
    "$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT:$ANDROID_JAR:$PWD/libs/apksigner.jar" com.lvmancang.apkaistudio.Step4JavaTest || fail=1
  else
    echo "FAIL [baseline] javac 编译"; cat "$OUT/javac.log"; fail=1
  fi
else
  echo "SKIP javac（工具链不在预期路径：JAVAC=$JAVAC ANDROID_JAR=$ANDROID_JAR）"
fi
rm -rf "$OUT"
exit $fail
