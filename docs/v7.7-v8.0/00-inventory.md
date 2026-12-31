# v7.7—v8.0 开工前盘点报告

由 AI agent（OpenHands）编写。盘点对象是 `openhands/ui-perf-v750` 的 `e2e15f2`。盘点完成前没有改业务代码。

## 0. 与任务书不一致的地方

| 任务书 | 实际 | 处理 |
|---|---|---|
| 基线 v7.6.0 / 152 | `build.sh`、`core.js`、README 都是 v7.5.0 / 151，全仓搜不到 7.6.0 | 以当前分支为基线；versionCode 从 153 起，给 152 留空 |
| 已有数据库可复用 | 没有 SQLite 或 Room | v7.8 选型时处理 |
| Magpie 适配 | 没有 Magpie 专用代码，也没有 `/models` 查询 | v7.7 新增 |

## 1. 请求链路

| 入口 | 位置 | 模式 |
|---|---|---|
| 普通聊天 | `chat.js:1 sendChat` → `core.js:2465 __aiStream` | 流式，失败转 `core.js:2521 fallbackNonStream` |
| Agent 每步 | `agent.js:408` | `httpStreamTracked`，不支持流式时转 `httpPostTracked` |
| Planner / Reviewer | `agent.js:690 callRoleModel` | 同上 |
| 测试连接 | `chat.js:4132 testAi` | 非流式 |
| MCP | `chat.js:4204 mcpPost` | 非流式，与模型共用 `httpPost` 桥 |

- Java 传输：`MainActivity.httpPostStream`（2763）、`httpPost`（12517）、`httpCancel`（2753），使用 `HttpURLConnection`，无自管连接池。
- 配置：`apkstudio_ai`（地址、模型、Key）和 `apkstudio_profiles`，都在 WebView localStorage。
- 并发：`activeReq` 与 `agentRun` 互斥，同一时间最多一个聊天或 Agent 请求。
- 持久化：`apkstudio_pending_task` 存单个任务的断点，上限 16 万字；没有请求记录。

## 2. 任务、检查点和工具状态

- 断点：`core.js:152 persistCheckpoint`，每步覆盖写。中断时没有结果的工具由 `repairCheckpointPairing`（120）标为「结果未知」。
- 没有工具执行台账，恢复后无法判断写操作是否已经生效。
- `TaskStateMachine.java` 在生产代码中没有调用方。
- `ModifyTransaction.java` 只校验步骤文字，不执行文件事务。
- 任务中心的「暂停」「继续」调用 `pauseAgent`、`resumeAgent`，这两个函数不存在，按钮只会弹提示。
- `HeavyWorkerService` 有串行锁和超时，没有取消、进度和进程死亡检测。

## 3. 问题清单

「动态」表示在未改动的基线产物上跑出来的，「读码」表示只由代码确认。

| # | 风险 | 问题 | 位置 | 确认方式 |
|---|---|---|---|---|
| 1 | 高 | SSE 无数据超时后不重试，整个任务结束为「请求失败」 | `agent.js:466` 排除了 `timedOut` | 动态 |
| 2 | 高 | SSE 中途断流后不重试，任务结束（状态码已是 200，不满足重试条件） | 同上 | 动态 |
| 3 | 高 | 流在 `finish_reason` 之前结束，半截文字被当成最终答案，任务报完成 | `chat.js:2089 httpStreamTracked` | 动态 |
| 4 | 高 | 流在工具参数到达前结束，空参数按 `{}` 进入执行。必填参数校验能拦住一部分，无必填参数的工具拦不住 | `agent.js` tool_calls 净化段 | 动态 |
| 5 | 高 | 非流式的「HTTP 超时」是总时长，默认 90 秒，超过 90 秒的回答会被掐断 | `chat.js:2015` | 读码 |
| 6 | 高 | DNS、连接、TLS、首字节、空闲超时都只剩一段异常文字，无法分类 | `MainActivity` 两处 `catch` | 读码 |
| 7 | 高 | POST 可能被底层静默重发一次。JDK 上服务端实收 2 次；改固定长度发送后为 1 次 | `httpPost`、`httpPostStream` | 动态（JDK，Android 实现不同） |
| 8 | 中 | 不读 `Retry-After`；429 与 5xx 用同一退避，没有抖动 | `agent.js:464-472` | 读码 |
| 9 | 中 | 回调队列超过 1000 条时会丢弃流式数据块和 `cancelled` 终结回调 | `MainActivity.trimJsQueueLocked` | 读码 |
| 10 | 中 | Java 丢弃 SSE 空行，事件边界丢失 | `MainActivity:2832` | 读码 |
| 11 | 中 | API Key 明文存在 localStorage | `core.js:2032 saveAi` | 读码 |
| 12 | 低 | 界面和注释写「非流式 180 秒、流式 3600 秒」，代码正好相反 | `index.tpl.html:647` | 读码 |

1、2 与「长任务因模型请求超时中断」的反馈吻合，但没有用户现场日志，不能断定就是那几次中断的原因。v7.7 的诊断日志用来确认这一点。

CF 524 在基线上会重试并恢复。Cloudflare 文档（页面标注 2026-07-23 更新）给出的 Proxy Read Timeout 默认值是 125 秒，只有企业版能调高，客户端加长超时绕不过去。

## 4. 测试基线

| 项目 | 结果 |
|---|---|
| `build.sh`（CI 临时签名） | 通过，32.5 秒 |
| `tests_v272/run_all.sh` | 1265 PASS / 0 FAIL，122.6 秒 |
| 环境 | JDK 17、build-tools 35.0.0、android-34、Node 24（CI 为 Node 20） |
| Android 真机 | 没有。另有一台无硬件加速的 API 30 x86_64 模拟器，它不能替代真机，也不能加载 arm64 的 DexKit |
| 用户的 Magpie / CF Tunnel | 没有地址和凭证，无法实测 |

## 5. v7.7.0 实施拆分

1. `AiHttpEngine.java`：独立传输层，分阶段计时、取消、固定长度发送、错误分类。用真实 socket 的模拟服务器测试。
2. 旧桥 `httpPost`、`httpPostStream` 签名不变，内部改走新引擎；新增 `httpOptions` 传入本次请求的超时。
3. `request.js`：请求记录、错误分类、重试策略、完整性判断、模型目录、切换、诊断日志。
4. Agent、聊天、角色模型接入同一策略；断流时发新请求并附恢复说明。
5. Key 迁到 Android Keystore；设置页增加网关、超时和诊断。
6. 版本号、文档、回归测试、构建。

回滚方式：每版一个提交，`git revert` 即可。
