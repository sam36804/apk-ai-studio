# v7.5.0 UI 改版、性能优化与缺陷修复报告

本报告由 AI agent（OpenHands）编写。基线是 main 的 `4c265f9`，245 个文件。分支是 `openhands/ui-perf-v750`。版本号没有改，没有用正式签名，没有发 Release。

没有真机。浏览器数据来自 Chromium 和模拟的 Java 桥，不代表手机上的绝对数值。

## 1. 结论

| 项目 | 结果 |
|---|---|
| 自带测试，root | 基线 1239 PASS / 0 FAIL，改后 1265 PASS / 0 FAIL |
| 自带测试，nobody | 基线 1239 PASS / 0 FAIL，改后 1265 PASS / 0 FAIL |
| 真编译 | 通过，33.9 秒（基线 33.8 秒）。临时签名，不能覆盖正式版 |
| 入口清单 | 18 页、290 个元素 ID、124 个桥方法、69 个工具，无一删除 |
| 缺陷 | 修复 20 项，其中 17 项在基线上动态复现过，3 项由读码确认 |

改后多出的 26 条 PASS 是本次新增的测试：前端 21 条，Java 5 条。

## 2. UI 改版

![改版前（上）与改版后（下）](compare-1.jpg)
![改版前（上）与改版后（下）](compare-2.jpg)
![深色](dark.jpg)

设计规则都在 `app/web/style.css` 开头定义：

- 颜色：中性底色加一个蓝紫强调色，去掉渐变。绿、橙、红只表示状态。
- 深浅色：默认跟随系统，手动选过之后以手动选择为准。系统状态栏和导航栏同步变色。
- 尺寸：间距为 4/8/12/16/24，圆角为 8/12/20 加胶囊形。
- 图标：导航、工具箱和文件列表改用同一套线宽的内联 SVG，不联网。
- 状态：主要列表的空、加载、错误态共用一个组件，高度固定。读取失败时带重试按钮。

运行日志和状态提示里仍保留 ⚠️、✅、❌ 等符号，因为它们表示结果。

### 各页改动与入口

| 页面 | 改动 | 入口 |
|---|---|---|
| 对话 chat | 顺序改为当前应用、双模式、最近任务、Agent 选项。对话开始后收起引导 | 底栏 |
| 应用 apps | 工作区和应用列表在卡片内滚动，修复按钮盖住文字和横向溢出 | 底栏 |
| 工具箱 tools | 分组卡片，每行 4 个 | 底栏 |
| 终端 term | 统一样式 | 底栏 |
| 我的 me | 统一表单样式 | 底栏 |
| MCP mcp | 总开关分关、开、异常、未运行四种外观 | 工具箱 |
| 插件中心 plugin | 仍按 App 图标分组，重排网格和详情 | 工具箱 |
| 工作区文件 files | 增量列表，编辑器配色统一 | 工具箱 |
| 抓包 capture | 候选域名改为增量列表 | 工具箱 |
| 性能 perf | 设备信息改为进入本页时读取 | 工具箱 |
| diagnose、task、analysis、test、recorder、centers、browser、exp | 只统一样式，结构不变 | 工具箱 |

### 事件对照

元素 ID 没有改名。新增 `recentTasks` 和图标用的 `i-*`。以下事件写法有变化：

| 原写法 | 新写法 |
|---|---|
| `oninput=renderLog()` | `debounced('log',renderLog)` |
| `oninput=lsposedRender()` | `debounced('lp',lsposedRender)` |
| `oninput=smaliEditorSync()` | `debounced('smali',smaliEditorSync,200)` |
| `onscroll=syncEditorGutter()` | `syncEditorScroll()` |
| 列表行内联的 `openApp(i)`、`pickerApp(i)` | 创建行时绑定，仍调用同名函数 |

## 3. 性能

测量条件：412×915 视口，CPU 降速 4 倍，800 个应用。新旧版本交替各跑 3 轮，表中取中位数。抓包候选一行单独测，每版 1 轮，取 5 次渲染的中位数。

