# TEST_REPORT 9.1.7/code183（Sam，2027-01-02）

基线：Sam v9.1.6 源码 sha256 df78ad3604a4e45e358299882fdf4ac5d85ee1f6f16c0191f200e50a6ad33fa3（Eva 已验收定版）。
任务书：13 站 itm_mydsmzgs438b38fe3defc493，sha256 ad4f41860ae4add3dd01b00707b5c60fd6ce10455337fbd28ff60a4a5840feca（下载核哈希一致）。
本版只做 9.1.7 阶段（AI 请求/Magpie/多模型/网络稳定性），停下等 Eva 验收，未进 9.1.8。

## 审计（先审计再设计后修改）
已有资产保留：分层超时、CF 分类、退避+Retry-After 解析、Key/模型/端点
故障切换、熔断半开单探针、partial 不切模型、日志脱敏、/models 健康检查。
确认缺口：生命周期无阶段时间戳；429 带 Retry-After 立即切 Key 绕过限流；
关自动切换后 v9016 仍切模型/端点；[DONE] 后数据仍拼、event:error 忽略、
SSE 缓冲无上限；断流续接分段未标记；故障域不分隧道/网关/供应商；
网络恢复无单飞健康门；诊断无成功率；Java 心跳/阶段时刻未入 meta。

## 本版改了什么（接生产调用链）
- 生命周期 CREATED→CONNECTING→WAITING_FIRST_BYTE→STREAMING→
  COMPLETED/FAILED/CANCELLED/TIMEOUT 入请求记录带 phaseTimes，
  非法跃迁拒绝计数、终态只进一次（v917.js + request.js 阶段回调）。
- 超时钳上限：连接 120s/写 300s/首字节 600s/空闲 600s/总 1800s，
  deadline 不小于首字节；不用数小时超时规避代理限制。
- 故障域细化 TUNNEL/MAGPIE_GATEWAY/KEY/MODEL/REQUEST/NETWORK 入记录。
- 429 带 Retry-After 先退避（上限 120s）不立即切 Key，超上限停下明示；
  无 Retry-After 才走原切 Key/退避。旧断言按任务书口径更新（不降断言）。
- 切换授权：关自动切换/手动模型不切模型/端点，同模型切 Key 允许
  （含熔断备用与切 Key+模型路径）。
- SSE 守卫（core.js）：重复 [DONE]/[DONE] 后数据计数丢弃不拼正文与
  工具参数；event:error 如实报错；心跳注释计数不冒充内容；
  半行/单事件 1M 字、正文+思考 4M 字上限，溢出明示不假完成。
- 断流续接分段标记（segments/segmentMark，聊天页显示分段来源）。
- 网络/隧道故障恢复单飞健康门：同端点并发只查一次 /models，
  30s 内不重复，查完照常退避重试。
- 诊断成功率（无记录 UNVERIFIED）；Java AiHttpEngine 心跳计数+
  阶段时刻入 meta。

## 测试项目对照（任务书 20 项）
| # | 场景 | 结果 |
|---|---|---|
| 1 | 正常 SSE | PASS（既有 mock 网关套件） |
| 2 | 非流式正常 | PASS（既有） |
| 3 | UTF-8 跨分片 | Java InputStreamReader 处理；桌面 V770 环境未跑，NOT_TESTED 本机 |
| 4 | data 行跨分片 | PASS（v917 半行/多行/CRLF） |
| 5 | SSE 提前断流 | PASS（既有 partial 不切模型+分段标记） |
| 6 | 首字节超时 | 桌面逻辑 PASS；Java 本机环境 NOT_TESTED |
| 7 | 流式空闲超时 | 同上 |
| 8 | 总超时 | PASS（既有 deadline 套件） |
| 9 | 401/403/429/500/502/503 | PASS（mock；429 新口径守 Retry-After） |
| 10 | DNS 失败 | 分类 PASS；Java 本机 NOT_TESTED |
| 11 | TLS 失败 | 分类既有；真机 NOT_TESTED |
| 12 | Tunnel 断开恢复 | 故障域+单飞健康门桌面 PASS；真实隧道 NOT_TESTED |
| 13 | Magpie 重启 | NOT_TESTED（无真实服务） |
| 14 | 主 Key 失效备用可用 | PASS（mock 401 切 Key） |
| 15 | 主模型不可用备用可用 | PASS（既有 404/备用套件） |
| 16 | 备用不支持工具 | PASS（能力未知不切，既有） |
| 17 | 部分输出后断流 | PASS（不切模型+分段标记） |
| 18 | 工具执行后断开 | 既有台账/幂等覆盖；真机 NOT_TESTED |
| 19 | 用户取消 | PASS（既有） |
| 20 | 长任务跨多轮 | 既有长任务套件；真机 NOT_TESTED |

## 测试与构建（实测）
- 新增：JS v917_test 10/10；Java V917AiHttpTest V917_PASS 4
  （本地服务不可达沙箱环境，心跳/阶段实测 NOT_TESTED 明示，
  分类与接线断言 PASS）。已接 run_all。
- run_all root：PASS 行 2768（^PASS 2702），FAIL 仅 V770 沙箱网络
  9 项+套件汇总（已知环境，Java 本地连接 status=-1，非本版引入）。
- run_all nobody（uid=65534，/var/tmp 暂存）：PASS 行 2766，
  FAIL 为 V770 9 项 + v560/v570 两项（暂存时删 build/dex 所致，
  root 同项通过）+套件汇总。不报双身份全绿。
- 真编译：BUILD_OK/VERIFY_OK 9.1.7/code183，本地新钥匙 cert
  5b0dca6c…27225，不能覆盖正式版，Eva 正式重签+盲注入。
  APK 5,790,957 字节 sha256 0e0c4f77…9580（不进源码包，钥匙已删）。
- bridge 清单 releases/9.1.7：139 签名/138 唯一名/stray 0。

## 未验（NOT_TESTED/BLOCKED）
- 真实 Magpie+Cloudflare Tunnel 完整链路、真机 SSE 断流、主 Key
  失效真机切换、Magpie 重启、隧道断开恢复：NOT_TESTED。
- 正式签名覆盖升级 BLOCKED（等 Eva 重签）。
