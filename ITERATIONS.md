## v2.8.1（versionCode 35）
- 小修复：中断标志清理、split 未合并提示、快照登记失败报错、tool_call id 去重、MCP 坏配置过滤、解包/保存状态 finally 清理。

## v2.8.0（versionCode 34）
- write_file diff 显示、断网重试；界面小调；前端拆 app/web/ 构建拼 index.html（改 web/ 勿改 index）；长聊天虚拟渲染；前台服务闪退修复；GitHub Actions 自动编译。
- 未做：流式输出、MainActivity 拆分、提速、界面重做。

## v2.7.3（versionCode 33）
- 旧按钮失效、旋转中断、返回键误退出、90秒超时修复；前台服务保活；Split 重签 install-multiple+暂存 /data/local/tmp；版本号快捷指令收紧；429/5xx 重试、截断提示、删死代码。
- 真机待验：split 安装（base 内置密钥重签）、前台保活/旋转长任务。

## v2.7.2（versionCode 32）
> ⚠️ 真机门未过：桌面验证通过（tests_v272 全跑 + 打包签名校验），未装真机。真机清单见交付说明，装机实测前不要当真机已可用。

- 第0步 备份 v2.7.1 基线（backup_v271_baseline，31 个源文件+哈希清单）+ 新建可复跑测试 tests_v272（Node vm 桩跑 index.html 真逻辑 + javac）；基线 8/8，step1 新验收基线 5/21 复现卡死。
- 第1步 Agent 不卡死：畸形 tool_calls 校验净化不执行、ERROR 回模型，非数组回模型重发；chain/loop/HTTP/快照抛错 catch 收尾；stopAgent 无在途直收、有在途等确认；MCP 拒绝/超时/null 工具守卫。验收 29/29。
- 第2步 停止竞态闭环：CallGate 锁内决胜、active 快照 owner/代次/票据、未确认终止 pid 登记+闸门、运行中回滚/清理拦截、并发解包串行锁。验收 JS 34/34+进程树 1/1+javac+Java 8/8。
- 第3步 接线最后一公里：warnings 到达用户、dex defined/referenced 标注、arsc/dex 子串提示、splits 打开/报告/合并复核、packVersion 独立 code、crashExtract 同步、launch 降 PARTIAL、降级报告明示、insertChat 顺序、保存代次、解包失败恢复、captured 损坏不误删。验收 60/60。
- 第4步 验证层最小版：新增 Verify.java（纳入 build.sh 的 find *.java 构建与上传集）；结构化四档 verified/unverified/partial/failed，旧格式不报已验证；Manifest 复读+系统 getPackageArchiveInfo 比对、arsc 复读计数、dex 完整 validate、打包产物 Manifest/系统解析/签名指纹/对齐复检、安装后探活、快照 begin 失败中止。验收 72/72。
- 第5步 真机门：本地无法做，未过，明示交付清单（exported/label 系统识别优先、全流程、停止压力、su 杀树、logcat -T、JKS/BKS、对齐、dex 排序表现等）。
- 第6步 打包发布准备：版本号 2.7.2/code32（build.sh+APP_VERSION+README/ITERATIONS 同步）、原签名打包、VERIFY 与同证书核对、私人标识扫源码+APK 解包、干净上传集 gh_v272（含 Verify.java 共 7 个 Java）。
- 明确不修：多 dex pending 内存、listDir 哈希、快照成本、http 无重试/流式重定向、testAi 只看 2xx；dex 方法补丁/xref/字符串池重建排 v2.8。

## v2.7.1
- 按 v2.7 复核「还差什么」清单： 一行级全修 + 必须修全修，v2.8 项顺手做 dex 标识符 force 入口/versionCodeMajor 桥/hex 翻页与 Agent hex/http 超时设置；dex 方法补丁、arsc 任意长度、split 完整合并仍排 v2.8。
- 验证见交付报告；真机未验证（exported 排序识别、su 杀树、MCP 实连、logcat -T、BKS/JKS、图标桌面）。

## v2.7
- 修假成功与丢数据，不加新功能（dex 方法补丁/arsc 任意长度排 v2.8）：编辑器部分加载/预览禁保存、dex 替换排序与标识符预检多 dex 原子、Dex 搜索切 DexTools 逐 dex、快照 shell 捕获/active 清除/meta 完整性、Agent 停止并发竞态与进程组杀树、MCP session headers、launch 存活判定、Manifest 引用不写坏；P1/P2 大部分修复（权限口径、启动器 label、属性排序、快照特殊文件名、打包不覆盖残产物、split 冲突报告、上下文压缩、会话防串、图标/logcat 等）。
- 验证：模块桌面测试 149 项、JS 语法/id、打包签名同证书；真机未验证。

