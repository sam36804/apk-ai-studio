// loop.js 提示词测试（v3.9.3 瘦身后只剩 loopSystemPrompt）：
// node loop_test.js。死代码引擎已删，不再测未接线的状态机/角色。
'use strict';
const assert = require('assert');
const L = require('../app/web/loop.js');

let passed = 0;
function ok(name, fn) {
  fn();
  passed++;
  console.log('PASS [loop] ' + name);
}

ok('只导出 loopSystemPrompt', () => {
  assert.deepStrictEqual(Object.keys(L), ['loopSystemPrompt']);
});
ok('提示词含闭环协议与配置的轮数上限', () => {
  const p = L.loopSystemPrompt(5);
  assert.ok(/修改→校验\(manifest_info\)→pack_apk/.test(p));
  assert.ok(/最多 5 轮/.test(p));
  assert.ok(/不无限重试、不自动回滚/.test(p));
  assert.ok(/签名冲突不擅自卸载清数据/.test(p));
});
ok('提示词明示工具链边界不冒充', () => {
  const p = L.loopSystemPrompt(5);
  assert.ok(/jadx_decompile/.test(p)&&/dexkit_query/.test(p));
  assert.ok(/做不到：整包 Java 反编译导出/.test(p));
});

console.log('loop: ' + passed + ' pass / 0 fail');
