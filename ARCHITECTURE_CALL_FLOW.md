# 真实调用链（9.0.9）

clStart→v9SeqDispatch(byTask 时 v9SeqPickModel 评分选型，否则尊重用户模型+能力兜底)→aiRequest(流式/非流式共用)→失败 v9SeqClassifyError 分类→可切换才 aiPickFallback（已输出不切、取消/400/401/403/404/422 不切）→clRunTool(规范化 args 执行)→v9SeqToolPre(事务备份 fail-closed)→runToolAsync→v9SeqToolPost(写后哈希)→v9SeqBuildObserve(闭环状态机)→v9SeqEvidenceSummary(分层证据)→交付报告。
