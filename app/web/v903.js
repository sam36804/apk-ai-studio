/* 9.0.3 自主工具执行：三档权限门禁+修改前备份/差异+回滚。 */
function v9SeqPerm(){var v='controlled';try{v={assist:'observe',auto:'controlled',high:'autonomous'}[localStorage.getItem('apkstudio_v9_autonomy')||'auto']||'controlled'}catch(e){}return v}
function v9SeqToolGate(run,name,args){
 var perm=v9SeqPerm(),write=(typeof toolIsWrite==='function')?toolIsWrite(name):true;
 if(perm==='observe'&&write)return{allow:false,reason:'观察模式禁止写工具 '+name};
 if(name==='install_apk'&&args&&args.uninstall_first)return{allow:false,needConfirm:true,reason:'卸载重装清数据须确认'};
 if(name==='run_command'&&/rm\s+-rf|mkfs|dd\s+if=/.test(String(args&&(args.cmd||args.command)||'')))return{allow:false,needConfirm:true,reason:'危险命令须确认'};
 if(name==='delete_file'&&perm!=='autonomous')return{allow:true,needConfirm:true,reason:'删除文件须确认'};
 return{allow:true,perm:perm}}
function v9SeqHash(s){var h=0x811c9dc5;s=String(s||'');for(var i=0;i<s.length;i++){h^=s.charCodeAt(i);h=Math.imul(h,0x01000193)>>>0}return ('0000000'+h.toString(16)).slice(-8)}
function v9SeqToolPre(run,n){
 var gate=v9SeqToolGate(run,n.name,n.args);
 if(!gate.allow&&!gate.needConfirm)return Promise.resolve('ERROR: '+gate.reason);
 if(gate.needConfirm&&typeof confirm==='function'&&!confirm(gate.reason+'\n确定执行 '+n.name+'？'))return Promise.resolve('用户拒绝（'+gate.reason+'未执行）');
 var path=n.args&&(n.args.path||n.args.to);
 if(!path||['write_file','replace_text','delete_file'].indexOf(n.name)<0||typeof bridgeCall!=='function')return Promise.resolve(null);
 return bridgeCall('readFile',[path],run).then(function(old){
  old=String(old);var exists=old.indexOf('ERROR')!==0;
  run.v9backups=run.v9backups||[];run.v9backups.push({path:path,exists:exists,content:exists?old:null,hash:v9SeqHash(exists?old:''),tool:n.name,at:Date.now()});
  var t=run.v9taskId&&v9SeqGet(run.v9taskId);if(t){t.evidence=t.evidence||[];t.evidence.push({kind:'modified',summary:'修改前备份 '+path,hash:v9SeqHash(exists?old:''),at:Date.now()});v9SeqPut(t)}
  return null}).catch(function(){return null})}
function v9SeqRollback(run){
 var list=(run&&run.v9backups||[]).slice().reverse();if(!list.length)return Promise.resolve('无备份可回滚');
 return list.reduce(function(p,b){return p.then(function(){
  return b.exists?bridgeCall('writeFile',[b.path,b.content],run):bridgeCall('fileOp',['delete',b.path,''],run)})},Promise.resolve())
  .then(function(){return '已回滚 '+list.length+' 个文件'})}
