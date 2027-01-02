## v10.0.0（versionCode 186：最终定版，任务书最终阶段，功能冻结）
- Skill 注入口径改「下拉选中即用」（Eva v9.1.9 定版补修口径）：只注入对话页下拉选中单个导入 Skill，选内置/无不注入；导入/启用即选中、其余停用，停用/删除清选中，同名覆盖后选中新内容。
- 最终门禁层（v1000.js + Java FinalRelease）：六大类别 A-F、十项硬门禁、评分六维不越门禁；交付报告恒带门禁节，缺真机/LIVE/正式签名证据如实 BLOCKED，不宣称正式稳定发布。
- 真机/正式签名/Magpie LIVE/升级迁移 NOT_TESTED/BLOCKED。详见 TEST_REPORT_10.0.0.md。

## v9.1.9（versionCode 185：全系统整合/磨合/压力，任务书阶段五）
- Skill 存储满假成功修复（lsSet 返回值+回读）、WebView onShowFileChooser 单选 .md（取消回 null 不卡死，真机导入无反应修复）。
- 资源采样接 Agent 心跳进交付报告（峰值/均值/趋势，无 heap API 明示 UNVERIFIED）；快照清理保护 pending/Agent 引用快照。
- Skill 全链探针：导入→启用→对话/Agent 请求体真含标记，停用不注入，同名覆盖新内容生效。
- 4 小时真机/兼容矩阵/故障注入真机 NOT_TESTED，不标 PASS。详见 TEST_REPORT_9.1.9.md。

## v9.1.8（versionCode 184：APK 修改/构建/签名/安装/运行闭环，任务书阶段四 + Skill 安装新增项）
- 结构化 APK 画像（ApkChain）：SHA-256/包名/版本/minSdk/targetSdk/DEX 数量与头校验/Native ABI/组件权限计数/入口/split 声明/资源摘要，未知字段明示不猜测。
- 构建产物验证接 BridgePack：ZIP/Manifest/DEX 可读、预期包名版本、新鲜度（旧产物冒充拒绝），不只看文件存在。
- 安装前预检接 BridgeInstall：签名兼容（不一致未授权卸载 block、不偷偷换签名）/minSdk/ABI/降级明示，block 时未卸载未安装。
- 冒烟计划校验（Java/JS 同口径）：步骤须预期+超时，未授权支付/发送/删除/发布拒绝；未执行标 NOT_TESTED。
- 新增项 Skill 安装：设置页文件选择器导入 .md（单文件 256KB/最多 50 个），列表启用/停用/删除，同名覆盖先确认，启用后注入 Agent/对话上下文（总上限 65536 字超限明示截断），只存本机。
- 真机安装/启动/冒烟/Skill 文件选择器 NOT_TESTED，不标 PASS。详见 TEST_REPORT_9.1.8.md。

## v9.1.7（versionCode 183：AI 请求、Magpie、多模型与网络稳定性，任务书阶段三）
- 请求生命周期 CREATED→CONNECTING→WAITING_FIRST_BYTE→STREAMING→COMPLETED/FAILED/CANCELLED/TIMEOUT 入记录带阶段时间戳，非法跃迁拒绝、终态只进一次；Java AiHttpEngine 阶段时刻+SSE 心跳计数入 meta，心跳不冒充内容。
- 超时钳上限（连接120s/首字节600s/空闲600s/总1800s），不用数小时超时规避代理限制；故障域细化 TUNNEL/MAGPIE_GATEWAY/KEY/MODEL/REQUEST/NETWORK。
- 429 带 Retry-After 先退避（上限120s）不立即切 Key 绕过限流，超上限停下明示；用户关自动切换/手动模型时不切模型/端点（同模型切 Key 允许），修 v9016 切换绕过 auto 设置。
- SSE 守卫：重复 [DONE]/[DONE] 后数据计数丢弃不拼正文与工具参数，event:error 如实报错，半行/单事件/正文缓冲上限溢出明示不假完成；断流续接标分段来源不无提示拼接。
- 网络/隧道故障恢复单飞健康门（同端点并发只查一次 /models，30s 内不重复），诊断加成功率（无记录 UNVERIFIED）。
- 真实 Magpie+Cloudflare Tunnel 链路、真机断流/Key 切换 NOT_TESTED，不标 PASS。详见 TEST_REPORT_9.1.7.md。

## v9.1.6（versionCode 182：长任务、任务引擎和恢复稳定性，任务书阶段二）
- 任务/步骤/操作身份贯通：stepId 入工具台账（TaskStore v3 step_id/attempt），检查点 schema v3（currentStepId/completedStepIds/runningOperationId/inputDigest/snapshotId/lastEvidenceId/retryCount/createdAt），旧 v1/v2 迁移、未来版拒绝。
- 持久化优先与原子落盘：暂停先检查点+状态落盘成功才显示已暂停；工具结果台账写失败明示结果未知不重复执行；blob 临时文件+fsync+回读哈希+原子改名，检查点 8MB 上限、journal 每任务 2000 条上限。
- 安全恢复三分类（Java TaskRecovery + JS v916 同口径）：SAFE_RESUME/NEEDS_CONFIRMATION/UNRECOVERABLE，未知副作用/工作区不一致须确认，取消/已验证/坏检查点不可恢复。
- 幂等与并发：同工作区写 FIFO 串行、不同工作区并行，锁等待 10 分钟超时只取消等待者不强夺；PAUSE/STOP 保留断点，CANCEL 真取消不可续跑。
- 真机 4 小时/设备重启/Magpie LIVE NOT_TESTED，不标 PASS。详见 TEST_REPORT_9.1.6.md。

## v9.1.5（versionCode 181：核心状态、验收门禁和证据一致性，任务书阶段一）
- 统一最终验收入口（Java RuntimeVerify.evaluateFinal + JS v913EvaluateFinal 同口径）：必需项 required/status/evidenceRef，空清单/PASS缺证据/未知状态/FAIL/BLOCKED 一律不 DONE，非必需 NOT_APPLICABLE 须理由；Java/JS 状态归一同表（别名大小写旧值，未知保守 UNKNOWN）。
- doneAllowed 真控生产链：BridgeInstall 探活 verified 但最终验收未满足降 partial，closedloop install 须 doneAllowed=true 才计 pass，工具步骤成功不提升项目完成。
- S5.7 两阶段事务归档：候选最终报告临时文件+fsync+回读哈希+原子落盘，重复同内容幂等、异内容冲突拒绝，失败 archived=false 重算；归档含 operationId/时间/版本/证据引用，与交付报告一致。install/launch 证据须 operationId 关联。
- 真机/Magpie LIVE NOT_TESTED，不标 PASS。详见 TEST_REPORT_9.1.5.md。

## v9.1.4（versionCode 180：v9.1.3 五组 P1 直接修复）
- releases 交付补齐（9.1.2/9.1.3/9.1.4 桥清单随包，缺件明示 FAIL）；C/D 接生产调用方（Java analyze+账本落盘、JS 闭环连败停/新崩溃回滚代码强制）；S5 去硬编码假 PASS（产物/签名/归档实测，冒烟未声明不 DONE）；基线空日志=证据缺失不当未崩；未确认 partial 与已证实闪退分开（LAUNCH_UNCONFIRMED/LAUNCH_NO_ENTRY/LAUNCH_CRASH）。真机阶段 E BLOCKED/NOT_TESTED，不标 PASS。详见 TEST_REPORT_9.1.4.md。

## v9.1.3（versionCode 179：目标 APK 安装后启动闪退诊断与修复闭环，补充任务）
- 状态细分 APK_BUILT/SIGNATURE_VERIFIED/INSTALLED/LAUNCH_PASSED/RUNTIME_STABLE/SMOKE_TEST_PASSED + FAILED/BLOCKED/NOT_TESTED；S5 拆 S5.1-S5.7（完整性/签名/安装/启动/崩溃监控/冒烟/归档），错误码区分安装失败/签名冲突/设备不可用/启动闪退。安装成功≠启动成功≠功能正常，闪退整体 FAILED 不得 partial/DONE（修 Verify.installStatus/launchStatus 旧降 partial 档位）。
- 新增 Java RuntimeVerify（纯逻辑）+ JS v913.js 同口径：崩溃分类（VerifyError/NoSuchMethodError/NoClassDefFoundError/ClassNotFoundException/Resources.NotFoundException/SecurityException/RuntimeException/UnsatisfiedLinkError/Fatal signal/ANR/未知）、直接异常与最深根因候选分离、栈帧映射 Smali/修改清单、原始 APK 基线对照、首次日志缺失标证据缺失降置信度。
- BridgeInstall 探活记录启动前 logcat 边界与启动命令，原始崩溃日志只追加归档到 crash-evidence/ 不覆盖，结果带崩溃分类与 S5 分段；二次探活观察到崩溃同样 FAILED。closedloop 闪退证据判 fail（旧 partial 文本也不当成功），delivery 未解决错误优先于 partial。
- 修复账本（轮次/基线与候选哈希/假设/日志哈希/变更文件/补丁差异/构建安装启动结果/快照）、同根因连败 3 次停转深度诊断、异常变化重新诊断、新崩溃回滚、超时检查点不自动成功；文件快照备份/回滚哈希比对。
- cap-48 不变。真机端到端 BLOCKED/NOT_TESTED（本地可控崩溃样本验证，见 TEST_REPORT_9.1.3.md 与 releases/9.1.3/）。

## v9.1.2（versionCode 178：稳定性修复阶段0+阶段1，桥兼容 P0）
- 阶段0 基线：v9.1.1 副本文件清单 SHA-256 与双身份测试结果见 releases/9.1.2/baseline_report.md（root/nobody 均 1605 PASS 行，仅 V770 沙箱网络环境 9 项 FAIL）。
- 阶段1 桥兼容：tools/bridge_manifest.py 生成 releases/9.1.2/bridge_api_manifest.json（JS 暴露 139 签名/138 唯一名，139 vs 142 差异已解释）；反射测试 V912BridgeCompatTest 遍历 Bridge 继承链 getMethods 与清单零差异，JS 专项 v912_test.js 核 dispatch 登记与 JS 调用落点。真 WebView Instrumentation 需真机，本地 BLOCKED（见 releases/9.1.2/bridge_compatibility_report.md）。
- 桥继承层 17 个中间类由 package-private 改 public：此前 getMethods 暴露的 139 法全是 javac 生成的 synthetic bridge 转发（注解靠复制），改后反射直接发现真实声明、synthetic 暴露数 0，不再依赖 WebView 对 synthetic 方法的识别口径（真机调用仍 BLOCKED 待验）。
- 修复真 bug 三处：BridgeDispatch.KNOWN 漏登记 backup* 七法（dispatch 已处理、JS 已调用却被未知方法拦截）；移除错位 @JavascriptInterface（曾落在包私有 confirmSandboxTreeDead 上）；v903 回滚调不存在的 deleteFile 改走 fileOp delete（原为假回滚）。
- cap-48 不变。阶段2-7 未做，真机 NOT_TESTED。

## v9.1.1（versionCode 177：拆 MainActivity 巨石，纯重构不加功能）
- MainActivity 13106 行/723739 字节 → 875 行/40493 字节，只留生命周期、飞行记录、Intent/分享导入与桥装配。进程/su/杀进程确认层搬 ActivityProcessBase（抽象基类）；Bridge 内类按职责拆继承链 18 个文件（BridgeCore 持全部桥字段与 host 引用，MCP/HTTP、工作区、打包、抓包、插件、安装、快照、dex/smali、分析等各一层，最终 Bridge 只留 dispatch）。
- 行为零变化：方法体逐字搬移，原内类对外部类引用改走 host.，private 放宽为包内可见（同包），JS 桥 @JavascriptInterface 方法清单与拆分前 diff 为空（139 条目含重载），UI 文案/入口/桥语义不改，静态共享状态原地保留只盘清单（见 docs/v9.1.1-拆巨石设计.md）。
- cap-48 不变。真机 NOT_TESTED，CI 临时签名不能覆盖正式版，须 Eva 正式重签+盲注入后真机点验（清单见交付报告）。

## v9.1.0（versionCode 176：全系统集成与发布门禁，任务书版本八）
- 跨模块集成层（app/web/v910.js + Java Integration）：模块接口审计、同一 taskId/stepId/transactionId 贯穿一致性（VERIFIED 须证据 PASS、未知非幂等操作须 NEEDS_RECOVERY、UI 与持久化状态一致、迁移失败保留原数据）、端到端场景 A-G 判定（缺证据 NOT_RUN 不假 PASS）、压力有界性（日志/历史封顶、同工作区串行异区并行、队列超限拒绝）、正式发布门禁（P0/P1/回归/专项/真实 Magpie/真机/E2E/独立构建/凭据扫描任一非 PASS 即 BLOCKED 列明）。
- 带 Eva v9.0.18 定版三处补修（JS+Java 同口径）：①命令 cwd `..` 穿越归一化后判界拒绝；②flavor release bundle（如 bundleFreeRelease）同 bundleRelease 人工门；③多 flavor 括号配对解析全识别（嵌套/字符串内括号不误报）。
- cap-48。真机验收/真实 Magpie LIVE/多小时压力 NOT_TESTED，发布门禁因此如实 BLOCKED（见 TEST_REPORT_9.1.0.md），待 Eva/坂本真机与 LIVE 实测后才可宣称正式发布。

## v9.0.18（versionCode 175：自主编译测试安装诊断修复闭环，任务书版本七）
- 项目画像实查（settings/build.gradle/gradle.properties/AndroidManifest/modules/variants，未知明示）+ 受控构建命令：只从 Gradle Wrapper+任务白名单生成参数数组，任意 Shell/未知模块拒绝，发布签名任务人工确认；命令规格 cwd 工作区内、环境白名单、超时/输出上限/进程组终止、stdout/stderr 分流落日志文件。
- 日志诊断提取失败任务/文件/行号/类别，解析不出保留原文不猜位置，退出码缺失标 UNVERIFIED 不合成；修复判定限轮数/耗时/改动范围/连续无进展，签名凭据文件与签名类错误停下人工，改前事务快照+差异审查（接 closedloop 账本，修复期敏感写入拦截）。
- 分层测试 static/unit/module/integration/artifact/device 缺证据 NOT_RUN/UNVERIFIED；APK 产物与设备安装启动证据缺字段不 PASS，命令已发送不算成功；构建报告含源码版本/commit/命令/变体/退出码/耗时/产物 SHA-256/测试/失败项，接入交付报告。Java BuildLoop 同口径+只读桥 buildLoopProfile。
- cap-48。真机安装启动/真实 Gradle 工程/Magpie NOT_TESTED（见 TEST_REPORT_9.0.18.md）。

## v9.0.17（versionCode 174：长任务断点恢复与幂等，任务书版本六）
- 工具 intent/result 台账强化：非幂等工具确定性 operationId（任务+步+工具+参数规范化哈希），执行前先查台账，已 VERIFIED 复用不重复、RUNNING/partial/unverified 结果未知先核查不重放；只读可重试。Java TaskStore v2 迁移加 operation_id/category 列。
- 检查点 schema v2：任务事实与对话分离（目标/计划版本/工作区/步骤/证据引用/模型摘要/结构化摘要/半截输出），旧 v1 迁移、未来版本拒绝；恢复前核对工作区与未知非幂等操作，中断含未知操作转 NEEDS_RECOVERY。
- 暂停/取消/恢复区分：CANCELLED/VERIFIED 终态不可续跑；半截模型输出落检查点。
- 带 Eva v9.0.16 定版补修：熔断 half-open 探针失败立即重开+指数退避。
- cap-48。真机进程被杀/设备重启/Magpie NOT_TESTED（见 TEST_REPORT_9.0.17.md）。

## v9.0.16（versionCode 173：Magpie 多模型多 Key 流式，任务书版本五）
- ProviderAdapter 层（app/web/v9016.js）：endpoint/provider/model/capabilities/authRef/timeout/priority 分离，候选通道=当前配置+已保存配置（多 Key/多端点，Key 在 Java Keystore 加密区）+同网关备用模型；日志/诊断只记 authRef+末四位掩码。
- 故障先归因再动作：401/403/429 切备用 Key、404 换模型、400/422 不盲重试、5xx/CF/DNS/TLS/超时同网关备用耗尽后切异端点；流式已输出不切模型续写标 PARTIAL/UNVERIFIED；逻辑请求幂等键跨切换不变，已执行工具不重放。
- 熔断器按通道记账防重试风暴（401/403 开路 10 分钟、其它 3 次开路指数翻倍、half-open 单探针、成功关闭）；设置新增连接诊断与健康检查（查 /models 且模型在列表才算健康）。
- cap-48。真实 Magpie/CF 隧道/真机 NOT_TESTED（本机无凭证，见 TEST_REPORT_9.0.16.md 与 MAGPIE_INTEGRATION_REPORT.md）。

## v9.0.15（versionCode 172：Java 文件级备份与恢复，任务书版本四）
- 备份正文迁 Java 私有目录 files/transactions/{taskId}/{txId}/（FileBackupStore 流式复制+流式 SHA-256、临时文件 fsync 原子移动、meta.tsv 追加元数据），前端 localStorage 只留索引无正文；大文件/二进制/目录/符号链接可备份，不再受桥文本截断限制。
- 恢复先验备份哈希+当前冲突检测，外部修改拒绝静默覆盖标 NEEDS_RECOVERY；新建/删除/目录/链接回滚齐；rollback.journal+启动 recover 处理中断。
- 容量上限 512MB+预留检查 fail-closed；保留 7 天清理只删全终态超期非 KEEP，needs_recovery 永不删，清理审计 audit.log。
- 文件证据 beforeHash 取 Java 备份真实 SHA-256，大文件 afterHash 走 fingerprint；legacy 正文记录仍可回滚并明示。
- cap-48。真机/Magpie NOT_TESTED（见 TEST_REPORT_9.0.15.md）。

## v9.0.14（versionCode 171：状态机与事务语义统一，任务书版本三）
- 四层状态分开（TaskState/StepState/ToolCallState/TransactionState，app/web/v9014.js 单一状态机+审计：旧态/新态/事件/证据引用，非法迁移明确报错并记拒绝记录）；任务终态 VERIFIED/PARTIAL/UNVERIFIED/FAILED/NEEDS_RECOVERY/CANCELLED，旧 SUCCEEDED 无证据口径迁移 UNVERIFIED，未知状态迁移 NEEDS_RECOVERY，绝不默认完成。
- 收尾先 VERIFYING，证据独立复核后按终态判定表定稿两套任务状态（Java 长任务+v9 任务同判同落）；VERIFIED 须必需节点完成+证据 PASS+无 partial/unverified 工具档位。必需节点按目标定（纯写文件不强制打包/安装证据，实际打包后全必需含 apk_artifact）。
- 工具档位显式允许列表贯穿 toolEnd/ToolObserved/ToolPost/BuildObserve：只有 verified 是成功，partial/unverified 不标节点 done、不生成 tool SUCCEEDED 证据、不满足步骤依赖；布尔 true 只降 unverified。闭环 pack/logcat pass 只认 verified；MCP partial 外部 isError 接口不变，内部状态永不按成功计。
- 事务台账新增 FAILED/ROLLED_BACK/NEEDS_RECOVERY（TSV 列序不变，旧台账可读）；写后登记失败降 partial 并补 NEEDS_RECOVERY 行；启动对账孤儿 PREPARED；FileTransaction 冲突落 NEEDS_RECOVERY 标记；事务提交/任务完成/结果交付三事件分别记 journal。
- 持久化先落库再更新镜像（ltMove），保存失败明示不假装；v9 任务存储损坏隔离保留原数据；重启中间态转 PAUSED/RECOVERING，running 步骤标 interrupted。
- cap-48。真机/Magpie真实链路 NOT_TESTED（见 TEST_REPORT_9.0.14.md）。

## v9.0.13（versionCode 170：证据验证系统修复，杜绝假完成）
- 执行声明与独立验证证据分离：模型自述/verified 标签/旧式 {kind,summary} 证据一律不计 PASS；只有结构化 Evidence（schema=9013，含 evidenceId/taskId/stepId/transactionId/evidenceType/resource/observed/expected/timestamp/producer/verificationMethod）经白名单验证器逐字段校验通过才算。
- 文件证据前后 SHA-256 由本地代码对实际字节计算（文本本地 SHA-256 复读、二进制/APK 走 Java fingerprint），新建文件 before 明确 absent 不伪造旧哈希；缺字段/文件不存在/哈希不匹配/跨 task 复用全部拒绝并返回结构化原因码。
- 编译证据须退出码+构建任务+日志+产物路径/哈希；APK 须存在/大小/ZIP 与签名可解析；安装/启动须设备 SUCCESS+包名（安装另须 versionCode），命令已发送不算成功。
- cap-48。真机/Magpie真实链路 NOT_TESTED（见 TEST_REPORT_9.0.13.md）。

## v9.0.12（versionCode 169：方案B strict + 版本一验收补齐统一事务守卫）

- 13 处改包落盘点改 captureCheckedStrict：无 active 快照自动建「改包前自动快照（方案B）」再捕获，覆盖 MCP 直调/手动工具箱/agent 三路；建快照失败或目标不在 active 工作区内 fail-closed 未落盘，不再静默放行。
- 新桥 activeSnapshotInfo：JS 改包成功结果标注快照 id 可回滚，查不到明示未确认。
- 版本一验收补齐：mutationGuard 统一守卫覆盖 write/delete/copy/move/rename/ai_memory/解包/shell/screenshot/heavy pack/改名工作区，工作区内无快照自动建、台账 mutation-ledger.tsv、失败未落盘；删工作区移回收站；MCP 远程需确认类拒绝；入口矩阵 docs/v9.0.12-入口矩阵.md。
- cap-48。真机/Magpie真实链路 NOT_TESTED（见 TEST_REPORT_9.0.12.md）。

## v9.0.11（versionCode 168：9.0.10 定版复审修复，改包工具入事务账本）
- manifest/dex/arsc/smali/merge 改包工具纳入 v9 事务：无任务快照 fail-closed 阻止、成功登记 evidence、回滚先整快照后文件备份；备份落盘核验不依赖 taskId；证据状态与 pass 一致；grab_logcat 崩溃进 ANALYZING。
- cap-48。真机/Magpie真实链路 NOT_TESTED（见 TEST_REPORT_9.0.11.md）。

## v9.0.10（versionCode 167：9.0.9 复核 P1 五条修复）
- 统一模型调度接真实请求链、错误分类（取消/参数/已输出不切换）、文件事务备份失败禁止写入、回滚哈希+冲突保护、分层证据、编译闭环状态机、幂等检查点。
- cap-48。真机/Magpie真实链路 NOT_TESTED（见 TEST_REPORT_9.0.10.md）。

## v9.0.8（versionCode 165：全系统集成与正式定版）
- 八模块调用审计、兼容/生命周期/恢复统一、集成报告，清理重复（复用longtask/closedloop/request/pack链路不另造）。
- cap-47。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.8/报告.md）。

## v9.0.7（versionCode 164：证据验收与质量保障系统）
- 证据聚合模型/工具/文件/编译/安装/启动，缺证据降级PASS WITH LIMITATIONS并改UI状态，区分真实/未验证。
- cap-46。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.7/报告.md）。

## v9.0.6（versionCode 163：自动编译安装与测试系统）
- pack/install/launch/logcat真实工具观察入账，编译错误解析定位，有界修复决策，产物记录。Gradle/APK构建复用现有pack_apk。
- cap-45。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.6/报告.md）。

## v9.0.5（versionCode 162：长任务与断点恢复系统）
- 检查点接ltCheckpoint，五态判定，超时分类，未知先核查/非幂等防重复，重启RUNNING转PAUSED，恢复报告。
- cap-44。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.5/报告.md）。

## v9.0.4（versionCode 161：多模型智能调度系统）
- 模型注册表/能力登记/实测评分/复杂度选型/故障切换决策/Key失效策略/用量统计接ltModelEvent；流式非流式重试fallback复用request.js真实Magpie链路。
- cap-43。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.4/报告.md）。

## v9.0.3（versionCode 160：自主工具执行系统）
- 观察/受控/自主三档门禁接clRunTool真实工具链，写前备份+哈希证据，危险操作确认，回滚函数。工具超时/异常恢复复用现有runToolAsync/ltToolRun。
- cap-42。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.3/报告.md）。

## v9.0.2（versionCode 159：自主任务规划系统）
- 需求分析+模块识别+DAG拓扑分层+资源/风险估算+计划持久化注入Agent+工具结果推进节点+失败重规划。
- cap-41。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.2/报告.md）。

## v9.0.1（versionCode 158：核心引擎接入）
- v9任务状态机接Agent创建/启动/暂停/恢复/取消/完成，持久化任务记录，旧pendingTask兼容，统一异常记录，状态返回UI。
- cap-40。真机/Magpie真实链路未验（桌面集成测试见 releases/9.0.1/报告.md）。

## v9.0.0（versionCode 157：自主开发引擎，Eva 版）
- 新增 app/web/v900.js：13 态状态机、任务图（依赖/成环/就绪/并行上限）、需求分类与计划模板、三档自主（危险操作永远确认）、真实文件差异（含重命名）与测试保护、路径穿越阻断、证据账本与 PASS/PASS WITH LIMITATIONS/FAIL 判定、按实测能力模型路由（锁定不切换）、重试分类/退避/流式完整性、脱敏与配置导出、脚本静态检查、v8 检查点迁移（备份/损坏不覆盖）、非幂等恢复先核对。
- 工具箱新增「v9 自主引擎」卡：自主档持久化、目标生成任务图预览。
- cap-39。真机/Magpie 真实链路未验，见 docs/v9.0.md 与交付报告。

## v8.0.0（versionCode 156：AI 自主开发闭环与交付）

- 任务结束时按工具返回生成交付报告，列出目标、步骤、改动、构建与测试结果、产物哈希、未完成事项、回滚方式和模型记录。模型的文字不算证据。
- 闭环分 13 个阶段，每个阶段有输入、输出和验收条件。改过 APK 内容却没有打包验证时，会要求模型补做，最多两次。仍有失败的检查时，任务记为失败并保留断点。
- 自动修复有上限：按设置的轮数和总时限停止，连续两轮错误不变也停止。用户主动继续任务时重新计数。
- 修复期间不能删除、跳过测试或减少断言。删除工作区外的文件须用户确认。
- 可按任务类型选择起始模型（默认关闭）。截图只发给声明支持图像输入的模型。
- 能力实测分别测试 JSON 输出和工具调用。
- MCP 远程调用记录参数摘要和结果（脱敏）。
- 修复：进程被杀后 jadx 临时目录残留在缓存里。
- 细节、测试结果与未验证项见 `docs/v7.7-v8.0/v8.0.0.md`。

## v7.9.0（versionCode 155：复杂 APK 分析与修改可靠性）

- 新增分阶段分析：文件完整性、Manifest、DEX、资源、代码索引、加固迹象。结论分为已证实、高概率推断和无法判断；内容没变的阶段用缓存。
- 加固判定不再只看文件名。有特征文件且多数组件类缺失时，才推断代码被隐藏。
- 新增按 DEX 检索：逐个 DEX 建目录并保存，只重建变化的 DEX，占用内存较少。
- 新增 `apply_edits` 工具：一次修改多个文件，要么全部生效，要么全部不变。中途失败或应用被杀会自动还原，文件被别人改过则拒绝。多 DEX 字符串替换也改用同一机制。
- 打包前检查剩余空间；失败时给出阶段、类别和建议；每次打包保存完整日志。连续失败超过自动修复上限后，不再执行打包。
- 重型任务可以取消；隔离进程崩溃后，任务会标为失败，不再一直显示等待。
- 签名密码移入 Android Keystore 加密区，不再明文保存。
- `.ai/` 目录不再打进 APK。
- 细节、测试结果与未验证项见 `docs/v7.7-v8.0/v7.9.0.md`。

