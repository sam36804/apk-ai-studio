# CHANGELOG 9.0.9 (code166/cap-48)

- P0-1 统一调度入口 v9SeqDispatch 接 clStart，调度原因落任务记录。
- P0-2 v9SeqClassifyError 接 request.js 故障切换；已输出部分内容不切模型。
- P0-3 文件事务 fail-closed：备份/读取失败、截断、路径穿越、并发锁冲突一律阻止；apply_edits/move 双路径全备份；规范化 args 真正执行。
- P0-4 回滚哈希校验、外部修改冲突拒绝、逐项报告、失败标 NEEDS_RECOVERY；delete 走 fileOp。
- P0-5 分层证据 PASS/FAIL/UNKNOWN/NOT_TESTED，调用记录不算成功。
- P0-6 编译闭环状态机，非法迁移拦截记录。
- P0-7 检查点幂等键+未知节点+非幂等已完成清单。
- P1 规划节点 input/output/executor/acceptance/failurePolicy 契约。
