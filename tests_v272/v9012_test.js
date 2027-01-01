const assert=require('assert'),fs=require('fs'),vm=require('vm');
let store={};
const sb={console,Date,Math,JSON,Promise,setTimeout,wsPath:'/ws',
 localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
 toolIsWrite:()=>true,confirm:()=>true,
 bridgeCall:()=>Promise.resolve('ERROR: 文件不存在'),
 aiRequest:o=>Promise.resolve({ok:true}),aiModelCfg:()=>({auto:true}),
 aiSelectModel:cfg=>({cfg,reason:'x'})};
vm.createContext(sb);
['v900.js','v901.js','v902.js','v903.js','v904.js','v905.js','v906.js','v907.js','v908.js','v909.js']
 .forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
// copy/move 源端入事务路径
assert.strictEqual(sb.v9SeqTxPaths({name:'move_file',args:{from:'/ws/a',to:'/ws/b'}}).join(','),'/ws/a,/ws/b');
assert.strictEqual(sb.v9SeqTxPaths({name:'copy_file',args:{from:'/ws/a',to:'/ws/b'}}).join(','),'/ws/a,/ws/b');
// run_command gate 认 cmd 字段
let g=sb.v9SeqToolGate(null,'run_command',{cmd:'rm -rf /ws/x'});
assert(!g.allow&&g.needConfirm,'危险命令须确认');
g=sb.v9SeqToolGate(null,'run_command',{cmd:'ls'});
assert(g.allow);
// MCP 远程需确认直接拒绝
assert(sb.v9SeqRemoteGate('delete_file',{path:'/ws/a'}).includes('远程'));
assert(sb.v9SeqRemoteGate('run_command',{cmd:'rm -rf /'}).includes('远程'));
assert(sb.v9SeqRemoteGate('install_apk',{uninstall_first:true}).includes('远程'));
assert.strictEqual(sb.v9SeqRemoteGate('write_file',{path:'/ws/a'}),'');
// 写入口登记表覆盖未入名单写工具
['ai_memory_rebuild','lsposed_plugin_save','plugin_template','heavy_isolation',
 'pack_apk','run_command','screenshot','test_script','recorder_import']
 .forEach(n=>assert(sb.V9012_WRITE_TOOLS[n],n+' 须登记'));
// Java 统一守卫落点
const _bd=__dirname+'/../app/src/com/lvmancang/apkaistudio/';const mj=['MainActivity','ActivityProcessBase','BridgeCore','BridgeMcpHttp','BridgeDevice','BridgeWorkspaceOpen','BridgeWorkspaceFiles','BridgePack','BridgeSearchFiles','BridgePlugin','BridgeCapture','BridgeBundle','BridgeShellSandbox','BridgeManifestDexEdit','BridgeInstall','BridgeSnapshot','BridgeDexTools','BridgeAnalysis','BridgeMiscUpdate','Bridge'].map(n=>{let t=fs.readFileSync(_bd+n+'.java','utf8');const c=t.indexOf('// ---- 各职责层方法抽象声明');return c>=0?t.slice(0,c):t;}).join('\n');
['mutationGuard("write_file"','mutationGuard("delete"','mutationGuard("move_src"',
 'mutationGuard("rename_src"','mutationGuard("ai_memory_rebuild"',
 'mutationGuard("open_workspace"','mutationGuard("reopen_merge"',
 'mutationGuard("screenshot"','mutationGuard("rename_project"',
 'shell 前自动快照','已移入回收站','mutation-ledger.tsv',
 'backupExternalBeforeOverwrite'].forEach(s=>assert(mj.includes(s),s));
const wm=fs.readFileSync(__dirname+'/../app/src/com/lvmancang/apkaistudio/WorkspaceMutation.java','utf8');
assert(wm.includes('workspaceOf')&&wm.includes('ledgerLine'));
const cj=fs.readFileSync(__dirname+'/../app/web/chat.js','utf8');
assert(cj.includes('v9SeqRemoteGate(name,args)'),'MCP 路径须过远程 gate');
console.log('V9012_PASS 12');
