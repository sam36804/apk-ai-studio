# 已知问题

- 真机、真实 Magpie 多模型/多 Key、CF 隧道：NOT_TESTED。
- 备份为桥文本内容：二进制/超桥上限文件备份不完整时已 fail-closed 阻止写入（宁可拒绝不假备份）。
- 沙箱 Java 回环限制致 V770HttpEngineTest 9 项环境失败（历版同现象，非本次引入）。
