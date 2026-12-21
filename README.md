# APK AI 工坊

在已 root 的安卓手机上运行的 APK 分析与修改工具：文件管理器 + 工作区形态，
选定一个 APK 后解包浏览、编辑文件、生成分析报告（含加固识别），
接入自有 AI 接口聊天辅助分析，并可本地重打包、测试签名。

## v3.3.0（versionCode 48：合并另一 AI 的项目记忆+精确补丁，保留任务引擎）
- 合并来源：另一 AI 基于 v3.1.3 的 v3.2.0（项目记忆+持久计划）与 v3.3.0（replace_text）；与我们 v3.2.0 任务引擎三方合并，备份 backup_v320_baseline。版本号暂定 3.3.0/code48，后续还会升。
- 项目长期记忆：按工作区路径隔离存本机 localStorage（单项目 8000 字），对话页可编辑，系统提示自动注入；AI 工具 project_memory_read/write（write 支持 mode=append 合并写防覆盖丢旧事实，疑似密钥/口令硬拒绝）。仅存本机、清数据可能丢失，工作区改名后按路径失联（已知限制）。
- 持久化任务计划：todo_write 同时驱动任务引擎结构化计划与按工作区持久化的可勾选计划（同名保留完成状态，结构化 {title,...} 取 title）。
- replace_text 精确补丁：expected_old 命中次数须与 expected_count（默认1）一致才写；Java 桥同工作区锁内读/匹配/快照捕获/原子写，拒符号链接/二进制，文件≤4MB、旧文本≤1MB、替换≤4MB、结果≤8M 字符，成功回 [状态: verified]+SHA-256，失败不写。纳入执行确认与桥互斥（BRIDGE_MUTATING）。文本级补丁，不是 AST/JADX/Apktool，Smali/Java 可视化编辑仍未落地，不宣称。
- 未验证真机：记忆 UI/注入、计划勾选、replace_text 真机落盘与编辑器过期提示，须真机确认。

## v3.2.0（versionCode 47：任务引擎第一轮）
- 审计+设计+逐文件清单见 V32_审计与设计.md（基线实际 v3.1.3）。
- 新增 app/web/task.js 任务引擎：结构化计划（默认快照→规划→执行→验证→报告，todo_write 可传 {title,dependsOn,tool,risk,verify}）、任务状态持久化（current+最近20条历史）、任务卡进度条与步骤状态、暂停（模型/工具边界生效）/继续/取消（走既有停止确认闸门）、任务前快照记录、工具结果统一格式 {success,operation,status,message,validation,durationMs}、失败/取消保留现场进历史、重启中断标 interrupted 不自动重跑、完成报告卡。
- 未集成 JADX/Apktool/Smali 编辑（v3.3 评估，不虚构）；项目记忆 .ai/、多 Agent 未做。
- 未验证真机：任务卡观感、暂停/继续真机时序、重启恢复提示，须真机确认。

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
- write_file 的 diff 是执行后的记录（掐头去尾、每侧截断 100 行），
  不是执行前预览确认；旧文件不可读时明示不可比。
- API Key 存本机应用私有存储，不进源码仓库与发布包；Android 备份/换机迁移
  是否携带未真机验证，不要当已隔离。
- `app/assets/debug.p12` 是随包分发的测试签名钥匙（重打包测试签名用），
  不是正式签名钥匙；正式 `release.keystore` 绝不入库、绝不随包分发。
- `libs/apksig.jar` 是历史下载失败的 404 HTML，未被构建引用，构建时会警告；
  应删除该文件并 `git rm --cached libs/apksig.jar`（.gitignore 已加，
  但已跟踪文件不会自动取消跟踪）。

## 构建
工具链钉版：JDK 17、Android SDK build-tools 34.0.0、android-34 平台，
build.sh 逐项校验版本，不符直接失败。路径用环境变量指定
（`TOOLS` / `JAVA_HOME` / `BT` / `ANDROID_JAR`），或把工具链放工程内
`toolchain/`（jdk + android-sdk 布局）；都没设时借用别工程
`~/workspace/kaiadan_apk/tools` 并大字警告。
版本在 build.sh 顶部（当前 3.1.3 / versionCode 46），界面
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

## v3.5.0
合并对方 v3.3.0（项目记忆+replace_text）与本方任务引擎；新增自主闭环/多角色串行分工/APK对比/测试脚本/性能诚实标注（app/web/loop.js，模式A提示词闭环）。JADX/Apktool/smali 未真集成，明示替代；UI自动化与目标性能无桥未做。