## v2.6
主题：Agent 不卡死 + 改包能力补齐 + 打包安装闭环。
- P0：异步桥 callAsync/cancelCall，Agent 停止、工具耗时显示、超时可调回传部分输出；Axml 结构化编辑（任意长度 versionName/label、权限增删、exported）、Arsc 字符串、DexTools 等长替换修校验、图标替换；install/launch/force_stop + 打包卡片按钮 + 失败崩溃段；Snapshot 增量快照/变更/回滚。
- P1：Agent 历史上下文/截断注明/read_file 分段；Dex 边界/MUTF-8/类上下文/字符串引用扫描；split 清单/分目录/合并；报告 SHA-256/组件/权限分级/导出 MD；产物唯一命名/失败阶段/自定义 keystore；MCP tools/list + Agent 调用。
- P2：hex/图片预览/排序/修改标记/正则搜索；终端多行历史/logcat 实时 PID 过滤；会话自动保存/工作区管理/模型测试；版本号单一来源、build.sh 工具链参数化。
- 未做/限制：arsc 修改仅等长；dex 替换仅编码等长；split 合并未自动清 Manifest split 属性、资源 id 冲突以 base 为准；shell 命令直接改的文件若未被工具捕获，快照回滚会明确报无法恢复；大 dex 仍整份读入（解析有边界检查）。

## v2.5
图标按用户提供的图形式更换：裁内层圆角方块生成五档 mipmap（48/72/96/144/192）、圆形 ic_launcher_round、自适应图标（anydpi-v26，前景 80% 缩放保 APK 字样不被遮罩裁掉）；Manifest 加 icon/roundIcon。

## v2.4
Agent 工具默认开启并持久化；系统提示硬性规则（运行在手机工坊内、必须实际调用工具、禁止声称不能写入/只给脚本，自定义提示词也追加）；新增 pack_apk（打包到工作区 out/ 回报路径大小，Packer 排除 out/）与 copy/move/delete 文件工具；tool_choice=auto。

## v2.3
- 分享接收：Manifest 注册 SEND/SEND_MULTIPLE/VIEW（APK MIME + .apk 后缀兜底 + octet-stream 分享），分享或打开 APK 自动流式导入、校验 AndroidManifest、建工作区、设为分析目标回对话页；singleTop + onNewIntent，页面未加载完回调排队不丢；文件名净化、同名加时间戳、非 APK 拒绝。

## v2.2
- 对话页新增分析目标栏与「选择应用」弹窗：已安装应用（可搜索）/已有工作区/文件管理器选 APK/输入路径，选中设为当前目标并回对话页显示名称与包名，可切换、清除；Agent 与普通聊天系统上下文带当前目标。

## v2.1
- Agent run_command/write_file 默认直接执行不弹窗（root 同样）；新增「执行前确认」开关默认关，可开回。
- Agent 步数上限默认 50（我的→Agent 执行可调），到上限给「继续执行」按钮。
- 修 Dex 搜索路径报错：从工作区列表打开时 current.path 为空，现回退工作区目录，Java 侧支持 APK/.dex 文件/工作区目录三种路径。

# 迭代记录 v0.8 → v1.0（2026-12-21）

每轮一个主题，改完构建+签名验证通过才进下一轮；只发布最终版 v1.0。

- v0.8 分析增强：敏感权限清单、native ABI、最大文件 Top10、解包后大小
- v0.9 加固/框架扩充：易盾/百度/阿里聚安全/娜迦/PairIP/DexGuard，React Native/Xamarin/Cocos；修复加固 .so 不计入 native 库数
- v0.10 编辑体验：文件内查找（报行号）、换行开关、字号增减、未保存标记与关闭确认、行数显示
- v0.11 AI 上下文：多轮历史（最近 10 条）、清空对话、上下文构成提示、请求失败显示 HTTP 状态
- v0.12 logcat：关键词过滤、只看错误、复制日志、抓取行数 1000→2000
- v0.13 打包健壮：打包前预检工作区/AndroidManifest/dex、版本号字符与同长度校验、回报产物大小
- v0.14 错误提示：全局 JS 异常提示、分析失败原因、切换文件未保存确认、保存异常兜底
- v0.15 性能：应用搜索 150ms 防抖、应用/文件列表截断并提示总数
- v0.16 界面：浅色/深色主题切换并记忆
- v1.0 说明完善：页内用法与安全边界、README 更新

未验证：真机 root 探测、真机打包安装、各新功能真机交互（需真机确认）。

- v1.1 聊天优化：流式 SSE 回复、思考过程折叠展示（reasoning_content/reasoning/thinking/<think>，无思考字段只显示真实请求状态）、停止/插入并继续/排队发送、不支持流式自动非流式兜底

## v1.5（借鉴成品工具功能，原创实现）
Agent 工具调用、Dex 搜索、工作区全文搜索与文件操作、终端、设备信息与应用操作、脚本插件模板、技能预设、自定义提示词、多模型配置、会话保存/导出。

## v2.0（界面大改，参考成品工具的组织方式，原创实现）
对话 Agent 为首页核心（欢迎区/建议 chips/技能/Agent 开关/todo/思考折叠/附件上下文/语音入口/停止插入排队），
底部导航 对话/应用/工具箱/终端/我的，抽屉放会话与最近工作区；
工作区文件/分析/Dex/日志/打包/插件模板作为工具箱辅助页保留全部旧功能；
新增 MCP 配置与 initialize 连通测试、性能页（电量/运行时间/内存/核心）、浏览器入口、主题色；
LSPosed 注入/界面检查/BSH 运行时/Ubuntu 沙箱/性能悬浮窗为架构级，实验页预留并注明未实现。
