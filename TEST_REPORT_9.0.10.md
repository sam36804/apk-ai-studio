# TEST_REPORT 9.0.10（Sam 修复版，2027-01-01）
- 基线 9.0.9/code166 源码 sha256 45d09457…5dac；本版 9.0.10/code167/cap-48。
- v909_test V909_PASS 24；v9010_test V9010_PASS 8（调度全入口/copy事务/备份落盘恢复/证据UNKNOWN）。
- run_all root：1386 PASS 行；唯一 FAIL 为 V770HttpEngineTest 9 项沙箱回环环境失败（KNOWN_ISSUES 历版同现象，非本次引入），故 RUN_ALL_FAIL 仅此项。
- run_all nobody：JS 段 616 PASS 后 Java 工具链在 /home/hatch 下 nobody 无权访问、/tmp 空间不足拷贝 JDK，Java 段未跑——明示未完成，不报双身份全绿。
- 真编译 BUILD_OK/VERIFY_OK code167/9.0.10，APK 5,692,653B，本地钥匙 f8862ecc… 须 Eva 正式重签，不能覆盖正式版。
- 真机/Magpie NOT_TESTED。
