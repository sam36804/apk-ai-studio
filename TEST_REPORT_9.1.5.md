# TEST_REPORT 9.1.5/code181（Sam，2027-01-02）

基线：v9.1.4 定版 13 站条目 itm_mydsnduua287d8944582b445，sha256 b94e6783f846f2b18d3b93940023e447d4aced809b582bd0a085eed1721d978b（下载核哈希一致）。
任务书：itm_mydsmzgs438b38fe3defc493，sha256 ad4f41860ae4add3dd01b00707b5c60fd6ce10455337fbd28ff60a4a5840feca（核哈希一致）。
本版只做 9.1.5 阶段，停下等 Eva 验收，未进 9.1.6。

## 本版改了什么（9.1.5-01~05）

- 01 统一最终验收：Java `RuntimeVerify.evaluateFinal(List<Item>)` 为唯一最终入口，JS `v913EvaluateFinal` 同口径镜像。每项 required/status/evidenceRef/reason；doneAllowed 只由它决定；空验收项、未知状态、必填 NOT_TESTED/FAIL/BLOCKED、PASS 无 evidenceRef、必填 NOT_APPLICABLE、非必填 NA 无理由，全部阻断 DONE。工具 verified 不再自动等于项目完成：`BridgeInstall` 在 doneAllowed=false 时把状态从 VERIFIED 降 PARTIAL；JS `clVerdict('install_apk')` 只认 verified 且文本含 doneAllowed=true，缺失/false 都是非证据；`clObserve` 不再凭 install verified 标 attempt PASS/清连续失败（launch_app 除外）。
- 02 Java/JS 状态映射：`normalizeStatus`/`v913NormalizeStatus` 同表（大小写/别名/空/未知/旧值），未知保守 UNKNOWN，绝不映射成功；跨语言契约由 v915 双侧测试同表断言。
- 03 S5.7 归档一致性：`RuntimeVerify.archiveFinalReport` 事务式归档——同目录临时文件写入+fsync+回读哈希校验+原子改名不覆盖+落盘回读校验；同内容重复归档幂等成功，不同内容冲突报错不覆盖；recordId 路径穿越拒绝；空载荷拒绝。`BridgeInstall` 两阶段：先算候选 pipe（含最终报告），归档成功才采用，失败 archived=false 重算并明示。归档载荷含 operationId/stepId=install_apk/pkg/timeMs/appVersion 与 initial/final 两份报告，界面最终报告与归档 finalReport 同文。
- 04 证据关联：S5.1~S5.7 PASS 必须带真实 evidenceRef（apk-sha256/签名问题空表/pm 复查引用/pid/logcat 窗口/archive-record），无 ref 不计 DONE。JS v9013 证据模型新增 operationId/doneAllowed/archiveRef，install/launch 证据缺 operationId 直接判 MISSING_OPERATION_ID；BuildObserve 从 Java 文本解析三字段挂到证据。模型文本仍只是解释，不能造证据（沿用 v9013 独立 observed 校验）。
- 05 最终交付报告：pipe 文本与 v913Report 附最终验收项与阻断清单；delivery 报告新增「最终验收（9.1.5）」节（doneAllowed/operationId/归档引用+sha256/阻断项），明示工具步骤成功≠项目完成；报告生成失败不改任务状态（只读渲染）。

生产调用链：BridgeInstall.installSuccessResult → RuntimeVerify.evaluate → evaluateFinal → archiveFinalReport；JS closedloop clObserve/clVerdict → delivery clReport；v9013 BuildObserve → 证据校验。新增代码均在生产链上，非孤立工具类。

## 任务书 15 个必测场景对照

| # | 场景 | 结果 | 证据 |
|---|---|---|---|
| 1 | 安装成功无启动证据 | PASS | V915 Java + v915 JS |
| 2 | 启动成功但必填冒烟未执行 | PASS | 同上 |
| 3 | 签名验证失败 | PASS | 同上 |
| 4 | 崩溃日志归档失败 | PASS（归档失败→S5.7 FAIL→阻断） | 同上场景 5 口径 |
| 5 | S5.7 最终归档失败 | PASS | 同上 |
| 6 | 磁盘空间不足 | PASS（目录不可用模拟归档失败不假成功；真磁盘满 NOT_TESTED） | V915 Java |
| 7 | 归档写入后进程被杀 | PASS（临时残留不冒充归档、重跑成功；真进程杀 NOT_TESTED） | V915 Java |
| 8 | 归档重复执行 | PASS（同内容幂等、异内容冲突不覆盖） | V915 Java |
| 9 | 回读哈希不一致 | PASS（篡改后哈希不一致可检出） | V915 Java |
| 10 | Java VERIFIED / JS FAILED | PASS（FAILED 阻断） | 双侧 |
| 11 | 工具 verified 但 doneAllowed=false | PASS（降 PARTIAL、clVerdict 非证据） | 双侧+生产链断言 |
| 12 | 必填证据为空 | PASS | 双侧 |
| 13 | 未知状态进最终验收 | PASS | 双侧 |
| 14 | 非必填显式 NOT_APPLICABLE | PASS（带理由放行、无理由/必填 NA 阻断） | 双侧 |
| 15 | 最终报告与归档状态不一致 | PASS（归档回读与载荷一致、报告含阻断） | 双侧 |

## 测试与构建（实测）

- 新增：Java V915FinalAcceptanceTest V915_PASS 24；JS v915_test PASS 21。已接 run_all。
- 专项回归：v913_test PASS 16、v914_test PASS 17、v9013_test V9013_PASS 36、v800-js 21/21。
- run_all root：PASS 行 2729（^PASS 2666），FAIL 仅 V770 沙箱网络 9 项 + step2 时序 1 项（均为已知环境/时序，非本版引入）。
- run_all nobody：PASS 行 2728（^PASS 2665），FAIL 为 V770 沙箱网络 9 项 + step2 时序 1 项 + v790 强杀子进程未跑起来 1 项（nobody 暂存环境子进程启动问题，root 同项通过；非本版代码路径）。
- 真编译：BUILD_OK/VERIFY_OK，9.1.5/code181，CI 临时签名 cert 765fa083…ebb3，不能覆盖正式版，Eva 正式重签+盲注入。APK output/APK_AI工坊_v9.1.5_CI-temp-signed-NOT-upgradeable.apk 5,774,573 字节 sha256 d66f2fa22b5e588a1a5bd790879653b1205ae5686afd4f6f512114d1cb3cf6cb。
- bridge 清单 releases/9.1.5/bridge_api_manifest.json：signatures=139 unique=138 dispatchOnly=29 stray=0。

## 未验（NOT_TESTED/BLOCKED）

- 真机全流程（安装/启动/冒烟/归档落盘回读）NOT_TESTED；Magpie LIVE NOT_TESTED。
- Java 桥拿不到真实 taskId，归档载荷明示 taskId=UNAVAILABLE_IN_BRIDGE；taskId/stepId 关联由 JS 证据层补齐（operationId 两侧一致）。不声称 Java 归档单独含真实 taskId。
- 真磁盘满、真进程被杀 NOT_TESTED（以目录不可用/临时残留模拟）。
- 正式签名覆盖升级 BLOCKED（等 Eva 重签）。
