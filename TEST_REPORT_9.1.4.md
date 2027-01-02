# TEST_REPORT 9.1.4（versionCode 180）

基线：13站 itm_mydn9ykidc884348eb647204，sha256 6f4ac546b11cb23a69c3c11e3b9b8049b65721f46143e208b14670045ae9011b（v9.1.3/code179）。
任务：直接修 v9.1.3 五组 P1，不删功能、不降断言。

## 五组修复
1. releases 交付完整性：补齐 releases/9.1.2、9.1.3、9.1.4 桥清单（139签名/138唯一名）随包；tools/bridge_manifest.py 默认按 build.sh 版本生成；测试缺件明示 FAIL 不再 ENOENT 堆栈。9.1.3 MCP 往返报告原件不在基线 zip，releases/9.1.3/mcp_13_relay_report.md 如实标 UNVERIFIED/原件缺失，未伪造。
2. C/D 接生产调用方：Java BridgeInstall.crashEvidence 分类→RuntimeVerify.analyze→原始日志归档→crash-evidence/<pkg>-ledger.tsv 账本（backupFiles 保护追加、回读核验、失败 rollbackFiles）→Ledger 决策输出；JS closedloop clObserve 调 v913Analyze/v913Decide，同根因连败>=3 置 stop 且 clGate 代码拦截写操作，新崩溃置 rollbackPending 且拦截写，longtask 实际执行 v9SeqRollback、失败置 stop。连败停/回滚不靠提示词。
3. S5 去硬编码假 PASS：apkBuilt 由 zip 可解析+AndroidManifest+sha256 实测，signatureOk 由 Verify.signatureProblems 实测（异常=null 未验证），archived 由崩溃归档与 S5 报告归档实测回传、失败 S5.7 FAIL；smoke_required 三态（未声明/声明未定义/要求冒烟），未声明不写"未定义核心路径"且不 DONE；二次探活后重算 S5。
4. baseline 空日志=证据缺失：analyze 先查 evidenceMissing，反证"不能当作基线未崩"，不支撑 HIGH；空修改清单不误映射；classify 校验进程包名。
5. 未确认 partial 与已证实闪退分开：设备启动行 SUCCESS/FAILED/UNCONFIRMED，errorCode LAUNCH_CRASH/LAUNCH_UNCONFIRMED/LAUNCH_NO_ENTRY 分开；v913CrashInText 不再把"设备启动结果: FAILED"本身当崩溃证据。

## 测试
- 新增专项：v914_test.js 17 PASS；V914RuntimeVerifyFixTest（见 run_all）。
- run_all root：含 PASS 行 2680、^PASS 行 2619；FAIL 仅 V770 沙箱网络 9 项（已知环境）+ step2 时序 2 项。step2 同 2 项在 v9.1.3 基线同环境复现，非本版回归；不报全绿。
- run_all nobody（uid=65534 实证）：含 PASS 行 2681、^PASS 行 2620；FAIL 仅 V770 沙箱网络 9 项 + step2 时序 1 项（同类时序失败 root 2 项、基线同环境复现）。双身份口径一致，不报全绿。
- 真编译：BUILD_OK/VERIFY_OK，com.lvmancang.apkaistudio，9.1.4/code180，CI 临时签名 c61fe053…f89，不能覆盖升级正式版，须 Eva 正式重签+盲注入。

## 未验证
- 真机阶段 E：BLOCKED/NOT_TESTED，不标 PASS（安装/启动/崩溃归档/账本/二次探活/冒烟/正式签名覆盖升级均待真机）。
- Magpie LIVE、GitHub 状态：NOT_TESTED。
- DEVICE_UNAVAILABLE 生产发射：无可靠生产信号处未伪造，仍以 BLOCKED 纯逻辑口径为准。
