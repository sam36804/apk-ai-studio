const assert=require('assert'),fs=require('fs'),vm=require('vm');
let store={},calls=[];
const sb={console,Date,Math,JSON,Promise,setTimeout,wsPath:'/ws',
 localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
 toolIsWrite:()=>true,confirm:()=>true,
 bridgeCall:(m,a)=>{calls.push([m,a]);return Promise.resolve(m==='snapshotRollback'?'OK rolled':'ERROR: 文件不存在')},
 aiRequest:o=>Promise.resolve({ok:true}),aiModelCfg:()=>({auto:true,byTask:false}),
 aiSelectModel:cfg=>({cfg,reason:'x'})};
vm.createContext(sb);
['v900.js','v901.js','v902.js','v903.js','v904.js','v905.js','v906.js','v907.js','v908.js','v909.js']
 .forEach(f=>vm.runInContext(fs.readFileSync(__dirname+'/../app/web/'+f,'utf8'),sb));
(async()=>{
 store.apkstudio_v9_tasks=JSON.stringify([{id:'t1',status:'RUNNING',evidence:[],plan:{nodes:[{id:'build'}]}}]);
 // 无快照改包 fail-closed
 let r=await sb.v9SeqToolPre({v9taskId:'t1'},{name:'manifest_edit',args:{}});
 assert(r&&r.startsWith('ERROR')&&r.includes('无任务快照'),r);
 r=await sb.v9SeqToolPre({v9taskId:'t1',snapId:'s1',snapWs:'/other'},{name:'dex_replace_string',args:{old:'a',new:'b'}});
 assert(r&&r.startsWith('ERROR'),'错区快照阻止');
 // 有快照放行+登记+evidence
 let run={v9taskId:'t1',snapId:'s1',snapWs:'/ws'};
 assert.strictEqual(await sb.v9SeqToolPre(run,{name:'smali_patch_method',args:{className:'A'}}),null);
 await sb.v9SeqToolPost(run,{name:'smali_patch_method',args:{className:'A'}},true);
 assert.strictEqual(run.v9apkTx[0].state,'committed');
 assert(sb.v9SeqGet('t1').evidence.some(e=>e.summary.includes('改包修改')&&e.snapshotId==='s1'));
 // smali_editor 非 patch 不拦
 assert.strictEqual(await sb.v9SeqToolPre({v9taskId:'t1'},{name:'smali_editor',args:{action:'export'}}),null);
 assert((await sb.v9SeqToolPre({v9taskId:'t1'},{name:'smali_editor',args:{action:'patch'}})).startsWith('ERROR'));
 // 回滚先整快照
 let rb=await sb.v9SeqRollback(run);
 assert(rb.includes('快照 s1 已回滚'),rb);
 assert(calls.some(c=>c[0]==='snapshotRollback'&&c[1][0]==='/ws'&&c[1][1]==='s1'));
 // 证据状态一致：计数但 BUILDING 时 status 不 PASS
 let s=sb.v9SeqEvidenceSummary({plan:{nodes:[{id:'build'}]},evidence:[],models:[],build:{packs:1,artifact:'/o.apk',installs:1,launches:1,state:'BUILDING'}});
 assert(s.checks.every(c=>c.status!=='PASS'||c.pass),JSON.stringify(s.checks));
 // TLS 瞬时握手失败可自动重试（真机 137/138 步 connection closed 后手动重试即通）
 const pol=fs.readFileSync(__dirname+'/../app/web/policy.js','utf8');
 assert(/NETWORK_TLS:\[[^\]]*,1,0\]/.test(pol),'NETWORK_TLS 须可重试不换模型');
 // 方案B：Java strict 落盘点齐全、无静默放行、桥登记
 const _bd=__dirname+'/../app/src/com/lvmancang/apkaistudio/';const mj=['MainActivity','ActivityProcessBase','BridgeCore','BridgeMcpHttp','BridgeDevice','BridgeWorkspaceOpen','BridgeWorkspaceFiles','BridgePack','BridgeSearchFiles','BridgePlugin','BridgeCapture','BridgeBundle','BridgeShellSandbox','BridgeManifestDexEdit','BridgeInstall','BridgeSnapshot','BridgeDexTools','BridgeAnalysis','BridgeMiscUpdate','Bridge'].map(n=>{let t=fs.readFileSync(_bd+n+'.java','utf8');const c=t.indexOf('// ---- 各职责层方法抽象声明');return c>=0?t.slice(0,c):t;}).join('\n');
 assert((mj.match(/captureCheckedStrict\(ws,/g)||[]).length>=11,'strict 落盘点>=11');
 assert(mj.includes('改包前自动快照（方案B）')&&mj.includes('自动建快照失败，改包未落盘'));
 assert(mj.includes('不在 active 快照工作区内，不可回滚，未落盘'));
 const bd=fs.readFileSync(__dirname+'/../app/src/com/lvmancang/apkaistudio/BridgeDispatch.java','utf8');
 assert(bd.includes('"activeSnapshotInfo"'));
 const cj=fs.readFileSync(__dirname+'/../app/web/chat.js','utf8');
 assert(cj.includes("bridgeCall('activeSnapshotInfo'")&&cj.includes('改包已进快照'));
 console.log('V9011_PASS 14');
})().catch(e=>{console.error(e);process.exit(1)});
