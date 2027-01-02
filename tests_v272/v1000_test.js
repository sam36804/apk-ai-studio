'use strict';
/* 10.0.0 最终定版：硬门禁/六大类/评分 + Skill 下拉选中即用单选口径 */
const assert=require('assert');const fs=require('fs');
const {load,suite,ai,until}=require('./web_harness');const {test,run}=suite('v1000-js');
test('硬门禁：缺真机/LIVE/正式签名如实 BLOCKED，齐全才 PASS',()=>{
 const {sb}=load({storage:{}});
 assert.strictEqual(sb.V1000_VERSION,'10.0.0');
 const bad=sb.v1000HardGate({});
 assert.strictEqual(bad.state,'BLOCKED');assert.strictEqual(bad.formalReleaseAllowed,false);
 assert(bad.blockers.length>=5);
 const ok=sb.v1000HardGate({apkLoopDevice:'PASS',formalSignature:'PASS',
  dataMigration:'PASS',deviceRequired:'PASS',magpieTunnel:'PASS'});
 assert.strictEqual(ok.state,'PASS');assert(ok.formalReleaseAllowed);
 const p1=sb.v1000HardGate({p1:1,apkLoopDevice:'PASS',formalSignature:'PASS',
  dataMigration:'PASS',deviceRequired:'PASS',magpieTunnel:'PASS'});
 assert.strictEqual(p1.state,'BLOCKED');
});
test('六大类 PASS 须证据，评分钳制且不越门禁',()=>{
 const {sb}=load({storage:{}});
 const cats=sb.v1000Categories({A:{state:'PASS'},B:{state:'PASS',evidence:'e1'}});
 assert.strictEqual(cats[0].state,'UNVERIFIED');
 assert.strictEqual(cats[1].state,'PASS');
 assert.strictEqual(cats[2].state,'NOT_TESTED');
 const s=sb.v1000Score({functionRegression:99,stateEvidence:-5});
 assert.strictEqual(s.total,20);assert.strictEqual(s.max,100);
 const r=sb.v1000FinalReport({scores:{functionRegression:20,stateEvidence:15,
  longTask:15,aiNetwork:15,apkLoop:20,deviceStability:15}});
 assert.strictEqual(r.score.total,100);
 assert.strictEqual(r.gate.state,'BLOCKED','满分也不越硬门禁');
 assert(/不得宣称/.test(r.markdown));
});
test('Skill选中即用：只注入下拉选中单个，选内置不注入',async()=>{
 const {sb}=load({storage:ai(9)});
 const A='MARK_A_1000',B='MARK_B_1000';
 assert(sb.userSkillImport('a.md','# A\n'+A,false).ok);
 assert(sb.userSkillImport('b.md','# B\n'+B,false).ok);
 /* 导入 b 即选中 b，a 自动停用，只注入 b 一份 */
 let p=sb.userSkillsPrompt();
 assert(p.includes(B)&&!p.includes(A),'应只注入选中 b: '+p);
 assert.strictEqual(sb.document.getElementById('skillSel').value,'user:b.md');
 /* 下拉改选 a：只注入 a */
 assert(sb.userSkillSelectUi('user:a.md').ok);
 p=sb.userSkillsPrompt();assert(p.includes(A)&&!p.includes(B));
 /* 选内置技能：导入 Skill 不注入（旧口径全部已启用注入已废） */
 sb.document.getElementById('skillSel').value='ad';
 assert.strictEqual(sb.userSkillsPrompt(),'');
 /* 设置页启用 b 自动选中；停用 b 清选中不注入 */
 sb.userSkillSetEnabled('b.md',true);
 assert.strictEqual(sb.document.getElementById('skillSel').value,'user:b.md');
 assert(sb.userSkillsPrompt().includes(B));
 sb.userSkillSetEnabled('b.md',false);
 assert.strictEqual(sb.document.getElementById('skillSel').value,'');
 assert.strictEqual(sb.userSkillsPrompt(),'');
 /* 对话请求体只含选中标记一份 */
 sb.userSkillSelectUi('user:a.md');
 const bodies=[];
 sb.document.getElementById('agentMode').checked=false;
 sb.B.httpPostStream=(u,h,b,id)=>{bodies.push({b,id})};
 sb.sendChat('选中探针');
 const sys=JSON.parse(bodies[0].b).messages[0].content;
 assert.strictEqual(sys.split(A).length-1,1);
 assert(!sys.includes(B));
 sb.__aiStream(bodies[0].id,'done',200,'');
 assert(await until(()=>!sb.activeReq,5000));
});
test('生产接线：交付报告含10.0.0门禁节，assemble含v1000',()=>{
 assert(fs.readFileSync('app/web/delivery.js','utf8').includes('v1000FinalReport'));
 assert(fs.readFileSync('tools/assemble.py','utf8').includes('"v1000.js"'));
 const html=fs.readFileSync('app/assets/index.html','utf8');
 assert(html.includes('v1000HardGate')&&html.includes('下拉选中即用'));
});
run();
