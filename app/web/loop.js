// 自主闭环提示词（v3.9.3 瘦身：此前近千行 loop 引擎从未接线，
// 外部调用只有 agent.js 的 Loop34.loopSystemPrompt()，其余为死代码
// 已删除，只保留提示词本身。闭环执行由 Agent 按此协议串行完成，
// 不再维护第二套未接线的状态机/角色/渲染实现。）
var Loop34 = (function () {
'use strict';

var MAX_REPAIR_ROUNDS = 5; // 硬上限：任务书默认 5 轮，不允许调更高
var LOOP_TOOLCHAIN_NOTE =
'无 JADX/Apktool/smali 真集成（设备本地无此工具链，本模块不冒充）。' +
'替代：dex_search 搜 strings/classes/methods（classes 区分 defined/referenced）、' +
'manifest_info/manifest_edit 改版本/权限/exported、arsc_strings/arsc_replace_string 与 ' +
'dex_replace_string 整串等长替换、search_workspace/read_file 看工作区文本。' +
'做不到：Java 反编译浏览、Smali 方法级修改、新增类/方法、资源新增删除与 arsc 重建。';

// 提示词模式：拼进 agent.js mandatory（单 Agent 按闭环协议执行时用）
function loopSystemPrompt() {
return '改包任务按 修改→校验(manifest_info)→pack_apk→' +
'install_apk(默认不 uninstall_first)→launch_app→grab_logcat 查崩溃段 执行；' +
'任一环 failed 读原因修复后重跑整环，自动修复最多 ' + MAX_REPAIR_ROUNDS +
' 轮，到上限停并保留现场给失败报告，不无限重试、不自动回滚。' +
'签名冲突不擅自卸载清数据，先问用户。安装/启动非 verified 或包名未知只能报 partial/未验证。' +
'多角色分工（Planner/Analyst/Developer/Builder/Tester/Reviewer）是同一模型的串行分工：' +
'先 todo_write 列角色步骤，Developer 是唯一写角色，同一文件写串行。' +
LOOP_TOOLCHAIN_NOTE;
}

var api = { loopSystemPrompt: loopSystemPrompt };
if (typeof module !== 'undefined' && module.exports) module.exports = api;
return api;
})();
