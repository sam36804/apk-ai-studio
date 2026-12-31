// v7.4.0 JS 纯逻辑回归：从 chat.js 抽函数原文 eval（不测 DOM）
const fs=require('fs'),assert=require('assert');
const chat=fs.readFileSync('app/web/chat.js','utf8');
function extract(name){
  const i=chat.indexOf('function '+name+'(');
  assert(i>=0,'missing '+name);
  let d=0,j=chat.indexOf('{',i);
  for(let k=j;k<chat.length;k++){
    if(chat[k]==='{')d++;else if(chat[k]==='}'){d--;if(d===0)return chat.slice(i,k+1);}
  }
  throw new Error('unbalanced '+name);
}
let wsPath='/data/projects/tech.pingx.watchface';
let report=null,reportForWs='';
eval(extract('mcpToolIsError'));
eval(extract('resolveWsPath'));
const TOOL_PATH_FIELDS={list_dir:['path'],read_file:['path'],write_file:['path'],
  replace_text:['path'],copy_file:['from','to'],move_file:['from','to'],
  delete_file:['path'],read_hex:['path'],install_apk:['path'],compare_apk:['a','b']};
eval(extract('normalizeToolPaths'));
// P1-1 相对路径
assert.strictEqual(resolveWsPath('AndroidManifest.xml').path,wsPath+'/AndroidManifest.xml');
assert.strictEqual(resolveWsPath('./tests/mcp_probe.txt').path,wsPath+'/tests/mcp_probe.txt');
assert.strictEqual(resolveWsPath('.').path,wsPath);
assert.strictEqual(resolveWsPath('tests').path,wsPath+'/tests');
assert.strictEqual(resolveWsPath('classes.dex').path,wsPath+'/classes.dex');
assert.strictEqual(resolveWsPath('/abs/x.apk').path,'/abs/x.apk');
assert(resolveWsPath('../etc/passwd').error.includes('穿越'));
assert.strictEqual(resolveWsPath('a/../b.txt').path,wsPath+'/b.txt');
assert.strictEqual(normalizeToolPaths('copy_file',{from:'a.txt',to:'out/b.txt'}).args.to,wsPath+'/out/b.txt');
assert.strictEqual(normalizeToolPaths('list_dir',{}).args.path,wsPath);
wsPath='';
assert(resolveWsPath('x.txt').error.includes('尚未选择工作区'));
assert(normalizeToolPaths('read_file',{path:'x'}).error.includes('尚未选择工作区'));
wsPath='/data/projects/tech.pingx.watchface';
// P2-3 isError
assert.strictEqual(mcpToolIsError('out\n[exit=1]'),true);
assert.strictEqual(mcpToolIsError('out\n[exit=0]'),false);
assert.strictEqual(mcpToolIsError('[状态: failed] x'),true);
assert.strictEqual(mcpToolIsError('ERROR: x'),true);
assert.strictEqual(mcpToolIsError('工具错误：x'),true);
assert.strictEqual(mcpToolIsError('PARTIAL 已提交 [exit=1]'),false);
assert.strictEqual(mcpToolIsError('[状态: partial] x'),false);
assert.strictEqual(mcpToolIsError('OK done'),false);
// P1-4 bridge timeout 表
assert(chat.includes("method==='captureQuery')return 120"),'captureQuery 120s');
// P2-9 task_state list（抽函数+stub）
let plan=null;
function taskPlanV35(){return plan;}
const TASK_STATE_TRANSITIONS={queued:['running'],running:['done']};
function updateTaskStep(){return 'ok';}
function renderTaskStateUi(){}
eval(extract('taskStateTool'));
assert(taskStateTool({action:'list'}).includes('无任务'));
plan={goal:'g',steps:[{id:'s1',status:'queued',title:'t'}]};
assert(taskStateTool({action:'list'}).includes('s1'));
assert(taskStateTool({action:'bogus'}).startsWith('ERROR'));
console.log('PASS [v740-js] 相对路径/isError/capture限时/task_state list');
