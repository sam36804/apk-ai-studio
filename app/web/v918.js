/* 10.0.0 新增项：用户 Skill 安装（.md 导入/列表/启用停用/删除/注入 Agent 上下文）
 * + 冒烟计划校验镜像。Skill 只存本机 localStorage，不上传；启用后注入
 * system 上下文并明示来源与截断。大小上限与同名覆盖明示，不静默。 */
var V918_VERSION='10.0.0'; /* 10.0.0 注入口径：下拉选中即用，只注入选中单个 */
var USER_SKILL_KEY='apkstudio_user_skills_v1';
var USER_SKILL_MAX_BYTES=262144;      /* 单个 Skill 上限 256KB */
var USER_SKILL_MAX_COUNT=50;
var USER_SKILL_INJECT_MAX=65536;      /* 启用注入总上限（字），超限截断明示 */

function userSkillBytes(s){try{return new Blob([s]).size}catch(e){
  return unescape(encodeURIComponent(s)).length}}
function userSkillsLoad(){
  try{var v=JSON.parse(lsGet(USER_SKILL_KEY)||'[]');
    return Array.isArray(v)?v.filter(function(x){return x&&x.name&&
      typeof x.content==='string'}):[]}catch(e){return[]}}
function userSkillsSave(list){
  /* 10.0.0 补修（Eva 定版补修同口径）：lsSet 存储满返回 false，
   * 旧版忽略返回值恒报成功=假安装。现以返回值+回读逐字一致为准。 */
  try{var raw=JSON.stringify(list);
    if(!lsSet(USER_SKILL_KEY,raw))return false;
    return lsGet(USER_SKILL_KEY)===raw}
  catch(e){return false}}
/* 选中同步：导入/启用即选中，停用/删除选中项即清选中。
 * 注入只认下拉选中（userSkillsPrompt），三处必须同口径。 */
function userSkillApplySelection(name){
  try{var sel=(typeof $==='function')?$('skillSel'):null;
    var v=name?('user:'+name):'';
    if(sel)sel.value=v;
    if(typeof lsSet==='function')lsSet('apkstudio_skill',v);
    return true}catch(e){return false}}
/* 导入校验：只收 .md/.markdown，非空、无 NUL、大小上限。
 * 同名且未确认覆盖返回 needsConfirm，不静默覆盖。 */
function userSkillImport(name,content,overwrite){
  name=String(name||'').split(/[\\/]/).pop().trim();
  if(!/\.(md|markdown)$/i.test(name))
    return {ok:false,error:'只支持 .md Skill 文件: '+name};
  if(typeof content!=='string'||!content.trim())
    return {ok:false,error:'Skill 内容为空，未安装'};
  if(content.indexOf('\0')>=0)
    return {ok:false,error:'Skill 含二进制内容，未安装'};
  var bytes=userSkillBytes(content);
  if(bytes>USER_SKILL_MAX_BYTES)
    return {ok:false,error:'Skill 超过上限 '+(USER_SKILL_MAX_BYTES/1024)
      +'KB（实际 '+Math.ceil(bytes/1024)+'KB），未安装'};
  var list=userSkillsLoad(),idx=-1;
  for(var i=0;i<list.length;i++)if(list[i].name===name)idx=i;
  if(idx>=0&&!overwrite)
    return {ok:false,needsConfirm:true,
      error:'已有同名 Skill「'+name+'」，确认后覆盖（覆盖后选中使用）'};
  if(idx<0&&list.length>=USER_SKILL_MAX_COUNT)
    return {ok:false,error:'Skill 数量已达上限 '+USER_SKILL_MAX_COUNT};
  var item={name:name,content:content,bytes:bytes,
    enabled:true,installedAt:Date.now()};
  /* 10.0.0 单选口径：新导入即选中使用，其余导入 Skill 停用，
   * 避免多个已启用同时注入与下拉单选不一致。 */
  list.forEach(function(x){x.enabled=false});
  if(idx>=0)list[idx]=item;else list.push(item);
  if(!userSkillsSave(list))
    return {ok:false,error:'保存失败（本机存储空间不足？），未安装'};
  userSkillApplySelection(name);
  return {ok:true,name:name,bytes:bytes,overwritten:idx>=0,
    enabled:item.enabled};
}
function userSkillSetEnabled(name,on){
  var list=userSkillsLoad(),found=false;
  list.forEach(function(x){if(x.name===name){x.enabled=!!on;found=true}
    else if(on)x.enabled=false}); /* 单选：启用一个即停用其余导入 Skill */
  if(!found)return {ok:false,error:'Skill 不存在: '+name};
  if(!userSkillsSave(list))return {ok:false,error:'保存失败'};
  if(on)userSkillApplySelection(name);
  else if(userSkillSelectedName()===name)userSkillApplySelection('');
  return {ok:true,name:name,enabled:!!on};
}
function userSkillDelete(name){
  var list=userSkillsLoad(),n=list.length;
  list=list.filter(function(x){return x.name!==name});
  if(list.length===n)return {ok:false,error:'Skill 不存在: '+name};
  if(!userSkillsSave(list))return {ok:false,error:'保存失败'};
  if(userSkillSelectedName()===name)userSkillApplySelection('');
  return {ok:true,name:name};
}
/* 10.0.0 注入口径（Eva 定版补修）：下拉选中即用。
 * 只注入对话页「技能：」下拉当前选中的单个导入 Skill；
 * 选内置/无、选中已删除、或无下拉元素时不注入导入 Skill，
 * 不再把全部已启用 Skill 一并注入。 */
