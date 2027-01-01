# TEST_REPORT v9.0.13（versionCode 170，证据验证系统）

- 基线：v9.0.12 补齐版 parent sha256 58397306…ad4（Eva 已验收通过）。
- UNIT：tests_v272/v9013_test.js V9013_PASS 36 + V9013EvidenceTest
  6 PASS。Eva 验收 P1 五条补齐：observed 只认独立复读注入（自填
  observedValue/observedPackage 拒绝）、汇总前 v9013ReverifyTask 异步
  复核接 EvidenceGate/FinalReport、Java evidenceFingerprint 真算
  字节哈希+ZIP/签名真解析、evidenceDeviceQuery PM+pid 实查、证据
  时效（早于 task.createdAt/30 天过期拒绝）、step/transaction 绑定
  （file tx 必填且须在备份台账）、apk_artifact 进必查、BuildObserve
  不合成 exitCode/logPath/zipParseable、安装包名只认设备实查行。
  Eva 探针场景复跑：全伪造汇总 UNKNOWN、一年前证据 STALE 拒绝、
  无 APK 产物不 PASS、BuildObserve 合成字段全 null 不 valid、
  install 误抓包名为空 UNVERIFIED。
- 回归：run_all 1446 PASS 行，FAIL 仅 V770 环境 9 项已知
  （沙箱网络），与基线同口径。
- 构建：本地新钥匙真编译 BUILD_OK / VERIFY_OK code170/9.0.13，
  不能覆盖正式版，待 Eva 正式重签+盲注入；钥匙未入源码包。
- DEVICE/LIVE：真机、真实 Magpie NOT_TESTED / UNVERIFIED。
- 已知问题：启动证据汇总时进程已退出记 UNVERIFIED；delete/copy/
  move/smali/dex 路径无 file 证据汇总 UNKNOWN（P2）；旧任务旧式
  证据不再计 PASS（预期口径）。
