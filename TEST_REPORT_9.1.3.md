# APK AI 工坊 v9.1.3 补充任务报告：目标 APK 安装后启动闪退诊断与修复闭环

基线 v912（v9.1.2/code178）复制为 v913 开发，升版 v9.1.3/code179。前半八阶段未重做。
开发书后半「补充开发任务」逐阶段实施、逐个验收。

## 源码定位清单（实施前核实）

| 能力 | 真实位置 | 职责/现状 |
|---|---|---|
| pack_apk | ToolSpecs.java:26 登记；BridgePack.java packApk/packApkEx/packInternal（555行）；chat.js 工具定义+分发 | 工作区重打包+测试签名到 out/，回报路径/大小/哈希 |
| install_apk | ToolSpecs.java:36；BridgeInstall.java installApk/installApkInner/installSuccessResult/launchProbe/secondProbe（809行）；chat.js:5239 分发 | root pm 优先、Session 兜底、安装后启动探活（4-15s 窗口+可选二次探活） |
| launch_app | BridgeInstall.launchApp → launchProbe | 单独启动探活，无入口转 failed |
| logcat 采集 | BridgePack.logcat(pkg,lines)；BridgeInstall.crashSegment（sinceMs 后目标包 FATAL/native/ANR 段，取不到返回 null 不当无崩溃）；CrashLog.findCrashSegment/logcatWindowCovers/launchVerdict | 已有边界过滤，缺原始日志归档与分类 |
| crash_analyze | BridgeAnalysis.crashAnalyze → ProjectOps.analyzeLogcat（Incident/CrashReport，2296行） | FATAL/ANR 提取、包相关性、顶帧；无类别表/根因分离 |
| workbench_report | BridgeAnalysis.workbenchReport → Workbench.report（287行） | 五中心文件证据盘点，只读，文件证据≠功能成功 |
| 档位判定 | Verify.java launchStatus/installStatus（865行） | **缺陷：探活 failed（闪退）被 installStatus 降为 partial；存活+崩溃段 launchStatus=partial** |
| 探活参数 | InstallPlan.java（111行） | PROBE_MIN 4s/MAX 15s/二次 10s、split 扫描、pm 命令 |
| 工坊自身闪退记录 | CrashLog.java（125行）、FlightRecorder.java（403行）、BridgeDevice diagnoseExport/flightExport | 工坊自身飞行记录，非目标 APK 崩溃证据 |
| 运行时探针 | RuntimeProbe.java（102行） | Hook 控件树/性能格式化，与启动验收无关 |
| 快照/回滚 | Snapshot.java begin/rollbackAll/rollbackFile（1856行）、BridgeSnapshot.java | 工作区快照捕获/回滚，Agent 任务级 |
| 自动修复调度 | app/web/closedloop.js（clVerdict/clObserve/clExhausted）、delivery.js（clGaps/clStages/clResult/clReport）、longtask.js（repairRounds）、agent.js 系统规则、v9018.js BuildLoop、BuildLoop.java | 修复轮数/无进展/耗时上限已有；clVerdict 对 partial 闪退文本不判 fail、clResult partial 改动优先于未解决错误（两处掩盖缺陷） |
| 证据系统 | v9013.js、EvidenceFingerprint.java、TaskStateMachine.java、FinalAcceptance.java | 结构化证据/状态机/最终验收清单 |
| 测试入口 | tests_v272/run_all.sh（JS+Java 双身份，夹具=output 同版 APK） | 新增专项接入此处 |

## 阶段结论

- **A 状态模型与证据账本：本地 PASS**
  - 新增 Java `RuntimeVerify`（纯逻辑）+ JS `app/web/v913.js` 同口径：细分状态
    APK_BUILT/SIGNATURE_VERIFIED/INSTALLED/LAUNCH_PASSED/RUNTIME_STABLE/
    SMOKE_TEST_PASSED + FAILED/BLOCKED/NOT_TESTED；S5.1-S5.7 分段
    （完整性/签名/安装/启动/崩溃监控/冒烟/归档）；错误码 APK_INVALID/
    SIGNATURE_INVALID/SIGNATURE_CONFLICT/INSTALL_FAILED/DEVICE_UNAVAILABLE/
    LAUNCH_CRASH/LAUNCH_UNCONFIRMED/RUNTIME_CRASH/SMOKE_FAILED。
  - 依赖未通过不 DONE；冒烟必需未测不 DONE；未定义冒烟只报启动通过、功能未测试。
  - 修 Verify：installStatus 探活 failed→failed（原 partial）；launchStatus
    观察到崩溃段→failed（原存活+崩溃=partial）。Step4JavaTest 两处期望同步更新并注明。
  - closedloop clVerdict：install/launch 文本含闪退证据判 fail（旧 partial 文本也不当成功）；
    delivery clResult：未解决错误优先于 partial 改动。
- **B 启动与崩溃证据采集：本地 PASS / 真机 BLOCKED**
  - BridgeInstall.launchProbe 记录启动前 logcat 边界（startMs）与启动命令
    （组件+边界），返回崩溃段+分类行；原始崩溃日志只追加归档到
    storageRoot/crash-evidence/<pkg>-raw.log（RuntimeVerify.appendRawLog，
    已存在绝不覆盖，归档失败明示证据缺失）；installSuccessResult/launchApp
    结果带崩溃分类与 S5 分段报告；二次探活观察到崩溃同样 FAILED。
  - 分类覆盖 VerifyError/NoSuchMethodError/NoClassDefFoundError/
    ClassNotFoundException/Resources.NotFoundException/SecurityException/
    RuntimeException/UnsatisfiedLinkError/Fatal signal/ANR/未知；
    epoch/threadtime/brief 前缀剥离；正常日志不误判、空日志标证据缺失。
