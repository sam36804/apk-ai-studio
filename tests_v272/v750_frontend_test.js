// v7.5.0 JS 纯逻辑回归：MCP 总开关切换/read_hex+dexkit+jadx 参数校验
const fs=require('fs'),assert=require('assert');
const chat=fs.readFileSync('app/web/chat.js','utf8');
const tpl=fs.readFileSync('app/web/index.tpl.html','utf8');
function extract(name){
  const i=chat.indexOf('function '+name+'(');
  assert(i>=0,'missing '+name);
  let d=0,j=chat.indexOf('{',i);
  for(let k=j;k<chat.length;k++){
    if(chat[k]==='{')d++;else if(chat[k]==='}'){d--;if(d===0)return chat.slice(i,k+1);}
  }
  throw new Error('unbalanced '+name);
}
function isObj(v){return !!v&&typeof v==='object'&&!Array.isArray(v)}
// MCP 总开关：stub 桥与 DOM
let enabled=false,running=false,toasts=[];
let els={};
function mkEl(){return {textContent:'',checked:false,setAttribute(k,v){this[k]=v}}}
['mcpRemoteToggleBtn','mcpRemoteToggleHint','mcpToolEntryState','mcpRemoteEnabled','mcpRemoteStatus','mcpRemoteUrl'].forEach(id=>els[id]=mkEl());
global.document={activeElement:null};
function $(id){return els[id]||null}
function toast(m){toasts.push(m)}
let B={
  mcpRemoteGet(){return JSON.stringify({baseUrl:'https://hub.example.com',hasHubToken:false,hasMcpToken:true,enabled:enabled,running:running,status:enabled?'轮询中':'已关闭',handled:0})},
  mcpRemoteSetEnabled(want){enabled=want;running=want;return this.mcpRemoteGet()}
};
let mcpRemoteEnabledCache=null;
eval(extract('mcpRemoteApplyUi'));
eval(extract('mcpRemoteSetEnabledUi'));
eval(extract('mcpRemoteToggle'));
eval(extract('mcpRemoteRefresh'));
mcpRemoteRefresh();
assert.strictEqual(mcpRemoteEnabledCache,false);
assert(els.mcpRemoteToggleBtn.textContent.includes('关'));
mcpRemoteToggle(); // 一键开
assert.strictEqual(enabled,true);assert.strictEqual(running,true);
assert(els.mcpRemoteToggleBtn.textContent.includes('开（轮询中'));
assert(els.mcpToolEntryState.textContent.includes('开'));
mcpRemoteToggle(); // 一键关
assert.strictEqual(enabled,false);assert.strictEqual(running,false);
assert(els.mcpRemoteToggleHint.textContent.includes('不轮询、不执行'));
assert(toasts.some(t=>t.includes('已关闭')));
// 参数校验
const AGENT_TOOLS_V26=[
 {function:{name:'read_hex',parameters:{type:'object',properties:{path:{type:'string'},offset:{type:'integer'},length:{type:'integer'}},required:['path']}}},
 {function:{name:'dexkit_query',parameters:{type:'object',properties:{mode:{type:'string',enum:['find_class','find_method','find_usage','find_caller']},nameContains:{type:'string'},limit:{type:'integer'}},required:['mode']}}},
 {function:{name:'jadx_decompile',parameters:{type:'object',properties:{className:{type:'string'},offset:{type:'integer'},maxChars:{type:'integer'}},required:['className']}}}
];
const mcpTools={};
eval(extract('schemaTypeName'));
eval(extract('validateAgainstSchema'));
eval(extract('validateToolArgs'));
assert.strictEqual(validateToolArgs('read_hex',{path:'classes.dex',length:32}),'');
assert(validateToolArgs('read_hex',{path:'x',length:0}).includes('1..2048'));
assert(validateToolArgs('read_hex',{path:'x',length:2049}).includes('1..2048'));
assert(validateToolArgs('read_hex',{path:'x',length:32.5}).includes('整数'));
assert.strictEqual(validateToolArgs('dexkit_query',{mode:'find_class',nameContains:'Foo',limit:50}),'');
assert(validateToolArgs('dexkit_query',{mode:'find_class',nameContain:'Foo'}).includes('未知参数'));
assert(validateToolArgs('dexkit_query',{mode:'bogus'}).includes('须为'));
assert(validateToolArgs('dexkit_query',{mode:'find_class',limit:5.5}).includes('整数'));
assert.strictEqual(validateToolArgs('jadx_decompile',{className:'com.foo.Bar'}),'');
assert(validateToolArgs('jadx_decompile',{}).includes('className'));
assert(validateToolArgs('jadx_decompile',{className:'x',offset:1.5}).includes('整数'));
assert(tpl.includes('id="mcpRemoteToggleBtn"'));
console.log('PASS [v750-js] MCP总开关一键开/关+状态同步/read_hex/dexkit/jadx参数校验');