## v7.8.0（versionCode 154：持久化长任务）

- 任务、步骤、检查点、事件日志、工具调用和产物写入本机数据库。应用被杀或重启后，可在任务中心继续任意未完成的任务。
- 每次工具调用先登记再执行。恢复时按文件指纹判断：已生效的复用结果，没执行的允许重做，无法确认的要求先核查。登记失败则不执行。
- 模型请求失败时任务转为「已暂停」，不再当作任务失败。
- 「暂停」「继续」按钮现在真正生效，暂停发生在当前一步完成之后。可设置单个任务的总时限，默认不限。
- 上下文过长时把较早过程压缩成摘要，保留报错、路径、类名和哈希，并把工具结果与模型判断分开写。预算按模型的上下文长度计算。
- 任务计划的步骤可标阶段和完成标准；每次请求会注明当前只处理哪一步。
- 任务中心新增任务列表、日志与产物查看、导出和删除。已完成和已取消的任务默认保留 30 天。
- 备用模型列表可填显示名称。
- 细节、测试结果与未验证项见 `docs/v7.7-v8.0/v7.8.0.md`。

## v7.7.0（versionCode 153：模型请求管理与超时恢复）

- 模型请求遇到断流、超时、429、5xx 或 Cloudflare 52x 时自动重试，已完成的步骤和工具结果保留，工具不重放。重试次数沿用「自动修复轮数」，单步总等待不超过 30 分钟。
- 流没有结束标记时不再当成完整回答；参数不完整的工具调用不执行。
- 连接、发送、首字节、空闲、单次总计分别计时，DNS、TLS、连接、读取错误分别归类。时限可在「我的」页调整。
- 可配置备用模型，当前模型反复失败时在同一网关内切换；只切到已声明或实测支持所需能力的模型。
- API Key 改存 Android Keystore 加密区，旧配置首次启动时自动迁移。降级回旧版本后需要重新填写 Key。
- 新增请求诊断记录，随「任务检测」一起导出，不含密钥和正文。
- 说明：断流后是重新请求，不是从原位置续写。经 Cloudflare 时，源站默认须在 125 秒内开始响应，客户端调大时限绕不过去。
- 细节、测试结果与未验证项见 `docs/v7.7-v8.0/v7.7.0.md`。

## v7.5.0（versionCode 151：MCP 总开关+真机残余修复，Eva）

- MCP 总开关（用户要求）：工具箱→MCP 页顶部醒目大按钮一键开/关远程接入（工具箱入口同步显示开/关状态，配置区复选框与总开关同步点选立即生效，不用再点保存）；关后立即停轮询、不执行远程请求（排队未执行请求不执行、JS 层拒绝、dispatch 守卫；已在执行的工具副作用不可撤销），状态明示已关闭/轮询中/已开未运行；开关持久化（SharedPreferences enabled，重启按上次状态自动恢复）；配置不完整时开启明示拒绝不假开启。
- read_hex length 真生效：去掉 Java 层 256 字节下限（length=32 曾返 256 字节段），JS 校验 length 1..2048 整数、offset 非负整数，给多少读多少。
- dex_xref 存储封顶真取回：常驻存储封顶（总量 20 万/单 target 500）曾使 codeRefs=2 stored=0 shown=0（checkTk）；查询时若存储未存够，按需重扫全部 dex code 真收集引用至 limit 条（完整取回回存索引），结果明示已重扫取回；重扫仍不足才报存储封顶。
- dexkit_query/jadx_decompile schema 核对：JS schema 与 Java 参数逐项对齐（mode 枚举、整数、未知参数拒绝）；Java 侧新增未知参数明示拒绝（拼错条件不再静默忽略），limit 小数拒绝；jadx 未指定 dexName 定位失败明示请指定 dexName 并列候选（v7.4 已可，本版复核保留）。69 工具不变，cap-36。
- 正式证书重签，个人版盲注入只自用；真机复测待装机。

## v7.4.0（versionCode 150：真机 MCP 实测 P1/P2 全修，Eva）