| 项目 | 改前 | 改后 | 改法 |
|---|---|---|---|
| 2MB 文件「加载全部」 | 52.9 秒 | 3.7 秒 | 分段先进内存，最后只写一次编辑器 |
| 同上，JS 堆峰值 | 17.6 MB | 12.8 MB | 同上 |
| 1500 条抓包候选渲染 | 576 ms，10500 个节点 | 19 ms，321 个节点 | 增量渲染 |
| 文件列表渲染 | 167 ms，首屏 500 行 | 28 ms，首屏 40 行 | 增量渲染 |
| 应用列表渲染 | 24.8 ms，首屏 100 行 | 10.1 ms，首屏 40 行 | 增量渲染，页面不可见时不渲染 |
| 应用列表能滚到的行数 | 100 / 800 | 800 / 800 | 同上 |
| 打开应用选择器 | 39.9 ms | 23.5 ms | 同上 |
| 日志过滤输入 7 个字符 | 606 ms | 147 ms | 防抖 150 ms |
| 插件搜索输入 7 个字符 | 340 ms，420 次图标桥调用 | 101 ms，30 次 | 防抖，每次渲染每个图标只查一次 |
| 启动后 DOM 节点 | 2123 | 1203 | 隐藏列表不提前渲染 |
| 启动 FCP | 200 ms | 172 ms | 同上 |
| 启动同步读取设备和存储信息 | 3 次 | 1 次 | 去重，延后到性能页 |
| MCP 空闲 10 分钟轮询 | 200 次 | 93 次 | 空闲约 2 分钟后，间隔从 3 秒降到 9 秒 |
| MCP 停止后 30 秒内请求 | 0 | 0 | 原本就是 0 |

### 没有改善或变差的项目

- `index.html` 从 782,025 字节增到 793,256 字节，脚本从 680,555 增到 691,358 字节。CSS 从 29,345 减到 23,247 字节。
- DCL 基本不变（325 → 320 ms），启动脚本耗时略增（35.9 → 37.9 ms）。
- 快速滚动应用列表时，139 帧里有 3 到 5 帧超过 32 ms，改前为 0。改前只渲染 100 行，改后边滚边加载到 800 行。
- 来回切页 40 轮后，堆增长从 49 KB 变为 72 KB，DOM 节点和监听器没有累积。
- MCP 降频后，10 分钟内的 TCP 连接从 1 条变为 54 条，因为间隔超过了连接保活时间。

### 未测

- 手机冷启动、手机帧率、耗电和整个应用的内存。
- jadx、dexkit、dex 索引、smali 和打包的耗时。这部分沿用现有的串行锁、缓存和 `:heavy` 进程，没有改动。

## 4. 缺陷修复

「复现」一栏：动态表示在基线上实际跑出了问题，读码表示只由代码确认。

| # | 级别 | 类型 | 原问题 | 修复位置 | 复现 |
|---|---|---|---|---|---|
| 1 | P0 | 丢数据 | 编辑器保存会把整份文件的 CRLF 改成 LF | core.js `restoreEol`，chat.js `saveFile` | 动态 |
| 2 | P0 | 丢数据 | 按路径导入超过 200KB 的抓包时丢条目，仍报成功 | chat.js `readWholeText` | 动态 |
| 3 | P0 | 丢数据 | 文本补丁遇到 GBK 等非 UTF-8 文件会损坏其他内容 | MainActivity `replaceText`，WorkspaceController `decodeUtf8Strict` | 读码 |
| 4 | P0 | 丢数据 | MCP 关后再开，新旧中继可能同时执行写工具 | McpRemoteRelay `HANDLER_EXEC` | 动态，并发峰值 2 |
| 5 | P0 | 丢数据 | Agent 运行中，远程可以切走工作区 | chat.js `workshop_select_workspace` | 动态 |
| 6 | P0 | 丢数据 | 编辑器有未保存内容时，远程切换会直接丢掉 | 同上 | 动态 |
| 7 | P1 | 丢数据 | 后台刷新清空未保存的项目记忆草稿 | core.js `loadProjectMemoryUi` | 动态 |
| 8 | P1 | 丢数据 | 保存第 21 个会话时静默删掉最旧的一个 | chat.js `saveSession` | 动态 |
| 9 | P1 | 丢数据 | 删除会话、删除模型配置（含 Key）没有确认 | chat.js `delSession`、`delProfile` | 动态 |
| 10 | P1 | 假成功 | smali 回贴返回结构化失败时仍按成功处理 | chat.js `smaliPatchUi`、`smaliEditorPatchUi` | 动态 |
| 11 | P1 | 假成功 | 调用未知工具时没有标记 isError | chat.js `mcpToolIsError` | 动态 |
| 12 | P1 | 误判 | 文件正文含 `[exit=1]` 时，读取成功被标成错误 | 同上 | 动态 |
| 13 | P1 | 误判 | 大文件含 CRLF 时，保存误报「已被外部修改」 | core.js、chat.js 的 `editRaw`、`editBase` | 动态 |
| 14 | P1 | 误判 | MCP 连续轮询失败仍显示「轮询中」，进入页面时状态不刷新 | chat.js `mcpRemoteApplyUi`，core.js `switchPage` | 动态 |
| 15 | P1 | 误判 | 应用列表超过 200KB 被截断，当成完整列表 | chat.js `refreshAppsAsync` | 动态 |
| 16 | P1 | 误判 | 大目录被截断时没有提示 | chat.js `renderFiles` | 动态 |
| 17 | P1 | 误判 | 工作区列表读取失败显示成「暂无」 | chat.js `refreshProjectsAsync` | 动态 |
| 18 | P1 | 误判 | 应用列表在 Java 层读取失败时返回空或残缺列表，并缓存 5 分钟 | MainActivity `appsRaw`、`listApps` | 读码 |
| 19 | P1 | 误判 | 工作区搜索跳过大文件但不说明 | MainActivity `searchDir`、`searchDirEx` | 读码 |
| 20 | P1 | 误判 | 工具超时显示 300 秒，实际 60 秒；合并 split 的提示与实际能力不符 | chat.js `agentModeCfg`、`mergeSplitsUi` | 动态 |

