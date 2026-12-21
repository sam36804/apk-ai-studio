# APK AI 工坊

在已 root 的安卓手机上运行的 APK 分析与修改工具：文件管理器 + 工作区形态，
选定一个 APK 后解包浏览、编辑文件、生成分析报告（含加固识别），
接入自有 AI 接口聊天辅助分析，并可本地重打包、测试签名。

## 功能（v2.8.1：小修复）
- 线程池中断标志清理、split 未合并验证提示、快照登记失败报错；tool_call id 去重、MCP 配置过滤坏项、解包/保存状态清理防卡死。

## 功能（v2.8.0：diff 显示/前端拆分/虚拟渲染/Actions）
- write_file 成功后显示可展开 diff（每侧最多100行，事后记录）；断网类错误自动重试；界面按钮加大、圆角统一（小调）。
- 前端源码拆到 app/web/（index.tpl.html/style.css/core.js/agent.js/chat.js），构建时 tools/assemble.py 拼回 app/assets/index.html；改前端改 app/web/，直接改 index.html 会被覆盖。
- 长聊天虚拟渲染只渲染可见部分；前台服务闪退修复；新增 GitHub Actions 自动编译（.github/workflows/build.yml）。
- 未做：Agent 流式输出、MainActivity 拆分、解包/搜索/打包提速、界面重做。真机待验：diff 显示、长聊天滚动、前台保活。

## 功能（v2.7.3：旧按钮/旋转/返回键/超时/前台保活/Split 安装）
- 聊天追加不重建旧按钮；旋转/深色不重建、返回键转后台、长任务前台服务保活；非流式超时不再固定90秒。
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

## 安全边界
- 原包不覆盖，修改在工作区副本上进行
- AI 修改文件先 diff 预览、用户确认后执行
- API Key 只存本机，不进备份
- root 命令走白名单，不执行 AI 给出的任意 shell

## 构建
需要 JDK、Android SDK build-tools 34 和 android-34 平台。
`build.sh` 中的工具链路径按本机环境修改后运行；
首次构建会自动生成 release.keystore（请妥善保管，勿提交到仓库）。

## 说明
测试签名与原版签名不同，安装重打包产物前需先卸载原版；
带签名校验的应用重打包后可能异常。

## v1.1
- 聊天流式回复（SSE）；接口返回 reasoning/thinking 时折叠展示思考过程，不返回时只显示发送/等待/已收字数/耗时状态，不伪造思考。
- 回复中可停止、插入新要求并继续（停当前后带新要求续答，保留已答部分进上下文）、或排队发送（完成后自动发，可取消排队）。
- 接口不支持流式时自动改非流式重试一次。