- P1：相对路径统一拼当前工作区（.. 穿越拒绝、无工作区明示、list_dir 不存在不再假报空目录）；workshop_select_workspace 校正包名并生成报告、analyze 无报告现场生成；run_command 直跑 cwd=工作区、沙箱 cwd=隔离副本（MCP 无 active 快照也能用已选工作区沙箱）；captureQuery 桥限时 120 秒+文件大小上限先查不整读、异常回 ERROR。
- P2：dex_xref limit 参数+存储封顶/limit 截断区分；resource_lookup 走 arsc 条目表按 type/key 与值两路带 resId；MCP isError 认 [exit=非0]/[状态: failed（PARTIAL 不算）；jadx 未指定 dexName 先定位单 dex 不回退全量并清索引缓存；dexkit 超 32MB 自动分批+dexName；search_workspace 跳二进制净化控制字符；list_projects 大小排除快照/out+缓存估算；arsc_strings offset/limit 分页；heavy_isolation status 无 taskId 列最近任务、task_state 支持 list；build_history 无记录列 out 现存 APK、project.json 旧格式自动迁移备份。69 工具不变，cap-35。
- 正式证书重签，个人版盲注入只自用；真机复测待装机。

## v7.3.0（versionCode 149：MCP tools/call 回传响应未确认修复，Eva）

- 根因：回传单次上传、回执无条目 ID 即抛未确认且不重试；上传异常与执行异常同一 try 捕获，工具已执行却回传「执行失败」错误条目遮住真响应，客户端可能误判未执行重试写工具。
- 修复：同一信封重试 4 次，每次失败后按 tag+req 查中转站核 size+sha256 落盘，确认已落盘不重复上传；执行/回传失败分离，回传最终未确认明示「工具已执行、勿直接重试」；大响应回执等待放宽 180 秒、回执 gzip 解码；客户端多条响应真响应优先、错误条目不遮住结果。69 工具不变，cap-34。
- 正式证书重签，个人版盲注入只自用；真机复测待装机。

## v7.2.0（versionCode 148：MCP list_apps/tools/list 超时修复，Eva）

- 根因：hub /api/items 全量列表约415KB经隧道频繁截断，手机3秒轮询与客户端取响应整轮失败重试。hub 新增 tag/req/limit/since 过滤+瘦身+gzip（已部署，过滤响应约1.3KB）；手机轮询与客户端改走过滤接口并解 gzip。
- list_apps 分页（query/offset/limit，默认50封顶100，带total/nextOffset）+应用清单5分钟缓存；tools/list 默认20条/页、描述120字、schema去嵌套description。69工具不变，cap-34。
- 正式证书重签，个人版盲注入只自用；真机复测待装机。

## v7.1.0（versionCode 147：MCP 真机问题修复，Eva）

- 真机实测修复：list_projects/list_apps/select_workspace/status 别名映射 workshop_*（客户端同步归一）；toolCount 改用 AGENT_TOOLS_V26 全表（69 内置+4 远程=73，此前误用旧 17 表报 21）；tools/list 描述瘦身 200 字+cursor/limit 分页防超时；客户端上传同信封重试 4 次退避（seen 去重不重复执行）、MCP_TIMEOUT 可调。

## v7.0.0（versionCode 146：继续做满+MCP合并复核，Eva）

- 基线 v6.9.0 MCP 中转站远程接入已合并在内（信封 v2 HMAC、轮询 hub、JS 工具分发），本版复核残余：Seen 满额 fail-closed 不淘汰未过期 ID 防重放、seen.add 竞态重复拒绝执行、MCP 停启复用同一 handler 单线程池防并发写工具。
- 继续做满开发书：重型执行器扩 pack（:heavy 内预检+压缩工作区为未签名产物，报告路径/字节/sha256/条目/警告，明示不可直接安装、签名回主进程）；heavy_isolation submit 自动带 workspace 参数。69 工具不变，cap-33。
- 正式证书重签，个人版盲注入只自用；真机未验。

## v6.9.0（versionCode 145：MCP 中转站远程接入，Eva）

- 新增 MCP 经中转站远程接入：手机轮询 hub 条目（tag=mcp-ws-req-v1），信封 v2 HMAC-SHA256 鉴权恒开、令牌不进条目；执行复用 JS runToolAsync（同一校验/确认开关/写锁），响应签名回传（tag=mcp-ws-resp-v1）。设置在工具箱→MCP 页：填中转站地址+MCP 令牌（必填）+启用，令牌存 SharedPreferences 不回传 JS 明文。
- 远程工具 = 69 内置工具 + workshop_status/workshop_list_projects/workshop_select_workspace/workshop_list_apps。Eva 侧客户端 tools/workshop_mcp_client.py（HUB/MCP_TOKEN 环境变量）。执行需工坊保持打开（前台最佳），页面未就绪明示拒绝不假执行。69 工具不变，cap-32。

## v6.8.0（versionCode 144：复核 Sam v6.7.0 修复定版，Eva）

- 基线 Sam v6.7.0 七卷 acc4bed2aca9 起、报告 675cb9f318ae，拼包 14087214B sha256 81e3fd08…91d7；P1 九组复核成立。
- 残余全修：旧 gen 迟到结果不落盘、不覆盖/删除新提交产物（产物按 gen 分文件）；pending 缺失时带 gen 结果拒绝报完成；search 改流式 KMP 不整读 dex、query 封顶；dex_index 校验 header_size/endian/file_size 与各表越界；gen 改 SecureRandom；dexPaths 不 trim 路径。
- 继续做满：执行器扩 smali 导出（className 必填、可选 methodName/signature、单 dex 16MB 守卫、maxChars 封顶）。69 工具不变，cap-31。
- 正式证书重签，个人版盲注入只自用；真机未验。

## v6.7.0（versionCode 143：复核 Eva v6.6.0 修复版，Sam）

- 基线 Eva v6.6.0 七卷 382f0c8bf394 起、报告 dc23e0cc41d0，拼包 14078265B sha256 d4ddabae…2cd 一致；约 94 分档无 P0，重型执行器接入属实。
- P1 全修：同 taskId 旧结果冒充（pending gen 代次核对）、超时后仍写 OK（作废写 TIMEOUT）、不支持类型 submit 假 PENDING（桥 upfront 拒绝+服务拒绝落盘 FAILED）、别名 decompile/dex_kit 服务误拒（按 Kind 统一）、status 失败报 OK 前缀（改 FAILED）、产物无封顶整读（16MB 封顶+流式哈希）、参数 null/对象静默 stringify（标量校验）、startService 空仍报 SUBMITTED、失败留旧产物、dexPaths 换行分隔、并发同 taskId tmp 碰撞（唯一 tmp+串行执行）、内存预算未核（执行前堆核对）。
- 继续做满：执行器扩 search（字节串 UTF-8/UTF-16LE 命中封顶明示）/dex_index（dex 头计数坏 magic 拒绝）。69 工具不变，cap-30。
- 本地临时签名不能覆盖正式版，须 Eva 正式重签；真机未验。

## v6.6.0（versionCode 142：复核 Sam v6.5.0 修复定版+重型执行器接入，Eva）

- 基线 Sam v6.5.0 七卷 a968b40c85e6/6b48d23aa73b/8e7fc6870d81/d1b563e7e1c6/74aa179ba701/0a4d5f8fb070/5f34ad1c7556 拼包 14075434B sha256 ef666c0b…a48，报告 a780d3c037c2；P1 六组复核成立。残余全修：Heavy 结果空白 error、HookDebug 数值/单引号敏感值脱敏、PluginTemplate meta-data 属性序/TARGET 空格/注释剥离、Smali .catch try 标签未查、task_state 非 done 吞 output 与重排 startedAt 残留、plugin_template generate 静默默认 name/pkg 与 cls/method 未校验、heavy_isolation 参数类型静默强转。
- 继续做满开发书：HeavyWorkerService 执行器真接入 jadx/dexkit（:heavy 后台线程执行、超时看门狗、结果协议+产物哈希原子落盘），heavy_isolation 新增 action=submit/status（submit 清旧结果防假完成，status 复核产物哈希才报 DONE，未落盘 PENDING），工具改非只读。69 工具不变，cap-29。
- 真机未验（:heavy 执行/超时中断、五工作区、Smali 回贴、插件模板、Hook 命中、覆盖升级）；nobody 全量见交付报告。

## v6.5.0（versionCode 141：复核 v6.4.0 修复版，Sam）

- 复核 Eva v6.4.0（七卷拼包 14066381B sha256 c5af9b46…076 与报告一致，基线真编译 code140、run_all 1194 PASS 复现）约 94 分档，无 P0。P1 六组全修：heavy_isolation 工具参数 tool 与桥 taskType 对不上恒报未知→对齐并接 validateRequest；task_state 同态迁移可覆盖终态证据、陈旧 output 冒充 done 证据→同态拒绝+done 须本次新鲜证据+重排清证据，Java VERIFY_PASS 只能在 VERIFYING 产生、断点 step 与 STEP 证据不一致拒绝恢复；plugin_template generate 吞 type/text 并静默默认 cls/method→明示拒绝未生成；SmaliEditor 重载同名标签串扰、wide 参数 p 槽误报、const-string 冒号与 switch payload 误报、.catch 标签未查→全修；HookDebug JSON 引号敏感键不打码、target 不脱敏无界→修；HeavyIsolation 结果协议矛盾字段（FAILED 带产物/OK 带 error）与 buildResult 假 OK、PluginTemplate 注释冒充校验→拒绝/锚定。新增 V650 回归 9 项，69 工具不变，cap-28。
- 本地临时签名不能覆盖正式版，须 Eva 正式证书重签；真机未验（五工作区、:heavy 执行器、Smali 回贴、插件模板、Hook 命中、覆盖升级）。

## v6.4.0（versionCode 140：开发书做满大版，Eva）

- MainActivity 深拆 8 Controller（12588→11992 行）；统一任务状态机、重型隔离（:heavy 进程声明+判定/结果协议，执行器真机未验）、Smali 编辑器、插件模板/Hook 调试、五工作区 UI；新增 5 工具共 69 工具，cap-27。真机未验，见交付报告。

## v6.3.0（versionCode 139：第10版最终版，验收证据残余修复，Eva）

- 复核 Sam 第9版 v6.2.0：嵌套空目录、0 字节 APK 仍算证据，D/G 靠报告正文子串判定可被路径名误伤，inputSha256 重复未拒（与报告不符），schemaVersion 超长数字溢出崩溃，清单/构建历史非严格 JSON 可蒙混，中心证据与快照空文件/空目录计数——本版全修。
- 新增 V630 回归 4 项；64 工具不变，cap-26。真机未验，见交付报告。

## v6.2.0（versionCode 138：第9版，验收证据加固，Sam）

- 复核 Eva 第8版 v6.1.0 修 P1：final_acceptance 空文件/空目录不算证据、父目录符号链接越界拒绝、A-G 任一缺证据抬头 PARTIAL（不再假 OK）；workbench 符号链接跳过/哈希失败/0 字节 APK 抬头 PARTIAL、APK 路径控制字符净化、空构建历史与非对象项目清单 fail-closed、空测试/报告文件不计数。64 工具不变，cap-25。
- 本地临时签名不能覆盖正式版，须 Eva 正式证书重签；真机未验。

## v6.1.0（versionCode 137：第8版，最终验收与假OK修复，Eva）
- 复核 Sam v6.0.0 修：Workbench 交付物超哈希预算/未列出时抬头仍报 OK（假完整）→预判 PARTIAL；.ai/project.json、build_history、.snapshots 符号链接可越界读证据→拒绝；构建历史 sha256 只查字段名、abc 也算完整→须 64 位 hex 且行闭合；清单 schemaVersion=1.5 误认 1、关键字段重复歧义→拒绝；name/路径控制字符可注入伪造报告行→净化；字节累加溢出→饱和；sha256 读取与预估长度不一致（文件被改）→失败不报哈希。抓包重定向纯查询 ?x 解析、基址大写 scheme；Hook manifest 段尾连字符/版本空后缀拒绝。
- 新增 FinalAcceptance + final_acceptance 只读工具（64 工具，cap-24）：按计划第十六章 A-G 逐项分有文件证据/无证据未验证/PARTIAL，真机恒未验证不以桌面测试替代，不报通过率。
- 正式证书重签可覆盖；个人版盲注入只自用。真机未验。

## v6.0.0（versionCode 136：第7版，统一工作台，Sam）
- 复核 Eva v5.9.0 修：hook_lifecycle 自报六阶段原报 OK 属假生效面，现只报「声明一致（未独立验证）」须探针日志/真机证据；manifest 放宽合法连字符 ID/四段版本；抓包重定向相对路径（无斜杠/协议相对/./../）解析、非法状态码（<100/>599）单列不进错误率分母、敏感头最长匹配防 refresh_token+token 双计；README 顶部 v5.8 误标 v5.9 更正、cap-22 说明补齐。hits/minHost/host 小数前端拒绝不截断。
- 计划第十章：新增 Workbench + workbench_report 只读工具（63 工具，cap-23）：五大中心（AI/分析/修改/抓包/插件）文件证据盘点、统一项目模型 .ai/project.json 校验（旧项目未迁移明示不静默创建、损坏/schema 不认 fail-closed）、构建历史损坏行 PARTIAL、回滚点计数、交付物 APK 列表+sha256（哈希预算封顶明示）、扫描条目/深度封顶与符号链接跳过明示；文件证据≠功能成功，无证据报未验证，不报虚假百分比。
- 本地临时签名（新钥匙，不能覆盖正式版），真机未验，正式版须 Eva 正式证书重签。

## v5.9.0（versionCode 135：第6版，插件/Hook 生命周期，Eva）
- 复核 Sam v5.8.0 修：JSON 驼峰敏感键、头名后缀、重定向链自身/相对、状态 0、域名口径。
- 计划第九章：HookLifecycle + hook_lifecycle 只读工具（62 工具，cap-22），六阶段不跳级、命中须 hits>0、manifest 兼容校验。正式证书可覆盖（Eva 版）；Sam v6.0 复核指出自报 OK 假生效面已修。

## v5.8.0（versionCode 134：第5版，抓包网络报告，Sam）
- 复核 Eva v5.7.0 修：ModifyTransaction 回滚假成功（COMMIT 后 ROLLED_BACK、无步骤 FAILED、回滚后仍有步骤、验收非法字符）。
- 计划第八章：HAR/schema 解析耗时/响应大小/mime/重定向，新增 capture_report 只读工具（61 工具）：p50/p95 未知明示、错误率、重定向链、重试嫌疑、敏感字段只计数不回值。本地临时签名，真机未验，正式版须 Eva 正式证书重签。

## v5.7.0（versionCode 133：第4版，DEX/Smali修改事务与分层验收，Eva）
- 复核 sam v5.6.0 修：apkDiffExtra 降级不报假增删、重复条目拒绝、传递继承、候选名称命中/证据去重、空查询、域名 userinfo、脱敏驼峰 accessToken、压缩总量饱和。
- 新增 ModifyTransaction + modify_acceptance 工具：事务六步不跳步、失败必须回滚、A-G 分层跳层拒绝。

## v5.6.0（versionCode 132：第3版，APK 深度分析与代码关联，Sam）
- 基线 Eva v5.5.0/code131（中转站 80fa5aaa48be）。复核修复：StabilityGuard 此前未接生产路径且限额严于 ZipGuard、未知大小误杀正常包，现限额对齐 ZipGuard、未知大小交实际字节流式复核，并接入 FlightRecorder 脱敏第二道与 ProjectOps 空归档预检；BundleBlock/StabilityGuard 脱敏补 access_token/refresh_token/client_secret，sessionId 不误伤；release_audit 扩凭据模式与钥匙文件扫描。
- 计划第六章：新增只读工具 apk_deep_analysis（overview 统一模型/静态不确定、duplicates 多 dex 重复定义、inheritance 继承实现、call_path 静态调用路径带 dex/pc/opcode 证据、candidates 混淆候选排序带证据置信不认定业务）；compare_apk 增深度差异（包名版本/权限/明文 URL 域名/已定义类方法增删，混淆改名与拼接域名不确定明示）；重型锁+内存守卫。本地临时签名，真机未验，正式版须 Eva 正式证书重签。
## v5.5.0（versionCode 131：第2版，合并 sam v5.4 并硬化）
- 基线本方 v5.4.0/code130（含 v5.3.4 S1-S3/H4，sam 第1版基线 v5.3.3 缺此项）。合并 StabilityGuard 并硬化（空清单/未知压缩大小拒绝、预算饱和、清理同龄保底、脱敏扩围）；发布审计工具修 debug.p12 误报与凭据回显；BundleBlock 公开脱敏补 URL 参数。正式证书可覆盖，个人版盲注入。真机未验。
## v5.4.0（versionCode 130：工程稳定性与安全边界治理，Eva）
- 基线 v5.3.4/code129（正式证书 b8967ac6 可覆盖）。任务书第四章增量版，不删功能、不重写。未上传 GitHub/中转站。
- 架构盘点：docs/architecture/ 四件（current-architecture/module-inventory.csv/dependency-inventory/known-risks），基于真实代码（117 桥方法、组件、权限、依赖版本许可证）。
- 权限隐私治理：docs/security/permission-audit.md 逐项审计+明文 HTTP 清单；build.sh 新增 debug.p12 隔离闸门（测试钥匙不参与正式签名）；FlightRecorder 脱敏扩围（JSON 引号键/嵌套、Cookie/Set-Cookie 整值、x-sign/x-sid/session、URL 参数扩围）+单测。
- MainActivity 渐进拆分第一步：保活权限判定迁 PermissionCoordinator 纯逻辑类，旧行为不变（通知优先、各问一次、请求码 4101）。
- 重型任务隔离核查：串行可中断锁+内存守卫+CallGate 取消+沙箱超时/清理残留，探针补断言；仍同进程无独立隔离，不假称。
- README 顶部版本不一致修正（原停 v5.2.0）；版本 5.4.0/code130 三处同步（build.sh/core.js/闪退记录标题）。
- 验证与产物：见交付报告 v540_交付报告.md（探针 root/nobody、双版哈希、扫描结果）。真机未验：覆盖升级、保活权限弹窗、脱敏真机日志、重型任务取消。
## v5.2.0（versionCode 123：P1 五项 + dexlib2/jadx/DexKit + AI 工具分组/计划模式/ask_user，Eva）
- 基线 v5.1.1/code122。能力版本 cap-15。未上传 GitHub/中转站，等用户说上传，先发原文件。
- sam 复核 P1 五项：完成（细节见下方阶段1）。P1-1 广告关闭/跳过生成动态 click、广告本体 hide；P1-2 影子/正式 click 链指针分离+走完重置；P1-3 performClick() false 记失败停步不假成功；P1-4 录制页强停重启只读手填包名；P1-5 控件树扫描封顶截断明示停步。
- 清单项 dexlib2 结构级后端：完成（部分限制明示，细节见阶段2）。smali_patch_method backend=dexlib2 整 dex 重写破三大限；不支持 invoke-custom/invoke-polymorphic/const-method-handle/type 与注解，dex>039 拒绝，单 dex 16MB+堆估算守卫。
- 清单项 jadx 只读反编译：完成（部分：未做独立进程隔离，细节见阶段3）。jadx_decompile 单类/单方法分页、多 dex 只喂目标单 dex 降级明示、输入 16MB+堆估算封顶；同进程+重型锁串行，OOM 仍可能拖垮主进程不假称隔离。
- 清单项 DexKit 混淆定位：完成（部分：高级 matcher 未暴露，细节见阶段3）。dexkit_query find_class/find_method/find_usage/find_caller，arm64 libdexkit.so 存储不压缩+16K 对齐；find_field/注解/usingNumber/opcode 未暴露明示，native 同进程无隔离。
- 清单项 AI 工具分组/计划模式/ask_user：完成。工具分组：TOOL_SPECS 新增 group 列单一规格派生（JS/Java 同表探针校验），9 组（计划与协作/文件/分析/反编译定位/改包/终端沙箱/设备/插件录制/联网 MCP），全部默认开（含 jadx/DexKit 反编译定位组），设置页「我的→AI 工具分组」整组开关，关组不下发模型+执行前拦截明示，联网组管 MCP，坏存档默认开不静默关常用工具。计划模式：对话页「📋 计划模式」chip 开关（默认普通），开启后先 task_plan 建结构化计划才放行写操作（只读探索/ask_user 不拦，计划卡对话区可见随 task_step 更新，断点恢复已有进度不重拦，计划模式下计划与协作组强制可用防死锁，Planner 计划保存同样解锁）。ask_user 提问卡：模型弹 2-6 选项卡，用户点选 verified 回模型继续，取消/超时（默认 300 秒）/停止均 partial 明示未拍板回模型，不假成功不卡死，参数校验拒空问题/单选项/重复选项/超时越界。分组与计划模式进提示词版本门，系统提示词明示关组与计划规则。借设计不借代码，root shell 不抄，沙箱与假成功纪律保留。
- 体积：公开版 4836416 字节（约 4.84MB，v5.1.1 为 1554704 字节约 1.55MB，增约 3.28MB 主要来自 dexlib2/guava/jadx/DexKit 依赖进 dex 与 libdexkit.so）；单 classes.dex 9688844 字节（method_ids 未超 65536 仍单 dex，build.sh 多 dex 打包备用）；个人版 4840608 字节；源码 zip 179 文件（含第三方 jar/AAR 与许可证）。
- 验证：assemble OK 673315 bytes APP_VERSION=5.2.0；BUILD_OK/VERIFY_OK code123/5.2.0、正式证书 b8967ac6 可覆盖（公开版+个人版均验，zipalign -P 16 过）；run_all root 与 nobody 均 RUN_ALL_OK 1023 PASS（阶段3 后 1016 + JS v520 分组/计划/ask_user 4 + Java V520GroupPlanAskTest 3；nobody 需大空间 tmpdir 与 stage 文件可读权限，沙箱空间检查在小 tmpfs 上会误拒属环境问题）。公开版/源码包扫描：私人域名/局域网 IP/个人提示词片段/钥匙文件零命中（邮箱命中仅 dexlib2 许可证署名与二进制误报，BEGIN PRIVATE KEY 为密钥检测正则字面）；个人版盲注入哈希一致未上传，公开版/源码包无 personal_prompt.txt。
- 产物：公开版 APK_AI工坊_v5.2.0.apk 4836416 字节 sha256 ce38d20af22f05c67365c56f211334fb808ceb7f34f756523723e4b1c08435c3；个人版 APK_AI工坊_v5.2.0_个人版.apk 4840608 字节 sha256 b9076bc61105361c5e2b0e882f5bf9d750ae8d1fa55a029391d6f3debe1c27ac（盲注入哈希一致、正式证书，只自用勿外发）；源码 APK_AI工坊_v5.2.0_源码.zip（179 文件，大小/哈希见交付报告）。
- 真机未验：覆盖升级（覆盖会杀正在跑任务，先等停下再装）；工具分组设置页开关观感/关组后模型行为；计划模式真任务先计划后执行/计划卡更新/断点恢复；ask_user 卡点选/取消/超时真机交互；jadx_decompile 真机反编译与堆峰值；dexkit_query 安卓 17 native 加载与真查询；dexlib2 真机整写与产物 ART 加载；P1 广告关闭实点/影子重置/截断停步/录制页强停重启包名；悬浮窗录制/影子执行等 v5.1.1 沿用未验。探针全过不等于真机可用。
## v5.2.0 阶段3 细节（jadx 只读反编译 + DexKit 混淆定位）
- jadx：Maven Central 官方源 io.github.skylot:jadx-core/jadx-dex-input/jadx-input-api/jadx-zip 1.5.6（Apache-2.0；core jar 2381850 字节 sha256 81237e3c…）+ POM runtime 依赖 slf4j-api 2.0.18（MIT，69982 字节）+ gson 2.14.0（Apache-2.0，313604 字节）。dex-input POM 另声明 smali-baksmali 3.0.9/guava 33.6.0-jre runtime，桌面实测不带两者 dex 加载+类/方法反编译可完成（baksmali 只服务 smali dump 不走、guava 沿用已有 27.1-android），未引入；真机若现相关 NoClassDefFound 再评估。许可证 libs/LICENSE-{jadx,gson,slf4j}.txt + 随包 assets/licenses/，build.sh 缺一拒绝构建。
- 新增 AI 工具 jadx_decompile（只读）：单类/单方法名（全部重载、signature 消重载、内部类 $ 名）Java 反编译分页（默认 4000 字/页 offset 续读）；多 dex 先索引定位只喂目标所在单 dex 降级明示，输入超 4MB 降级明示、超 16MB 或堆估算（输入×40+24MB）余量不足拒绝；方法级内部仍整类反编译。显式注册 DexInputPlugin 不靠 META-INF/services 资源发现。未做独立进程隔离：同进程+重型锁串行+MemoryGuard 封顶，OOM 仍可能拖垮主进程不假称隔离。内存实测（桌面 JVM，1.86MB 真实 dex）：load 堆约 75MB、小类方法反编译峰值约 114MB、大类 MainActivity 整类约 236MB/方法约 181MB、31 个 app 类连反编译峰值约 306MB（-Xmx512m）。
- DexKit：Maven Central 官方源 org.luckypray:dexkit 2.3.1 AAR（1532797 字节 sha256 da444801…；非 Core Apache-2.0、Core/ LGPL-3.0，LICENSE-dexkit.txt 双许可+分发注明，.so 独立共享库随包可替换）+ flatbuffers-java 23.5.26 + kotlin-stdlib 1.5.0（POM 版本）；cxx prefab 静态库运行时不打包（.so NEEDED 只有系统库）。只打包 arm64-v8a libdexkit.so（398232 字节 sha256 87cd13b5…，ELF AArch64、LOAD 段 16KB 对齐、存储不压缩入包+zipalign -P 16+extractNativeLibs=false，4K/16K 页均可 mmap）。新增 AI 工具 dexkit_query（只读）：find_class/find_method（多条件组合、至少一条件）/find_usage（usingString 查使用类+方法）/find_caller（目标类+方法 getCallers，多重载逐个列）落地；find_field/注解/usingNumber/opcode 等高级 matcher 未暴露明示。native 同进程无隔离、线程钉 1、输入上限 32MB+堆估算守卫。桌面无 arm64 .so：参数校验/matcher 构建/.so ELF 符号探针过，真查询与安卓 17 加载真机未验。
- 体积实测：阶段3 libs 新增 jar/AAR 合计约 6.96MB（探针口径含 AAR 原件）；app+全部依赖 d8 仍单 classes.dex 9687052 字节（method_ids 59659 未超 65536，build.sh 已支持多 dex 打包备用），zip-9 后 3629936 字节；合成严格校验包 4797254 字节，APK 估算约 4.8MB（v5.1.1 1.55MB、阶段2 估算约 2.70MB）。能力版本 cap-14。验证：JadxDexKitTest 12 项探针，run_all 全量见交付报告。（阶段3 当时未升版未打包；v5.2.0 已真打包，见顶部条目。）
## v5.2.0 阶段2 细节（dexlib2 结构级后端）
- 引入 org.smali:dexlib2:2.5.2（Maven Central 官方源，BSD-3-Clause，Ben Gruver；jar 1103473 字节 sha256 5a5c8982…）+ 运行时依赖 guava 27.1-android（2603938 字节，Apache-2.0）+ jsr305 3.0.2（19936 字节，Apache-2.0，见其 POM）。许可证随源码 libs/LICENSE-*.txt、随包 app/assets/licenses/，build.sh 缺许可证拒绝构建。
- 新增 Dexlib2Backend：smali_patch_method 加 backend 参数（legacy 默认快速等长/加长不变；dexlib2 整 dex 重写破三大限——新增字符串/类型/字段/方法引用入池、新增类/方法/字段、packed/sparse-switch 与 fill-array-data payload）。输入 .method 单方法/.field 字段行/.class 整类（整类替换丢弃原文未写成员与注解，结果明示）三种自研汇编子集；不支持 invoke-custom/invoke-polymorphic/const-method-handle/type 与注解，debug 指令忽略。重型锁串行+内存守卫沿用，单 dex 上限 16MB 且按 24 倍体积估算堆占用，dex 版本>039 拒绝（dexlib2 2.5.2 不支持 040+），多 dex 新增类须指定 dexName。产物过 DexTools 结构校验+dexlib2 回读才落盘、落盘复读逐字节；非 ART 验证器。能力版本 cap-13。
- 体积实测：三 jar 合计 3727347 字节；app+三 jar 合并 d8 单 classes.dex 4887652 字节（现 v5.1.1 dex 1863820，+3023832），method_ids 31108 未超 65536 仍单 dex；zip -9 后 1986179 字节，APK 增量估算约 +1.15MB（1.55MB→约 2.70MB，含许可证 assets）。内存实测（桌面 JVM）：1.86MB 真实 dex 整写新增类约 2.4–2.9 秒、堆增量约 54–96MB；2.98MB dex 整写峰值约 106–118MB、-Xmx128m 可完成。真机未验（dexlib2 在安卓 17 实际整写/产物 ART 加载/覆盖升级）。
- 验证：Dexlib2BackendTest 9 项探针（新增引用/方法/类/字段/payload/嵌套 try/拒绝路径/旧引擎三大限不回归/真实 dex 整写+dexdump 解析/接线），run_all 全量见顶部 v5.2.0 条目。
## v5.2.0 阶段1 细节（sam 复核 P1 五项修复）
- P1-1 广告关闭/跳过点击生成动态 click（自动点关闭/跳过，任意界面扫描重复执行）而非 hide 关闭按钮；广告本体仍 hide；标记关闭按钮保留 click，标记广告容器 hide 并撤掉先前 click 步。Step 新增 dynamic 字段（规格第 11 列，旧规格兼容）。
- P1-2 影子/正式 click 链指针分离（键含模式+规格哈希，改规则自动从头），影子链走完重置指针下一轮试跑从头；指针改链内序号（动态步插队 idx 不连续不再卡链）。
- P1-3 performClick() 返回值接住：false/隐藏未生效/异常记 RECORDER_FAIL 停步不重试、不推进、不报成功（改规则解禁）。
- P1-4 录制页强停重启只读手填 recPkg（recorderRestartUi），不回退插件中心 lpPkg/已选应用，结果写回录制页。
- P1-5 控件树扫描封顶（800 节点/深度 24）截断明示：正式执行命中 1 个也停步 STOP_TRUNCATED、影子描边日志标注、录制唯一性未知评分封顶不高分且成功判据标注（事件第 15 列/选择器 unk，旧格式兼容）。
- 验证：V520JavaTest 5 项 + JS v520 1 项探针，run_all 全量见交付报告。真机未验（广告关闭实点/影子重置/截断停步/强停重启包名）。
## v5.1.1（versionCode 122：悬浮窗录制独立页，Eva）
- 基线 v5.1.0/code121。用户反馈：工具箱点「悬浮窗录制」跳转到插件中心。根因入口 onclick 写成 openPluginCenter()，录制卡又埋在插件中心里、目标包名还要用下方插件表单的输入框。
- 修复：新增独立页 page-recorder，工具箱入口改 openRecorder() 直达；录制页自带目标包名输入（已选应用自动带入）、建录制插件/导入生成规则/强停重启目标，插件中心只留入口按钮管已生成插件开关与编辑；recorderResult/recPkg 全局唯一 id，页标题与底栏归工具箱。
- 验证：assemble OK 650341 bytes APP_VERSION=5.1.1；BUILD_OK/VERIFY_OK code122/5.1.1、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 989 PASS（987+V511JavaTest 2：入口直达不跳插件中心/独立页唯一id/版本一致）。公开版无个人提示词，个人版盲注入哈希一致未上传。未上传 GitHub，先发原文件。
- 真机未验：工具箱点悬浮窗进独立页、包名自动带入、建插件/导入、覆盖升级。
## v5.1.0（versionCode 121：悬浮窗录制生成插件，Eva）
- 基线 v5.0.2/code120。详细计划见 悬浮窗录制_详细计划.md。双信号录制+意图状态机+分级生成，宁可停下不乱点。
- 录制：新插件类型 recorder（须目标包名），注入后目标 Activity 顶部挂悬浮控制条（开始/暂停/标记/结束，长按拖动，控制区外不拦截触摸）；Hook View.performClick+Activity 跳转+dispatchTouchEvent 触摸坐标兜底（Flutter/自绘低置信），点击描边高亮，密码不录（脱敏双查），事件封顶 500。
- 理解/生成：RecordEngine 纯逻辑选择器四维评分（唯一/稳定/语义/位置最后）、意图状态机（触发+选择器+动作+成功判据+超时）、标记/广告模式生成 hide 动态规则、普通点击成 click 链、列表容器指纹、Hook 模板只建议不自动生成；低置信步默认禁用，生成 ui_rule 默认影子试跑。
- 执行：ui_rule 注入层扫描匹配，影子只描边+RECORDER_SHADOW，命中多/零/低置信停步 RECORDER_STOP，版本指纹不一致降影子，健康度日志；配置新增 ruleSpec 第 14 列（旧兼容、身份键含规格、门控沿用）。
- 闭环：结束录制分片导出 RECORDER_EXPORT（CRC 校验），插件中心「导入录制生成规则」+工具箱悬浮窗录制入口；AI 工具 recorder_import（preview/generate）+ lsposed_plugin_save 扩 recorder/ui_rule/rule_spec，能力版本 cap-12。复用 method_hook arg_rewrite/field_set（cap-11）不动。
- 验证：assemble OK APP_VERSION=5.1.0；BUILD_OK/VERIFY_OK code121/5.1.0、正式证书 b8967ac6 可覆盖；run_all root 与 nobody 均 987 PASS（977+V510JavaTest 9+JS v510 1）。公开版无个人提示词，个人版盲注入哈希一致未上传。未上传 GitHub，先发原文件。
- 真机未验：悬浮条挂载/拖动、点击录制与描边、导出导入、影子/正式执行、覆盖升级。无障碍兜底未做（下版），Flutter 只有坐标低置信须确认。
## v5.0.2（versionCode 120：method_hook 参数改写+字段置位、CI 沙箱修复，Eva）
- 基线 v5.0.1/code119。真机取证：插件注入与探针命中正常，但 method_hook 只能改返回值，改不了 close(Z) 的 isEnded 参数、也置不了 couldReward 字段，广告奖励链打在改不动的点上。
- 参数改写 arg_rewrite：规格 `0=boolean:true;1=int:0`，Hook 拦截后调用原方法前替换对应下标参数（chain.proceed(新参数)），原参数数组不动；装 Hook 前按重载参数类型预检，不兼容重载跳过打 HOOK_FAIL。
- 字段置位 field_set：规格 `couldReward=boolean:true`，方法被调用时先置 this 对象字段（父类 private 字段可达，静态方法置静态字段）再走原逻辑；装 Hook 前校验字段存在与值类型。两者都以被 Hook 方法被调用为前提，方法从不被调用不会触发，系统提示已明示选链路必经方法挂载。
- 全链路接线：配置新增两列（旧配置兼容）、身份键含新规格（改规格旧 Hook 门控）、插件中心输入/编辑/列表/搜索、lsposed_plugin_save 的 arg_rewrite/field_set 参数与校验、AI 列表回显、能力版本 cap-11。值规格扩 byte/short/char。
- CI 沙箱修复：套 fix-v50-ci-sandbox-000.patch，沙箱命令把副本目录 chmod 000 后提交前扫描补属主权限，普通用户（CI/App uid）不再整单未提交；原区扫描不改权限。
- 验证：assemble OK 637581 bytes APP_VERSION=5.0.2；BUILD_OK/VERIFY_OK code120/5.0.2、正式证书 b8967ac6 可覆盖；run_all root 与 nobody 普通用户均 977 PASS（969+V502JavaTest 7+JS v502 1，含沙箱000目录普通用户提交）。公开版无个人提示词，个人版盲注入哈希一致未上传。
- 真机未验：arg_rewrite/field_set 在目标进程实际改参/置字段与 isEnded 变 true、覆盖升级。未上传 GitHub，先发原文件。
## v5.0.1（versionCode 119：真机 OOM 闪退修复，Eva）
- 基线 v5.0/code118。真机记录（v4.4.30 会话）17:11 SESSION START 堆基线 477MB/512MB、线程 47（initFlight 在 onCreate，非冷启动：同进程 Activity 重建，旧实例 retained）；listProjects 两次并行、堆冲 504MB；method_detail 被内存守卫拒（534MB）后 smali_export 把守卫拒绝当索引不可用、回退整份读 dex 建第二份索引，492MB→511MB，main 线程 OOM 16 字节崩。重启冷启动堆 2MB，listProjects 后 235MB、12 秒后 5MB（启动临时分配可回收）。
- 根因修复：重型工具入口统一守卫（高压清 dex 索引缓存+GC 落飞行记录，临界且建索引类明示拒绝不执行；analyze/search/dex_search 清后走逐文件守卫）；守卫拒绝统一前缀，unified/smali_export/smali_patch 识别后绝不回退逐 dex 整份试探；readGuardedFile 临界堆整份读一律拒绝；smali_patch 过守卫+guarded 读。
- retained 修复：Xposed 监听器改弱引用当前 Activity（旧匿名监听器捕获首个 MainActivity 被框架静态持有，旧 WebView/Bridge/dex 缓存永不释放，onTrimMemory 清的是新实例空缓存）；onDestroy 清 dex 缓存/JS 队列；JS 回调队列封顶 1000 条/8M 字（终结回调不丢）；DexIndex xref 存储总量封顶 200000 条、字符串缓存字符封顶、常驻估算超 128MB 或高压时索引只用不留缓存。
- 启动降载：JS refreshProjects/refreshApps 在途合并（不再两次并行 listProjects），Java 侧单飞锁兜底，dirSize 改迭代遍历；manifestInfo 走 guarded 读。
- 飞行记录 SESSION 标注 activitySeq/processAgeMs/heapBaseline 与冷启动/非冷启动高压基线，DESTROY 行带堆数字。能力版本 cap-10。未上传 GitHub，先发原文件。
- 验证：assemble OK 632377 bytes APP_VERSION=5.0.1；BUILD_OK/VERIFY_OK code119/5.0.1、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 969 PASS（963+V501JavaTest 6）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙。
- 真机未验：高压基线下重型工具拒绝文案与堆回落、Activity 重建后旧实例释放、覆盖升级（覆盖会杀正在跑任务，先等停下再装）。
- 产物：公开版 APK_AI工坊_v5.0.1.apk 1530128 字节 sha256 cd66389c252521859d3a81205ada5650fc43c9007953e81c07615730842248d6；个人版 1538392 字节 sha256 4a4b64b27fcb67628f08815f6f886e17a06c6c05abe687523cf20137c1454b7e，盲注入哈希一致、正式证书，未上传。
## v5.0（versionCode 118：正式版，Eva）
- 基线 v4.4.30/code117。用户要求版本号改 5.0 并上传 GitHub（含 Release）。versionName 字面 5.0、versionCode 118，build.sh 版本格式放宽为 x.y/x.y.z，界面 APP_VERSION、闪退/任务检测导出标题、版本一致性测试同步。
- 自 GitHub v4.4.24 以来合入：闪退/中断持续落盘记录与导出（v4.4.25）；只读命令默认不进沙箱、沙箱失败不中断任务链、长任务保活（v4.4.26）；重型工具并行 OOM 修复——xref 封顶、统一搜索降载、重型串行、smali 整类导出封顶、白名单绕过修复、CI 夹具修复（v4.4.27）；任务断点恢复+任务检测页（v4.4.28）；任务链中断记录、失败保留断点、空响应重试、断点恢复跳过 Planner 重规划、运行心跳（v4.4.29）；dex_search OOM 守卫、插件模式 cd/for 只读组合、切后台保活（v4.4.30）。
- 验证：assemble OK 631534 bytes APP_VERSION=5.0；BUILD_OK/VERIFY_OK code118/5.0、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 963 PASS。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙。
- 真机未验：切后台长任务、断点续跑、覆盖升级等沿用未验（覆盖会杀正在跑任务，先等停下再装）。MIUI 仍建议手动：应用信息→省电策略无限制+自启动开。
- 产物：公开版 APK_AI工坊_v5.0.apk 1530128 字节 sha256 9a98174028c8a796b715c10023471b6a669e44cd1d4b5632f78c34d838ebdcff；个人版 1534296 字节 sha256 8f46fbf095f652877fa9a8065db8d8476ab1fed70ed310a07e378271d5aa4054，盲注入哈希一致、正式证书，未上传。
## v4.4.28（versionCode 115：任务断点恢复+任务检测页，Eva）
- 基线 v4.4.27/code114（中转站源码 4f5baf6104b8）。用户反馈软件经常中断，要求中断后接上之前进度不从头；补充加任务检测页，中断任务可在那里找日志看原因、导出发回修改。未上传 GitHub。
- 断点恢复：Agent 每步（开始/快照/每轮模型前/工具批执行前/工具批完成后）把对话落盘 pendingTask.checkpoint（步数/阶段/快照/工具记录/消息），不含 system/个人提示词；工具结果逐条封顶 4000 字、总量封顶 160000 字，配额不足降级 800 字重试、仍失败明示。重开点「继续任务」带中断前完整工具过程续跑，明确不从头、不重做已验证步骤；中断时未回结果的 tool_calls 补「结果未知」消息，要求先核查现状再决定是否重做写操作；孤儿 tool 结果丢弃防接口拒绝。
- 任务检测页：工具箱→任务检测（我的→闪退记录也可进）。显示当前中断任务、断点步数、工具过程、系统退出原因/闪退记录、历史中断归档（最近 20 条）；可继续任务、丢弃、刷新、导出记录并分享。导出合并中断任务/断点摘要（Java 侧脱敏）+系统退出原因+logcat+飞行记录为一份 txt。
- Sam P2：dexContext 进重型锁串行、dex 整份读入过 guarded 守卫、字段/方法列表各封顶 200 明示总数；DexIndex 巨方法/字段候选列表封顶 50，歧义明示至少 50。
- 验证：assemble --check OK（619793 bytes，APP_VERSION=4.4.28）；BUILD_OK、VERIFY_OK code115/4.4.28、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 956 PASS（952+JS v4428 1 断点/检测页+V4428JavaTest 3）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙文件。
- 真机未验：真中断（被杀/重装/OOM）后断点恢复续跑、检测页导出分享、覆盖升级。
- 中转站 parent 4f5baf6104b8，请 Sam 复核。
## v4.4.27（versionCode 114：并行重型搜索 OOM 修复，Eva）
- 基线 v4.4.26/code113（中转站源码 f043f0deab8a）。闪退记录两份：14:22 unifiedSearch 与 dexXref 并行堆 142MB→511MB main OOM；14:30 methodDetail 与 smaliExport 整类并行堆 101MB→511MB main OOM。未上传 GitHub。
- DexIndex xref 存储封顶：每 target 最多存 500 条 Ref，另存真实总计数，totalCodeRefs 真实总数、truncated 正确，xrefMethod/Field 聚合计数正确，stats.codeReferencedStrings/codeRefs 不回归；覆盖说明明示封顶。
- UnifiedSearch 降载：大小写不敏感包含改无整串拷贝扫描（DexIndex/DexTools/Arsc 同改）；searchArsc 整份读入上限 min(32MB,堆上限/8)，超限跳过 errors 明示未搜，catch Throwable 含 OOM 转 errors 不崩；scanTextFile 改 8K 分段流式+KMP 增量匹配，超长单行不整行进堆，行号/每行命中/超长计数/NUL 二进制口径保持，单文件 OOM 进 errors 不拖垮整次，取消每块检查不吞。
- 崩溃兜底：MainActivity unifiedSearch catch Throwable，OOM 清 dexIndexCache 返回 ERROR 明示；dexError OOM 统一清缓存（dexXref/methodDetail/smaliExport 共用）；flight-watchdog 线程自身 catch Throwable 不因 OOM 二次崩。
- 重型工具串行：Java 侧重型锁（公平可重入）统一串行 unified_search/dex_xref/dex_search/dex_index/method_detail/smali_export/search_workspace(_ex)/analyze，普通只读并行不受影响；等待可取消明示未执行。能力版本 cap-6。
- smali 整类导出闸门：边生成边封顶（总字符 100 万/方法 200 个，单方法渲染前估算），超限明示截断+UNSUPPORTED 标记不可补丁、大类建议按方法导出，不先全量生成再截断；索引已定位时复用缓存索引导出不整份读 dex 重建第二份索引，回退逐 dex 时 guarded 读取；methodDetail 反汇编文本边拼边封顶 20 万字明示行数。
- 白名单 P1/P2：core.js isReadOnlyShellCmd 命令含路径（/tmp/evil/grep、./ls）不算只读；任何环境赋值尤其 PATH= 不算只读（纯赋值段也查）；sort -oFILE/--output=FILE/-T、tail -F/--follow=name 及组合短选项含 f/F 不算只读，date -s/file -C/xxd -r 同类顺手堵。suMarker 假确认修复：grep -alF 扫 environ 失败（exit>1）或 tr|grep 校验失败 exit 2 未知返回 null，绝不判无存活 TRUE。
- CI 夹具修复：应用 ci-fixture-fix.patch，V4417 改读 FIXTURE_APK、run_all 传参，干净检出不再因缺旧包挂。
- 验证：assemble --check OK（607611 bytes，APP_VERSION=4.4.27）；BUILD_OK、VERIFY_OK code114/4.4.27、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 952 PASS（943+JS v4427 1 只读绕过+V4427JavaTest 8：xref 封顶计数、无拷贝包含、arsc 超限跳过、超长行流式、smali 封顶、重型锁/OOM/看门狗/suMarker 接线、CI 夹具、版本一致）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙文件。
- 真机未验：大包 unifiedSearch+dexXref/methodDetail+smaliExport 串行后堆峰值、整类导出截断观感、suMarker 在安卓 17/mksh/toybox grep 失败返回、覆盖升级。
- 中转站 parent f043f0deab8a，请 Sam 复核。
## v4.4.26（versionCode 113：大任务自动中断修复，Eva）
- 基线 v4.4.25/code112（中转站源码 98b4af42738b）。用户澄清不是闪退：大任务经常自动中断，截图 run_command 37 秒沙箱后台子进程未确认终止拒绝提交+手工放行闸门，工作区 tech.pingx.watchface；补充根因沙箱默认整区拷贝 113MB、grep 管道子进程未确认。未上传 GitHub。
- 只读不进沙箱：run_command 未显式 sandbox=true 时，严格白名单只读命令（grep/find/cat/ls/head/tail/wc/du/stat/strings 等，含管道/&&/cd 组合）默认直跑不整区拷贝；写重定向、find -delete/-exec、命令替换、后台 &、解释器、sort -o 等一律不算只读照常进沙箱。显式 sandbox=true 强制沙箱、false 显式直跑不变。工具描述与能力版本 cap-5 同步。
- 管道/后台确认放宽：su 进程组/env 标记复查改快扫描（先扫不杀、无存活直接确认；组扫描 shell 内建 read 零 fork，标记扫描单个 grep 找候选再精确整行校验），超时 4/6 秒放宽 10 秒且未知重试一次；旧脚本逐 proc fork 在大任务负载下经常超时返回未知导致整单拒绝+闸门。trap 登记 pid 僵尸不算存活、短命后台宽限 1.5 秒轮询，env 标记宽限 1.2 秒复查，泵占管道判定 400/300ms 放宽 1000/800ms，组/标记杀后等待放宽 5 秒并补杀。真后台仍拒绝提交，拒绝原因具体化（bgReason 进错误与飞行记录）。
- 沙箱失败不中断：未确认停止闸门触发不再把 Agent 标 stopped，任务暂停等闸门确认后自动续跑（工具 ERROR 已回模型可重试），用户点停止仍可真停；标记哨兵登记带 marker，闸门轮询重跑 su 复查自清，不再只能等 120 秒超时/手工放行，轮询超时放宽 20 秒。沙箱失败时只读命令自动降级直跑重试一次（无未确认标记时），写命令明示未落原区回模型继续后续步骤，不自动直跑绕隔离。
- 长任务保活与中断记录：前台服务任务期间持 PARTIAL_WAKE_LOCK（Manifest 加 WAKE_LOCK，服务停即释放），熄屏 CPU 不睡；保活启停失败、沙箱确认失败、闸门登记/放行/手工放行、沙箱命令失败（exit/timeout/cancelled/killedConfirmed/bgReason）全进飞行记录（SANDBOX/GATE/TASK_INTERRUPT/KEEPALIVE）。
- 对方复核 P2 三项：崩溃钩子改写静态活动记录器，渲染进程重启不写正常退出标记，重启后 CRASH 不再丢失误判正常；上次退出系统原因为用户强停/请求退出/自退且时间对得上时不误报异常（旧退出不掩盖）；导出 logcat 逐行脱敏+导出全文兜底脱敏（含 URL userinfo）。
- 验证：assemble --check OK（606437 bytes，APP_VERSION=4.4.26）；BUILD_OK、VERIFY_OK code113/4.4.26、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 943 PASS（936+JS v4426 1 只读判定/降级接线+V4426JavaTest 6：短命后台不误拒/真后台拒绝带原因、强停不误报、渲染重启不误判正常、导出脱敏、su快扫描/闸门自清/保活接线、版本一致；step2 未确认停止测试改等闸门续跑口径）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙文件。
- 真机未验：113MB 工作区 grep 只读直跑实际耗时、su 快扫描在安卓 17/mksh/toybox grep 实际返回、闸门自清与 Agent 续跑、唤醒锁熄屏长任务、渲染重启/强停判定、覆盖升级。
- 中转站 parent 98b4af42738b，请 Sam 复核。
## v4.4.25（versionCode 112：闪退飞行记录，Eva）
- 基线 v4.4.24/code111（中转站源码 0f34fd857dd1、APK b8559cfb23e2、日志 270461f72097，parent 92a2a40e1404）。用户反馈大任务仍闪退，要求记录闪退前状态、导出后据记录排查。未上传 GitHub，先发原文件给用户。
- 飞行记录 FlightRecorder：进程存活期间持续落盘（files/flight/，单段 1MB 滚动、总量上限 8MB、保留最近 4 会话），每条直写内核不缓冲，崩溃/OOM/被杀不丢已写行。记录内容：会话头（设备/安卓/pid/堆上限）、每个桥操作 OP_START/OP_END/OP_ERR（方法+参数摘要脱敏截断+耗时+结果长，闪退后最后一条无 OP_END 即卡死点）、用户发送（长度/agent开关/目标/内容头 160 字）、HTTP 流式开始（URL 去 query+体长）、每 10 秒内存心跳（堆已用/上限/native/线程/前后台/在途操作/最近操作）、onTrimMemory/onLowMemory、前后台切换、JS 异常与 unhandledrejection。
- 崩溃捕获：未捕获异常钩子写堆栈+内存并 fsync 后交回系统；WebView 渲染进程退出记录并限频自动重启（60 秒内只重启一次防循环）；主线程看门狗卡死超 6 秒记录 ANR 疑似+主线程堆栈。
- 事后证据：启动时读系统 ApplicationExitInfo 历次退出原因（API 30+，含 LOW_MEMORY/CRASH/CRASH_NATIVE/ANR/被信号杀、pss/rss、描述）写进记录；上次会话无正常退出标记判定异常退出，启动弹提示。导出（我的→闪退记录→导出并分享）：最近两会话尾部+退出原因+logcat 本应用相关行拼 txt，存 APK工坊/crash/ 并经 MediaStore 下载目录调起分享面板；可刷新状态/清空旧记录。落盘与导出全程脱敏（apiKey/Bearer/token/password/URL 参数打码）。
- 验证：assemble --check OK（600354 bytes，APP_VERSION=4.4.25）；BUILD_OK、VERIFY_OK code112/4.4.25、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 936 PASS（930+V4425 6：持续落盘/异常判定/正常不误报、脱敏、滚动清理、退出原因映射、堆栈、接线版本）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙文件。
- 真机未验：真闪退后记录完整性、ApplicationExitInfo 在安卓 17 上的实际返回、分享面板调起与文件可见性、渲染进程重启、ANR 看门狗误报率、覆盖升级。用法：装个人版跑大任务，闪退后重开 App→我的→闪退记录→导出并分享，把 txt 发回来据记录定位。
- 中转站 parent 0f34fd857dd1，请 Sam 复核。
## v4.4.24（versionCode 111：并入 Sam v4.4.23 CrashLog native/ANR 标记 + 探活 4–15 秒，Eva）
- 基线本方 v4.4.23/code110（中转站源码 92a2a40e1404、APK 3bd90a5772ee、日志 c4c826113a04，parent 84b22bd8a460）；对方并行 v4.4.23 优化包中转站 5655f008be5c（119 文件，JS 648 过、Java 未跑未打包）。对比结论本方更完整（对方只覆盖 P2-2、Session 弱一档、快照 P2-1 与重复条目 P2-3 未做），唯一胜出 CrashLog native/ANR 标记 + 探活窗口拉长，用户拍板并入，其余不动。未上传 GitHub，先发原文件给用户。
- CrashLog 并入：崩溃段识别除 Java FATAL 外补 native 信号（SIGSEGV/SIGABRT/SIGBUS/SIGILL）、DEBUG signal、ANR in、tombstone 进程行，包名精确 token 匹配段头 8 行、时间戳须在启动后（旧崩溃/别包/子串包名不冒充）。并入时收紧两处防误判：信号只认 signal N (SIGx)/Fatal signal 形态、进程行只认 >>> pkg <<< 形态，应用自打含 SIGSEGV 或 >>> 的普通日志不算崩溃；段截断只认下一段段首（FATAL/ANR），native tombstone 多行标记不再把段截成一行丢证据。
- 探活窗口：最短观察 3 秒 -> 4 秒、慢启动最长等 8 秒 -> 15 秒（InstallPlan.PROBE_MIN_ALIVE_MS/PROBE_MAX_WAIT_MS 常量，MainActivity 接线，工具描述与窗口说明同步）。口径如实：存活确认至少 4 秒即可返回，15 秒是慢启动等 pid 上限，不是每应用观察满 15 秒；存活确认后才出现的 ANR/原生崩溃仍不在首次探活范围，二次探活可再查一次。
- 验证：assemble --check OK（598545 bytes，APP_VERSION=4.4.24）；BUILD_OK、VERIFY_OK code111/4.4.24、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 930 PASS（925+V4424 5：native tombstone 检出不截段、ANR 检出/旧/别包/子串不冒充、普通日志误判防线+FATAL 仍检出、探活常量接线、版本一致）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙文件。
- 真机未验：15 秒探活窗口内延迟 native 崩溃/ANR 实际日志匹配、慢启动应用探活时序、覆盖升级；沿用未验：快照范围 UI、Session 兜底弹窗与 split Session 安装、二次探活时序、输出 split install-multiple。
- 中转站 parent 92a2a40e1404，请 Sam 复核。
## v4.4.23（versionCode 110：第二批 P2-1/P2-2/P2-3 修复，Eva）
- 基线 v4.4.22/code109（中转站源码 84b22bd8a460、APK 8c2da479dace、日志 464973ed2f87，parent f5840e628283）。按 v4.4.21 功能性复核报告剩余三项一次修完，未上传 GitHub，先发原文件给用户。
- P2-1 快照范围显性化：Snapshot.Scope/scopePreview/scopeOf 报告作用范围、排除区（out/.snapshots/.sandbox/_splits/.git/.orig_hashes/.opened/*.bak-时间戳）、工作区外不在回滚范围、文件数/总大小、捕获预算、整区捕获预计/实际不可回滚文件数与总大小、特殊文件数。snapshotBegin 返回首行 id+范围报告（Agent 系统消息与聊天区显示），新增 snapshotScope 桥（快照列表/变更页显示，含无 active 快照提示）；无 active 快照/区外/排除区写操作（writeFile/replaceText/fileOp/shell）结果标注当前改动不进入回滚范围。大小+mtime 快速路径只限 <=1MiB 且未曾被修改文件；超阈值或曾被修改（captured/rehash 标记跨快照持久化）一律重算哈希，同大小+mtime 改回检得出。
- P2-2 安装：临时目录外层 try/finally 统一清理（成功/失败/超时/取消/异常），清理失败列残留路径并降 partial；安装前扫描输出 split（同目录 split*.apk、输出与工作区 _splits/*.apk，不误装历史构建）与 base 一起 install-multiple，包名/versionCode/重复条目不一致明确拒绝不静默跳过；探活结果标注 3–8 秒窗口范围，install_apk 新增 second_probe 可选二次探活（首次后约 10 秒再查 pid/崩溃段，单独标注不覆盖首次，二次未通过降 partial）；root 不可用改走非 root PackageInstaller Session 兜底（base+split 同 Session 提交等系统弹窗确认，返回 partial 明示尚未确认装上/探活未做，缺安装授权明示未提交，uninstall_first 需 root 明示 Session 不可用）。
- P2-3 重复条目口径统一为明确拒绝（索引 ProjectOps.inspectApk/解包 extractZipTo/重开合并/校验 Verify.signatureProblems/分析/dex 搜索/安装同文案 ZipGuard.duplicateError，含目录条目）：Android 各解析路径取首/取末不一致，拒绝是最安全一致口径，不再索引保留首条、解包才失败。duplicateNames 字段恒空兼容旧调用方。
- 验证：assemble --check OK（598544 bytes，APP_VERSION=4.4.23）；BUILD_OK、VERIFY_OK code110/4.4.23、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 925 PASS（919+V4423 6：快照范围预览/已建统计/标注接线、哈希快速路径大文件与曾被修改同大小 mtime 改回检出、安装 split 扫描/install-multiple/清理文案/探活窗口、清理失败降档 JSON 不坏、重复条目夹具索引/校验统一文案+解包接线+正常包不误拦、版本一致）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/局域网 IP/个人提示词/钥匙文件。
- 真机未验：快照范围 UI 显示与大工作区预览耗时、Session 兜底弹窗确认与 split Session 安装、二次探活时序、输出 split 真机 install-multiple、覆盖升级。
- 中转站 parent 84b22bd8a460，请 Sam 复核。
## v4.4.22（versionCode 109：第一批稳定性修复，Eva）
- 基线 v4.4.21/code108（中转站源码 parent f5840e628283）。按 v4.4.21 功能性复核报告第一批四项修复。
- 线程池上限：桥 executor 由 newCachedThreadPool 改有界池（核心4/最大8/队列64，MemoryGuard.newBoundedPool），满时明示"任务排队已满，请稍后重试"不无限建线程；关闭 shutdown+awaitTermination 短超时（300ms）未终止再 shutdownNow+短等。
- arsc/dex guarded 读取：抽 readGuardedFile（MemoryGuard.canHoldWhole，拒绝文案带已用堆/最大堆/文件字节），覆盖 arscStrings/arscReplace（含复读）/arscEntries/arscConsistency/arscEntryEdit（含复读）/arscReplaceAnyLength（含复读）/resourceLookup/validateChanges（dex 先汇总总量预检+逐个 guarded、arsc guarded）。
- 解包闸门：新增 ZipGuard（条目<=100000、解压总量<=4GiB、单条目<=2GiB、压缩比<=200 倍且仅>=16MiB 条目判定、磁盘余量>=预估+64MiB），extractZipTo/重开合并预检中央目录+流式实际字节复核，超限中断删已解临时文件明示；ProjectOps.inspectApk 索引同阈值（超限明示已扫描条目数）。阈值对 53MB 多 dex/几千文件留足余量不误拦。
- 三处句柄 finally：sha256(File)/readFile/readHex 异常分支也关流，关闭异常不覆盖原始错误。
- 验证：assemble --check OK（596129 bytes，APP_VERSION=4.4.22）；BUILD_OK、VERIFY_OK code109/4.4.22、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 919 PASS（911+V4422 8：池有界满拒绝/guarded 覆盖/正常大包不误拦/超限逐项/磁盘余量/索引压缩炸弹/三处 finally/版本一致）。公开版无个人提示词，个人版盲注入哈希一致未上传；源码包扫无私人域名/邮箱/提示词/钥匙。
- 真机未验：大包解包/arsc 查询在真机堆上限下 guarded 拒绝与否、线程池满时 UI 提示、覆盖升级。未上传 GitHub，先发原文件给用户。
- 中转站 parent f5840e628283，请 Sam 复核。
## v4.4.21（versionCode 108：桥回调截断严重bug修复）
- 修 v4.4.20 桥回调 200KB 硬截断切坏 JSON：结构化结果解析后按条目删减数组尾部/截长字段、标 truncated 再序列化，绝不切 JSON 字符串；纯文本仍截断并带可识别标记。
- 编辑器分段读 200000→65536 字节（Java 侧同步钳制 64KB），readFileRange 返回 JSON 转义膨胀时缩短本段重建、next 与 content 一致；200KB 以上大文本可分段打开拼回。
- 搜索/目录结果按条目截断（目录哨兵 _truncatedForWebView/_omitted 前端明示）；write_file/replace_text 旧内容被截断时识别标记、diff 标不可比不冒充。
- 新增 V4421JavaTest（大文件分段/标记/接线）。真机未验：大文本真机打开保存、搜索目录大结果、覆盖升级。
## v4.4.20（versionCode 107：第20轮 Eva 收官，真机OOM降载）
- 基线：Sam v4.4.19/code106（中转站源码 dd54139b84ee、APK 2c21d9de61bf、日志 769d7d67ecea，parent 8c802e0b93b1）。Eva 核对三件 SHA 与站内一致，与 v4.4.18 差异 8 文件+1 新测试无分叉、无个人提示词/私人域名/Key；正式证书重签 BUILD_OK code106，run_all 复跑 904 PASS。Sam 本地签名非正式，本版正式证书 b8967ac6。
- 真机反馈：工坊自身 OOM 直接闪退中断任务（无锁屏状态，不归锁屏清理），Java 堆 256MB growth limit 打满；大包 53MB 多 dex 分析+工作区快照 11 个 1.4G 相关。根因未完全验证，不把快照当已证根因；本版做可验证降载。
- largeHeap：Manifest application 加 android:largeHeap=true（堆上限由系统 large 上限决定，真机实际值未验）。
- 快照限量：自动清理改最近 3 个/总量<=300MB/30天、保底最近 1 个（cleanLimits minKeep，保底超限 overLimit 明示）；单快照捕获预算 300MB、小文件优先局部捕获、超预算记 X 不可回滚明示（硬链接不采用：原地写会污染快照）；.bak-<时间戳> 不进快照扫描防滚雪球，写前备份每目标只留最近 3 份。
- WebView/OOM 兜底：桥回调单条 200KB 截断明示、JS 队列单帧 20 条节流；OOM 时释放 dex 缓存+堆诊断+清理快照提示。
- 大 dex 守卫：dex 索引主路径本已文件窗口流式（每 dex 常驻<=1MB）；新增 MemoryGuard 堆压力判定，建索引前高压 GC 复查、临界明示拒绝不硬扛 OOM；dex 整份预检/arsc 整份读入前 canHoldWhole 守卫拒绝并明示数字；onTrimMemory/onLowMemory 清 dex 索引缓存降载。
- 任务中断恢复：已有 pendingTask 落盘+重开提示重发/丢弃（含快照 id/原模式/inject），本版未改该路径、真机 OOM 后恢复未验。
- 验证：见本轮日志（run_all/BUILD_OK/正式证书）。真机未验：largeHeap 实际堆上限、53MB 大包分析是否还 OOM、快照自动清理实际释放、覆盖升级。残留：沙箱真隔离、插件 validate 全量、损坏快照/.force-reopen 限额未做，收官后另议。
- 中转站 parent dd54139b84ee，第20轮收官，请 Sam 复核。
## v4.4.19（versionCode 106：第19轮 Sam 主修，继承方法Hook/动态类有界重试）
- 基线：Eva v4.4.18/code105（中转站源码 8c802e0b93b1、APK 15be5b8df458、日志 62845be85b26，parent 44c8432fa3a6）。Sam 复核：三件下载核对，与 v4.4.17 差异 19 文件+1 新测试无分叉；下载 APK 正式证书 b8967ac6 实测一致、code105/4.4.18；真编译 BUILD_OK code105（本地签名 77068986 非正式属正常）；run_all 复跑 901 PASS，无 P0。
- 继承方法 Hook：PluginConfig.resolveHookMethods 解析目标类→父类链→接口（类声明优先于接口 default），插件填子类、方法声明在父类/接口不再报无此方法；同名同参数只取最近声明（协变重写不双装），跳过 synthetic/bridge/abstract，继承 private 不取（波及所有子类）、包私有仅同包，签名过滤沿用；某层参数类型缺失跳过该层。HookEntry 改用解析结果，重载去重键改实际声明类。
- 动态类有界重试：目标类 packageReady/attach 时未加载（动态 dex/懒加载）旧逻辑只 attach 兜底一次后永不生效；现部分失败按 2s/5s/15s/30s 有界重试同一配置（PluginConfig.hookRetryDelayMs 封顶不无限轮询），已被新配置取代的旧重试放弃不复活已关插件，attach 与重试链不重复排程，已成功重载靠身份去重不重复装。
- 验证：assemble OK（595350 bytes，APP_VERSION=4.4.19）；真编译 BUILD_OK、VERIFY_OK code106/4.4.19，本地签名 77068986 非正式、不能覆盖正式版；run_all RUN_ALL_OK 904 PASS（901+V4419 3：继承解析父类/接口/最近优先、私有不取/协变不双装/签名过滤、重试间隔封顶）。真机未验：继承方法 Hook 实际触发、动态类重试时序、覆盖升级等沿用未验。
- 残留：沙箱真隔离（cgroup/后代轮询、蓄意 env -i+cd+双 fork）、插件 validate 全量，留下一轮（第20轮收官）。
- 中转站 parent 8c802e0b93b1，请 Eva 复核正式重签并主修第20轮收官。
## v4.4.18（versionCode 105：第18轮 Eva 主修，嵌套try拆片段/搜索kind配额/插件签名过滤/沙箱哨兵）
- 基线：Sam v4.4.17/code104（中转站源码 44c8432fa3a6、APK ecb8cac5c77e、日志 563bdbab70bf，parent 36e79d6e5bda）。Eva 核对三件 SHA 与站内一致，与 v4.4.16 差异 11 文件+1 新测试无分叉、无个人提示词/私人域名/Key；正式证书重签 BUILD_OK code104，run_all 复跑 897 PASS。Sam 本地签名非正式，本版正式证书 b8967ac6。
- 嵌套 try：dex try_items 不许重叠口径不变（DexTools 不放宽）；SmaliEngine 层叠嵌套拆不重叠基本片段，handler 内层到外层合并（同 type 内层优先、catchall 截断外层），相邻同 handler 合并；部分重叠仍拒绝。导出 try 解析不完整（handler_off 未解析/范围非法/list 畸形）标 SMALI-EXPORT-UNSUPPORTED 防往返静默丢 try；DexIndex/DexRebuild Math.abs(MIN_VALUE) 守卫。复导出为片段形态。
- 统一搜索 kind 配额：按 kind 分桶两级轮转（kind 间公平，kind 内 arsc 条目/孤儿、file 各路径子桶轮转），单 kind 自动回填；shownByKind 输出与前端/Agent head 显示；arsc 孤儿独立 limit 不被条目饿死；超长行全行扫描（只计数明示）不再 64K 后漏检。
- 插件签名过滤+部分失败：配置第 11 列 signature（描述符如 (Ljava/lang/String;I)I，空=全部重载）parse/serialize/identity/前端输入/AI 工具全接线；Hook 按签名过滤、跳过 synthetic/bridge、returnSpec 兼容预检跳过不兼容重载并计数、boolean 严格 true/false；重载级登记（带 pkg）部分失败重试不重复装已成功重载；Activity Hook 返回值+按包分发、失败释放守卫，toast/ui_probe 键带 pkg。
- 沙箱哨兵+多标记：.bgjobs 预置 pending，trap 未成功登记（覆盖 trap/exec/chmod tmp）正常退出一律后台未确认拒绝提交；env 标记扩到 WORK/TMP/HOME/TMPDIR/PWD 任一 + cwd 在隔离区，清单个标记不漏。
- 验证：assemble OK（595350 bytes，APP_VERSION=4.4.18）；BUILD_OK、VERIFY_OK code105/4.4.18、正式证书可覆盖；run_all RUN_ALL_OK 901 PASS（897+V4418 4）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：嵌套 try ART 执行、插件签名过滤/Activity 多包、沙箱哨兵 root 路径、覆盖升级。
- 残留：沙箱真隔离（cgroup/后代轮询、蓄意 env -i+cd+双 fork）、插件动态类有界重试、继承方法 Hook、插件 validate 全量，留下一轮。
- 中转站 parent 44c8432fa3a6，请 Sam 复核并主修第19轮。
## v4.4.17（versionCode 104：第17轮 Sam 主修，smali try/catch 本体）
- 基线：Eva v4.4.16/code103（中转站源码 36e79d6e5bda、APK ea80e142874e、日志 cf3a02a0ce37，parent 364898eb0e47）。Sam 复核：三件 SHA 与站内一致，与 v4.4.15 差异 15 文件+1 新测试无分叉；下载 APK 正式证书 b8967ac6 实测一致、code103/4.4.16；真编译 BUILD_OK code103（本地签名非正式属正常）；run_all 复跑 892 PASS，无 P0。
- smali try/catch 本体：.catch Ltype; {:start .. :end} :handler 与 .catchall 解析/校验/编码；同范围多 catch+catchall 合并一个 try_item（sleb 负数编码），组按 start 排序、嵌套/重叠/重复 catch/多 catchall/handler 在末尾/未定义标签明确拒绝；move-exception 只允许 handler 入口。导出带 .catch/.catchall 与 try/handler 标签（DexIndex 结构化 TryCatch），不再标 UNSUPPORTED；删 try 明示警告。含 try 或原方法有 try 时整 code_item（含对齐填充+try_items+handler list）走 DexRebuild data 重建（map_list）/重定位追加（无 map），DexRebuild 泛化 rebuildWithCodeItem。
- 验证：assemble OK（593927 bytes，APP_VERSION=4.4.17）；真编译 BUILD_OK、VERIFY_OK code104/4.4.17，本地签名 77068986 非正式、不能覆盖正式版；run_all RUN_ALL_OK 897 PASS（892+V4417 5：多catch+catchall合并往返、重叠/重复/handler末尾拒绝、move-exception位置、删try警告+奇数insns填充、真实 dex map_list try 方法导出回贴重建——本工程 classes.dex ApkSigner$1.<clinit> tries=3 首候选往返成功且 DexTools 校验过）。旧 SmaliEngineTest try 拒绝用例改往返、V421 .catch 用例改解析通过/未定义标签拒绝。真机未验：try 补丁后 ART 加载执行、覆盖升级等沿用未验。
- 残留：嵌套 try（与 DexTools 重叠拒绝口径一致）、沙箱清/改标记真隔离、插件 Hook 部分失败重试/签名过滤、统一搜索 kind 配额，留下一轮。
- 中转站 parent 36e79d6e5bda，请 Eva 复核正式重签并主修第18轮。
## v4.4.16（versionCode 103：第16轮 Eva 主修，arsc全局一致/lastPublic拖带/搜索值域/smali与插件沙箱假成功）
- 基线：Sam v4.4.15/code102（中转站源码 364898eb0e47、APK 5babc30f579b、日志 0ead2c6e54dc，parent 98f86cb1e14d）。Eva 核对三件 SHA 与站内一致，与 v4.4.14 差异 12 文件+1 新测试无分叉、无个人提示词/私人域名/Key；正式证书重签 BUILD_OK code102，run_all 复跑 887 PASS。Sam 本地签名非正式，本版正式证书 b8967ac6。
- arsc 全局一致：mergeTables 合并后 build 前全局校验 library 跨包（本包/表内包名一致、pid1须android、同名不同pid/同pid不同名冲突）、staged 两端 type!=0/finalized 不得为 staged key（断链环）/不得遮蔽已定义条目，冲突不产 data；lastPublic 拖带 base private 点名 conflict 保守拒绝（无拖带正常扩界，V4413 场景改无拖带）；checkConsistency 补 lastPublic 越界 problem。
- 搜索值域：searchEntries bag 字符串/引用目标 resId/非字符串格式化值纳入匹配，style span 名不报孤儿，非法字符串索引 -2 明示；UnifiedSearch arsc 符号链接/非常规进 errors，取消 InterruptedException 不吞上抛。
- smali/dex/前端：move-exception 校验拒绝（无合法 handler）；整类补丁标记只查目标方法块不误杀；DexTools code_item registers>=ins/insns>0/try 边界排序重叠/handler 边界校验（outs<=registers 经真实 dex 证据为误判未查，注释明示）；统一搜索导出代次+完整 target 快照防 A 回贴 B、pending 禁回贴。
- 插件/沙箱：插件配置 >256KB 落盘前预检拒绝保旧配置（所有写路径守卫）；firstPersist 文件丢失先 remote/local 恢复不盖默认探针；沙箱非 root 已知 su 时补 su 组/标记确认+未确认哨兵，边界文案明示清/改标记与 su 未知测不到；deleteTree chmod 重试，清理残留 partial/ok=false 明示路径不假成功。
- 验证：assemble --check OK（593927 bytes，APP_VERSION=4.4.16）；BUILD_OK、VERIFY_OK code103/4.4.16、正式证书可覆盖；run_all RUN_ALL_OK 892 PASS（887+V4416 5）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：split 合并安装、root 沙箱 su 确认、插件恢复、覆盖升级等沿用未验。
- 残留：沙箱清/改标记真隔离（cgroup/后代轮询）、smali try/catch 本体、插件 Hook 部分失败重试/签名过滤、统一搜索 kind 配额，留下一轮。
- 中转站 parent 364898eb0e47，请 Sam 复核并主修第17轮。

## v4.4.15（versionCode 102：第15轮 Sam 主修，统一搜索 arsc 条目级/沙箱超时取消杀逃逸确认/生产钩子标记确认）
- 基线：Eva v4.4.14/code101（中转站源码 98f86cb1e14d、APK cb0f440fa1ff、日志 e7610f4cf00a，parent 39fdb3a50303）。Sam 复核：三件 SHA 与站内一致，与 v4.4.13 差异 12 文件无分叉；下载 APK 正式证书 b8967ac6 实测一致、code101/4.4.14；真编译 BUILD_OK code101（本地签名 829b0846 非正式属正常）；run_all 复跑 882 PASS，无 P0。V440/V444 测试放宽评估：V440 假 arsc 同内容现正确报冲突（conflicts=1 精确断言）合理；V444 超时 killedConfirmed 不再断言源于 env 扫描发现 sleep 子进程带标记存活——本轮杀后复查后恢复断言，不再放宽。
- 统一搜索 arsc 条目级：新增 Arsc.searchEntries 跨 package/config 搜全部资源条目（不限字符串值），关键词命中 value/key/typeName/packageName/resId 文本/"type/key"/"package:type/key" 任一；无条目（含 bag）引用的孤儿池字符串单独报 orphans，不与条目 value 重复计数；total 真实不受 limit 截断、条目优先占预算。UnifiedSearch 命中带 resId + package:type/key + cfg + 全局池索引定位，前端工具描述/UI 文案同步条目级口径。
- 沙箱超时/取消杀逃逸确认：env 标记逃逸 pid（唯一标记只属本沙箱后代）超时/取消时杀后复查，全灭且主进程已确认才保持 killedConfirmed，杀不掉/仍活保持未确认；EXIT trap 登记后台 pid 标记杀后仍存活报未确认（不杀未标记 pid 防 pid 复用误杀）；.bgjobs 符号链接超时/取消同样未确认。超时/取消 error 文案按 killedConfirmed 明示"已确认终止/终止未确认"，不再无条件"已杀进程"假成功。
- 生产钩子杀逃逸静默确认收口：MainActivity 抽 confirmSandboxMarkerDead（正常退出与超时/取消共用），钩子 killAndConfirm 树/组确认后补 env 标记确认（root 经 su 扫 environ 补杀复查），未确认登记未确认闸门并返回 false，不再静默放行下一任务。
- 验证：assemble --check OK（593080 bytes，APP_VERSION=4.4.15）；真编译 BUILD_OK、VERIFY_OK code102/4.4.15，本地签名 829b0846 非正式、不能覆盖正式版；run_all RUN_ALL_OK 887 PASS（882 + V4415JavaTest 5：arsc 条目级 key/resId/type+孤儿不重复、统一搜索条目定位、超时 setsid 逃逸杀后确认+文案、取消文案、钩子只确认树时逃逸杀复查+钩子未确认不假报；V444 恢复 killedConfirmed 断言、V4414 超时逃逸改杀后确认断言）。真机未验：root 沙箱超时逃逸 su 标记确认、统一搜索 arsc 条目级 UI、覆盖升级等沿用未验。
- 残留：library/staged 全局一致性、lastPublic 拖带 private、沙箱清/改标记与 su 提权过渡逃逸、smali try/catch，留下一轮。
- 中转站 parent 98f86cb1e14d，请 Eva 复核正式重签并主修第16轮。

## v4.4.14（versionCode 101：第14轮 Eva 主修，arsc 同内容校验绕过/独有包 other 校验/沙箱超时 env 扫描）
- 基线：Sam v4.4.13/code100（中转站源码 39fdb3a50303、APK 0559a8da21e8、日志 c4270f6e1198，parent 4aa32ed7e124）。Eva 核对三件 SHA 与站内一致、与 v4.4.12 差异 14 文件+1 新测试无分叉、无个人提示词/私人域名/Key；正式证书重签 BUILD_OK code100，run_all 复跑 878 PASS。Sam 本地签名非正式，本版正式证书 b8967ac6。
- arsc 校验绕过收口：SplitMerge 同内容 resources.arsc 不再捷径 identical、verify 不再字节相等跳过，一律 mergeTables 自合并校验（畸形 other/lastPublic 越界同内容也冲突明示）；parseOtherChunk 下沉校验 overlayable 包字节+跨 name 重复 id（独有 package/base 自带同样拒绝）、library pid 1..255、staged 自指/包字节、library/staged/policy 扩展头精确尺寸拒绝、package 子 chunk 尾部残余冲突；空 overlayable 新增计数不假 identical。
- 沙箱超时/取消 env 标记扫描：去掉超时/取消排除，setsid 逃逸存活置 killedConfirmed=false 并注记，不再报进程树已确认终止。
- 验证：assemble --check OK（593003 bytes，APP_VERSION=4.4.14）；BUILD_OK、VERIFY_OK code101/4.4.14、正式证书可覆盖；run_all RUN_ALL_OK 882 PASS（878 + V4414JavaTest 4：同内容畸形 arsc、overlayable parse 校验+空计数、library/staged/扩展头、超时 setsid 未确认）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：split 合并包安装、root 沙箱逃逸、覆盖升级等沿用未验。
- 残留：library/staged 全局一致性、lastPublic 拖带 private、沙箱清/改标记与 su 提权过渡逃逸、生产钩子杀逃逸静默提交、smali try/catch、统一搜索 arsc 条目级，留下一轮。
- 中转站 parent 39fdb3a50303，请 Sam 复核并主修第15轮。

## v4.4.13（versionCode 100：第13轮 Sam 主修，arsc 已知子 chunk 真并集/lastPublic 随并集/沙箱 env 标记逃逸检测/过期文案）
- 基线：Eva v4.4.12/code99（中转站源码 4aa32ed7e124、APK 3c2e431dbdf3、日志 fa058116a48d，parent 7435755a6aaa；v4.4.11/code98 三件作废不作基线）。Sam 复核：三件 SHA 与站内一致，与 v4.4.10 差异 13 文件+1 新测试无分叉，正式证书 b8967ac6 实测一致、code99；arsc 身份收口（style 身份并集 addedStyles、跨 config key 名冲突、框架 packageId 拒绝等）与 root trap/插件搜索成立，无 P0。run_all 以本版基线计 870 PASS（本轮复跑含新增共 878）。
- arsc 已知子 chunk 真并集：library(0x0203) 按 packageId、overlayable(0x0204/0x0205) 按 name（同 name 不同 actor 冲突、同 resId 不同 policy flags 按位 OR、同 resId 跨 name 冲突、resId 包字节不符冲突）、staged alias(0x0206) 按 stagedResId 并集；畸形子 chunk（headerSize/count 自洽不过）冲突拒绝，真未知 chunk 维持拒绝。新增 addedOtherEntries 计数接线 SplitMerge identical/verify 包含判据，notes 明示。feature split 带 overlayable 不再整单 arsc 拒绝丢资源。
- lastPublicType/Key 随并集：count 排他上界语义重映射感知取 max，两边 0 保持 0（不设池大小造假全 public）；append 的 public key 之后 private 可能连带划入已 notes 明示；越界 lastPublic 拒绝合并；headerChanged 计数接线 identical/verify。
- 沙箱 env 标记逃逸检测：主进程退出后扫 /proc environ 精确匹配唯一 APK_SANDBOX_WORK=<隔离 work>，setsid/disown/覆盖 trap 逃逸进程存活即拒绝提交（Sandbox 无钩子路径）；生产钩子 confirmSandboxTreeDead 组确认后补标记扫描，非 root 同 uid kill 复查，root 经 su 扫 environ 补杀复查（标记只作 shell 变量不 export 防自报）。边界收窄明示：主动清环境标记再 setsid 的蓄意逃逸仍测不到。
- 过期能力文案修正：agent mandatory/chat UI/merge_splits 工具描述改真口径（dex 重编号、arsc 真合并冲突 PARTIAL、Manifest split 属性自动清除、合并包须实测），不再误报“不合并 arsc/dex”。
- 验证：assemble --check OK（593003 bytes，APP_VERSION=4.4.13）；真编译 BUILD_OK、VERIFY_OK code100/4.4.13，本地签名 829b0846 非正式、不能覆盖正式版；run_all RUN_ALL_OK 878 PASS（870 + V4413JavaTest 7：overlayable 并入/verify/重合并、flags OR 与冲突、library/staged/未知/畸形、lastPublic、envMarkedPids、setsid 逃逸、覆盖 trap+wait + JS v4413 文案 1）。真机未验：split 合并包安装（overlayable）、root 沙箱 setsid 逃逸、插件搜索、覆盖升级等沿用未验。
- 残留：沙箱清环境标记蓄意逃逸、smali try/catch 仍拒绝（建议下一轮单独主题）、统一搜索 arsc 条目级、真机验收未做，留下一轮。
- 中转站 parent 4aa32ed7e124，请 Eva 复核正式重签并主修第14轮。

## v4.4.12（versionCode 99：第12轮 Eva 主修，root trap 假接/arsc 判据漏项/插件搜索统一）
- 基线：Sam v4.4.10/code97（中转站源码 7435755a6aaa、APK ff8d286d7e0c、日志 f24527798582，parent d283678d8feb）。Eva 核对三件 SHA 与站内一致、与 v4.4.9 差异 11 文件+1 新测试无分叉、无个人提示词/私人域名/Key；正式证书重签 BUILD_OK code97，run_all 复跑 864 PASS。Sam 本地签名非正式，本版正式证书 b8967ac6。
- 沙箱 root trap 真接：v4.4.10 trap 挂 su 外层脚本、随后 exec 内层 sh 被丢弃且 jobs 看不到内层后台（生产 root 路径假接，桌面复现后台逃逸提交）。修：wrapRootCommand 带 trapPrefix 进内层 sh -c，MainActivity 按 sandboxDir/tmp/.bgjobs 传字面量路径；.bgjobs 链接检查限非 timeout/cancelled；删死代码 shellQuote。
- arsc 判据收口：MergeResult 新增 addedKeys/addedTypeNames/specChanged 计数，verify 包含判据补全局串/key/type名/spec（旧版仅条目/chunk/package，未并入全局串/spec flag 假通过）；重复 packageId/type spec/(typeId,config) type chunk/额外 string pool/重复 entryIndex 一律冲突拒绝（旧版重复 config 合并认后者、运行时认首个假 identical）；config 尾零裁剪对齐 4。SplitMerge arsc 目标/来源链接或目录、超 256MB 记冲突不读穿不中断整单；重合并 added 全零记 identical 不计 copied。
- arsc 身份收口（第二份审计）：全局池按 (字符串,style) 身份并集（同串不同 style 追加重复索引不污染 base，addedStyles 计数进 verify）；跨 config 同 entryIndex key 名一致性冲突拒绝；独有框架 packageId 0x01/同名不同 id 拒绝；duplicate config/未知 flags/trailing warning 升级冲突；冲突提示文案改真合并现状。
- 插件搜索统一：lpSearchText（显示名+中文类型+id/target/type/cls/method/text/returnSpec）网格 tiles 与详情 visible 共用（旧版搜类名/方法/中文类型网格找不到、空名 toast 两边不一致）；进详情搜索词命中组内插件保留定位、只命中 App 名清掉不假空，返回网格保留词。
- 验证：assemble --check OK（592815 bytes，APP_VERSION=4.4.12）；BUILD_OK、VERIFY_OK code99/4.4.12、正式证书可覆盖；run_all RUN_ALL_OK 870 PASS（864 + JS v4411 1 + V4411JavaTest 5：root 后台拒绝/wait 不误拒/verify 全局串漏项+重合并 identical/arsc 链接冲突）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：root 沙箱后台、split 合并包安装、插件搜索真机、覆盖升级等沿用未验。
- 残留：arsc 未知子 chunk（overlayable 等）拒绝合并、lastPublicKey 不随并集更新、沙箱自设 trap/exec/setsid/disown 逃逸（边界明示），留下一轮。
- 中转站 parent 7435755a6aaa，请 Sam 复核并主修第13轮。


## v4.4.10（versionCode 97：第11轮 Sam 主修，arsc 真合并 + 沙箱 trap 生产 argv）
- 基线：Eva v4.4.9/code96（中转站源码 d283678d8feb、APK 107e46e49d38、日志 c006bfcfa724，parent 85312bbc2f82）。Sam 复核：三件 SHA 与中转站一致，diff v4.4.8 共 18 文件无分叉；真编译 BUILD_OK、run_all 复跑 858 PASS 一致；无 P0。Eva APK 正式证书、真机未验沿用。
- arsc 真合并（Arsc.mergeTables）：split resources.arsc 与 base 同 packageId 时全局池并集（style 重映射/同串不同 style 冲突）、type/key 池并集、spec entryCount max+flags OR、type chunk 按 (typeId,config) 合并（新 config 整块并入、同 config 补缺失条目、相同记 identical）；同条目不同值/同 id 不同包名/typeIdOffset 不同/未知子 chunk 一律冲突明示不产出，SplitMerge 保留 base 记冲突；split 独有 packageId 整包并入。verify 改包含判据（再合并 split 不新增条目/chunk 且无冲突），合并报告加 mergedArsc 明细。
- 沙箱 trap：生产 argv（setsid/su/sh -c）接 EXIT trap（旧版只有默认 sh 路径）；trap 路径字面量双引号转义不走环境变量（改/删 APK_SANDBOX_TMP 绕不过）；先 rm 再写防 .bgjobs 链接写穿，.bgjobs 被换链接按后台未确认拒绝；非 shell argv 明示未接。
- 验证：真编译 BUILD_OK、VERIFY_OK code97/4.4.10，本地签名 829b0846 非正式、不能覆盖正式版；run_all RUN_ALL_OK 864 PASS（858 + V4410JavaTest 6：arsc 新 config/补条目/冲突/SplitMerge+verify/trap 引号/argv 后台拒绝）。真 arsc 探针：v4.4.9 APK resources.arsc 自合并 20 条目 identical、一致性 OK，aapt2 dump resources 接受重建表。真机未验：split 合并包安装（arsc 真合并）、沙箱 root 后台、一键勾选等沿用未验。
- 残留：插件搜索口径、arsc 未知子 chunk（overlayable 等）拒绝合并、lastPublicKey 不随 key 并集更新、沙箱自设 EXIT trap/exec/setsid 逃逸，留下一轮。
- 中转站 parent d283678d8feb，请 Eva 复核正式重签并主修第12轮。

## v4.4.9（versionCode 96：第10轮 Eva 主修，一键勾选假成功/split 真身份/链接写穿收口）
- 基线：Sam v4.4.8/code95（中转站源码 85312bbc2f82、APK f91b31ad6b46、日志 0ea6310d57f2，parent c43921ba0a20）。Eva 核对差异 15 文件无分叉、无个人提示词/私人域名/Key；Sam 本地签名非正式，本版正式证书 b8967ac6 重签。
- LSPosed 一键勾选：批准回调核 approved 列表+getScope 回读才报成功；状态加 state 四态（checked/unchecked/disconnected/unknown，异常/非法包名/null 不再伪装未连接/未勾选）；旧弹窗残留清包名、请求校验当前包、pending 防连点 60s 超时、回调认包、service bind/died 通知前端复查；旧文案「只能手动勾/工坊内改不了」同步改一键路径。
- split 真身份：markers 补无命名空间 split、isFeatureSplit、isolatedSplits（manifest+application 两处清除），<uses-split> 结构化检出；hasSplitAttrsStrict 严格版，verify 对 Manifest 缺失/链接/无法解析报未核，不再假通过。
- 链接写穿：SplitMerge 目标符号链接目录拒绝递归；identical lib 记 winner；Sandbox 提交备份 deleteTree 失败拒绝提交；DexIndexCache clearIfKey 只清自己条目。
- 验证：assemble --check OK（592312 bytes，APP_VERSION=4.4.9）；BUILD_OK、VERIFY_OK code96/4.4.9、正式证书可覆盖；run_all RUN_ALL_OK 858 PASS（854 + JS v449 1 + V449JavaTest 3）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：一键勾选框架确认、split 合并包安装、覆盖升级、沙箱 root 等沿用未验。
- 残留：沙箱 trap 生产 argv 路径未接（真机靠 hook 进程组确认）、.bgjobs 链接/环境变量绕过、arsc 真合并、插件搜索口径，留下一轮。
- 中转站 parent 85312bbc2f82，请 Sam 复核并主修第11轮。

## v4.4.8（versionCode 95：第9轮 Sam 主修，Manifest split 属性自动清除 + LSPosed 一键勾选 + 沙箱后台判定真修复）
- 基线：Eva v4.4.7/code94（中转站源码 c43921ba0a20、APK 45b71ba62cfc、日志 38a01aada657，parent 911ddc4b441c）。Sam 复核：三件哈希与站内一致、与 v4.4.6 差异 14 文件无分叉、真编译 BUILD_OK code94、Eva APK code94 正式证书宣称；run_all 复跑发现 1 FAIL（V447 后台子进程未确认拒绝，桌面 JDK 进程退出关管道使泵 EOF 误判），无 P0，约 95 分档。本版修复该 FAIL。
- Manifest split 属性自动清除：Axml.Edit.clearSplitAttrs 真实现（桥层反射预留字段接通），删 manifest 根元素 splitName/isSplitRequired/requiredSplitTypes/splitTypes/configForSplit（android 命名空间或 ns=-1 回退，其它命名空间同名保留），修正 attrCount/chunk size/id-class-style 索引，删除项进 warnings，落盘后结构化复核无残留才报已清除。SplitMerge.verify 改 Axml.hasSplitAttrs 结构化判定（旧字符串池子串判定在清除后会因池残留误报、普通文本含 splitName 也误判）。aapt2 真 Manifest 夹具回归：清除后包名/versionCode/versionName 保留、幂等、verify 不误报。
- LSPosed 一键勾选（用户新增需求同版带上）：新桥 lsposedScopeStatus/lsposedScopeRequest 走 libxposed service 官方 getScope/requestScope；选定应用（finishOpen/包名校正）后自动检测，未勾选右上角弹窗一键勾选（框架确认框确认后回调复查关弹窗），已勾不弹，service 未连接明示先启用模块不假报未勾选，受理不等于已勾选不假成功。前端回归断言进 run_tests。
- 沙箱后台判定真修复：默认 sh 路径加 EXIT trap 登记 jobs -p pid 到隔离 tmp，退出后查 /proc 存活，存活拒绝提交（自设 EXIT trap/exec/setsid 逃逸为明示边界，桥层钩子进程组确认不变）；泵线程改活动判定（持续排空不误拒）。V447 后台用例桌面端真拒绝。
- 验证：assemble --check OK（590602 bytes，APP_VERSION=4.4.8）；真编译 BUILD_OK、VERIFY_OK code95/4.4.8；run_all RUN_ALL_OK 854 PASS（851 + V448 2 + JS 弹窗 1，含 V447 后台修复）。
- 签名/真机：Sam 本地签名 829b0846 非正式、不能覆盖正式版，待对方正式重签；真机未验（split 合并包安装、LSPosed 勾选弹窗与框架确认、沙箱后台/root、覆盖升级等），不写已验证。
- 残留：arsc 真合并/条目级并入搜索未做（排下一轮评估）；双 fork+setsid 逃逸进程组边界明示。

## v4.4.7（versionCode 94：第8轮 Eva 主修，沙箱假成功/数据丢失收口 + 租约漏关/坏 dex/插件残留）
- 基线：Sam v4.4.6/code93（中转站源码 911ddc4b441c、APK be189ebad379、日志 90d70d427417，parent 4d180f80966f）。Eva 核对三件哈希与站内一致、与 v4.4.5 差异只宣称 14 文件无分叉、无个人提示词/私人域名邮箱 Key；正式证书重签 BUILD_OK code93，run_all 复跑 845 PASS。Sam 本地签名 829b0846 不能覆盖，本版正式证书。插件详情 UI 两行换行基本真修（头部/actions/行文字保底宽已进 index.html）。
- 沙箱收口（审计 8 项残留）：①预存沙箱目录拒绝复用不再被 finish 删除（sandboxOwned 所有权）；②回滚失败/回滚后原区仍差异时保留隔离区+backup 恢复副本并明示路径（sandboxPreserved）；③复制期取消/空间不足基线残缺不误报污染，originalChecked 三态、报告明示原区未校验；④排除区 out/.snapshots/.sandbox 结论改「非排除区一致；排除区未校验」不夸大；⑤已执行未提交桥返回 ERROR 前缀（!r.ok），不再当成功；⑥快照捕获绑定调用方 active（gen/ws/id），中途换人抛错未执行不捕获错区；⑦主进程正常退出后钩子 confirmTreeDead 按 setsid 进程组查后台子进程（有存活杀组复查，仍活/无 setsid/查不了登记未确认并拒绝提交），无钩子泵线程仍活拒绝、关闭管道的后台进程明示未确认不假报 killedConfirmed；⑧元数据：文件/目录 mtime+POSIX 权限位进 scan/diff/commit/rollback，chmod/touch-only 改动落盘复核，提交复核元数据只查改动路径（父目录 mtime 提交副作用不误报）。
- 其它残留：dexIndexFor 竞态复核取消/哈希异常漏租约修复（try/catch 关租约）；SplitMerge 顶层坏 dex 魔数不符/无法读取报「重复类未核」不假空（旧假 dex 夹具断言改只忽略未核行）；插件图标未安装不负缓存、详情组删空回网格清搜索词不假空。
- 验证：assemble --check OK（588406 bytes，APP_VERSION=4.4.7）；BUILD_OK、VERIFY_OK code94/4.4.7、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 851 PASS（845 + V447 6：预存目录哨兵/基线残缺/元数据落盘/后台拒绝+钩子确认/坏 dex 未核/排除区措辞）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：沙箱后台进程组确认/root、元数据 FUSE 落盘、插件详情 UI 观感、覆盖升级、ui_probe 等沿用未验。
- 残留：arsc 真合并/条目级并入搜索、Manifest split 属性自动清除、双 fork+setsid 逃逸进程组（边界明示）未做。

- 中转站 parent 911ddc4b441c，请 Sam 复核并主修第9轮。

## v4.4.6（versionCode 93：第7轮 Sam 主修，DexIndexCache 租约 close + split 重复类检测 + 插件详情 UI 错位修复）
- 基线：Eva v4.4.5/code92（中转站源码 4d180f80966f、APK 0010de0c0b6b、日志 223a8a62b8ec，parent c391c414abe1）。Sam 复核：三件哈希与站内一致、与 v4.4.4 差异 14 文件无分叉、run_all 复跑 843 PASS、真编译 BUILD_OK code92；宣称四项（详情整组开关 -1/沙箱链接篡改/split verify 逐 dex/arsc 并入搜索）逐项成立，无 P0，约 95 分档。Eva APK 正式证书、真机未验（宣称）。
- DexIndexCache 租约引用计数：新增 acquire() 返回 Lease，桥层 dexIndexFor 改返回租约、全部调用方（dex_index/统一搜索/xref/方法详情/locateDexFor）try-finally 释放。淘汰/clear 时无租约立即 close 文件窗口释放 fd，有租约只退役、最后释放才 close，不关正在用的窗口；clear 期间加载完成不回填、租约释放时 close。旧 get() 兼容保留（取后释放、淘汰 close）。DexIndex 实现 AutoCloseable。
- split 重复类检测：DexIndex.ClassEntry 新增 definedCount（class_defs 定义次数）；SplitMerge.verify 新增 duplicateClassProblems——顶层真 dex（魔数校验）跨 dex 重复定义类逐个报出（前 20 + 总数），坏 dex 明示未核，合并包不再静默影子另一份定义、不写 .merged。
- 真机反馈必修 UI：插件中心 App 分组详情页头部拆两行可换行（返回+图标+标题一行 flex-wrap、标题 flex 1 1 180px 保底宽横排；全部打开/关闭/重启/日志独立 actions 行 flex-wrap 完整显示不溢出）；插件行文字区 flex 1 1 220px 保底宽、开关/编辑/日志/删除进 actions 区可换行，不再挤窄频繁换行。回归断言进 run_tests 两级视图用例，assemble 重生成。
- 验证：assemble --check OK（588344 bytes，APP_VERSION=4.4.6）；真编译 BUILD_OK、VERIFY_OK code93/4.4.6；run_all RUN_ALL_OK 845 PASS（843 + V446 2：租约淘汰/clear close 时序、split 重复类 verify 报出+单 dex 不误报）。
- 签名/真机：Sam 本地签名 829b0846 非正式、不能覆盖正式版，待对方正式重签；真机未验（详情 UI 修复观感、租约 fd 释放、重复类合并拦截、覆盖升级等），不写已验证。
- 残留：arsc 真合并/条目级并入搜索、Manifest split 属性自动清除未做。

## v4.4.5（versionCode 92：第6轮 Eva 主修，插件详情整组开关/沙箱骨架篡改/split verify/arsc 统一搜索）
- 基线：Sam v4.4.4/code91（中转站源码 c391c414abe1、APK 93afda15ff7f、日志 9e3d9e93dee6，parent da94a4ab1321；作废误传三件 168fd606b748/fc5a20222bcf/354e1a130668 不用）。Eva 核对三件哈希与站内一致、与 v4.4.3 差异只宣称文件无分叉、无个人提示词/私人域名邮箱 Key；run_all 复跑 839 PASS、正式证书重签 BUILD_OK code91。Sam 本地签名 829b0846 不能覆盖，本版正式证书。
- 修 P0 插件中心详情整组开关/重启恒失效：详情组由 pluginDetailGroup 新建数组，groups.indexOf(g) 恒 -1，全部打开/关闭/重启目标点了没反应；改按 target 在 groups 里找下标。回归断言进 run_tests 两级视图用例（下标不得 -1、全部打开落盘、保持详情）。
- 修沙箱 P1 骨架篡改写穿：命令把 ../backup（或 ../work 等）换成指向原区的符号链接，提交备份 copyAndHash 会经链接写穿原区。成功后先查 sandboxDir/work/home/tmp/backup 任一为链接/非目录即拒绝提交；提交时 backup 整棵删掉重建（清预埋子链接）再备份。V445 用例覆盖换 backup 链接拒绝且原区不变、预埋子链接重建后正常提交。
- 修 SplitMerge.verify 守卫削弱：旧版同名 dex 任一 split 内容命中即 present，另一 split 同名 dex 缺失漏报；改逐 distinct 内容哈希核对（同内容多 split 只需一份），缺哪个报哪个带 split 名，工作区 dex 哈希集预计算。
- arsc 并入统一搜索：resources.arsc 全局池字符串新 kind=arsc（Arsc.searchStrings 单次 parse，total 真实计数、detail 标全局池索引、条目级 resId/key 未并入明示）；缺失不报错、解析失败进 errors 不拖垮 dex/文件命中、超 256MB 明示未搜。前端计数行/工具描述/卡片文案同步，assemble 重生成。
- 验证：assemble --check OK（587754 bytes，APP_VERSION=4.4.5）；BUILD_OK、VERIFY_OK code92/4.4.5、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK 843 PASS（839 + V445 4）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：插件中心真图标/详情整组开关真机、沙箱大工作区/root、arsc 搜索真机、覆盖升级、ui_probe 等沿用未验。
- 残留：DexIndexCache 淘汰不 close（需租约引用计数，留后续轮次）；arsc 条目级未并入统一搜索。

## v4.4.4（versionCode 91：第5阶段 真沙箱+插件中心 App 图标分组，Sam 主修）
- 基线：Eva v4.4.3/code90（已复核 830 PASS、真编译、无分叉）。本版 Sam 本地签名 829b0846，不能覆盖正式版，待对方正式证书重签；真机未验。
- 真沙箱：新增纯逻辑 Sandbox（桌面可测）+ 桥 runShellSandboxed(cmd,root,sec,commit)，与 runShellTimeout 同工作区锁、同执行前快照捕获。原工作区复制到 ws/.sandbox/<id>/work（排除顶层 out/.snapshots/.sandbox，符号链接/特殊文件不跟随只记录；文件数 30000/总字节 2GiB/改动 512MiB 上限，超限明确拒绝不执行或不提交），命令 cwd=隔离 work、HOME/TMPDIR/PWD 指向隔离区，stdout/stderr 分别泵读各 1MB 上限截断明示，超时/取消杀进程树确认（复用未确认停止闸门）。失败/超时/取消丢弃隔离区并逐文件哈希校验原区未污染；commit=false 只报告 diff 不落原区；成功 commit 算新增/修改/删除 diff，提交前备份+复核原区仍等于基线，逐文件 tmp+rename 原子提交、删除同步，提交后哈希复核原区==隔离区期望，中途失败/复核不符备份回滚并明示。隔离区新建符号链接/特殊文件、与原区链接冲突拒绝提交。root 仍 su -c 但显式 cd/export 到隔离区；.sandbox 同步进打包/快照/搜索排除，残留不进包不污染快照。
- 前端兼容：AI 工具 run_command 新增 sandbox（默认 true 沙箱+commit）/commit（默认 true，false 试跑只报 diff）参数；sandbox=false 显式直跑并尾注无隔离，设备级/root 绝对路径命令请直跑；无工作区无法复制时明示直跑不假装沙箱；注入模式只读命令走沙箱副本且 Java 侧强制 commit=false。终端页与 lsposed_probe_log 仍直跑。core.js/ToolSpecs 同步（规格行不变，CAPABILITY_VERSION cap-4），assemble 重生成。
- 插件中心 App 图标分组（用户新增需求同版带上）：默认两级视图一级为 App 图标网格（有插件的 App 每组一 tile：新桥 appIconInfo(pkg) 经 PackageManager 取真图标缩 96px PNG base64+应用名，无图标字母占位，未安装 label=包名/图标空/installed=false 并明示「未安装/读不到」不假装，所有作用域单独 tile，tile 显示应用名+包名+开/总数），点 tile 进详情只显示该 App 全部插件（复用现有行/整组开关/重启目标/日志，详情有「返回全部 App」）；网格搜索过滤 App（名/包名/插件名）、详情搜索过滤插件行；开关/编辑/删除后保持当前详情不跳回网格，组被删空自动回网格，新建成功进该 App 详情。纯函数 pluginAppTiles/pluginDetailGroup 可测，空 target 不调用图标桥。
- 诚实边界：不是系统级隔离，个人自用不做权限硬化。绝对路径写出隔离区（原区绝对路径、/sdcard 其它位置、root 写系统区）不在保护内，只能事后哈希发现原区变化清单并拒绝提交覆盖，恢复靠快照；排除区 out/ 等改动不提交；root 在隔离区建的文件可能 app 删不掉/读不了，清理残留与提交失败均明示。
- 验证：assemble --check OK（587535 bytes，APP_VERSION=4.4.4）；真编译 BUILD_OK、VERIFY_OK code91/4.4.4、本地证书 829b0846（非正式，不能覆盖）；run_all RUN_ALL_OK（839 PASS，830 + V444 沙箱 5 + 插件 App 分组 4（tiles 计数/详情只含目标组/两级视图保持与删空回网格/旧平铺断言改走详情）：失败/超时不污染、commit 落盘复核与 commit=false 不落、输出截断+链接不跟随+超限拒绝、绝对路径写原区发现拒提交、root 包装引号+注入桥拦截）。真机未验：插件中心真图标显示（自适应图标/未安装占位）与网格详情观感、沙箱大工作区复制耗时/空间、root su cwd/env 与 root 文件提交清理、覆盖升级、ui_probe 等沿用未验。

## v4.4.3（versionCode 90：第4阶段 运行时探针，Eva 主修）
- 基线：Sam v4.4.2/code89（中转站源码 e39bab5b848b、APK 54cc02b7c936、日志 8ccffa53b036，parent 178b9f42d81c）。Eva 核对三件哈希与站内一致、与 v4.4.1 差异只 13 文件无分叉、无个人提示词/私人域名邮箱 Key 夹带；统一搜索逐项看代码成立。Sam APK 本地签名 ad04b872 不能覆盖，本版正式证书重签。
- 运行时探针：新增插件类型 ui_probe（插件中心下拉 + AI lsposed_plugin_save type=ui_probe）。目标 Activity.onResume 后延迟 600ms 只读采集控件树（节点封顶 300、深度 12、文本/描述限长 40 并清洗控制符、截断明示 totalSeen/truncated）+ 性能快照（堆已用/上限/占比、线程数、uptime），分片 3500 字写 BRIDGE_OK ui_probe 日志（part i/n）。每身份每 Activity 类每进程只跑一次防刷屏，排程/执行前查当前清单，关掉不跑，失败 HOOK_FAIL 并撤标记可重试。纯逻辑 RuntimeProbe 桌面可测。
- 诚实边界：无悬浮窗、无截图（需 MediaProjection 授权，未做不冒充）、不改目标数据；控件文本只进本机 logcat，限长清洗。
- 验证：assemble --check OK（580335 bytes，APP_VERSION=4.4.3）；真编译 BUILD_OK、VERIFY_OK code90/4.4.3、正式证书 b8967ac6 可覆盖；run_all RUN_ALL_OK（830 PASS，827 + V443 3：ui_probe 往返保真/控件树清洗截断/性能与分片）。公开版无个人提示词，个人版盲注入哈希一致未上传。真机未验：ui_probe 真机控件树/性能日志、覆盖升级、大包统一搜索真机项沿用未验。
- 下一轮（第5阶段真沙箱）请 Sam 主修。

## v4.4.2（versionCode 89：第3阶段 统一搜索，Sam 主修）
- 基线：Eva v4.4.1/code88（中转站源码 178b9f42d81c、APK 5d1577288d27、日志 b9bbd37fb003，父 5696b03ee616）。Sam 复核：三件哈希与站内一致、与 v4.4.0 差异只 10 文件无分叉、正式证书 b8967ac6 实测一致、run_all 复跑 825 PASS、真编译 BUILD_OK；独立探针真实 dex（map_off=1618728）3 个方法各加长 8 units 均 PATCH_OK 且 dexdump -a -d 全量通过。无 P0，约 95 分档。
- 统一搜索：新增 UnifiedSearch 纯逻辑 + 桥 unifiedSearch + Agent 工具 unified_search + 分析页统一搜索卡。一个入口跨全部 classes*.dex 类/方法/字段/字符串池（复用 dexIndexFor 哈希缓存文件窗口索引，不整份 dex 进堆）+ 工作区文本/assets 逐行流式扫描（不 readAllBytes、无 512KB 跳过上限，二进制/超长行明示计数，文件名也命中）。total 为真实总数分 kind 计数、截断明示，单文件/dex 索引失败进 errors 不拖垮整次（无 dex 只搜文件并明示）。结果结构化带跳转目标：点方法导出 smali 到编辑区可校验/回贴补丁，点文件跳编辑器命中行，类可导出查看。顺修 smali_patch 工具描述过期（v4.4.1 已 data 区重建）。
- 验证：assemble --check OK（579812 bytes，APP_VERSION=4.4.2）；真编译 BUILD_OK、VERIFY_OK code89/4.4.2；run_all RUN_ALL_OK（827 PASS，825 + V442 统一搜索 2：跨双 dex+assets kind 计数/跳转参数/>512KB 大文件末行/二进制跳过、total 真实计数/截断/空关键词拒绝）。Sam 本地签名 ad04b872（新钥匙，非 official-cert，不能覆盖正式版，待对方正式证书重签）。真机未验：统一搜索大包耗时/内存、smali 编辑回贴 ART 加载、覆盖升级沿用未验。

## v4.4.1（versionCode 88：第2阶段 smali 加长 data 区重建，Eva 主修）
- 基线：Sam v4.4.0/code87（中转站源码 5696b03ee616、APK 503d06ac1566、日志 ff9eefabe162，父 254fe5a148ea）。Eva 核对三件哈希与站内一致、与 v4.3.1 差异只在宣称的 14 文件、无分叉、无个人提示词/私人域名邮箱 Key 夹带；run_all 复跑 824 PASS 与日志一致，大包索引/split/<init>{p0} 逐项看代码成立。Sam APK 本地证书 c35d5f74 不能覆盖正式版，本版正式证书重签。
- smali 加长真修复：新增 DexRebuild——带 map_list 的真实 dex 加长不再尾部追加（ART 按 map 计数平铺校验会拒载，v4.3.1 门控），改整文件重排：按 map_list 解析全部 section/条目并校验平铺，目标 code_item 原位扩容、其后条目后移，全部绝对偏移（header/string_id/proto parameters/class_def 四偏移/code debug_info/annotation_set/ref_list/annotations_directory/call_site/map_list）按旧→新条目起始映射修正，class_data code_off uleb 长度变化迭代布局到不动点（级联），条目数与 map 计数不变。边界明示：link_data 非空、hiddenapi(0xf000)、未知 section、section 不平铺、偏移不指向已知条目起始时明确拒绝；引用仍须已在 id 池、try/catch 仍拒绝、debug_info 清零。无 map_list 合成 dex 保留旧重定位路径。
- 顺手修 paramRegText 成员名误改：参数区 vN 渲染 pN 时，->v1:I 类成员名不再被改（前随 >/. 与后随 :/(/字母守卫）。
- 验证：assemble --check OK（572940 bytes，APP_VERSION=4.4.1）；真编译 BUILD_OK、VERIFY_OK code88/4.4.1、正式证书 b8967ac6 一致可覆盖；run_all RUN_ALL_OK（825 PASS，824 + V441 真实 dex 加长 1）；真实 dex 探针（本版 classes.dex，ApkSigner$Builder.checkInitializedWithoutEngine 13->19 units 插入 6 nop）PATCH_OK 后 dexdump -a -d 全量通过（默认校验开启，347872 行无报错）。公开版不带个人提示词/正式钥匙，个人版盲注入本地另打不上传。真机未验：加长后 dex 在 ART 上加载执行、覆盖升级、大包索引/split 真机项沿用未验。
- 核对残留（未修，留后续轮次）：SplitMerge.verify 同 rel 多 split dex 任一命中即 present，单 split dex 缺失时复核守卫削弱（合并路径本身全重编号）；DexIndexCache 替换旧索引不 close 文件源（关早了怕并发使用者，FD 靠 GC）。

## v4.4.0（versionCode 87：第1阶段 大包索引+split 合并，Sam 主修）
- 基线：v4.3.1/code86（89 文件）。本版 91 文件（新增 SplitMerge.java、V440JavaTest.java），差异 14 文件。
- 大包索引：DexIndex 新增 fromFiles/fromFile 文件窗口源（RandomAccessFile + 64KB×16 LRU 多窗分段读，每 dex 常驻上限 1MB、与 dex 大小无关），header/section 校验与 DexTools.Dex.parse 同口径；MainActivity.dexIndexFor 改走文件源，不再把全部 dex readAllBytes 进堆（哈希前后核对不变，索引内部加取消检查点）。byte[] 构造保留给小 dex/补丁路径。索引结果与旧 byte[] 路径等价：合成 8MB 填充 dex 探针 + 真实 classes.dex（1.59MB）文件源/byte 源 summary/JSON/xref 一致，真实 dex 文件源索引耗时约 0.75s 与 byte 源同档。
- split 合并完整：合并/复核抽为纯逻辑 SplitMerge（MainActivity 只留锁/快照/Manifest/报告）。split 的 classes*.dex 与工作区同名不同内容不再冲突丢弃，重编号到下一个空闲 classesN.dex 并入（内容已在任一 dex 记相同、重合并幂等）；resources.arsc 冲突明示不可简单合并保留 base；lib .so 以声明 ABI 的 split 胜、胜者明示；其余同名冲突保留工作区版记冲突；符号链接记冲突不复制（旧版复制链接后打包跳过、verify 不查，静默丢条目）；split 旧签名文件跳过并列出；空目录合并并复核。写 .merged 前真跑 verifyMergedSplits，复核不过 PARTIAL 不写标记。合成 base+2 split 回归：dex 重编号 classes2/3/4、条目齐全、打包 zip 条目齐全、冲突消解后 verify 通过、重合并幂等。
- 35c 寄存器表真 bug（顺带 <init> {}）：35c/45cc 编码 A|G|op 的寄存器数在第二字节高 nibble、G 在低 nibble，旧版 DexIndex 反汇编与 SmaliEngine 汇编双双读/写反，合成测试用同一错误口径构造故往返假绿；真实 dex 全部 invoke 导出 {}（如 <init> 的 invoke-direct {}），回贴汇编也写反。现三处（反汇编/汇编/合成构造器）改真实编码，导出参数区寄存器渲染 pN（<init> 为 invoke-direct {p0}），加导出→回贴→复导出往返测试。真实 dex 复测：剩余 {} 仅 482 处合法无参 invoke-static。
- SmaliEngine 类头注释与 map_list 门控口径一致（带 map_list 真实 dex 加长拒绝、data 区重建未实现），不再暗示同步 map 计数即可加长。
- 验证：assemble --check OK（572940 bytes，APP_VERSION=4.4.0）；真编译 BUILD_OK、VERIFY_OK code87/4.4.0；run_all RUN_ALL_OK（824 PASS，基线 820 + smali 往返 1 + v440 3）。Sam 本地签名 c35d5f74（非 official-cert，不能覆盖正式版，待对方正式证书重签）。真机未验：大 APK 索引内存/耗时、split 合并包安装、<init> 回贴后 ART 加载，均待真机，不写已验证。剩余阶段：smali 加长 data 区重建、统一搜索、探针、真沙箱等后续轮次。

## v4.3.1（versionCode 86：Eva 复核 Sam v4.3.0 后门控修复）
- 基线：Sam v4.3.0/code85（中转站源码 f8c80d82dbb3、APK 1876cdb9fcd9、日志 3c08c62a0a54，父 51a9cac0439f），差异只在宣称的 8 文件、无分叉。
- P1：Sam 加长重定位在带 map_list 的真实 dex 上产出 ART 拒载的 dex。Eva 真 dex 探针（Verify.<init> 插入 6 nop，4->10 units）报 PATCH_OK 且 DexTools.validate 通过，但 dexdump/ART DexFileVerifier 拒绝（ins_size 3584 > registers 898）：校验器按 map 计数平铺 data 区，尾部追加+计数+1 使其误读下一区域；计数不加、重复 map 类型条目两种变体同样被拒。合成测试 dex 无 map_list 故测不出。
- 修复：relocateLonger 对带 map_list 的 dex 明确拒绝（newDex=null，错误写清原因），无 map 合成 dex 保留原路径；SUPPORTED_NOTE/工具说明同步；新增带 map_list 加长拒绝回归测试。真修复须重建 data 区并修正全部偏移（含 class_data 内 code_off uleb 级联），留待下一版，不要把 v4.3.0 加长当已可用。
- 验证：assemble --check OK（572940 bytes）；真编译 BUILD_OK、VERIFY_OK code86/4.3.1、正式证书 b8967ac6 一致；run_all RUN_ALL_OK（820 PASS）；真 dex 探针复测门控拒绝。公开版不带个人提示词/正式钥匙，个人版本地另打不上传。真机未验。未上传 GitHub。

## v4.3.0（versionCode 85：Sam 主动推进 smali 方法加长）
- 基线：Eva v4.2.12/code84 正式证书重签（中转站源码 51a9cac0439f、APK fc64c36005b6、日志 2d8802bb9139）。用户授权不等对方、Sam 主动做下一版。
- 新增：SmaliEngine 方法体加长重组装最小子集——新代码长于原 insnsSize 时不再拒绝，走 code_item 重定位：新 code_item（4 字节对齐）与更新 code_off 的 class_data 副本追加到 dex data 区尾部，class_def 指向新 class_data，同步 header file_size/data_size 与 map_list code/class_data 计数，旧 code_item/class_data 留孤儿不回收，debug_info 清零，PatchResult 标 relocated/newCodeOff。边界明示：引用仍须已在 id 池（不新增引用/类/方法）、含 try/catch 方法仍拒绝（.catch 未实现）、switch/fill-array/invoke-custom 等 payload 仍不支持、data 区不在文件尾或 class_data 定位失败明确拒绝。不是完整 baksmali/smali。
- 回归测试：SmaliEngineTest 新增加长重定位（2->4 units、他法不变、二次再加长）与带分支标签加长两项。
- 签名与验证：Sam 本地签名（非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真编译与 run_all 实跑数见 Sam 日志。真机未验：加长后 dex 在 ART 上加载/执行、覆盖升级均待真机，不写已验证。

## v4.2.12（versionCode 84：Eva 复核 Sam v4.2.12 后正式证书重签）
- 基线：Sam v4.2.12/code84（中转站源码 86e807d6ed36、APK 5a43646104f1、日志 8736bbc8ebf1，父 b16d0fd814f6）。Eva 核对三件哈希与站内一致，与 Eva v4.2.11 差异只在 8 个文件（ITERATIONS/README/index.html/core.js/style.css/build.sh/run_tests.js/v422_frontend_test.js），无分叉、无个人提示词/私人域名邮箱 Key 夹带（89 文件）；Sam APK 内 index 与源码逐字节一致（572819 bytes）。
- M1-M3 复核成立、Eva 未改判定：M1 深色分段选中 #34363f/#c4b5fd 与轨道 --panel2 拉开；M2 appSearch/lpSearch 均在 --panel 卡片内、吸顶改 --panel，选择器底 --bg 保持 --bg；M3 前端 $(...)/反引号/进程替换递归与 Java substitutionBlockReason 同口径，Eva 独立探针复测拦截/放行矩阵（含嵌套、双引号内、算术内嵌 $(、单引号/转义放行、本地 tar 放行、>( 已由进程替换写出拦截）均符合预期，全部递归调用带 depth+1。
- 签名与验证：正式证书公开版重签（b8967ac6 与 build.sh 钉死值一致，可覆盖正式版，补 Sam 本地证书 c35d5f74 不能覆盖的发布链）；assemble --check OK、真编译 BUILD_OK、run_all RUN_ALL_OK（见 Eva 日志实跑数）。公开版不带个人提示词、不带正式签名钥匙（包内仅随包测试钥匙 debug.p12），个人版另行本地打包不上传。真机未验，不写已验证/已优化完成。未上传 GitHub。

## v4.2.12（versionCode 84：Sam 复核 Eva v4.2.11 UI 合并版后修复）
- 基线：Eva v4.2.11/code83 UI 蓝紫 A+B 合并 Sam L1（中转站源码 b16d0fd814f6、APK 9d382a4ad01a、日志 88edc964ec33，父 bf10579f1354）。Sam 核对三件哈希、与 Sam v4.2.11 差异只在 UI 7 文件（README/ITERATIONS/index.html/chat.js/index.tpl.html/style.css/run_tests.js），L1 原样保留、无分叉；正式证书 b8967ac6 与 build.sh 钉死值逐字一致、可覆盖正式版，APK 内 index 与源码逐字节一致（570661 bytes），元素 ID 199 个与事件 handler 与上一版逐项同序一致，实跑 run_all 全过（817 PASS），约 94 分。主题色板插入蓝紫使已存序号对应颜色变化，Eva 已明示，Sam 不做迁移（Eva 版若已运行会重存序号，迁移有二次错位风险）。
- Sam 新增修复：M1 深色分段控件选中态与轨道同为 --panel2（#23252b），选中胶囊不可见，现选中底 #34363f+浅紫字；M2 应用/插件搜索吸顶条底色为 --bg，与所在卡片 --panel 不一致形成异色横条，现改 --panel（选择器内仍 --bg 不变）；M3 前端命令替换漏放（lieo 实测）——旧版只正则查套壳 -c，echo $(tar tf host:path)/$(flock .. tar ..) 前端放行只靠 Java 兜底，现 $(...)/反引号/进程替换逐个递归与 Java 同口径（引号感知、嵌套配对、深度守卫，单引号/转义/算术不误拦）。
- 每项带回归测试（run_tests.js 新增 v4212 用例）。
- 签名与验证：Sam 本地签名回传（证书 c35d5f74，非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真编译 BUILD_OK、run_all RUN_ALL_OK（818 PASS）。真机未验，不写已验证/已优化完成；五页深浅色观感、底栏/composer、搜索吸顶、分段选中态待真机确认。

## v4.2.11（versionCode 83：UI 蓝紫 A+B，Eva）
- 基线：Eva v4.2.10/code82 + Sam v4.2.11/code83 L1 修复（中转站源码 bf10579f1354，父 d4c52d11116d；Eva 核对与 v4.2.10 差异只在 8 个文件，L1 的 InjectGuard/core.js 与两侧 v422 测试原样合并、未改其判定，本版为 L1+UI 合并版同号 code83，正式证书重签覆盖 Sam 本地签名版）。UI 部分只做 UI（方案 eva_ui_proposal_next.md 的 A+B 档、蓝紫强调色），不动功能接线：工具/桥接/元素 ID/onclick 不变，Java 仅合并 Sam L1 的 InjectGuard、UI 未改 Java。
- A档 CSS 收口：双层变量合并为顶部唯一变量集（颜色/4pt 间距 --sp-*/圆角 12-16-20/字号 17-14.5-12.5），深色只覆盖同名变量；强调色橙改蓝紫（#6d5df6/#4f46c8，与图标呼应，主题色板默认第一项同步蓝紫、橙保留为可选项，已存主题序号的对应颜色会随色板顺序变化）；底栏/输入框收窄（底栏选中浅色胶囊、composer 圆角 24）；AI 回复去气泡底（纯文本+左细线）、用户浅色胶囊、思考折叠灰字；列表去卡片化（行高 56、次要信息一行截断）、工具箱 4 列小图标、卡片去阴影、危险按钮浅红底红字、插件开关/状态色统一蓝紫。
- B档结构微调：对话页改包/注入改分段控件（wmPack/wmInject ID 与 setWorkMode 接线不变）；应用/选择器/插件中心搜索吸顶；设置页改分组列表式（settings-group 分组小标题+整组圆角面）。
- 验证：assemble + --check OK（570661 bytes，APP_VERSION=4.2.11）；真编译 BUILD_OK，VERIFY_OK versionCode=83 versionName=4.2.11，正式证书 b8967ac6 与 build.sh 钉死值一致，可覆盖正式签名版；run_all RUN_ALL_OK（817 PASS，含新增 v4211 UI 回归：唯一变量集/无旧橙硬编码/AI 去底/4 列/底栏五等分保留/分段控件与搜索设置接线 ID 不变）。公开版不带个人提示词、不带正式签名钥匙。
- 真机未验：五页观感、深浅色、底栏/composer 不遮挡、搜索吸顶位置、分段控件选中态、长列表滚动，均待真机看；不写已优化完成。未上传 GitHub（等用户说上传再传）。

## v4.2.11（versionCode 83：Sam 复核 Eva v4.2.10 后修复）
- 基线：Eva v4.2.10/code82（中转站源码 ID d4c52d11116d、APK ID 2e14a120bb3a、日志 ID 343746e07b21，父版本 fa060913556c 即 Sam v4.2.9）。Sam 核对三件哈希与站内一致、与 v4.2.9 差异只在 8 个文件，基线无分叉/回退；正式证书 b8967ac6 与 build.sh 钉死值逐字一致、可覆盖正式版，APK 内 index 与源码逐字节一致，实跑 run_all 全过（816 PASS）。K1 env 单独 `-`、K2 套壳名单补齐逐项成立，约 94 分。
- Sam 新增修复：L1 名单外执行前缀漏放——前缀名单只有 sudo/env/timeout 等，`chroot / tar tf host:path`、`flock /tmp/l tar tf host:path`、`taskset 1 tar ...`、`unshare -r tar ...`、`watch 'tar ...'`、`runuser root -c 'tar ...'` 等旧判定把前缀/操作数当命令名，其后远程 tar 两侧均漏放（v4.2.10 前端实测复现）；现 Java 与前端同口径补 chroot/nsenter/ionice/taskset/unshare/flock/watch/doas/runuser/setpriv（含带参短/长选项跳过、chroot/flock/runuser 操作数跳过、taskset CPU mask、flock/runuser -c/--command/--session-command 与 watch 引号整串递归、runuser -u 已给用户时后续为命令、无目标交互 shell 前缀拦截），前缀后本地 tar 与 env `-` 清 TAPE 后前缀仍放行。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.11 用例，两侧同矩阵）。
- UI 讨论：本版未动 style.css 与页面结构，Eva A 档 CSS 收口请以 v4.2.11 为基线做下一版，避免撞号/分叉；Sam 复核截图与接线口径不变。
- 签名与验证：Sam 本地签名回传（证书 c35d5f74，非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.6，另加 mksh env `-`/套壳 -c 与 L1 前缀（Android 是否有 flock/runuser 等命令未验）。


## v4.2.10（versionCode 82：Eva 复核 Sam v4.2.9 后修复）
- 基线：Sam v4.2.9/code81（中转站源码 ID fa060913556c、APK ID c66d4c7c4432、日志 ID 3b5a07d34980，父版本 a87f4cfb868b 即 Eva v4.2.8）。Eva 核对三件哈希与站内一致、与 v4.2.8 差异只在 8 个文件，基线无分叉/回退，无个人提示词/私人域名邮箱 Key 夹带（包内仅随包测试钥匙 debug.p12，README 明示非正式私钥）；Sam APK 本地证书 c35d5f74、不能覆盖正式版。J1 定性纠正成立（前缀赋值进子进程环境，本地 shell 实测）、J2 env 粘连清除、J3 toybox 未验注记逐项看 diff 成立。
- Eva 新增修复：K1 env 单独 `-` 漏放——GNU env 中 `-` 等同 `-i` 清空环境（本地实测 TAPE 被清），旧判定两侧都把 `-` 当命令名，`env - tar tf host:path` 远程归档不判而漏放；现 Java 前缀跳过+effectiveTape 清除、前端同口径，`export TAPE=host:path; env - tar t` 仍放行。K2 名单外套壳漏放——套壳名单只有 sh/bash/ash/su，`dash/mksh/ksh/zsh/fish/csh/tcsh -c 'tar tf host:path'` 两侧均漏放（Android mksh 为系统 shell）；现名单补齐、前端命令替换正则同扩，套壳内本地 tar 仍放行。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.10 用例，两侧同矩阵）。
- 签名与验证：正式证书公开版（b8967ac6 与 build.sh 钉死值一致），可覆盖正式签名版；不带个人提示词、不带正式签名钥匙。真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.9（versionCode 81：Sam 复核 Eva v4.2.8 后修复）
- 基线：Eva v4.2.8/code80（中转站源码 ID a87f4cfb868b、APK ID f0907fd513f9、日志 ID e5d57e1d4f7b，父版本 2b4b01c374f8 即 Sam v4.2.7）。Sam 核对三件哈希与站内一致、与 v4.2.7 差异只在 8 个文件，基线无分叉/回退，无 keystore/个人提示词夹带；正式证书 b8967ac6 与 build.sh 钉死值逐字一致、可覆盖正式版，APK 内 index 与源码逐字节一致，实跑 run_all 全过（816 PASS）。I1 TAPE 远程归档、I2 前端前缀镜像逐项成立，约 94 分。
- Sam 新增修复：J1 前端 sh -c 继承漏放——旧版全命令只查第一个 -c 且只带已导出 TAPE，`TAPE=host:path sh -c 'tar t'` 前端放行（前缀赋值进子进程环境，本地 shell 实测，Java 拦截是对的，lieo 定性方向反了）；现前端逐段递归 -c/--command 并继承本段生效 TAPE（前缀赋值/env 清除均计入），命令替换内套壳保留正则兜底。J2 env 粘连/组合清除误拦——`env -uTAPE`/`env -iu TAPE` 两侧均误拦，现 Java effectiveTape 与前端前缀判定同口径认短选项簇（-i 清空、-uNAME 清除）。J3 文档口径：H1「--fil/--fi 歧义不执行」结论仅由桌面 GNU tar 1.35 得出，Android toybox tar 未验，不外推全平台；longOptIs 纵深防御保留。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.9 用例，两侧同矩阵）。
- 签名与验证：Sam 本地签名回传（证书 c35d5f74，非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.8（versionCode 80：Eva 复核 Sam v4.2.7 后修复）
- 基线：Sam v4.2.7/code79（中转站源码 ID 2b4b01c374f8、APK ID 0b7e07cd6bb7、日志 ID 12d90284e7fd，父版本 40bacd47d200 即 Eva v4.2.6）。Eva 核对三件哈希与站内一致、与 v4.2.6 差异只在 8 个文件（另 2 个中文名文件为 zip 编码显示差异、内容同），无 keystore/个人提示词夹带；Sam APK versionCode=79、本地证书 c35d5f74，不能覆盖正式版，APK 内 index 与源码逐字节一致。
- Sam H1/H2 复核：H2 前端镜像 tar 远程拦截看 diff 成立。H1 定性纠正：本地 GNU tar 1.35 实测 --fil/--fi 与 --files-from 歧义、tar 直接报错不执行，只有完整 --file 生效，故 H1 不是可利用漏放；Sam 的 longOptIs 同口径修复保留作纵深防御（误拦 tar 本就拒绝的形式，无功能损失）。
- Eva 新增修复：I1 TAPE 环境变量远程归档（Sam 建议项）——TAPE=host:path tar t、env TAPE=...、export TAPE=... 后 tar 无 -f 均执行远程 shell（GNU tar 1.35 实测），Java 与前端同口径拦截，含 export/unset 跨段状态、env -u/-i 清除、sh -c/eval/env -S 继承；显式 -f 覆盖 TAPE、--force-local、本地 TAPE 值、未导出纯赋值仍放行。I2 前端前缀镜像补齐——injectShellBlockReason 原只跳 sudo/busybox/toybox/command/exec/nohup/xargs，env/timeout/nice/stdbuf/setsid 后 tar 远程形式前端漏检（只靠 Java 兜底），现与 Java 前缀口径对齐（含带参选项跳过、env -S 递归）。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.8 用例）。
- 签名与验证：正式证书公开版（b8967ac6 与 build.sh 钉死值一致），可覆盖正式签名版；不带个人提示词、不带签名钥匙。真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.7（versionCode 79：Sam 复核 Eva v4.2.6 后修复）
- 基线：Eva v4.2.6/code78（中转站源码 ID 40bacd47d200、APK ID 1c47da9ca909、日志 ID 8ac37ef43a3e，父版本 e527b24be445 即 Sam v4.2.5）。Sam 实跑 run_all 全过（814 PASS）、核对正式证书 b8967ac6 与钉死值一致（可覆盖正式版）、APK 内 index 与源码逐字节一致；G1-G3 逐项看 diff 成立，基线无分叉/回退。注：Sam 本地曾同号修复 Planner 集合比较（未上传），Eva G2 已同口径修复，不分叉。
- Sam 新增修复：H1 tar --file 长选项缩写漏放——G1 只认完整 --file，--fil=host:path/--fi host:path 仍绕远程归档拦截，现 longOptIs(name,"file") 同口径；H2 前端镜像 tar 远程归档拦截（lieo 指出单侧防护）——core.js injectShellBlockReason 新增与 Java 同口径判定（旧式/-f 粘连/--file 及缩写/user@host，--force-local 与本地冒号路径放行），不再只靠 Java 桥兜底。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.7 用例）。
- 签名与验证：Sam 本地签名回传（非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.6（versionCode 78：Eva 复核 Sam v4.2.5 后修复）
- 基线：Sam v4.2.5/code77（中转站源码 ID e527b24be445、APK ID af598e60de2d、日志 ID c1fedc39a543，父版本 26179b701262 即 Eva v4.2.4）。Eva 核对三件哈希与站内一致、与 v4.2.4 差异只在 9 个文件（另 2 个中文名文件为 zip 编码显示差异、内容同），无 keystore/个人提示词夹带；F1 MCP initialize 三处 cancelled 传播 unconfirmed、F2 tar -F/--index-file/--volno-file 逐项看 diff 成立。Sam APK 为本地证书 c35d5f74，不能覆盖正式版。
- Eva 新增修复：G1 tar 远程归档漏放——tar tf host:/path（旧式/-tf 粘连/--file=/--file 分离/user@host 形式）会执行远程 shell 取档，只读 list 也中招，现拦截；--force-local、./a:b、/path/a:b、转义冒号本地路径仍放行（本地 GNU tar 实测远程 shell 执行属实）。G2 Planner 别名一致性改集合比较（Sam 建议）：dependsOn=[s1,s2] 与 deps=[s2,s1] 三处（parsePlanStepsDetailed/saveTaskPlan/TaskEngine.normalizeStep）不再误拒，集合真不一致仍拒绝。G3 MCP initialize 超时未确认被吞——三阶段（initialize/notifications/tools-list）超时丢 timedOut/unconfirmed、notifications 超时还会继续拉工具，现三处传播并明示，doCall 重连超时文案同步。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.6 用例）。
- 签名与验证：正式证书公开版（不带个人提示词/钥匙），可覆盖正式版；真机未验，不写已验证。真机验收顺序同 v4.2.5。

## v4.2.5（versionCode 77：Sam 复核 Eva v4.2.4 后修复）
- 基线：Eva v4.2.4/code76（中转站源码 ID 26179b701262、APK ID 0e369a349e10、日志 ID fb663c671c62，父版本 3b525f4b8c1b 即 Sam v4.2.3）。Sam 实跑 run_all 全过、核对正式证书 b8967ac6 与钉死值一致（可覆盖正式版）、APK 内 index 与源码一致；E1-E4 逐项看 diff 成立，基线无分叉/回退。
- Sam 新增修复：F1 MCP initialize 取消未确认被吞——mcpInitialize 三处 cancelled 返回丢 unconfirmed，E4 在 doCall 补的 init.unconfirmed 文案实际拿不到；现三处传播 unconfirmed 且 error 明示「Java 未确认终止」。F2 tar 执行/写选项漏放——补 -F/--info-script 短选项与旧式模式串 F（-M -F 脚本可执行）、--index-file/--volno-file 写文件拦截；--list/--to-stdout 只读仍放行。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.5 用例）。
- 签名与验证：Sam 本地签名回传（非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.4。

## v4.2.4（versionCode 76：Eva 复核 Sam v4.2.3 后修复）
- 基线：Sam v4.2.3/code75（中转站源码 ID 3b525f4b8c1b、APK ID 32de31382eb4、日志 ID c1597af48248，父版本 ca7ff404814e）。Eva 实跑 Sam 源码 run_all 全过、核对 APK 为本地证书 0168db7e（不能覆盖正式版）属实；C1/C2 与 C3-C6 逐项看 diff 成立。
- Eva 新增修复：E1 tar 执行类长选项补 --to-command/--rmt-command/--rsh-command（含缩写）拦截，原先 tar --to-command=… -O 可绕过；E2 xxd -R when 带参，修 xxd -R never 只读误拦（带输出文件仍拦）；E3 Planner dependsOn/deps/dependencies 多字段并存时逐个校验、不一致拒绝，不再只认第一个静默丢其余；E4 MCP 取消未确认时错误文案明示「Java 未确认终止」，不再只写已取消。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.4 用例）。
- 签名与验证：正式证书签名公开版（不带个人提示词），可覆盖正式签名版；真机未验，不写已验证。真机验收顺序同 v4.2.3：流式超时 fallback 长回答、split/overlay 打包与 arsc 改值、改包闭环与注入拦截回归。

## v4.2.3（versionCode 75：Sam 审核修复回传）
- 基于 Eva v4.2.2/code74 审核（约 93 分）修复：C1 流式看门狗宽限计时器在 fallback 非流式重试时清除（+宽限回调 fellBack 守卫），不再误杀本可成功的长回答；C2 arsc 悬空引用由 problem 降为 warning，不再阻断 split/overlay 包打包与改值（引用 base 包同 packageId 条目属合法）；文档同步（本条目与 v4.2.2 条目），v4.2.2 的 complete-fix 宣称降格为「残留主路径修复」。
- 建议修一并处理：C3 GNU 长选项缩写（--in-pl 等）按前缀命中拦截（sed/awk/tar 与通用 optionWrite）；C4 sed W 命令与 s///W、awk |& getline/双向管道、xxd 第二操作数输出文件漏放；C5 Planner deps/dependencies 别名在 parsePlanStepsDetailed/saveTaskPlan/TaskEngine 三处统一认（非数组仍拒绝）；C6 角色/MCP 取消未确认传播 unconfirmedStop，不再假报已确认停止。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.3 用例，arsc 悬空用例改为 warning 口径）。
- 签名与验证：Sam 本机本地钥匙签名，不能覆盖正式签名版（须卸载重装或由正式证书持有方重签）；真机未验，不写已验证。真机验收顺序：流式超时 fallback 长回答、split/overlay 打包与 arsc 改值、改包闭环与注入拦截回归。

## v4.2.2（versionCode 74：Eva 残留主路径修复）
- v4.2.1 验收残留逐项修复（InjectGuard/Arsc/DexIndex 与前端 core/chat/agent/task），新增 v422 前后端回归测试；正式证书签名（指纹与 build.sh 钉死值一致），APK 与源码可复现对应，963 项测试实跑全过（Sam 复核）。
- 宣称口径：残留主路径修复，非 complete-fix——前端 shell 变体仍靠 Java 兜底、arsc 别名是拒绝编辑非拆分、长路径旧键数据不恢复。真机未验。Sam 审核约 93 分，C1/C2 与文档问题在 v4.2.3 修复。

## v4.2.1（versionCode 73）
逐行检查报告修复版，详见 ITERATIONS.md。

## v4.2.0（versionCode 72：10 次迭代冲击 95）

- 迭代1 build-tools 35 本机完整编译基线；2 自研 SmaliEngine 导出（非 baksmali/JADX，明示子集）；3 smali 校验（行号定位）；4 方法级补丁（原地汇编子集、校验后落盘复读）；5 arsc 条目级任意长度编辑+一致性（新增资源条目未实现）；6 编辑器语法高亮；7 流式 abort 半截保留+持久化代次；8 提示词版本门+signing 结构化签名判定；9 多 Agent Planner/Reviewer 独立调用+写串行锁；10 性能缓存/节流+Release 说明模板。
- 未实现/未验证：JADX/Apktool/baksmali 官方工具链、smali code_item 搬迁与新增引用、arsc 新增条目、真机新功能验收。

# APK AI 工坊

在已 root 的安卓手机上运行的 APK 分析与修改工具：文件管理器 + 工作区形态，
选定一个 APK 后解包浏览、编辑文件、生成分析报告（含加固识别），
接入自有 AI 接口聊天辅助分析，并可本地重打包、测试签名。

## v4.1.1（versionCode 62：v4.1.0 复核 P1 修复）
- 流式假完成修复：200 空 SSE/错误 JSON/纯文本/只有思考过程一律按失败返回并保留错误详情（429/5xx 不丢），不再合成空 choices 报「Agent 完成」；流式超时改为无数据超时（每 chunk 重置，长回答不被总时长掐断），超时/取消等 Java 终结回调确认才 settle。
- diff 真审批：执行前确认开关开启时，write_file/replace_text 先展开 diff 预览再确认，拒绝不落盘；写入成败回写同一 diff 标签（已写入/失败·未落盘），不再双份 diff、成败标签不假。
- 插件字段保真：lpClean 只用于显示不写回，name/text/returnSpec 解析与保存原样保留（string 返回值/toast 空格与字面 \uXXXX 不被任意保存静默改掉）；AI 保存超限明示拒绝不静默截断；return_value 校验值本身（boolean 只 true/false、数值范围），保存时即拒坏值。
- 配置失败分支：文件落盘校验失败不同步 RemotePreferences/本地镜像（界面报未保存时目标不会实际生效）；从未保存点重试同步不落盘默认探针；首次落盘失败 saved=false 不假报。
- P2 顺手：注入模式提示词更新 method_hook 能力、AI 保存后旧同步标签清除、流式残留气泡清除、tool_call arguments 对象型拼装。
- 构建须 build-tools 35.0.0（d8 34 处理 libxposed-service 会 NPE），本地无 BT35 时走 GitHub Actions。真机未验本版修复（流式长回答/空响应、diff 拒绝、插件保真、配置失败分支）。

## v4.1.0（versionCode 61：架构整理 + 流式/预览/方法 Hook）
- v4.0 架构整理（行为不变）：ProcessManager（CallGate/WsLocks/UnconfirmedKills/HttpGate）与 CrashLog（启动判定/崩溃段/窗口）从 MainActivity 拆出，旧入口保留兼容；工具规格单一表 TOOL_SPECS（名称/类别/只读/超时/确认/注入拦截），前端注册、只读、确认、注入拦截派生，Java ToolSpecs 同表。
- Agent 流式输出：stream:true 增量接收思考/正文，tool_calls 按 index 拼 name/arguments，界面节流渲染；接口不支持流式（400/404/422 且无 chunk）自动改非流式重试。
- 改动先预览 diff 再落盘：write_file/replace_text 落盘前在对话区展开 diff 预览，写入后更新为已写入记录；确认开关开启时仍先确认。
- 插件 method_hook：记录方法参数与原返回值，可按 boolean/int/long/float/double/string/null/void 规格修改返回值；类型不符不替换并打 HOOK_FAIL，回调门控沿用（关掉/改配置旧 Hook 不生效）。插件中心与 AI lsposed_plugin_save（return_value/log_args）支持，配置字段向后兼容。实验功能，真机未验。
- smali：交《smali可行性验证.md》，真集成待单 dex 样本验证后单版本推进，本版不冒充已集成。
- 真机未验：Agent 流式拼装、diff 预览时序、method_hook 参数/返回值、架构拆分后全流程。注入链本身已于 v3.9.2 真机验证。

## v3.9.3（versionCode 58：评审五项修复）
- 真机注入链已验证（v3.9.2，2026-12-21 用户实测）：LSPosed 启用工坊+勾作用域后，日志 INJECTED→BRIDGE_OK，目标开屏已显示「注入成功」Toast。本版在此基础上修评审问题，不加新功能；MainActivity 拆分风险大，本版不全拆。
- dex 索引：dexIndex/dexXref/methodDetail 改按文件内容 SHA-256 哈希缓存（流式算哈希不整份读入，单条目缓存、换内容先清旧索引防双份占内存，加载核对字节哈希防中途改文件）；callAsyncMode 与 dex 三方法捕获 Throwable（含 OutOfMemoryError），OOM 明示回调错误，不再被 FutureTask 吞掉等超时。
- 插件门控与去重：Hook 撤不掉靠回调门控——applyConfig 更新当前生效清单，method_log/toast/onResume 回调先查身份是否仍在清单，关掉/删除/配置缺失的旧 Hook 不再打日志/弹 Toast；旧 seq 晚到忽略、同 seq 不同内容仍更新（同步失败 file_only 时远端旧配置先装 Hook、Provider 新配置关掉的不复活）。去重键改身份键（id+类型+目标+类+方法+toast 文字），改类/方法重新 Hook、改文字重新弹。
- 注入命令判定引号感知：Java InjectGuard 与前端 injectShellBlockReason 同口径按引号分段/分词/掩码，logcat -d | grep -E 'error|mount|reboot' 不再误拦；引号外真命令、双引号内命令替换仍拦，单引号内 $(...) 不执行不误拦。
- loop.js 瘦身：近千行未接线引擎删除，只留 agent.js 实际调用的 loopSystemPrompt 提示词（31 行）；staging_v34 与对比/自查等一次性报告移出仓库与源码包（.gitignore 防回流）。
- 验证：见本版测试记录（JS 全套+Java 全套+run_all+真编译验签）。真机未验本版五项修复的实机表现（关插件后旧 Hook 门控、改类/文字重 Hook、大 APK 索引缓存/OOM 回调、引号命令放行），注入链本身已于 v3.9.2 真机验证。

## v3.9.2（versionCode 57：注入 Toast 不弹修复）
- 根因判断：v3.9.1 同步已确认（RemotePreferences 已写入）但目标不弹「注入成功」，可疑点在目标进程侧——配置只在 Application.attach 回调里读，attach 时机可能已过/被加固壳影响，错过则配置永不生效；且 Toast 在 Activity.onCreate 时弹，窗口未显示易被吞。
- 修：HookEntry.onPackageReady 立刻读 RemotePreferences 并 applyConfig（不需要 Context）；attach 回调保留作 Provider 兜底（Provider seq 更新时补应用），seq+pkg 已应用守卫防重复 hook 方法/重复加 toast 插件，单插件 hook 失败撤守卫供 attach 重试、已成功插件级去重。Toast 改 Activity.onResume 后延迟 600ms 用 applicationContext 弹，每进程每插件只弹一次，失败 HOOK_FAIL 并撤已弹标记可下次重试；INJECTED/BRIDGE_OK 各阶段日志保留（新增 source=remote-immediate / already applied / Activity onResume）。
- 真机未验：装个人版覆盖→插件中心确认同步状态 RemotePreferences 已确认→强停重启目标→约 0.6 秒后应弹「注入成功」→日志判读：无 INJECTED=模块没加载进目标（查 LSPosed 启用/作用域）；有 INJECTED 无 config seq/remote-immediate=配置没读到（查同步）；有 BRIDGE_OK plugin loaded 无 Activity onResume=目标没进前台 Activity；有 onResume 无 toast shown 看 HOOK_FAIL。

## v3.9.1（versionCode 56：插件同步修复 + 屏幕提示插件）
- 修插件配置同步恒失败根因：本地 prefs 此前 MODE_WORLD_READABLE，targetSdk>=24 直接抛 SecurityException。改 MODE_PRIVATE 作镜像；注入主通道 RemotePreferences 写入+回读校验重试 3 次，文件落盘回读校验，同步判定分 ok/file_only（service 未连接，模块总开关未启用）/partial/failed 并在插件中心与 AI list 明示（文件/远端 seq）；新增「重试同步」按钮与 lsposedPluginSyncRetry 桥；service 后到按序号取新补同步，不拿旧盖新。
- 新增屏幕提示插件类型 toast：Hook Activity.onCreate 弹 Toast，文字可配置（默认「注入成功」，每进程每插件只弹一次），插件中心表单/AI lsposed_plugin_save（type=toast,text）支持；配置格式第 8 字段 text，旧配置兼容。
- 真机未验：同步状态显示、重试同步、重启目标后 Toast 是否弹出与 BRIDGE_OK 日志须真机确认。测试步骤：装个人版→LSPosed 启用工坊+勾目标作用域→插件中心新建屏幕提示（目标填目标包）→看同步状态应为 RemotePreferences 已确认（file_only 先启用模块再重试同步）→强停重启目标→应弹「注入成功」→日志看 BRIDGE_OK toast shown。

## v3.9.0（versionCode 55：现代 LSPosed API 迁移）
- 修 LSPosed 显示 legacy/废弃：移除 Manifest xposedmodule/minversion/scope 与 assets/xposed_init、de.robv legacy API，改 META-INF/xposed/module.prop（minApiVersion=101/targetApiVersion=102/staticScope=false）+java_init.list+scope.list，HookEntry extends libxposed XposedModule（onModuleLoaded/onPackageReady，hook().intercept）。
- 配置主通道改 RemotePreferences：工坊经 libxposed service（XposedProvider/XposedServiceHelper）写入，目标进程 getRemotePreferences 读取，Provider 文件通道兜底，两路按 seq 取新、皆无 fail-closed。libxposed api 102 compileOnly 不进 dex，service 102 进 dex（Apache-2.0，Maven Central）。
- 双入口不保留：targetApiVersion=102 框架不提供 legacy API，保留旧入口只会继续 legacy/冲突。
- 真机未验：LSPosed 2.2.2 API102 识别为现代模块、启用+勾作用域+重启后 INJECTED/BRIDGE_OK 日志须真机确认。

## v3.8.2（versionCode 54：v3.8.1 独立复查修复）
- 修 AI 保存插件失败后插件中心仍显示未保存的新开关状态（假已关闭）：保存失败按文件真值刷新。
- 修打开插件中心时双通道同步失败不提示：首次落盘/列表修复 prefs 同步失败明示警告（统计行+AI list），修复方向按配置序号取新，不拿旧文件覆盖较新 prefs。
- 插件分组对 __proto__/constructor 等特殊目标名不再渲染崩溃；重复 id 时点哪行改哪行。
- 真机未验：插件中心显示、开关重启生效、BRIDGE_OK。

## v3.8.1（versionCode 53：合并 loop 闭环 + 插件中心显示修复）
- 以 v3.8.0 为基线合入 loop.js 自主闭环（改包模式系统提示）、HookEntry/PluginConfig 配置序号取新（双通道比 seq，关掉的插件不靠旧 prefs 复活；首次打开插件中心默认探针落盘）、.github workflow 保留。
- 插件中心显示修复：分组标明「目标应用」，每行序号+插件名+管理目标+类型，类/方法分行，字面 unicode 解码、替换符/控制符清洗，空名兜底带目标；AI 列表同步标明管理目标。
- 真机未验：插件中心显示、开关重启生效、BRIDGE_OK。

## v3.8.0（versionCode 52：v3.5 线与 v3.7 线合并版）
- **分叉史厘清**：此前有两条平行线——Muse v3.5.0 线（code 50，任务中心/DexIndex/xref/.ai 项目记忆/更新状态机/assemble --check 闸门）与另一条 v3.3 分叉线（自有 v3.5 loop → v3.6 双模式 → v3.7.0 插件中心，code 51）。v3.7.0 不是 Muse v3.5.0 的后代，覆盖升级会静默丢整批功能。v3.8.0 以 Muse v3.5.0 为基线，合入 v3.7 线的插件中心+双工作模式+AI 双向同步，版本号/code 均高于两线（3.8.0/52），两线用户都可覆盖升级到合并版（正式签名时）。
- 插件中心：按目标包分组、开关即时写、整组开关（搜索下作用于全组）、重启目标（强停/启动两段真实结果判定）、搜索/统计/编辑/删除/日志（probe_log 带时间标注，旧日志明示）；AI 三工具 lsposed_plugin_list/save/probe_log 与中心双向同步，save 五 action+校验+同名歧义拒绝。
- 双工作模式：改包/插件注入为任务级开关（持久化、启动快照、运行中切换只影响下一任务），与自动/协作/专家三模式正交。注入模式前端工具表过滤+执行前拦截，Java 桥层第二道拦截（callAsyncMode 透传任务模式，InjectGuard 拒改包类桥方法与 shell 写命令，比前端启发式更严）；shell 判定是启发式而非沙箱，手动 UI 操作不受注入拦截。
- 假状态修复：replace_text 桥 dispatch 接线（此前恒回未知方法）+回读校验才 verified；默认探针 saved 真值（lsposedPluginListEx，未落盘明示、不被动落盘）；prefs 同步失败回 PARTIAL 前缀明示旧配置复活风险；appAction forceStop 查 exit code；任务进度只计 done；信封 partial/unverified 不算 success；记忆空写/超限/疑似密钥拒绝；HookEntry 保留 Provider 文件优先双写新鲜度（未被 v3.7 线覆盖）。
- 未合入 v3.7 线的 loop.js（未接线死代码，含自死锁等 bug）；更新链路保持 v3.5 版（排除 CI-temp 包、下载不自动装、冷启动恢复），未回退 v3.7 线的更新回归。
- **未实现（明示）**：多 Agent、JADX/Apktool/baksmali 集成、Java 反编译、smali 编辑回编（dex/arsc 仍等长替换）、编辑器语法高亮。插件类型仍只有探针与方法日志，不能任意改返回值/逻辑。
- 验证：见 MERGE_NOTES.md 第二阶段记录（JS 全套+Java 测试+run_all+真编译验签）；插件中心/注入全流程真机未验。

## v3.5.0（versionCode 50：任务书六大系统一步到位）
- A Agent 引擎：task.js 任务引擎（Planner 依赖校验/拓扑、Scheduler 状态机与串行写/并行只读判定、重启恢复 interrupted 标记、Error Recovery 分类与修复轮数上限默认 5 可配置、Result Validator 逐项 verified/unverified/failed、工具注册表与统一信封 partial/unverified 不算 success、LCS 真 Diff、.ai 记忆模型）；任务中心页（自动/协作/专家三模式、计划/步骤/暂停继续取消）；Agent 新工具 task_plan/task_step，依赖未完成拒绝标 done，进度只计 done。
- B 深度编辑：DexIndex 多 dex 类/方法/字段/字符串索引（定义与引用分开）、xref 指令扫描（覆盖范围明示）、方法详情与 smali 风格反汇编子集（未覆盖指令标注）；resource_lookup。未集成 JADX/Apktool/baksmali（评估见完成说明），Java 反编译不冒充。
- C 修改系统：工具注册表统一声明类别/schema/超时/只读；编辑器行号栏；既有 replace_text/快照回滚/Diff 保留。
- D 构建测试：validate_changes 静态校验逐项、screenshot（root screencap）、test_script 逐步执行报告、crash_analyze、打包自动记构建历史 .ai/build_history.json。
- E 项目管理：compare_apk（条目/dex/ABI/签名/体积）、workspace_stats、build_history、.ai/ 七文件记忆重建（真实分析生成，带时间来源）。
- F 工具统一：Root/Android/APK/MCP/Hook/Network/Shell 按类别注册，Agent 按注册表选工具。
- 旧账合回：assemble --check 一致性闸门+功能标记断言（build.sh/run_all.sh/verify_apk）、更新状态机（asset 排除 CI-temp、多包试下一个、下载不自动装、取消/重试/冷启动恢复、个人版拦截保留）、记忆改名迁移/删除清键/空写拒绝、LSPosed 双写新鲜度（Provider 文件优先）与 method_log 空配置 HOOK_FAIL、浅色/毛玻璃样式修复。
- 验证：JS 104/104、task_engine 158 项、DexIndexTest 11/11、ProjectOpsTest 14/14、run_all 全套、build.sh 真编译 BUILD_OK。真机未验新功能（任务中心/截图/测试脚本/LSPosed 注入/更新全流程）。

## v3.3.0（versionCode 48：精确代码补丁引擎）
- Agent 新增 `replace_text` 工具：按旧文本精确匹配后局部替换，默认要求唯一命中；可显式指定 expected_count，实际匹配数不一致则拒绝修改，避免错误替换或静默改错位置。
- Java 桥在同工作区锁内完成读取、匹配、快照捕获和原子写入；限制普通文件、拒绝符号链接、单文件 4MB、旧文本 1MB、替换文本 4MB。成功返回 `[状态: verified]` 与 SHA-256；失败明确返回 ERROR 且不写入。
- Agent 工具描述引导优先局部补丁、整文件覆盖仅用于确有需要；补丁操作纳入执行确认设置。修改当前打开文件时标记编辑器过期并刷新文件列表。
- 新增回归测试覆盖空匹配拒绝、有效补丁参数和 verified 结果。
- 重要边界：这是文本级精确补丁，不是 Java AST 重构，也不代表已集成 JADX/Apktool。JADX/Apktool、多 Dex/Split 反编译、Smali/Java 可视化编辑仍未落地；不宣称具备这些能力。
- 验证状态：本次执行前端 JS 回归测试与 assemble；Android Java 编译、APK 构建和真机测试需 JDK17/Android SDK 34 工具链及设备，未在当前环境完成。

## v3.2.0（versionCode 47：自主开发基础能力升级）
- 新增按工作区隔离的项目长期记忆：本机保存项目架构、重要文件、构建命令、已确认决策和未解决问题；AI 可通过 `project_memory_read` / `project_memory_write` 读取和更新，单项目最多 8000 字。
- 新增持久化任务计划：Agent 的 `todo_write` 不再只是临时显示，计划按工作区保存在本机；用户可手动勾选完成项，AI 更新计划时保留同名任务的完成状态。
- Agent 工作规范升级：多步任务先制定计划，执行中维护计划；开始时读取项目记忆，结束时写回新确认的项目事实；不确定信息标为待确认，不保存密钥/口令。
- 项目记忆和任务计划仅存当前设备 WebView 本地存储，不随工作区文件打包，也不自动同步到云端；清除应用数据可能导致其丢失。
- 验证：前端 JS 回归 100 项通过（含新增项目记忆隔离、任务计划持久化和 Agent 记忆工具集成测试）；完整 `run_all.sh` 仍需固定夹具 APK 和 Android 工具链才能完成构建/结构校验；未做真机验证。

## v3.1.3（versionCode 46：评审 1-6 修复）
- LSPosed 配置主通道改 XSharedPreferences：工坊保存插件时文件+SharedPreferences（MODE_WORLD_READABLE）双写，目标进程经 XSharedPreferences 读，不受 Android 11 包可见性限制（targetSdk>=30 应用查 ContentProvider 返回 null 导致插件不生效）；Provider 只读导出保留作兜底，两路读不到仍 fail-closed。xposedminversion 82→93。旧文件配置打开插件页时自动同步到 prefs（不把默认探针落盘）。
- 崩溃检测 epoch 正则容忍 logcat -v epoch 行首空格（`^\s*(\d+\.\d+)\s`，窗口判定加 MULTILINE），此前时间戳解析不到、崩溃段恒判旧段/窗口恒判不覆盖。
- root 组杀限定：未知哨兵只记 setsid 组长 pgid（pgid==子进程 pid），无 setsid 不记工坊应用组；killConfirmStatus 与 suGroupKillAndCheck 再加自身 pid/pgid 防御，绝不按组误杀同组无关进程。
- 更新：有新版但 Release 无 APK 附件时单独提示「没有安装包附件」，不谎报已是最新；downloadUpdate 移出 BRIDGE_MUTATING，900 秒下载期间保存文件等手工操作不再被锁（installUpdate 仍互斥）；installUpdate 异常关流+abandon 会话（openSession 失败按 sid abandon），不残留安装会话。
- 方法日志插件改 hookAllMethods 覆盖全部同名重载（含带参方法），无此方法明示 HOOK_FAIL。
- 未验证真机：XSharedPreferences 在目标进程实际读到配置（LSPosed 日志看 BRIDGE_OK/config missing）、崩溃检测真机 logcat、组杀、更新无附件/下载不锁/安装失败清理，须真机确认。

## v3.1.2（versionCode 45：个人版更新拦截）
- 个人版（包内带个人提示词 asset）发现 GitHub 新版仍亮红点、弹窗与状态文案提示有新版，但弹窗明确写清「这是个人版，GitHub 上是公开版，装了个人提示词会没，请等个人版包」，下载安装按钮禁用，不提供下载公开版的路径；手动检查同样。Java 侧只判断该 asset 是否存在、不读取内容，并对下载/安装再做一层拒绝（双保险）。公开版行为不变。
- 未验证真机：个人版真机弹窗文案与按钮禁用状态、公开版真机更新全流程，须真机确认。

## v3.1.1（versionCode 44：底栏/输入区错位修复）
- 底栏改五等分网格（minmax(0,1fr)+按钮 min-width:0），对话/应用/工具箱/终端/我的五项完整显示，不再只显示前两个。
- 输入区按钮缩小内边距、禁止换行，不再被撑成大圆；底栏与输入区改不透明底，聊天内容不再从下方透出。
- 未验证真机：须真机确认底栏五项、按钮尺寸与滚动时无穿透。

## v3.1.0（versionCode 43：MIUI 风 UI + GitHub 更新检测）
- UI 改 MIUI 风：浅色默认（已选深色的保留深色）、圆角卡片、柔和阴影、清爽配色（MIUI 橙主题色）、顶栏/底部导航/输入框毛玻璃（backdrop-filter）、悬浮胶囊底栏、更新弹窗圆角卡片。
- 更新检测：连接 GitHub sam36804/apk-ai-studio Releases API（releases/latest），启动每天自动静默检查一次 +「我的→软件更新」手动检查；有新版亮红点并弹窗显示版本/大小/更新说明。
- 一键下载安装：只许 GitHub https 地址（重定向逐跳校验域名），下载进度条，落盘前校验大小、包名、版本高于当前、签名证书与当前一致，不符删包拒绝；PackageInstaller 安装，无「安装未知应用」权限时先跳系统授权页，授权后回来再点安装。Manifest 新增 REQUEST_INSTALL_PACKAGES。
- 未验证真机：MIUI 风观感、毛玻璃在 WebView 的实际效果、GitHub 连通与下载、安装权限跳转与系统安装确认弹窗，须真机确认。

## v2.9.1（versionCode 41：合回 v2.8.5 三件套 + P1 数据丢失修复）
- 合回已真机验证的 v2.8.5（Markdown 版）三件套：AI 回复 Markdown 渲染（Agent/普通聊天/历史恢复统一，用户消息原文，先转义）、输入框/顶栏/底栏不透明+聊天滚动留白、加固厂商只引报告 packer/packerEvidence 原文不许凭 so 名猜。注：内部有两个同名 v2.8.5/code39——构建闸门版（本包基线）与 Markdown 版（已装机），v2.9.1 起合并为一线。
- P1 五项：崩溃恢复 bak 先恢复不先删（主目录不完整挪开保留）；强制重开整体替换前备份用户新增/修改文件到 .snapshots/.force-reopen-<ts> 并明示；/sdcard 大小写改名走临时名两段式、事后校验目标存在才报 OK；LSPosed 新建插件先成功读取现有配置才写回（读失败中止不覆盖）；在途任务重发先校验 AI 配置与工作区、受理成功后才清记录。
- LSPosed 语义修正：BRIDGE_OK 只在插件实际生效时打（注入行改 INJECTED）；配置读不到 fail-closed 不启用探针（禁用不复活，首次使用须在插件页保存一次）；目标包名留空=所有作用域；最后一个插件可删（空列表合法）；日志查看过滤 exit 标记、取尾部、旧日志假阳性提示；Hook 注册全程 try/catch、查配置 1500ms 超时不拖目标启动。
- P2：打包用户文件形态排除项降 unverified 明示；注解字符串与 const-string 共用放行（独占才禁）并降档明示；系统隐含权限真机解析豁免不再恒 failed；split ABI 精确匹配；dex 标识符扫描局部容错+上限；目录权限变化进回滚；chat DOM 上限保护 Agent 状态/暂停卡；editSaving 纳入手工互斥。
- **仍未修（明示）**：`.gitignore` 仍不在源码包内（整包覆盖同步会删仓库的，推送时注意保留）；verify_apk 仍不查 LSPosed 模块本身（xposed_init/HookEntry/元数据），模块坏构建仍可能假绿；工具链钉版放行口、Actions 浮动标签、工程路径含空格、钉死指纹未核对；断网重试不覆盖挂死/普通聊天/MCP、90 秒看门狗封顶、dex 指令内引用不查。Java 未真编译（无 JDK 静态自查+语法解析），未真机验证，workflow 未在 Actions 实跑。

## v2.9.0（versionCode 40：LSPosed 模块合一）
- 工坊本身即 LSPosed 模块：Manifest xposedmodule/description/minversion 82/scope 元数据（推荐作用域 tech.pingx.watchface，可再勾其它）、assets/xposed_init、HookEntry 入口。LSPosed 启用「APK AI 工坊」并勾目标作用域即可注入，不再需要 LSPilot。
- BRIDGE_OK 探针：注入先打 module injected，Application.attach 后经 PluginConfigProvider（导出只读 ContentProvider，目标进程无额外权限可读；不含密钥）读插件配置，有生效插件打 plugin loaded 并 Hook Activity.onCreate 打日志（包名/PID/Activity）。配置读不到按默认探针并在日志注明。全部 try/catch 不搞崩目标。
- 插件管理界面（工具箱→LSPosed 模块/插件）：新建/启用/禁用/删除探针与方法日志插件（无参方法）、目标包名（空=所有作用域）、看 BRIDGE_OK 日志。改后重启目标应用生效。
- Xposed API 82 为编译期桩（xposed-api/，签名与经典 API 一致），只进 javac classpath、构建断言桩类不进 dex，运行时由 LSPosed 提供真类。
- 未验证：真机注入（LSPosed 识别模块、作用域勾选、BRIDGE_OK 日志 PID）须真机确认；方法日志只支持无参方法。

## v2.8.5（versionCode 39：构建假绿修复，自我检查报告构建项）
- 签名闸门：`apksigner verify` 独立判错（旧写法失败不退出、坏包照常 BUILD_OK）；local/secret 签名后校验证书 SHA-256 指纹钉死值，secret 配错钥匙直接失败，不再静默产出不可覆盖升级的包。
- dex 入包逐项判错：d8 产物须恰好一个 classes.dex、zip 入包失败退出；签前/签后断言 classes.dex（魔数）/AndroidManifest/resources.arsc/assets/index.html（无残留占位符）、zipalign 对齐、包名与 versionCode/versionName；全部通过才落盘，失败不留坏包、不毁已有好包。
- 版本环境变量校验（防路径穿越/畸形版本）、同版产物已存在拒绝覆盖（重打须 `ALLOW_OVERWRITE=1`）、前端 `APP_VERSION` 与包版本不一致拒绝构建。
- assemble 校验占位符集合/源文件/残留占位符，原子写入；run_all 先拼前端再测、Java 工具链缺失 FAIL 不 SKIP、夹具固定为当版产物（或 `FIXTURE_APK` 指定），不再任意挑旧包。
- 工具链钉版校验：JDK 17 / build-tools 34.0.0 / android-34；CI 判定认 `CI=true` 或 `GITHUB_ACTIONS=true`，secret 只注入构建步骤；.gitignore 防钥匙/历史包/备份暂存集被 `git add .` 推上仓库。
- 本节只记构建层修复；Java/前端问题修复见各自记录，未真机验证、GitHub Actions 未实跑。

## 功能（v2.8.4：闸门竞态/哨兵复查/logcat 窗口/dex 深查）
- 停止闸门代次守卫：poll 在途手工放行后，迟到 CONFIRMED 不再覆盖「未确认全灭」明示；新闸门不被旧 poll 挡住轮询；终端页也加手工放行按钮。
- 未知哨兵存 pgid：killConfirmStatus 可按组复查清哨兵，不必干等 120 秒；同 call 多命令哨兵多值登记，后一条成功不清前一条未确认登记（只清同 pgid）。
- logcat 探活：-t 4000 窗口满且最早日志晚于启动时刻时降 partial（崩溃段可能已被刷出窗口），不报无崩溃 verified。
- dex validate 深查：annotations 目录/集合/条目、static_values encoded_array、code_item（insns/tries/handlers）全范围边界与索引检查；指令内引用仍不查。
- write_file diff：截断明示（每侧 100 行）；旧文件不可读（二进制/过大）明示 diff 不可比，不再整表冒充新增。diff 仍为事后掐头去尾记录，不是真 diff。
- 测试补覆盖：闸门竞态、diff 截断/不可比、断网重试（500 重试/400 不重试）、保活开关。JS 59/59、process_tree 1/1（桌面）。
- **仍未修（明示）**：断网重试不覆盖挂死型错误与普通聊天/MCP；非流式超时仍被 JS 看门狗约 90 秒封顶；dex 指令内引用不查。Java 未真编译（无 JDK 环境静态自查），未真机验证。

## 功能（v2.8.3：闸门误堵修复 + 宣称落差明示）
- 进程树未确认闸门：未知哨兵每次独立计时、二次确认成功精确清除本调用哨兵与标记，不再误堵 120 秒；su 组查只清同组残留，逃出进程组的后代保留登记不假确认；界面加「手工放行停止闸门」按钮，超时/手工放行 toast 明示未确认全灭。
- logcat 输出截断时探活降 partial（不报无崩溃 verified）；dex 工具描述改「结构/引用索引 validate（不查指令内引用与注解语义）」。
- **宣称落差三项未修（明示）**：① write_file diff 为事后记录、掐头去尾且截断未明示，不是真 diff；② 断网重试不覆盖挂死型错误与普通聊天/MCP；③ 非流式超时仍被 JS 看门狗约 90 秒封顶（Java 侧改长未生效）。排后续版本。
- 未真机验证：su 杀树、logcat 截断、闸门真机时序。

## 功能（v2.8.2：CI 签名不冒充 + 保存/MCP 小修）
- GitHub Actions 钉 ubuntu-24.04 + setup-java@v4（temurin 17，JAVA_HOME 用其输出）；构建/测试分步，测试失败仍上传 artifact（upload-artifact `if: always()`，无产物则报错）；sdkmanager 输出不再丢弃。
- CI 签名：无 `release.keystore` 时支持 Secrets 注入正式签名（见下「CI 签名」）；未配置则临时钥匙签名 + 大字警告 + 产物名标记 `CI-temp-signed-NOT-upgradeable`，不能覆盖升级正式版，绝不冒充。本地有 keystore 行为不变。
- 保存代次：`editSaving` 只由自己那一代保存回调清除，切文件（openFile）/切工作区都作废旧保存代次，旧回调不碰新编辑器、保存按钮不卡「保存中」。
- MCP 坏配置（缺 name/url、非 http(s)、类型错）过滤干净，不进列表与工具索引。
- 快照 begin 失败中止任务、不调模型、系统提示不宣称可回滚（已有，补测试）；Agent 运行中手工回滚/清理快照 JS 设防（已有，补测试）。
- 未真机验证：本版桌面 Node 测试 + 本地打包签名校验；CI 临时/secret 签名路径本地模拟验证，GitHub Actions 实跑未验。

## 功能（v2.8.1：小修复）
- 线程池中断标志清理、split 未合并验证提示、快照登记失败报错；tool_call id 去重、MCP 配置过滤坏项、解包/保存状态清理防卡死。

## 功能（v2.8.0：diff 显示/前端拆分/虚拟渲染/Actions）
- write_file 成功后显示可展开 diff（每侧最多100行，事后记录）；断网类错误自动重试；界面按钮加大、圆角统一（小调）。
- 前端源码拆到 app/web/（index.tpl.html/style.css/core.js/agent.js/chat.js），构建时 tools/assemble.py 拼回 app/assets/index.html；改前端改 app/web/，直接改 index.html 会被覆盖。
- 长聊天虚拟渲染只渲染可见部分；前台服务闪退修复；新增 GitHub Actions 自动编译（.github/workflows/build.yml）。
- 未做：Agent 流式输出、MainActivity 拆分、解包/搜索/打包提速、界面重做。真机待验：diff 显示、长聊天滚动、前台保活。

## 功能（v2.7.3：旧按钮/旋转/返回键/超时/前台保活/Split 安装）
- 聊天追加不重建旧按钮；旋转/深色不重建、返回键转后台、长任务前台服务保活；非流式超时 Java 侧可调，但 JS 看门狗仍约 90 秒封顶（v2.8.4 仍未修，旧文案「不再固定90秒」已更正）。
- Split 重签后 install-multiple、暂存 /data/local/tmp（base 用内置密钥重签覆盖自定义签名，签名不同需卸载重装数据清空；改 versionCode 的 split 拒绝）。
- 版本号快捷打包只响应明确指令；429/5xx 重试、截断提示、删重名死代码。真机重点：split 安装、前台保活与旋转。

## 功能（v2.7.2：Agent 不卡死 + 停止竞态 + 接线 + 验证层最小版）
> ⚠️ 真机门未过：本版只在桌面（Node 桩 + Java 桌面逻辑测试 + 打包签名校验）验证，未装真机、未连真实模型/MCP。真机全流程、停止压力、su 杀进程树、系统解析（getPackageArchiveInfo）等见交付清单，装机后需逐项实测，不要当真机已可用。

- 第0步 基线：备份 v2.7.1 源码并建可复跑测试（tests_v272），基线 8/8、step1 新验收基线仅 5/21（复现卡死）。
- 第1步 Agent 不卡死：畸形 tool_calls 逐个校验净化（无 function/缺 name/arguments 非法 JSON 或非对象等跳过不执行、ERROR 回模型；tool_calls 非数组回模型重发）；chain/loop/模型 HTTP/快照链抛错均 catch 收尾；stopAgent 无在途直接收尾、有在途等 Java 确认不假停止；MCP 拒绝/超时/工具表含 null 均有守卫回传。
- 第2步 停止竞态闭环：cancelCall 锁内复查（CallGate，取消与启动同一把锁决胜、不复活、回调只发一次）；active 快照 owner/代次/票据令牌，迟到 begin 不覆盖新 active；进程树未确认终止登记存活 pid 并设闸门（下一任务排队/终端拒绝，确认全灭才解除，未确认明示不写已终止）；Agent 运行中手工回滚/清理拦截；并发解包同工作区串行锁、快速切换取消旧解包。
- 第3步 接线最后一公里：Manifest warnings 全链路到达界面/Agent（文本「警告:」行 + JSON warnings 去重）；dex_search 命中带 [defined]/[referenced] 标注与计数；arsc/dex 未命中子串提示接线；splits 文件打开走 openWorkspaceSplits、报告渲染 splitsSource/manifestSplit、合并按钮可点、.merged 复核不假 OK（降 PARTIAL 并移除失效标记）；packVersion 独立 versionCode 输入（留空不改 code、不拼 code、倒退给可操作改法）；JS crashExtract 同步时间下限+包名精确 token；launch 未检出/旧 pid 降 PARTIAL；降级报告明示未分析；insertChat 暂停态顺序、保存代次防双存、解包失败恢复原工作区、captured.txt 损坏不误删快照。
- 第4步 验证层最小版（新增 Verify.java，纳入构建与上传集）：manifestEdit/arscReplace/dexReplace/pack/install/launch/snapshotBegin 失败返回结构化四档 `{status: verified|unverified|partial|failed, statusLabel, message, checks[], warnings[]}`，档位不靠文本前缀，旧格式无 status 一律不报已验证，UI 与 Agent 同显档位+验证项；改 Manifest 落盘前复读比对目标值 + 临时 zip 交系统 getPackageArchiveInfo 比对（系统无结果降 unverified，不冒充）；arsc 落盘复读整串计数比对；dex 替换完整 validate、落盘复读再校验、原无效不假 OK；打包产物验 Manifest 复读/系统解析/ApkVerifier 签名与证书指纹/zip 对齐（STORED .so 4096、resources.arsc 4 字节），不一致报 failed 且不设可安装路径；安装后自动启动探活（新 pid 存活≥3 秒+无新崩溃段才 verified）；快照 begin 失败中止任务、不调模型、不冒充可回滚。
- 明确不修（本版）：多 dex pending 内存占用、listDir 哈希成本、快照捕获成本、http 无重试/流式重定向处理、testAi 只看 2xx；dex 方法补丁/xref/字符串池重建排 v2.8（arsc/dex 仍仅等长替换）。
- 测试：tests_v272/run_all.sh 全跑（JS + 进程树模拟 + javac 7 个 Java + Java 桌面逻辑），结果见交付说明；桌面测试不等于真机验证。

## 功能（v2.7.1：v2.7 复核小修）
- 修快照阶段停止双 Agent、取消等 Java 确认、loadMore 双击写坏、特殊文件名回滚、splits 报告/.merged 假成功、图标删文件写坏 arsc、logcat 重连断流、多 dex 预检门控、证书指纹/arsc 总数接线、整串匹配明示、link 偏移、桥层类型校验、openProject 重新分析、用户删文件不恢复、packVersion 校验、上下文压缩 tool_calls；顺手 dex 标识符 force 入口（合法性仍校验）、versionCodeMajor 桥、hex 翻页/Agent hex、http 超时设置。
- 限制：arsc/dex 仅等长替换；split 不合并 arsc/dex 且 Manifest split 属性未清时报 PARTIAL；图标 vector/anydpi-only 如实报未换。

## 功能（v2.7：修假成功与丢数据（复核报告 P0/P1/P2））
- Agent 工具全部后台线程执行，界面可滚动/切换；Agent 可停止（取消 HTTP 与工具进程），单工具超时可调、超时回传已输出部分。
- Manifest 结构化编辑：versionName 任意长度、versionCode、应用名、权限增删、组件 exported；resources.arsc 字符串浏览/搜索/等长替换；Dex 字符串等长替换并修复 checksum/SHA-1；图标替换各密度。
- 打包安装闭环：install_apk/launch_app/force_stop 工具，打包卡片安装/安装并启动/分享，失败自动附 logcat 崩溃段；产物不覆盖、失败报阶段、支持自定义 keystore。
- 任务前增量快照、变更列表、逐文件/整任务回滚。
- Agent 带历史上下文、截断注明、read_file 分段；Dex 解析边界检查/MUTF-8/类方法上下文；split 清单与分目录解包、合并选项；报告证书 SHA-256/组件名单/权限分级/导出 Markdown。
- MCP tools/list 展示且 Agent 可调用；hex 查看/图片预览/文件排序与修改标记/正则搜索；终端多行与历史、logcat 实时；会话自动保存恢复、工作区改名/删除/占用、模型测试连接。

## 功能（v2.5：新图标）
- 图标换为深蓝紫渐变圆角底 + 白色 APK 文件卡 + 绿色安卓小标 + 青色代码尖括号；含五档 mipmap、圆形图标与自适应图标（前景 80% 缩放保 APK 字样在安全区）。

## 功能（v2.4：Agent 工具默认开启 + pack_apk 打包工具）

- Agent 工具模式默认开启（对话页开关可关，状态持久化）；系统提示明确 AI 运行在手机工坊内、可直接读写工作区/跑命令/打包，禁止只给脚本。
- 新增 Agent 工具 `pack_apk`（重打包+测试签名到工作区 `out/`，回报路径大小）与 `copy_file`/`move_file`/`delete_file`。

## 功能（v2.3：分享 APK 到工坊直接打开分析）
- 在文件管理器/微信等把 APK 分享到「APK AI 工坊」，或用工坊打开 .apk 文件，自动导入、建工作区、设为分析目标并回对话页；多个分享先打开第一个；非 APK 会拒绝并提示

## 功能（v2.2：对话页顶部可选分析应用）
- 对话页目标栏：选择/切换/清除分析应用，弹窗内可选已安装应用、已有工作区、文件管理器 APK 或路径，选中回对话页并显示应用名/包名，Agent 与普通聊天上下文默认针对该应用

## 功能（v2.1：Agent 默认直接执行，不弹窗确认；我的→Agent 执行可开回确认）

## 功能（v2.0 界面大改）
- 对话 Agent 首页：流式/思考折叠/停止插入排队/附件上下文/语音入口/Agent 工具模式
- 底部导航 对话/应用/工具箱/终端/我的，抽屉会话与最近工作区
- 工具箱：工作区文件、分析报告、Dex 搜索、日志、打包、插件模板、MCP 配置测试、性能、浏览器
- 实验页预留 LSPosed 注入/沙箱等架构级功能（未实现，已注明）

## 历史功能
- 系统文件管理器选 APK / 选已安装应用 / 输入路径，自动建工作区解包
- 文件树浏览、文本文件编辑保存
- 分析报告：包名、版本、权限、组件、签名、dex、native 库、框架与加固识别
- AI 聊天：带分析报告和当前文件上下文（自备 OpenAI 兼容接口，Key 只存本机）
- logcat 查看，一键发给 AI 分析
- 打包闭环：改版本号 → 重打包 → 测试签名 → 输出到 APK工坊/output/
- v0.7：root 逐路径实测 uid=0 并给出 Magisk 授权引导；打包流式压缩防大包内存溢出，
  resources.arsc 与 .so 不压缩并对齐（.so 页对齐）；找不到 versionName 时报错不写回；
  工作区跟随存储位置回退；源 APK 变化时提示确认后再重新解包
- v0.8–v1.0：分析报告加敏感权限/ABI/最大文件；加固与框架识别扩充（易盾/百度/阿里/
  娜迦/PairIP/DexGuard、React Native/Xamarin/Cocos）；编辑器查找/换行/字号/未保存提醒；
  AI 多轮上下文与失败提示；logcat 关键词与错误过滤、复制；打包前工作区预检与版本号校验；
  全局错误提示；搜索防抖与列表截断；浅色/深色主题；页内使用说明

## 安全边界（按当前默认行为如实写，个人 root 自用）
- 原包不覆盖，修改在工作区副本上进行。
- Agent 默认直接执行：run_command/write_file（含 root 命令）默认不弹窗确认，
  「执行前确认」开关在「我的→Agent 执行」，默认关、可开回。不是白名单模式，
  AI 给出的 shell 会被实际执行，只在自己可信的接口/提示词下使用。
- write_file/replace_text 落盘前展开真 diff 预览；「执行前确认」开启时预览后确认、拒绝不落盘，成败回写同一 diff 标签；旧文件不可读时明示不可比。
- API Key 存本机应用私有存储，不进源码仓库与发布包；Android 备份/换机迁移
  是否携带未真机验证，不要当已隔离。
- `app/assets/debug.p12` 是随包分发的测试签名钥匙（重打包测试签名用），
  不是正式签名钥匙；正式 `release.keystore` 绝不入库、绝不随包分发。
- `libs/apksig.jar` 是历史下载失败的 404 HTML，未被构建引用，构建时会警告；
  应删除该文件并 `git rm --cached libs/apksig.jar`（.gitignore 已加，
  但已跟踪文件不会自动取消跟踪）。

## 构建
工具链钉版：JDK 17、Android SDK build-tools 35.0.0、android-34 平台（BT34 的 d8 处理 libxposed-service 会 NPE，勿降版；本地无 BT35 走 GitHub Actions），
build.sh 逐项校验版本，不符直接失败。路径用环境变量指定
（`TOOLS` / `JAVA_HOME` / `BT` / `ANDROID_JAR`），或把工具链放工程内
`toolchain/`（jdk + android-sdk 布局）；都没设时借用别工程
`~/workspace/kaiadan_apk/tools` 并大字警告。
版本在 build.sh 顶部（当前 4.1.1 / versionCode 62；v4.0/code 60 为架构整理、随 v4.1.0/code 61 一并发布），界面
`app/web/core.js` 的 `APP_VERSION` 必须同步，不一致拒绝构建。
`VERSION_NAME`/`VERSION_CODE` 可用环境变量覆盖但会校验格式（防路径穿越）；
同版产物已存在时拒绝覆盖，重打同版显式 `ALLOW_OVERWRITE=1 bash build.sh`。
签后断言（verify/证书指纹/结构/对齐/包名版本）全部通过才落盘到 `output/`。
首次构建（本地无 keystore、非 CI）会自动生成 release.keystore
（请妥善保管，勿提交到仓库，已在 .gitignore）；新钥匙指纹与 build.sh
钉死值不同，须按构建输出把 `EXPECTED_CERT_SHA256` 改为新指纹，
否则下次构建被指纹闸门拦下（换正式钥匙后旧版不能覆盖升级）。
测试：`bash tests_v272/run_all.sh`（先拼前端；夹具固定为当版
`output/` 产物或 `FIXTURE_APK=<路径>`；Java 工具链缺失直接 FAIL，不 SKIP）。

## CI 签名（GitHub Actions）
仓库里没有、也绝不能提交 `release.keystore`。CI 构建（`.github/workflows/build.yml`）签名分三种：

1. **正式签名（可覆盖升级）**：在 GitHub 仓库 Settings → Secrets and variables → Actions 配置：
   - `RELEASE_KEYSTORE_B64`（必填）：正式 `release.keystore` 的 base64。本机生成：`base64 -w0 release.keystore`（macOS：`base64 -i release.keystore`），把输出整段粘进 secret，不要发到聊天/issue，不要提交仓库。
   - `RELEASE_KS_PASS`（必填）：keystore 密码。
   - `RELEASE_KEY_PASS`（可选）：key 密码，缺省同 `RELEASE_KS_PASS`。
   - `RELEASE_ALIAS`（可选）：key 别名，缺省 `apkstudio`。
   `build.sh` 把 B64 解码到临时文件（600 权限）签名、用完即删，解码后立即 unset B64、签后 unset 密码，密码走环境变量不进命令行；workflow 里 secret 只注入构建步骤。只配一部分（如有密码没 B64）构建直接失败，不静默降级。签后校验证书 SHA-256 指纹与 build.sh 钉死值逐字相等，secret 配错钥匙直接失败、产物不落盘。
2. **临时签名（未配置 Secrets 时）**：CI 环境（`CI=true` 或 `GITHUB_ACTIONS=true`）且无 secret 注入时生成一次性临时钥匙，日志大字警告 + `::warning::` + Step Summary 标注，产物名带 `CI-temp-signed-NOT-upgradeable`，不与钉死指纹比对。证书与正式版不同，**不能覆盖升级**已装正式版（卸载重装会清空数据），只用于验证构建或全新安装试用，不要当正式包分发。
3. **本地构建**：有 `release.keystore` 时正式签名且校验证书指纹钉死值；没有则首次生成新 keystore（新证书，与旧正式版不同则不能覆盖升级，须按构建输出更新钉死指纹）。

## 说明
测试签名与原版签名不同，安装重打包产物前需先卸载原版；
带签名校验的应用重打包后可能异常。

## v1.1
- 聊天流式回复（SSE）；接口返回 reasoning/thinking 时折叠展示思考过程，不返回时只显示发送/等待/已收字数/耗时状态，不伪造思考。
- 回复中可停止、插入新要求并继续（停当前后带新要求续答，保留已答部分进上下文）、或排队发送（完成后自动发，可取消排队）。
- 接口不支持流式时自动改非流式重试一次。

## v3.0.0 自我迭代 10 轮（基于 v2.9.1）
1. verify_apk LSPosed 模块完整性断言（xposed_init/Manifest/dex 入口），模块坏不再假绿。
2. LSPosed 启停/删除先重读配置按 id 操作，旧列表不覆盖别处改动。
3. dex validate 指令流解码+指令内引用索引校验（string/type/field/method/proto/call_site/method_handle）。
4. split 子目录 .replace-bak 崩溃恢复、暂存残留清理。
5. HTTP 超时上限 90→600 秒；普通聊天非流式 429/5xx/断网自动重试 2 次。
6. CI 禁止 ALLOW_* 放行口、workflow 20 分钟超时。
7. MCP 429 自动重试（5xx/断网可能已执行不自动重发防副作用重复）。
8. write_file 真行级 LCS diff（大变更段降级明示）。
9. 新增 v300 回归测试（JS 87 项）。
10. 版本 v3.0.0/code42，文档与发布收口。
未验证真机：LSPosed 注入、su 杀树、保活旋转、MCP/模型重试真机时序。
