# 9.0.8 基线审计

基线 v9seq 9.0.8/code165/cap-47，工程复制为 v909 后修改，原基线未动。

## 调用链（审计实测）
用户任务→agent.js→clStart(longtask.js,原 aiSelectModel)→aiRequest(request.js,重试/aiPickFallback)→clRunTool→v9SeqToolPre(v903)→runToolAsync→clObserve/v9SeqToolObserved(v906 包装)→v9SeqEvidenceGate(v907,agent.js 完成处)。

## 风险点（与任务书一致，逐项核实）
1. v9SeqPickModel/v9SeqFailover 无真实调用方（孤立函数）。
2. v903 v9SeqToolPre 读取失败 catch 返回 null 放行写入；回滚无哈希/冲突校验，deleteFile 桥不存在（实为 fileOp delete）。
3. v907 证据只数记录：模型/工具记录即 pass。
4. v906 只计数无状态机，未编译可记安装。
5. clRunTool 规范化 args 只用于门禁，执行仍传原始 n.args。
6. request.js 已输出部分内容仍可切模型。

## 修改计划
新增 v909.js 覆盖宽松实现并接线 longtask/request，旧接口兼容，不删旧测试。
