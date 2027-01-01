# TEST_REPORT 9.0.16（versionCode 173，任务书版本五 Magpie 多模型多 Key 流式）

基线 v9.0.15/code172 parent 424522ef。凭据不入源码/日志/报告（测试只用假 Key）。

## 专项 v9016_test.js（MOCK/INTEGRATION，本地 mock 网关真 HTTP）12/12
- 故障归因矩阵：401/403/429→key 切 Key；404→model；400→stop；CF/DNS/TLS→endpoint；partial 不切换。
- Adapter 字段分离、endpoint 去 userinfo/query、只露末四位掩码、候选含已保存配置。
- 401 切备用 Key 后成功；429 不等 Retry-After 切 Key；无备用 Key 401 只发一次。
- 熔断：3 次端点故障开路、half-open 单探针、成功关闭、参数错不熔断；
  开路时 aiRequest 切备用通道不打故障端点。
- 健康检查查 /models，模型缺失标 MODEL_MISSING 不假报健康。
- 诊断含端点/模型/掩码/健康/最近错误；日志+存储+诊断无假 Key 明文。
- 流式已输出后断开不切模型；连续切换 401→429 逐通道掩码序列正确；
  端点故障同网关备用耗尽后切异端点配置成功。
- 幂等键跨切换不变（logicalId 一致）。

## 回归
- v770_request 33/33、v904 7、v909 24（本地先行）。
- run_all 全量 1484 PASS 行，FAIL 仅 V770HttpEngineTest 9 项沙箱网络环境失败
  （HTTP_-1，基线同口径）+ 套件汇总行；基线 Sam 1471 + v9016 专项 12 +
  V4428 版本断言修复 1 = 1484。
- 真编译 9.0.16/code173 通过（本地新钥匙 SIGN_MODE=local-new，不能覆盖
  正式版，须 Eva 正式重签；APK 5,725,421 字节未随源码包交付）。

## NOT_TESTED / BLOCKED（不冒充 LIVE）
- 真实 Magpie 双模型端点、多测试 Key、流式/非流式真实链路：本机无凭证/通道。
- 失效 Key/429/5xx/模型不存在的真实网关响应形态、CF 隧道断开/恢复、
  长响应、流中途断开、连续切换的真实环境表现。
- 真机（正式签名覆盖升级、Keystore 加密区多配置、诊断页 UI）。
- nobody 身份未跑（与前版同口径明示）。
