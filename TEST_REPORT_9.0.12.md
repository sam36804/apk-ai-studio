# 工坊 v9.0.12 测试报告（code169，方案B strict）

- sam 方案B候选（parent v9.0.11 ac0fa6c3，候选 zip sha 59c907be…5f45）Eva 审核定版升 9.0.12/code169。
- 改动：13 处改包落盘 captureCheckedStrict（无 active 自动建快照、失败/区外 fail-closed 未落盘）、activeSnapshotInfo 桥、JS 改包结果标注快照 id；v9011_test 9→14。
- 验证：run_all 全量双身份复跑结果见定版报告（releases/9.0.12/报告.md）；双版真编译 VERIFY_OK code169 正式证书同证可覆盖；个人版盲注入、公开版无 personal_prompt。
- 未验证：真机 MCP 直调自动建快照、手动改 dex 快照回滚、agent 运行中手动改包拦截、真实 Magpie。NOT_TESTED。
- 版本一验收补齐（sam 按 v9.1.0 阶梯任务书核）：原包仅方案B改包 strict，文本/MCP/手动写无快照不可回滚等不达标，已补 mutationGuard 等（见 docs/v9.0.12-入口矩阵.md）；新增 v9012_test 12 PASS、V9012MutationTest Java 桌面测试并入 run_all。
