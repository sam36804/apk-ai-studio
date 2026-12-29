# smali 编辑与重编译可行性验证（v4.1）

结论：可做，但不适合直接塞进当前单包默认路径；建议 v4.2 先做实验开关 + 单 dex 小样本。

## 路线对比
1. baksmali/smali jar：成熟、支持多 dex 与资源引用校验弱点需自补。体积约数 MB，安卓端需 dex 化或用 ART 运行 jar，启动与内存成本高；许可证与版本钉版要处理。
2. 自研 dex 写回：已有 DexIndex/等长替换基础，但任意长度改指令涉及 code_item 重排、try/catch、debug_info、method_ids/string_ids 排序与 checksum，风险最高。
3. 插件 Hook 替代：v4.1 method_hook 已能记录参数、改基本类型/String/null 返回值，覆盖多数验证需求，不改包。

## 最小验证（下一步）
- 样本：单 dex 小 APK、双 dex APK、含 try/catch 与注解样本各一。
- 流程：baksmali 反汇编 → 改一条 const-string/return → smali 回编 → zipalign/apksigner → 安装启动 → logcat 无 VerifyError。
- 验收：回编 dex 结构校验、签名校验、启动探活、失败不覆盖原工作区；包体积增量与耗时实测记录。
- 边界：加固壳、split、资源 ID 变化不在首版；不做绕过付费限制用途。

## 决策
v4.1 只交本验证文档与 method_hook 替代能力；smali 真集成待样本验证通过后单版本推进，避免与流式/插件同版叠风险。