另修了 3 处测试脚本问题：

- `V700PackMcpTest` 写死了夹具文件名。main 现有的 CI 就是因此失败的。
- `Dexlib2BackendTest` 在 `/tmp` 用固定文件名，换用户运行时会因权限失败。
- `V511JavaTest` 把 🎬 图标写进了断言。现在改为检查入口和标题，检查目的不变。

### 只记录、未修的外部攻击面

- `MainActivity` 对外导出，会接收其他应用的分享 Intent。
- `PluginConfigProvider` 对外导出，`query` 里没有找到调用方校验。代码注释称内容不含密钥。
- 应用允许明文 HTTP。

## 5. 双身份测试

应用里没有发现账号登录体系，所以按任务书用系统身份 root 和 nobody 测试，另外补测了手机 root 权限的两种状态。

| 步骤 | root | nobody |
|---|---|---|
| 复制源码到各自目录，以该用户运行 `tests_v272/run_all.sh` | 1265 PASS / 0 FAIL，126 秒 | 1265 PASS / 0 FAIL，124 秒 |

| 浏览器核心流程（模拟桥） | root 可用 | root 不可用 |
|---|---|---|
| 顶栏如实显示 root 状态 | 通过 | 通过 |
| 打开选择器并选中应用 | 通过 | 通过 |
| 18 页可打开，无横向溢出 | 通过 | 通过 |
| 插件按 App 分组，可进入详情 | 通过 | 通过 |
| MCP 开关：关、开、关 | 通过 | 通过 |
| 页面脚本错误 | 0 | 0 |

- 数据隔离：项目记忆草稿按工作区分开，已有自动测试。
- 版本差异：个人版和公开版的抓包脱敏说明不同，已有自动测试。
- 权限边界：su 被拒绝后各工具的真实表现没有测，需要真机。

## 6. 真机核对表

1. 用正式签名覆盖安装，确认原有数据还在。
2. 切换系统深浅色，确认页面、状态栏和导航栏一起变化。
3. 选应用、解包、改包、签名、安装走一遍。
4. 开关插件并重启目标应用，确认日志出现 BRIDGE_OK。
5. 开启 MCP，断网后确认显示「连接异常」，恢复网络后确认恢复。
6. MCP 空闲 2 分钟后发远程请求，确认延迟可以接受。
7. 编辑一个 CRLF 文件，保存后确认换行没变。
8. 拒绝 root 授权，确认各功能提示清楚。

## 7. 请你决定

1. MCP 空闲降频会让空闲后的第一条远程请求最多多等约 6 秒（默认 3 秒间隔时）。是否保留？
2. 新增了 4 处手动操作的确认：删会话、删模型配置、会话满 20 个、记忆被 AI 改过后再保存。Agent 执行流程没有加确认。是否保留？
3. 远程切换工作区在 Agent 运行中或有未保存内容时会被拒绝。是否符合你的用法？

## 8. 改动文件

- 前端：`app/web/` 下的 `style.css`、`index.tpl.html`、`core.js`、`chat.js`、`agent.js`，以及拼装产物 `app/assets/index.html`
- 资源：`app/res/values/styles.xml`、`app/res/values/app_colors.xml`、`app/res/values-night/styles.xml`、`app/res/values-night/app_colors.xml`
- Java：`MainActivity.java`、`McpRemote.java`、`McpRemoteRelay.java`、`WorkspaceController.java`
- 新增测试：`v750_ui_perf_test.js`、`v750_ui_inventory.json`、`V750UiPerfJavaTest.java`
- 修改测试：`run_all.sh`、`V511JavaTest.java`、`V700PackMcpTest.java`、`Dexlib2BackendTest.java`
- 文档：`docs/ui-perf-v750/` 下的本报告和 3 张截图