- **C 根因分析与基线对照：本地 PASS / 真机 BLOCKED**
  - RuntimeVerify.analyze：直接异常 vs 最深 Caused by 根因候选分开；
    首个应用帧映射 Smali 候选路径并核对本轮修改清单；原始 APK 基线对照
    （未崩/同崩/异崩三分支）；证据/反证/置信度（HIGH/MEDIUM/LOW）；
    首次日志缺失标证据缺失降置信度，不臆造、不拿后续日志冒充首次证据；
    分类仅引导诊断，报告明示不凭异常名自动套补丁。
- **D 有限修复快照回滚：本地 PASS**
  - 修复账本 Attempt/Ledger：轮次ID/基线与候选哈希/假设ID/根因键/日志摘要哈希/
    变更文件/补丁差异/构建·安装·启动结果/快照ID，TSV 导出；
    同根因连败 3 次 STOP_DEEP_DIAGNOSIS、异常/首帧变化 REDIAGNOSE、
    新崩溃 ROLLBACK、超时 CHECKPOINT 不自动成功（Java+JS 同口径）。
  - 文件快照 backupFiles/rollbackFiles：回滚恢复原文件+删除快照后新增，
    回滚后哈希表与快照一致（专项测试实测）。工作区级快照沿用现有 Snapshot。
  - agent.js 系统规则加入 S5 纪律（每轮先快照、最小补丁、连败3次停等）。
- **E 端到端真机验收：BLOCKED / NOT_TESTED**
  - 本地无真机：正常样本全流程、崩溃样本真机判失败留证、设备不可用真机
    BLOCKED 均未做，不冒充。本地以可控崩溃日志样本/模拟流水线验证 A-D。

## 小七软件库案例复盘（com.app.xqapp v1.8.0 屏蔽分享任务）

- 已知事实：S1-S4 完成、pack_apk 产出 APK、install_apk 返回 partial；
  用户确认实际为安装后启动闪退。
- 系统缺陷定位（代码实证）：Verify.installStatus 把探活 failed 降为 partial，
  且 launchStatus 存活+崩溃段=partial——闪退被 partial 掩盖，正是本次
  install partial 的机制。v9.1.3 已修为 FAILED，closedloop/delivery 同步堵掩盖。
- 首次崩溃日志缺失：历史日志未保存，标为系统缺陷；本版补齐原始日志
  只追加归档+分类+S5 分段，未来同类任务留证。
- 根因：**不臆造**。无首次日志、无每轮差异/哈希记录可回查，无法确认
  本次闪退根因。专项验收待真机：原始 APK 同设备基线 → 当前失败 APK 复现 →
  比对启动日志与文件差异 → 最小修复 → 重跑完整 S5.1-S5.7。

## 改动文件

功能改动：
- 新增 app/src/com/lvmancang/apkaistudio/RuntimeVerify.java
- 新增 app/web/v913.js（assemble 登记：tools/assemble.py、app/web/index.tpl.html）
- app/src/.../Verify.java（档位修复）、BridgeInstall.java（边界/归档/分类/S5/二次崩溃 FAILED）
- app/web/closedloop.js、delivery.js、agent.js、chat.js（闪退判 fail/优先级/S5 规则/工具描述）
- 新增 tests_v272/V913RuntimeVerifyTest.java、v913_test.js；run_all.sh 接入；
  Step4JavaTest 两处档位期望更新
- 版本升 9.1.3/code179：build.sh、app/web/core.js 等版本串与各版本断言测试
  同步（diff 中大量 tests 文件仅版本串变化）、README/ITERATIONS 顶部新版条目、
  releases/9.1.3/bridge_api_manifest.json 重新生成（139 签名/138 唯一名，与 v912 一致）

## 测试结果

- 专项：V913RuntimeVerifyTest 36 PASS（分类11类/状态区分/根因/账本3次停止/
  重新诊断/回滚/超时/只追加归档/回滚哈希一致/正常不误判）；
  v913_test.js 15 PASS。
- run_all root：2590 PASS 行，FAIL 仅 V770 沙箱网络环境 9 项（与 v912 基线相同），
  退出码 1。日志 logs/run_all_root.log。
- run_all nobody：2589 PASS 行，FAIL V770 环境 9 项 + step2 压力50次抖动 1 项
  （单跑 run_tests.js 复跑 133/133 全过，logs/step2_rerun.log），退出码 1。
  日志 logs/run_all_nobody.log。
- 构建：公开版+个人版 BUILD_OK/VERIFY_OK code179，正式证书
  b8967ac6…c9aa 与 v912 同证可覆盖；个人版盲注入 14250B 哈希一致
  （内容未查看，只进个人版，公开版无 personal_prompt 资产）。

## 未验证

- 真机全部：安装/启动探活/崩溃归档落盘/二次探活、正常与崩溃样本端到端、
  设备不可用 BLOCKED 真机表现、小七案例基线复现与最小修复。
- 功能冒烟自动执行：本版只做状态/报告口径（未定义路径明示未测试），
  未新增自动冒烟执行器。
- 未上传 GitHub。