function userSkillSelectedName(){
  try{var sel=(typeof $==='function')?$('skillSel'):null;
    var v=sel?String(sel.value||''):'';
    return v.indexOf('user:')===0?v.slice(5):''}catch(e){return''}}
function userSkillsPrompt(){
  var name=userSkillSelectedName();if(!name)return '';
  var item=userSkillsLoad().filter(function(x){return x.name===name})[0];
  if(!item)return '';
  var head='\n--- Skill: '+item.name+' ---\n';
  var out='【用户安装的 Skill（下拉选中即用：'+item.name+'）】\n';
  var room=USER_SKILL_INJECT_MAX-head.length,body=item.content,truncated=false;
  if(body.length>room){body=body.slice(0,Math.max(0,room));truncated=true}
  out+=head+body;
  if(truncated)out+='\n【注意：注入上限 '+USER_SKILL_INJECT_MAX
    +' 字，Skill '+item.name+' 已截断】';
  return out+'\n';
}
/* ---- 设置页 UI ---- */
function userSkillsRender(){
  userSkillsRefreshDropdown();
  var el=$('userSkillList');if(!el)return;
  var list=userSkillsLoad();
  if(!list.length){el.innerHTML='<div class="small">暂无用户 Skill。点「导入 .md」选择文件安装，在对话页「技能：」下拉选中即注入（只注入选中单个）。单文件上限 256KB，同名导入会先确认覆盖。</div>';return}
  el.innerHTML=list.map(function(x){
    return '<div class="row" style="margin-top:8px"><span class="small grow">'
      +esc(x.name)+'（'+Math.ceil((x.bytes||0)/1024)+'KB，'
      +(x.enabled?'已启用':'已停用')+'）</span>'
      +'<button class="ghost" onclick="userSkillToggleUi(\''
      +esc(x.name).replace(/'/g,"\\'")+'\')">'
      +(x.enabled?'停用':'启用')+'</button>'
      +'<button class="ghost" onclick="userSkillDeleteUi(\''
      +esc(x.name).replace(/'/g,"\\'")+'\')">删除</button></div>';
  }).join('');
}
function userSkillToggleUi(name){
  var cur=userSkillsLoad().filter(function(x){return x.name===name})[0];
  var r=userSkillSetEnabled(name,!(cur&&cur.enabled));
  toast(r.ok?('Skill '+name+(r.enabled?' 已选中，将注入对话/Agent 上下文':' 已停用'))
    :r.error);userSkillsRender();
}
function userSkillDeleteUi(name){
  if(typeof confirm==='function'&&!confirm('删除 Skill「'+name+'」？'))return;
  var r=userSkillDelete(name);
  toast(r.ok?('已删除 Skill '+name):r.error);userSkillsRender();
}
function userSkillFileUi(input){
  var f=input&&input.files&&input.files[0];if(!f)return;
  if(f.size>USER_SKILL_MAX_BYTES){
    toast('Skill 超过上限 256KB（实际 '+Math.ceil(f.size/1024)+'KB），未安装');
    input.value='';return}
  var rd=new FileReader();
  rd.onload=function(){
    var r=userSkillImport(f.name,String(rd.result||''),false);
    if(r.needsConfirm&&typeof confirm==='function'
        &&confirm(r.error+'\n确定覆盖？'))
      r=userSkillImport(f.name,String(rd.result||''),true);
    toast(r.ok?('Skill 已安装: '+r.name+(r.overwritten?'（已覆盖）':'')
      +(r.enabled?'，已选中注入对话/Agent 上下文':'')):r.error);
    input.value='';userSkillsRender();
    if(r.ok)userSkillSelectUi(userSkillOptionValue(r.name));
  };
  rd.onerror=function(){toast('读取 Skill 文件失败，未安装');input.value=''};
  rd.readAsText(f);
}

/* ---- 对话页「技能：」下拉同步导入 Skill（10.0.0 Eva 追加） ----
 * 导入 Skill 以 user:<文件名> 出现在下拉；选中即启用，走既有
 * userSkillsPrompt 注入链单路径（不另注入一份防重复）。设置页
 * 停用/删除同步下拉标签与选中态。 */
function userSkillOptionValue(name){return 'user:'+name}
function userSkillsRefreshDropdown(){
  try{
    var sel=(typeof $==='function')?$('skillSel'):null;
    if(!sel||!sel.options)return false;
    var cur=sel.value||'';
    for(var i=sel.options.length-1;i>=0;i--)
      if(String(sel.options[i].value||'').indexOf('user:')===0)
        sel.remove(i);
    var list=userSkillsLoad();
    list.forEach(function(x){
      var o=document.createElement('option');
      o.value=userSkillOptionValue(x.name);
      o.textContent='技能：'+x.name.replace(/\.(md|markdown)$/i,'')
        +'（导入'+(x.enabled?'·选中使用':'')+'）';
      sel.appendChild(o);});
    var still=list.some(function(x){
      return userSkillOptionValue(x.name)===cur&&x.enabled});
    sel.value=still?cur:(cur.indexOf('user:')===0?'':cur);
    return true;
  }catch(e){return false}}
/* 下拉选中处理（chat change 调用）：选导入 Skill 即启用并注入；
 * 选内置/无不改变导入 Skill 启用集（设置页统一管理）。 */
function userSkillSelectUi(value){
  value=String(value||'');
  if(value.indexOf('user:')!==0)return {ok:true,builtin:true};
  var name=value.slice(5);
  var r=userSkillSetEnabled(name,true);
  userSkillsRefreshDropdown();userSkillsRender();
  try{var sel=$('skillSel');if(sel&&r.ok){sel.value=value;
    if(typeof lsSet==='function')lsSet('apkstudio_skill',value)}}catch(e){}
  if(typeof toast==='function')
    toast(r.ok?('Skill '+name+' 已选中，将注入对话/Agent 上下文'):r.error);
  return r;
}
/* 冒烟计划校验镜像（Java ApkChain.validateSmokePlan 同口径） */
function v918ValidateSmokePlan(plan){
  var problems=[];
  if(!plan||!String(plan).trim())return ['冒烟计划为空'];
  var banned=['pay','支付','send_message','发送消息','delete','删除数据','publish','发布'];
  String(plan).split('\n').forEach(function(line){
    var s=line.trim();if(!s||s[0]==='#')return;
    banned.forEach(function(b){if(s.toLowerCase().indexOf(b)>=0)
      problems.push('冒烟步骤含未授权操作: '+s)});
    if(s.indexOf('expect=')<0&&s.indexOf('预期')<0)
      problems.push('冒烟步骤缺预期结果: '+s);
    if(s.indexOf('timeout=')<0&&s.indexOf('超时')<0)
      problems.push('冒烟步骤缺超时: '+s);
  });
  return problems;
}
if(typeof document!=='undefined'&&document.addEventListener)
  document.addEventListener('DOMContentLoaded',function(){
    try{userSkillsRender();
      var saved=(typeof lsGet==='function')?lsGet('apkstudio_skill'):'';
      if(saved&&String(saved).indexOf('user:')===0){
        var nm=String(saved).slice(5);
        var found=userSkillsLoad().some(function(x){
          return x.name===nm&&x.enabled});
        var sel=$('skillSel');
        if(sel)sel.value=found?saved:'';
      }}catch(e){}});
