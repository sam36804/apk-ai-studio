'use strict';
/* 10.0.0 JS 专项：用户 Skill 安装/覆盖/启停删/注入截断 + 冒烟计划校验 */
const assert=require('assert');const fs=require('fs');
const {load,suite}=require('./web_harness');const {test,run}=suite('v918-js');
test('Skill 导入校验：扩展名/空/超限拒绝',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(sb.V918_VERSION,'10.0.0');
 assert.strictEqual(sb.userSkillImport('x.txt','# hi',false).ok,false);
 assert.strictEqual(sb.userSkillImport('x.md','  ',false).ok,false);
 assert.strictEqual(sb.userSkillImport('x.md','a'.repeat(262145),false).ok,false);
 assert(sb.userSkillImport('x.md','a'.repeat(262145),false).error.includes('上限'));
});
test('Skill 安装启用注入，停用不注入，删除消失',()=>{
 const {sb}=load({storage:{}});
 const r=sb.userSkillImport('广告.md','# 广告定位\n先查 SDK',false);
 assert(r.ok&&r.enabled);
 assert(sb.userSkillsPrompt().includes('广告定位'));
 assert(sb.userSkillsPrompt().includes('Skill: 广告.md'));
 sb.userSkillSetEnabled('广告.md',false);
 assert.strictEqual(sb.userSkillsPrompt(),'');
 sb.userSkillSetEnabled('广告.md',true);
 assert(sb.userSkillsPrompt().includes('广告定位'));
 sb.userSkillDelete('广告.md');
 assert.strictEqual(sb.userSkillsPrompt(),'');
 assert.strictEqual(sb.userSkillDelete('广告.md').ok,false);
});
test('同名覆盖须确认，覆盖后选中使用（10.0.0下拉选中即用口径）',()=>{
 const {sb}=load({storage:{}});
 sb.userSkillImport('a.md','旧内容',false);
 sb.userSkillSetEnabled('a.md',false);
 const r=sb.userSkillImport('a.md','新内容',false);
 assert.strictEqual(r.ok,false);assert(r.needsConfirm);
 assert(sb.userSkillsPrompt()==='');
 const r2=sb.userSkillImport('a.md','新内容',true);
 assert(r2.ok&&r2.overwritten&&r2.enabled===true);assert(sb.userSkillsPrompt().includes('新内容'));
 sb.userSkillSetEnabled('a.md',true);
 assert(sb.userSkillsPrompt().includes('新内容'));
 assert(!sb.userSkillsPrompt().includes('旧内容'));
});
test('注入超限截断明示',()=>{
 const {sb}=load({storage:{}});
 sb.userSkillImport('big.md','x'.repeat(70000),false);
 const p=sb.userSkillsPrompt();
 assert(p.includes('已截断'));assert(p.length<70000);
});
test('生产接线：设置页文件选择器+agent/chat 注入',()=>{
 const tpl=fs.readFileSync('app/web/index.tpl.html','utf8');
 assert(tpl.includes('id="userSkillFile"')&&tpl.includes('accept=".md'));
 assert(tpl.includes('id="userSkillList"'));
 assert(fs.readFileSync('app/web/agent.js','utf8').includes('userSkillsPrompt()'));
 assert(fs.readFileSync('app/web/chat.js','utf8').includes('userSkillsPrompt()'));
 const html=fs.readFileSync('app/assets/index.html','utf8');
 assert(html.includes('userSkillImport')&&html.includes('userSkillFile'));
});
test('冒烟计划校验：缺预期/超时/未授权操作拒绝',()=>{
 const {sb}=load({storage:{}});
 assert(sb.v918ValidateSmokePlan('').length>0);
 assert(sb.v918ValidateSmokePlan('launch expect=首页 timeout=10s').length===0);
 assert(sb.v918ValidateSmokePlan('launch').length>=2);
 assert(sb.v918ValidateSmokePlan('pay expect=ok timeout=5s').length>0);
});
run();
