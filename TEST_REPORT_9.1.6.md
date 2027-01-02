# TEST_REPORT 9.1.6/code182（Sam，2027-01-02）

基线：Sam v9.1.5 源码 sha256 f39b4f33995557c39c84f2910b477fcc6a892b29de463558116a1e5c2eed2714（Eva 已验收定版）。
任务书：13 站 itm_mydsmzgs438b38fe3defc493，sha256 ad4f41860ae4add3dd01b00707b5c60fd6ce10455337fbd28ff60a4a5840feca。
本版只做 9.1.6 阶段（长任务/任务引擎/恢复稳定性），停下等 Eva 验收，未进 9.1.7。

## 审计（先审计再设计后修改）
已有资产保留：taskId、operationId 台账、检查点 v2、恢复前核对、写 FIFO 锁、暂停/停止、快照回滚。
确认缺口：stepId 未入台账；检查点缺任务书 9.1.6-03 多字段；blob 直写非原子；journal 无上限；恢复未分安全/需确认/不可恢复；暂停先改 UI 后落盘；toolEnd 写失败被吞（结果未知却报原结果）；写锁全局无超时且不同工作区也串行；任务中心「取消任务」实际走 stopAgent 可续跑，语义误判。

## 本版改了什么（9.1.6-01~06，接生产调用链）
- 01 身份：stepId=taskId:step-N 入 toolBegin 台账（TaskStore v3 加 step_id/attempt 列，v1/v2 迁移加列不伪造旧行）；日志带 stepId/operationId；重试 attempt 随台账。
- 02 持久化优先：暂停先 persistCheckpoint+ltMove 落盘、成功才显示已暂停，失败明示未暂停继续执行；toolEnd 台账写失败返回 ERROR 明示结果未知不重复执行；blob 临时文件+fsync+回读哈希+原子改名；检查点登记前回读校验；检查点 8MB 上限、journal 每任务 2000 条上限，超限明示拒绝不假落盘。
- 03 检查点 v3：currentStepId/completedStepIds/runningOperationId/inputDigest/snapshotId/lastEvidenceId/retryCount/createdAt/workspace，旧 v1/v2 迁移、未来版 Java/JS 双拒绝；上下文仍摘要+引用不无限保存。
- 04 安全恢复三分类：Java TaskRecovery.classify 与 JS v916RecoveryClass 同口径 SAFE_RESUME/NEEDS_CONFIRMATION/UNRECOVERABLE；recoverPlan 返回 recoveryClass/reason；ltHydrate 需确认弹确认、不可恢复不自动续；未知副作用先核查不重放（沿用台账）。
- 05 幂等与并发：同工作区写 FIFO 串行、不同工作区并行（toolWriteLockFor 按 wsPath 分锁，未知工作区全局保守）；锁等待 10 分钟超时只取消等待者不强夺持有者，未执行明示 LOCK_TIMEOUT；只读不进锁。
- 06 暂停/取消/停止：PAUSE 保存后暂停可恢复；STOP 停调度保留断点可继续；CANCEL 真取消（cancelRequested→CANCELLED、pending 清理、不可续跑），任务中心取消按钮改走 cancelAgent 并确认。

生产调用链：agent 暂停→persistCheckpoint/ltMove；ltToolRun→toolBegin(stepId/attempt)/toolEnd；ltCheckpoint→v916CheckpointFields→TaskStore.checkpoint；ltHydrate→recoverPlan+v916RecoveryClass；runToolAsync→toolWriteLockFor；taskCenterCancel→cancelAgent→stopAgent→ltFinish CANCELLED。

## 压力与故障测试对照（任务书 15 项）
| # | 场景 | 结果 |
|---|---|---|
| 1 | 连续 4 小时任务 | NOT_TESTED（真机未跑，不标 PASS） |
| 2 | 同 APK 改 20 次 | NOT_TESTED（真机）；台账/锁逻辑桌面覆盖 |
| 3 | 网络断开恢复 | NOT_TESTED 本版；V770 沙箱网络环境失败已知 |
| 4 | 进程被杀恢复 | 桌面逻辑 PASS（检查点/台账/三分类）；真机 NOT_TESTED |
| 5 | 设备重启恢复 | NOT_TESTED |
| 6 | 检查点写入时退出 | 桌面 PASS（原子 blob+回读，半文件不冒充）；真杀 NOT_TESTED |
| 7 | 文件事务提交时退出 | 沿用既有事务测试 PASS；真机 NOT_TESTED |
| 8 | 两任务同工作区 | 桌面 PASS（同区串行锁单测） |
| 9 | 两任务不同工作区 | 桌面 PASS（分锁并行单测） |
| 10 | 重复 operationId | PASS（既有台账复用/核查回归） |
| 11 | 暂停后恢复 | 桌面 PASS（语义+持久化优先断言）；真机 NOT_TESTED |
| 12 | 取消等待模型 | 桌面 PASS（CANCEL 语义/disposition）；真机 NOT_TESTED |
| 13 | 取消编译中 | NOT_TESTED 真机；停止确认链沿用 |
| 14 | 存储空间不足 | 桌面 PASS（检查点超限/空拒绝明示）；真磁盘满 NOT_TESTED |
| 15 | 日志容量上限 | PASS（journal 2000 条上限接线断言） |

## 测试与构建（实测）
- 新增：JS v916_test 6/6；Java V916RecoveryTest V916_PASS 15。已接 run_all。
- run_all root：PASS 行 2752（^PASS 2688），FAIL 仅 V770 沙箱网络 9 项+套件汇总（已知环境，非本版引入）。
- run_all nobody（uid=65534，/var/tmp 暂存）：PASS 行 2751（^PASS 2687），FAIL 为 V770 沙箱网络 9 项 + v790 强杀子进程未跑起来 1 项（nobody 暂存环境问题，root 同项通过）+套件汇总。不报双身份全绿。
- 真编译：BUILD_OK/VERIFY_OK 9.1.6/code182，本地新钥匙 cert 67395e08…589d，不能覆盖正式版，Eva 正式重签+盲注入。APK 5,774,573 字节 sha256 4711fdf0806b5ad8ed9e2f4857421cbcef3ac83c00c6956e0c93b32a49d4f159（不进源码包）。
- bridge 清单 releases/9.1.6/bridge_api_manifest.json：signatures=139 unique=138 stray=0。

## 未验（NOT_TESTED/BLOCKED）
- 真机全流程、4 小时长任务、设备重启、真磁盘满、TaskStore v2->v3 真机升级、Magpie LIVE：NOT_TESTED。
- 正式签名覆盖升级 BLOCKED（等 Eva 重签）。
