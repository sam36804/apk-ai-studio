# TEST_REPORT 9.0.11（Sam 定版复审修复版，2027-01-01）
- 基线 Eva 定版包 9.0.10/code167 源码 sha256 06b43863…bae4（与 Sam 版仅差剔除 release.keystore，diff 实证）。
- v909_test V909_PASS 24；v9010_test V9010_PASS 8；v9011_test V9011_PASS 8（改包无快照阻止/错区阻止/登记 evidence/回滚整快照/证据状态一致）。
- run_all root（9.0.10 基线复跑）：仅 V770HttpEngineTest 9 项沙箱回环环境失败，其余全过；9.0.11 全量结果见复审报告。
- nobody：9.0.10 已真跑 Java 段与 root 同结果（并行准备报告实证，1384 PASS 行，FAIL 仅 V770 9 项+step2 时序 2 项）。
- 真编译 CI 临时签名 BUILD_OK/VERIFY_OK code168/9.0.11，须 Eva 正式钥匙重签，不能覆盖正式版。
- 真机/Magpie NOT_TESTED。MCP 直调/手动工具箱改包仍无快照账本（方案 B 未做，Java 侧 captureChecked 无 active 时静默放行，结果带 rollbackScopeNote 的仅文件操作）——明示残留。
