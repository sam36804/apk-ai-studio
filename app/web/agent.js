function updatePendingInjects(run){
  var pt=pendingTask();
  if(pt&&pt.kind==='agent'&&pt.text===run.text){
    pt.injects=(run.pendingInject||[]).slice();persistPendingTask(pt)}
}
function sendAgent(text,s,resumeToken){
  var queueReason=agentRun?'Agent 已在跑/停止确认中':
    stopGateBlocked?'未确认停止：进程树可能仍在运行':
    unpackInFlight>0?'解包中':
    manualBusy>0?'手工修改进行中':
    termBusyNow()?'终端命令运行中':
    (typeof editSaving!=='undefined'&&editSaving)?'编辑器保存中':'';
  if(queueReason){
    if(!enqueueChat(text))return;
    toast(queueReason+'，已排队（FIFO），完成后自动开始（快照不抢跑）');return}
  chatSink.html='<div class="chat-me">'+esc(text)+'</div>';
  var ctx=(report&&reportForWs===wsPath)?(reportRestored?'当前 APK 报告（恢复的旧报告，可能已过期）：':'当前 APK 报告：')+trunc(JSON.stringify(report),6000):'';
  var skill=SKILLS[$('skillSel').value]||'';
  var memoryText=projectMemory();
  var modeCfg=(typeof agentModeCfg==='function')?agentModeCfg():{mode:'auto',repairRounds:5,toolTimeoutSec:300};
  var modeRule=(modeCfg.mode==='collab'
    ?'【协作模式】自主分析与方案；写操作执行前系统会弹确认（diff/参数预览），被拒不要绕过。'
    :modeCfg.mode==='expert'
    ?'【专家模式】单步串行、写前确认；按用户配置执行。'
    :'【自动模式】自主规划、分析、修改、编译、测试、修复；目标不明确、不可逆或超出范围时暂停询问。')+
    '自动修复重试上限 '+modeCfg.repairRounds+' 轮（HTTP 429/5xx，0=不重试），达上限停下保留现场给失败报告，不无限循环。'+
    '同批连续只读工具真并行（上限 '+modeCfg.maxParallel+'），写工具 FIFO 串行锁逐个执行；'+
    '单工具超时 '+modeCfg.toolTimeoutSec+' 秒用于 run_command/终端，长工具按规格上限。';
  var taskPlanMode=(typeof planModeOn==='function'&&planModeOn());
  if(taskPlanMode)modeRule+='【计划模式】先用 task_plan 建结构化计划（步骤含依赖/工具/验证，计划卡显示给用户）再执行写操作；只读探索可先行，写工具在计划建立前会被系统拦下明示。逐步用 task_step 更新状态（running/done/failed，done 必须带 output 证据）；偏离计划先更新计划并说明。需要用户拍板（路线/不可逆/范围）用 ask_user 弹选项卡，不要替用户决定。';
  var disabledGroups=(typeof disabledToolGroupsText==='function')
    ?disabledToolGroupsText():'';
  if(disabledGroups)modeRule+='【工具分组】用户已关闭以下工具组，该组工具未下发、不可用，不要假装能用：'+disabledGroups+'。需要时请用户到「我的→AI 工具分组」打开，或改用已开启组工具。'+
    (taskPlanMode?'计划模式下「计划与协作」组强制可用。':'');
  var mandatory='【运行环境与硬性规则】你运行在用户手机的「APK AI 工坊」App 内，拥有真实工具，可直接读写工作区（'+(wsPath||'未选择')+'）、执行 shell/root、搜 Dex（classes 含已定义与仅引用类；per-dex errors 时 total 为部分总数）、改 Manifest（versionName 任意长度/权限/exported，warnings 须转告用户）、dex/arsc 字符串整串精确匹配等长替换（非子串）、打包、安装、启动、抓崩溃日志（grab_logcat 结果已附带崩溃段标注：无 FATAL 时明示未见崩溃，不要把错误段当崩溃）。图标替换/split 合并为实验功能：split 合并含 dex 重编号并入、resources.arsc 真合并（冲突记 PARTIAL 保留 base）、Manifest split 属性自动清除，合并包仍须实测安装并向用户明示。禁止声称不能写入/只能给脚本。局部文本修改优先使用 replace_text（精确旧文本+命中次数校验+原子写入），仅在新增文件/整文件重写时使用 write_file；不得用猜测的旧文本强行补丁，匹配失败先重新读取文件。修改类任务必须实际调用工具完成并回报产物路径大小。改包闭环：改→pack_apk→install_apk（已含启动探活）→看结果，失败读崩溃段继续修。工具结果首行[工具信封]含 status 档位（verified/unverified/partial/failed）与 success：只有 verified/success=true 可宣称成功且已验证，unverified/partial 必须明示未验证/部分完成，failed 读原因修复。快照状态见系统消息末尾标注：只有标注快照成功才可宣称可回滚，无快照时明示不可回滚。多步任务先 todo_write 建计划；执行中按实际进展维护计划，完成后更新状态说明。开始前读取 project_memory_read，结束前把新确认的架构、构建命令、重要决策和未解决问题用 project_memory_write mode=append 写回（空写/超限会被拒绝明示）；不确定的信息标为待确认，不要覆盖已有有效信息。项目记忆仅记录项目事实，禁止保存密钥/口令。加固厂商只能引用分析报告 packer/packerEvidence 原文：报告未给出或与特征文件对不上时只报特征文件、明示厂商未确认，禁止凭 so 名自行归属厂商。边界：脱壳改 isVIP 解锁会员类不做。';
  var resumeState=(resumeToken&&typeof pendingResume!=='undefined'&&
    pendingResume&&pendingResume.id===resumeToken&&pendingResume.text===text&&
    (!pendingResume.wsPath||pendingResume.wsPath===wsPath))?pendingResume:null;
  var taskWorkMode=resumeState&&resumeState.workMode?resumeState.workMode:workMode();
  if(typeof Loop34!=='undefined'&&taskWorkMode!=='inject')mandatory+='\n'+Loop34.loopSystemPrompt();
  var resumeCkpt=(resumeState&&typeof validCheckpoint==='function')
    ?validCheckpoint({checkpoint:resumeState.checkpoint,snapId:resumeState.snapId}):null;
  var sysMsg={role:'system',content:systemPromptVersionLine()+'\n'+($('sysPrompt').value.trim()||'你是 Android APK 分析修改助手。')+'\n'+personalPromptText()+'\n'+mandatory+'\n'+modeRule+'\n'+workModeSystemPrompt(taskWorkMode)+'\n'+skill+'\n【当前项目长期记忆】\n'+(memoryText||'（暂无；如为多步开发任务，请先检查项目结构并逐步建立）')+'\n当前分析目标：'+(current?((current.name||'')+' ('+(knownPkg()||'包名待分析校正')+')'):'未选择')+'\n工作区：'+wsPath+'\n'+ctx};
  var msgs=resumeCkpt
    ?[sysMsg].concat(resumeCkpt.msgs).concat([{role:'user',content:
      '【断点恢复】上次任务在第 '+resumeCkpt.step+' 步附近中断（进程被杀/闪退/重装等），'+
      '以上是中断前的完整工具过程。不要从头开始、不要重做已完成且已验证的步骤；'+
      '从中断处继续。标为「结果未知」的工具可能已部分执行，先核查工作区/目标现状再决定是否重做，'+
      '写操作尤其不要盲目重复。'+(resumeCkpt.snapId?'中断前快照 '+resumeCkpt.snapId+' 仍可回滚。':'')}])
    :[sysMsg]
    .concat(chatHistory.slice(-10).map(function(m){
      return {role:m.role,content:summarizeToolText(m.content,1500)}}))
    .concat([{role:'user',content:text}]);
  // run 对象全程捕获：所有回调先比对 agentRun===run，旧 run 回调绝不碰新 run
  var run={stopped:false,stopping:false,httpId:'',httpCancelFn:null,httpPending:false,toolPending:0,
    currentCallId:'',mcpHttpId:'',step:0,phase:'snapshot',paused:false,discard:false,
    finished:false,toolLog:[],finish:null,snapId:'',snapWs:'',snapOwner:'r'+(++seq)+'_'+Date.now(),
    unconfirmedStop:false,pendingBridge:{},statusEl:null,stopTimer:null,
    text:text,pendingInject:[],resume:null,workMode:taskWorkMode,modeCfg:modeCfg,
    planMode:taskPlanMode,_planReady:false,planEl:null,
    startedAt:Date.now(),phaseDetail:'快照中',modelStartedAt:0,gateWaitSince:0,emptyRetries:0,
    multi:(typeof multiAgentOn==='function'&&multiAgentOn())?
      {planner:{status:'pending'},reviewer:{status:'pending'},startedAt:Date.now()}:null};
  if(resumeState){
    run.pendingInject=(resumeState.injects||[]).slice(); /* 中断恢复带回插入要求 */
    if(resumeCkpt){run.step=resumeCkpt.step;run.toolLog=resumeCkpt.toolLog.slice();
      run._resumedFromStep=resumeCkpt.step;
      if(resumeCkpt.step>0||resumeCkpt.toolLog.length)run._planReady=true;}
    pendingResume=null; /* 一次性令牌用完即清，同文本新任务不串话 */
  }
  agentRun=run;
  persistPendingTask({kind:'agent',text:text,wsPath:wsPath,pkg:knownPkg(),
    startedAt:Date.now(),agent:true,snapId:'',
    injects:run.pendingInject.slice(),workMode:taskWorkMode});
  if(typeof persistCheckpoint==='function')persistCheckpoint(run,msgs,'start');
  if(typeof recordTaskEvent==='function')recordTaskEvent(run,'start',
    resumeCkpt?'断点恢复接上第 '+resumeCkpt.step+' 步':'任务开始');
  /* 心跳：每 5 秒落 lastEvent+状态已用时。进程/页面被杀后检测页
   * 能看到最后心跳停在哪一步哪个阶段，不再拿旧退出记录猜原因；
   * 模型单次调用总时长封顶 10 分钟（流式一直吐思考也会重置
   * 无数据超时，此前可无限挂着像中断），超时取消走重试/保留断点。 */
  run.heartbeatTimer=setInterval(function(){
    if(agentRun!==run||run.finished)return;
    if(typeof recordTaskEvent==='function')
      recordTaskEvent(run,run.phase,run.phaseDetail);
    if(run.httpPending&&run.modelStartedAt&&
       Date.now()-run.modelStartedAt>600000&&run.httpCancelFn){
      run._modelWatchdog=true;
      statusEl.textContent='⏱ 模型单次调用超 10 分钟，取消并重试/保留断点…';
      try{run.httpCancelFn()}catch(e){}}
  },5000);
  setChatBusy(true);
  var statusEl=document.createElement('div');statusEl.className='queue-item';
  statusEl.textContent='Agent '+(resumeCkpt?'断点恢复（接上第 '+resumeCkpt.step+' 步，不从头）':'执行中')+'…（'+(taskWorkMode==='inject'?'插件注入模式，不改包':'改包模式')+(taskPlanMode?'，计划模式：先计划再执行':'')+'，快照中，可点停止）';
  $('chatLog').appendChild(statusEl);
  run.statusEl=statusEl;
  function finishAgent(finalText){
    if(run.finished)return;
    /* 迭代9 Reviewer：主 Agent 正常答完后独立模型审查一次再收尾。
     * 停止/中止/内部错误（括号开头）不审查；审查失败明示未审查，
     * 不宣称已审查。审查期间 httpPending=true，停止按钮可取消审查。 */
    if(run.multi&&!run._reviewDone&&!run.stopped&&!run.aborted&&
       !run.unconfirmedStop&&agentRun===run&&
       finalText&&String(finalText).charAt(0)!=='('){
      run._reviewDone=true;run.phase='reviewer';run.modelStartedAt=Date.now();
      if(typeof recordTaskEvent==='function')recordTaskEvent(run,'reviewer','Reviewer 独立审查中');
      /* 主答先落盘为 agent partial：审查中被杀也能恢复主答，
       * Reviewer 半截不得覆盖它冒充/顶掉主回答 */
      setPartial(run,{kind:'agent',text:text,answer:String(finalText),at:Date.now()});
      persistPartialThrottled(true);
      statusEl.textContent='Reviewer 独立审查中…（可点停止，停止则明示未审查）';
      runReviewer(run,text,finalText).then(function(review){
        run.reviewVerdict=review.ok?(review.verdict||'unparsed'):'failed';
        run.multi.reviewer={status:!review.ok?'failed'
          :(review.verdict==='issues'?'issues'
            :(review.verdict==='pass'?'done':'done-unparsed')),
          model:review.model||'',verdict:review.verdict||'',
          error:review.error||'',at:Date.now()};
        if(typeof saveMultiAgentState==='function')saveMultiAgentState(run.multi);
        var el=document.createElement('div');el.className='chat-ai md';
        el.innerHTML=review.ok
          ?mdLite('**Reviewer 审查**（'+review.model+'，结论 '+
             (review.verdict||'未解析')+'）\n'+review.text)
          :esc('Reviewer 未完成审查：'+review.error+'（不宣称已审查）');
        $('chatLog').appendChild(el);
        finishAgent(String(finalText)+(review.ok
          ?'\n【Reviewer 审查（'+review.model+'，结论 '+(review.verdict||'未解析')+'）】\n'+review.text
          :'\n【Reviewer 未完成审查】'+review.error+'（不宣称已审查）'));
      });
      return;
    }
    run.finished=true;run.phase='done';
    if(run.heartbeatTimer)clearInterval(run.heartbeatTimer);
    clearPartialForRun(run); /* 含 Planner/Reviewer 角色半截 owner */
    if(run.stopTimer)clearInterval(run.stopTimer);
    if(agentRun!==run)return; // 旧 run 迟到收尾：不碰全局、不 pump、不清新 run 的 active
    statusEl.textContent=run.unconfirmedStop
      ?'⏹ 未确认停止：进程树可能仍在运行，已完成步骤与已改文件保留；确认终止前不会开始下一任务'
      :(run.aborted?'⛔ Agent 已中止（快照创建失败，未执行任何修改，无快照不可回滚）'
      :(run.stopped?'⏹ Agent 已停止（已完成步骤与已改文件保留）'
      :(run.reviewVerdict==='issues'?'⚠️ Agent 已答完，但 Reviewer 发现问题（见审查结论，不算已通过）'
      :(run.reviewVerdict==='unparsed'?'⚠️ Agent 已答完，Reviewer 结论未解析（不宣称审查通过）'
      :(run.reviewVerdict==='failed'?'⚠️ Agent 已答完，Reviewer 未完成审查（不宣称已审查）'
      :(run.truncated?'⚠️ Agent 回复被截断':'✅ Agent 完成'))))));
    var discard=run.discard,toolLog=run.toolLog.slice(),mySnap=run.snapId;
    /* v4.4.29：失败/停止/截断/空回复保留断点+结束原因，可点
     * 继续任务接上；只有正常答完才清 pending（旧版一律清，
     * 任务链一断进度全丢、检测页无原因）。 */
    var disp=(typeof agentEndDisposition==='function')
      ?agentEndDisposition(finalText,run):{keep:false,reason:'正常完成'};
    var pt=pendingTask();
    if(pt&&pt.kind==='agent'&&pt.text===text){
      if(disp.keep){
        pt.endReason=disp.reason;pt.endedAt=Date.now();
        pt.lastEvent={at:Date.now(),phase:'ended',step:run.step||0,
          detail:disp.reason};
        persistPendingTask(pt);
        if(typeof persistCheckpoint==='function')
          persistCheckpoint(run,msgs,'ended');
        pt=pendingTask();
        if(pt){pt.endReason=disp.reason;pt.endedAt=Date.now();
          persistPendingTask(pt);}
      }else persistPendingTask(null);
    }
    if(typeof recordTaskEvent==='function'&&!disp.keep)
      recordTaskEvent(run,'done','正常完成');
    try{if(B&&B.flightLogJs)B.flightLogJs('TASK','结束 step='+
      (run.step||0)+' 保留断点='+disp.keep+' 原因='+disp.reason)}catch(e){}
    if(!discard&&run.pendingInject&&run.pendingInject.length){
      // 未被带入的插入要求（停止/审查阶段插入等）一律转队首，不丢失
      // 插入要求还没带入就停止：转到队首，不丢失
      var injects=run.pendingInject.splice(0).map(function(x){
        return '【中途插入要求，请结合原任务继续】'+x});
      enqueueChatMany(injects,true); /* 上限明示，未入队不静默丢 */
    }
    agentRun=null;setChatBusy(false);
    if(mySnap&&B){try{
      if(B.clearActiveSnapshotIf)B.clearActiveSnapshotIf(run.snapWs,mySnap,run.snapOwner);
      else if(B.clearActiveSnapshot)B.clearActiveSnapshot();
    }catch(e){}}
    if(!discard){
      var histText=finalText||'(Agent 任务结束)';
      if(toolLog.length){
        var logText=toolLog.join('\n');
        if(logText.length>3000)logText=logText.slice(0,1400)+
          '\n…(工具过程共 '+toolLog.length+' 条已压缩)…\n'+logText.slice(-1400);
        histText+='\n【工具过程摘要】\n'+logText;
      }
      chatHistory.push({role:'user',content:text});
      chatHistory.push({role:'assistant',content:histText});
      if(chatHistory.length>20)chatHistory=chatHistory.slice(-20);
    }
    autosave();
    if(!discard&&mySnap){
      var snapWsAtFinish=run.snapWs;
      var card=document.createElement('div');card.className='chat-ai';
      card.innerHTML='↩️ 本任务快照 '+esc(mySnap)+'（'+esc(snapWsAtFinish)+'，作用范围=工作区内除排除区 out/_splits/.snapshots 等外，区外改动不在回滚范围） <button class="ghost">看变更/回滚</button>';
      card.querySelector('button').onclick=function(){
        if(wsPath!==snapWsAtFinish){
          toast('快照在工作区 '+snapWsAtFinish+'，先切回该工作区再回滚（防回滚错区）');return}
        switchPage('files');snapChanges(mySnap,snapWsAtFinish)};
      $('chatLog').appendChild(card);
    }
    if(disp.keep&&!discard){
      var contCard=document.createElement('div');contCard.className='chat-ai';
      contCard.innerHTML='⚠️ 任务未完成（'+esc(disp.reason)+'），断点已保留到第 '+
        (run.step||0)+' 步。 <button class="ghost">▶ 继续任务（接上进度）</button>';
      contCard.querySelector('button').onclick=function(){
        if(typeof resumePendingTask==='function')resumePendingTask()};
      $('chatLog').appendChild(contCard);
    }
    try{pumpQueue()}catch(e){toast('下一条排队消息启动失败：'+((e&&e.message)||e))}
  }
  run.finish=finishAgent;
  var snapWs=wsPath;run.snapWs=snapWs;
  var snapPromise=snapWs?bridgeCall('snapshotBegin',[snapWs,text.slice(0,60),run.snapOwner],run):Promise.resolve('');
  function snapAbort(reason){
    // 第4步：快照 begin 失败中止任务（不警告后照常改），禁止宣称
    // 可回滚却没快照。未调模型、未执行任何修改。
    run.aborted=true;if(lastSnapWs===snapWs)lastSnapId='';
    var msg='快照创建失败，已中止本任务，未执行任何修改（无快照不可回滚，不冒充可回滚）：'+reason;
    toast(msg.slice(0,120));
    var el=document.createElement('div');el.className='chat-ai';
    el.textContent='⛔ '+msg;$('chatLog').appendChild(el);
    finishAgent('('+msg+')');
  }
  snapPromise.then(function(snapRaw){
    // snapshotBegin 返回首行 id、后续行快照范围报告（P2-1）
    var snapLines=String(snapRaw||'').split('\n');
    var snapId=snapLines[0]||'';
    var snapScope=snapLines.slice(1).join('\n');
    var snapParsed=parseResult(snapRaw);
    var snapOk=!!snapId&&snapParsed.status!=='failed'
      &&String(snapId).indexOf('ERROR')!==0;
    if(agentRun!==run||run.finished){
      // begin 迟到且本 run 已结束：按 (ws,id,owner) 清自己的 active，
      // 新 run 的 active 不会被误清（Java 侧三者全对才清）
      if(snapOk&&B&&B.clearActiveSnapshotIf){
        try{B.clearActiveSnapshotIf(snapWs,snapId,run.snapOwner)}catch(e){}}
      return;
    }
    if(run.stopped){
      if(snapOk)run.snapId=snapId; // finishAgent 按 (ws,id,owner) 清自己的 active
      finishAgent(run.unconfirmedStop?'(未确认停止，快照阶段已结束，进程树确认前不开始下一任务)':'(被用户停止，快照阶段已结束)');return}
    if(!snapWs){
      msgs[0].content+='\n【快照】未选择工作区，本任务无工作区快照，修改不可回滚（无 active 快照，当前改动不进入回滚范围），须向用户明示。工作区外路径写操作结果会标注不在回滚范围。';
      var warnEl=document.createElement('div');warnEl.className='queue-item';
      warnEl.textContent='⚠️ 未选择工作区：本任务无快照，修改不可回滚';
      $('chatLog').appendChild(warnEl);
      startLoop();return;
    }
    if(!snapOk){snapAbort(snapParsed.message||'快照创建返回空');return}
    run.snapId=snapId;lastSnapId=snapId;lastSnapWs=snapWs;
    var pt2=pendingTask();
    if(pt2&&pt2.kind==='agent'&&pt2.text===text){pt2.snapId=snapId;pt2.wsPath=snapWs;
      persistPendingTask(pt2)}
    if(typeof persistCheckpoint==='function')persistCheckpoint(run,msgs,'snapshot');
    msgs[0].content+='\n【快照】本任务快照 '+snapId+' 已创建，改坏可回滚。'
      +(snapScope?'\n'+snapScope:'')
      +'\n工作区外/排除区路径的写操作结果会标注不在回滚范围，须向用户明示。';
    if(snapScope){
      var scopeEl=document.createElement('div');scopeEl.className='queue-item';
      scopeEl.textContent='↩️ '+snapScope;
      $('chatLog').appendChild(scopeEl);
    }
    startLoop();
  }).catch(function(e){
    // 快照链抛错同 begin 失败：中止任务，不挂死也不照常改
    if(agentRun!==run||run.finished)return;
    if(run.stopped){finishAgent('(被用户停止)');return}
    if(!snapWs){startLoop();return}
    snapAbort(String((e&&e.message)||e));
  });
  /* 迭代9 Planner：快照后、主循环前独立模型规划。规划失败明示并由
   * 主 Agent 按原任务继续（不宣称有计划）；解析出步骤则写入共享
   * task 状态（task_plan_v35 + todo），主 Agent 按计划执行并更新。 */
  function startLoop(){
    /* 断点恢复已有工具进度：跳过 Planner 重规划。旧版每次继续
     * 都先重跑 Planner，规划阶段再被中断就循环卡在规划、主任务
     * 一步不动（15:35 Planner 中断实证）；原计划已在断点消息里。 */
    if(resumeCkpt&&(resumeCkpt.step>0||resumeCkpt.toolLog.length)){
      if(typeof recordTaskEvent==='function')recordTaskEvent(run,'resume',
        '断点恢复跳过 Planner 重规划，接上第 '+resumeCkpt.step+' 步');
      var skipEl=document.createElement('div');skipEl.className='queue-item';
      skipEl.textContent='▶ 断点恢复：已有第 '+resumeCkpt.step+
        ' 步进度，跳过 Planner 重规划，直接接上主任务';
      $('chatLog').appendChild(skipEl);
      loop();return}
    if(!run.multi){loop();return}
    if(agentRun!==run||run.finished)return;
    if(run.stopped){finishAgent('(被用户停止)');return}
    run.phase='planner';run.modelStartedAt=Date.now();
    if(typeof recordTaskEvent==='function')recordTaskEvent(run,'planner','Planner 独立规划中');
    if(typeof persistCheckpoint==='function')persistCheckpoint(run,msgs,'planner');
    statusEl.textContent='Planner 独立规划中…（可点停止）';
    runPlanner(run,text,ctx,memoryText).then(function(plan){
      if(agentRun!==run||run.finished)return;
      if(run.stopped){finishAgent('(被用户停止，Planner 阶段已结束，未执行修改)');return}
      var planSaved=false,planSaveMsg='';
      if(plan.ok&&plan.steps.length&&!plan.planError&&typeof saveTaskPlan==='function'){
        planSaveMsg=saveTaskPlan(text,plan.steps);
        planSaved=String(planSaveMsg).indexOf('ERROR')!==0;
        if(planSaved&&typeof setProjectPlan==='function'&&
           !setProjectPlan(plan.steps.map(function(x){return x.title})))
          planSaveMsg+='（todo 清单保存失败，结构化计划已保存）';
        if(planSaved){run._planReady=true;
          if(typeof renderPlanCard==='function')renderPlanCard(run);}
      }
      run.multi.planner={status:!plan.ok?'failed'
          :(plan.planError?'done-invalid'
            :(plan.steps.length?(planSaved?'done':'done-unsaved'):'done-unparsed')),
        model:plan.model||'',error:plan.error||plan.planError||'',
        steps:plan.steps.length,saved:planSaved,at:Date.now()};
      if(plan.ok){
        var el=document.createElement('div');el.className='chat-ai md';
        el.innerHTML=mdLite('**Planner 计划**（'+plan.model+'）\n'+plan.text);
        $('chatLog').appendChild(el);
        if(plan.planError||(plan.steps.length&&!planSaved)){
          var note=document.createElement('div');note.className='queue-item queue-head';
          note.textContent='⚠️ Planner 计划未写入共享任务计划：'+
            (plan.planError||planSaveMsg)+'（计划文本已保留并交给主 Agent，不宣称已写入）';
          $('chatLog').appendChild(note);
        }else if(!plan.steps.length){
          var note2=document.createElement('div');note2.className='queue-item';
          note2.textContent='⚠️ Planner 未给出可解析的结构化步骤（计划文本已保留并交给主 Agent），共享任务计划未更新';
          $('chatLog').appendChild(note2);
        }
        msgs.push({role:'user',content:'【Planner 独立规划（'+plan.model+
          '）】\n'+plan.text+'\n请按此计划执行；偏离计划时说明原因。'+
          (planSaved?'共享计划已写入 task_plan，逐步用 task_step 更新状态（标 done 须带 output 证据）。'
            :'共享计划未写入（'+(plan.planError||planSaveMsg||'无结构化步骤')+
              '），不要宣称已写入；需要时自己用 task_plan 建合法计划。')});
      }else{
        var failEl=document.createElement('div');failEl.className='queue-item';
        failEl.textContent='⚠️ Planner 规划失败：'+plan.error+
          '。主 Agent 按原任务继续执行（无 Planner 计划，不宣称已规划）';
        $('chatLog').appendChild(failEl);
      }
      if(typeof saveMultiAgentState==='function')saveMultiAgentState(run.multi);
      loop();
    });
  }
  function loop(){
    // loop 同步段任何抛错都收尾（finish），不留 agentRun 占死队列
    try{loopInner()}catch(e){
      run.httpPending=false;
      if(agentRun===run&&!run.finished)
        finishAgent('(Agent 内部错误，已结束本任务：'+((e&&e.message)||e)+')');
    }
  }
  function loopInner(){
    if(agentRun!==run||run.finished)return;
    if(run.stopped){finishAgent('(被用户停止)');return}
    if(run.unconfirmedStop){
      // v4.4.26：等闸门确认后自动续跑，不再整任务中断。闸门由
      // pollKillConfirm 轮询 Java 复查自清（或超时/手工放行）；
      // 等待期间保持 busy+前台保活，用户点停止走 stopped 收尾。
      if(stopGateBlocked){
        if(!run.gateWaitSince)run.gateWaitSince=Date.now();
        if(Date.now()-run.gateWaitSince>180000){
          /* 闸门久等封顶：保留断点结束本轮，不无限挂着像中断；
           * 手工放行闸门后点继续任务接上。 */
          finishAgent('(未确认停止闸门等待超 3 分钟，断点已保留；手工放行闸门后点继续任务)');
          return;}
        statusEl.textContent='⏸ 未确认停止：等进程树确认终止后自动继续（已等 '+
          Math.round((Date.now()-run.gateWaitSince)/1000)+
          ' 秒，超 3 分钟保留断点结束；可点停止，或手工放行闸门）…';
        if(!run._gateWaitLogged){run._gateWaitLogged=true;
          try{if(B&&B.flightLogJs)B.flightLogJs('GATE','Agent 等待闸门确认 step='+run.step)}catch(e){}}
        setTimeout(function(){
          if(agentRun===run&&!run.finished)loop()},2000);
        return;
      }
      run.unconfirmedStop=false;run._gateWaitLogged=false;run.gateWaitSince=0;
      statusEl.textContent='▶ 进程树已确认，Agent 自动继续…';
      try{if(B&&B.flightLogJs)B.flightLogJs('GATE','Agent 闸门放行自动续跑 step='+run.step)}catch(e){}
    }
    if(run.pendingInject&&run.pendingInject.length){
      var injects=run.pendingInject.splice(0);
      injects.forEach(function(x){
        msgs.push({role:'user',content:'【中途插入要求，请结合已完成步骤继续，不要重做已完成修改】'+x});
        if(run.toolLog.length<100)run.toolLog.push('- 中途插入：'+x.slice(0,120));
      });
      updatePendingInjects(run);
      statusEl.textContent='已带入 '+injects.length+' 条中途插入要求，继续执行…';
    }
    if(run.step++>=agentMaxSteps()){
      run.paused=true;run.phase='paused';
      var cid='cont'+(++seq);
      var pauseEl=document.createElement('div');pauseEl.className='chat-ai';
      pauseEl.innerHTML='已达 '+agentMaxSteps()+' 步上限（Agent 暂停中，排队消息等它结束或点停止 Agent）。<button class="ghost">▶ 继续执行</button>';
      $('chatLog').appendChild(pauseEl);
      setChatBusy(true);
      run.resume=function(){
        if(agentRun!==run||run.finished||run.stopped||!run.paused)return;
        var btn=pauseEl.querySelector('button');if(btn)btn.disabled=true;
        run.paused=false;run.step=0;setChatBusy(true);loop()};
      pauseEl.querySelector('button').onclick=function(){run.resume()};
      return;
    }
    run.phase='model';run.httpPending=true;run.modelStartedAt=Date.now();
    run.phaseDetail='等待模型（第 '+run.step+' 步）';
    if(typeof recordTaskEvent==='function')recordTaskEvent(run,'model',run.phaseDetail);
    if(typeof persistCheckpoint==='function')persistCheckpoint(run,msgs,'model');
    statusEl.textContent='Agent 第 '+run.step+' 步：等待模型…';
    if(!B||!B.httpPost){run.httpPending=false;finishAgent('(无网络桥)');return}
    var streamEl=null;
    httpStreamTracked(aiChatUrl(s.baseUrl),
      {'Content-Type':'application/json','Authorization':'Bearer '+s.key},
      JSON.stringify({model:s.model,temperature:0,messages:compressMsgs(msgs),stream:true,
        tools:agentToolsAll(run),tool_choice:'auto'}),
      {onId:function(id){run.httpId=id},
       registerCancel:function(fn){run.httpCancelFn=fn},
       onDelta:function(acc){statusEl.textContent='Agent 第 '+run.step+' 步：流式接收 思考 '+acc.reasoning.length+' 字 · 回答 '+acc.content.length+' 字'+(acc.toolCalls.length?' · 工具调用拼装中':'');
         if(acc.content&&!run.discard){
           setPartial(run,{kind:'agent',text:text,answer:acc.content,at:Date.now()});
           persistPartialThrottled(false);}
         if(acc.content){if(!streamEl){streamEl=document.createElement('div');streamEl.className='chat-ai md';$('chatLog').appendChild(streamEl)}
           /* 超长流式纯文本渲染，防每 chunk 全量 mdLite O(n^2) */
           if(acc.content.length>20000)streamEl.textContent=acc.content;
           else streamEl.innerHTML=mdLite(acc.content)}}})
    .then(function(r){
      if((r.streamUnsupported||(!r.ok&&!r.gotChunk&&!r.cancelled&&[400,404,422].indexOf(r.status)>=0))&&!run.stopped){
        statusEl.textContent='接口不支持流式，改非流式重试…';
        return httpPostTracked(aiChatUrl(s.baseUrl),
          {'Content-Type':'application/json','Authorization':'Bearer '+s.key},
          JSON.stringify({model:s.model,temperature:0,messages:compressMsgs(msgs),
            tools:agentToolsAll(run),tool_choice:'auto'}),
          {onId:function(id){run.httpId=id},registerCancel:function(fn){run.httpCancelFn=fn}});
      }
      if(streamEl)streamEl.remove(); /* 残留气泡一律清掉，最终正文/错误另行渲染，不重复不冒充 */
      return r;})
    .then(function(r){
      run.httpPending=false;run.httpCancelFn=null;
      if(agentRun!==run||run.finished)return;
      run.phase='tool';
      if(r.cancelled&&run._modelWatchdog&&!run.stopped){
        run._modelWatchdog=false;
        var wdLimit=run.modeCfg?run.modeCfg.repairRounds:3;
        if((run.retries||0)<wdLimit){
          run.retries=(run.retries||0)+1;run.step--;
          statusEl.textContent='⏱ 模型调用超时已取消，第 '+run.retries+'/'+
            wdLimit+' 次重试…';
          if(typeof recordTaskEvent==='function')recordTaskEvent(run,'retry',
            '模型单次调用超 10 分钟取消重试 '+run.retries+'/'+wdLimit);
          run.retryTimer=setTimeout(function(){run.retryTimer=null;
            if(agentRun===run&&!run.finished)loop()},2000);return;}
        finishAgent('(模型单次调用多次超时，断点已保留，可点继续任务重试)');
        return;}
      if(run.stopped||r.cancelled){
        var partialText=(r.acc&&r.acc.content)?r.acc.content:'';
        if(partialText&&!run.discard){
          var keepEl=document.createElement('div');keepEl.className='chat-ai md';
          keepEl.innerHTML=mdLite(partialText+'\n\n⏹（已停止，以上为停止前已收到的半截回答，未答完）');
          $('chatLog').appendChild(keepEl);
        }
        var stopNote=r.unconfirmed
          ?'被用户停止，模型请求未确认终止（Java 未在宽限内确认，迟到结果已丢弃）'
          :'被用户停止，模型请求已确认终止';
        if(r.unconfirmed)run.unconfirmedStop=true;
        finishAgent(partialText
          ?'('+stopNote+'；以下为停止前已收到的半截回答，未答完)\n'+partialText
          :'('+stopNote+')');return}
      var retryLimit=run.modeCfg?run.modeCfg.repairRounds:3;
      var emptyResp=!r.ok&&r.status===200&&/空响应|只有思考|无正文|不是合法 JSON/.test(String(r.body||''));
      if(!r.ok&&(r.status===408||r.status===429||r.status>=500||emptyResp||(!r.status&&!r.timedOut&&!r.cancelled&&!run.stopped))&&(run.retries||0)<retryLimit){
        run.retries=(run.retries||0)+1;run.step--;
        statusEl.textContent='HTTP '+r.status+'，第 '+run.retries+'/'+retryLimit+
          ' 次自动修复重试…（可点停止，等待期停止立即收尾）';
        run.retryTimer=setTimeout(function(){run.retryTimer=null;
          if(run.stopped){if(agentRun===run&&!run.finished)finishAgent('(被用户停止)');return}
          loop()},Math.min(15000,2000*Math.pow(2,run.retries-1)));return;
      }
      run.retries=0;
      if(!r.ok){
        var errEl=document.createElement('div');errEl.className='chat-ai';
        errEl.textContent='Agent 请求失败（HTTP '+r.status+'）：'+String(r.body).slice(0,400)+
          '\n接口可能不支持 tool calling，可取消 Agent 模式用普通聊天，或点发送重试。';
        $('chatLog').appendChild(errEl);
        finishAgent('(请求失败)');return;
      }
      var d;try{d=JSON.parse(r.body)}catch(e){
        var rawEl=document.createElement('div');rawEl.className='chat-ai';
        rawEl.textContent='Agent 响应不是 JSON（不报成功）：'+String(r.body).slice(0,2000);
        $('chatLog').appendChild(rawEl);
        finishAgent('(响应不是 JSON，任务未完成)');return}
      var choice=aiChoiceOf(d);
      if(choice.error&&/空|无 choices/.test(choice.error)&&
         (run.emptyRetries||0)<(run.modeCfg?run.modeCfg.repairRounds:3)){
        run.emptyRetries=(run.emptyRetries||0)+1;run.step--;
        statusEl.textContent='模型空响应，第 '+run.emptyRetries+' 次自动重试…';
        if(typeof recordTaskEvent==='function')recordTaskEvent(run,'retry',
          '模型空响应重试 '+run.emptyRetries);
        run.retryTimer=setTimeout(function(){run.retryTimer=null;
          if(agentRun===run&&!run.finished)loop()},600);return;}
      if(choice.error){
        var errEl2=document.createElement('div');errEl2.className='chat-ai';
        errEl2.textContent='Agent 请求失败（HTTP 200 错误/空响应，不报成功）：'+choice.error.slice(0,500);
        $('chatLog').appendChild(errEl2);
        finishAgent('(请求失败：'+choice.error.slice(0,200)+')');return}
      var msg=choice.msg||{};
      var contentText=aiTextOf(msg.content);
      /* 有正文或工具调用即非空回复：空回复重试计数清零，
       * 只数连续空回复，不全程累计提前放弃。 */
      if(contentText.trim()||(Array.isArray(msg.tool_calls)&&msg.tool_calls.length))
        run.emptyRetries=0;
      if(contentText){
        var msgEl=document.createElement('div');msgEl.className='chat-ai md';
        msgEl.innerHTML=mdLite(contentText);$('chatLog').appendChild(msgEl);
      }
      if(msg.tool_calls!==undefined&&msg.tool_calls!==null&&!Array.isArray(msg.tool_calls)){
        // tool_calls 非数组：不执行、把结构错误回模型让它重发（步数上限兜底防死循环）
        msgs.push({role:'assistant',content:contentText});
        msgs.push({role:'user',content:'ERROR: 你上一条回复的 tool_calls 结构不合法（应为数组），已跳过、未执行任何工具。请重新以合法 tool_calls 调用，或直接文字回答。'});
        loop();return;
      }
      var calls=msg.tool_calls||[];
      if(!calls.length&&run.pendingInject&&run.pendingInject.length){
        msgs.push({role:'assistant',content:contentText});
        loop();return}
      if(!calls.length&&!contentText.trim()){
        /* 空回复无工具：旧版直接当完成结束、任务像被中断。
         * 自动重试并明确要求继续，耗尽保留断点。 */
        if((run.emptyRetries||0)<(run.modeCfg?run.modeCfg.repairRounds:3)){
          run.emptyRetries=(run.emptyRetries||0)+1;
          msgs.push({role:'user',content:'【系统】你上一条回复为空且未调用工具，任务未完成。请从当前进度继续：需要信息就调用工具，已完成就给出完整结论，不要空回复。'});
          statusEl.textContent='模型空回复，第 '+run.emptyRetries+' 次自动重试…';
          if(typeof recordTaskEvent==='function')recordTaskEvent(run,'retry',
            '模型空回复无工具重试 '+run.emptyRetries);
          loop();return;}
        finishAgent('(模型连续空回复，断点已保留，可点继续任务)');return;}
      if(!calls.length){
        if(choice.finishReason==='length'){
          chatSink.html='<div class="queue-item">⚠️ 回复因长度上限被截断，任务可能未完成，可发送“继续”</div>';
          run.truncated=true;}
        finishAgent(contentText);return}
      // 校验+净化每个 tool_call：无 function / arguments 非合法 JSON / 缺字段一律跳过不执行，
      // 以 ERROR tool 结果回模型；回传的 assistant 消息只含净化结构，防下一轮被接口整单拒绝。
      // 缺/重复 id 修复生成（保证 tool 结果配对），name+arguments 合法时照常执行。
      var seenIds={},norm=calls.map(function(c,i){
        var err='',name='',args={},argsStr='{}',id='';
        if(!c||typeof c!=='object'||Array.isArray(c))err='tool_call 不是对象';
        else{
          if(typeof c.id==='string'&&c.id)id=c.id;
          else if(typeof c.id==='number')id=String(c.id);
          if(!c.function||typeof c.function!=='object'||Array.isArray(c.function))
            err='缺少 function 对象';
          else if(typeof c.function.name!=='string'||!c.function.name)
            err='缺少 function.name';
          else{
            name=c.function.name;
            var raw=c.function.arguments;
            if(raw===undefined||raw===null||raw===''){args={};argsStr='{}'}
            else if(typeof raw==='string'){
              try{args=JSON.parse(raw)}catch(e){err='arguments 不是合法 JSON（'+e.message+'）'}
              if(!err){
                if(!args||typeof args!=='object'||Array.isArray(args))
                  err='arguments 解析后不是对象';
                else argsStr=raw;
              }
            }else if(typeof raw==='object'&&!Array.isArray(raw)){
              args=raw;argsStr=JSON.stringify(raw);
            }else err='arguments 类型不合法';
          }
        }
        if(!id)id='call_invalid_'+run.step+'_'+i;
        for(var k=1,base=id;seenIds[id];k++)id=base+'_'+k;
        seenIds[id]=true;
        return {id:id,name:name||'invalid_tool_call',args:args,error:err,
          call:{id:id,type:'function',
            function:{name:name||'invalid_tool_call',arguments:err?'{}':argsStr}}};
      });
      /* 工具循环护栏：单批上限 20（与断点存档 tool_calls 封顶
       * 对齐，超批执行了也存不进断点、恢复会重复写）；同批相同
       * 写调用只执行第一条；相同调用连续第 4 次拦截（防模型
       * 原地打转烧步数/重复副作用，换参数或先做别的即清零）。
       * 被拦调用仍回 tool 结果配对，不执行明示。 */
      var batchWriteSeen={};
      norm.forEach(function(n,i){
        if(n.error)return;
        var sig=n.name+'\n'+n.call.function.arguments;
        if(i>=20){n.blocked='单批工具调用超过 20 个上限，本条未执行；请分批调用';return}
        if(toolIsWrite(n.name)&&batchWriteSeen[sig]){
          n.blocked='同批重复写调用（与本批前一条相同），本条未重复执行';return}
        if(toolIsWrite(n.name))batchWriteSeen[sig]=1;
        if(run._lastToolSig===sig&&(run._toolSigRun||0)>=3){
          n.blocked='相同工具调用已连续执行 3 次仍无进展，本条未执行；请换参数/换工具/先核查现状，不要原样重试';return}
        if(run._lastToolSig===sig)run._toolSigRun=(run._toolSigRun||0)+1;
        else{run._lastToolSig=sig;run._toolSigRun=1}
      });
      msgs.push({role:'assistant',content:contentText,
        tool_calls:norm.map(function(n){return n.call})});
      if(typeof persistCheckpoint==='function')persistCheckpoint(run,msgs,'tool');
      /* 同批工具执行：连续只读真并行（上限 modeCfg.maxParallel，
       * Scheduler.canRunParallelDetail 判定），写工具/畸形调用串行屏障；
       * 结果按原顺序回 msgs，配对不乱。 */
      function executeOne(n){
        if(agentRun!==run||run.finished||run.stopped)
          return Promise.resolve(null);
        if(n.error||n.blocked){
          var badCard=document.createElement('div');badCard.className='queue-item';
          badCard.textContent=n.blocked
            ?'⚠️ 工具调用已拦截未执行：'+n.blocked
            :'⚠️ 畸形 tool_call 已跳过未执行：'+n.error;
          $('chatLog').appendChild(badCard);
          if(run.toolLog.length<100)
            run.toolLog.push(n.blocked
              ?'- 工具调用已拦截：'+n.blocked
              :'- 畸形 tool_call 已跳过：'+n.error);
          return Promise.resolve({n:n,content:n.blocked
            ?'ERROR: '+n.blocked
            :'ERROR: 畸形 tool_call 已跳过、未执行：'+n.error+
            '。请重新以合法 tool_calls 调用（function.name 必填，arguments 须为合法 JSON 对象字符串），或直接文字回答。'});
        }
        run.phaseDetail='工具 '+n.name+' 执行中（第 '+run.step+' 步）';
        if(typeof recordTaskEvent==='function')recordTaskEvent(run,'tool',run.phaseDetail);
        var card=document.createElement('div');card.className='queue-item';
        var t0=Date.now();
        card.textContent=''+n.name+' '+JSON.stringify(n.args).slice(0,120)+' · 执行中 0s';
        $('chatLog').appendChild(card);
        var timer=setInterval(function(){
          card.textContent=''+n.name+' · 执行中 '+Math.round((Date.now()-t0)/1000)+'s（可点停止）';
        },500);
        run.toolPending++;
        return Promise.resolve().then(function(){return runToolAsync(n.name,n.args,run)})
        .then(function(result){
          run.toolPending--;clearInterval(timer);
          card.textContent=''+n.name+' · '+Math.round((Date.now()-t0)/1000)+'s · '+String(result).slice(0,160);
          if(run.toolLog.length<100)run.toolLog.push('- '+n.name+'：'+
            String(result).replace(/\s+/g,' ').slice(0,160));
          return {n:n,content:toolResultForModel(n.name,result)};
        },function(e){
          run.toolPending--;clearInterval(timer);
          var errText='ERROR: 工具执行失败：'+((e&&e.message)||e);
          card.textContent=''+n.name+' · '+errText.slice(0,160);
          if(run.toolLog.length<100)run.toolLog.push('- '+n.name+'：'+errText.slice(0,160));
          return {n:n,content:toolResultForModel(n.name,errText)};
        });
      }
      function isParallelRead(n){
        if(n.error||n.blocked||toolIsWrite(n.name))return false;
        if(typeof TaskEngine!=='undefined'&&TaskEngine.canRunParallelDetail){
          var d=TaskEngine.canRunParallelDetail(
            {id:'a',tool:n.name,readOnly:true},{id:'b',tool:n.name,readOnly:true});
          return d.ok;}
        return true;
      }
      var groups=[],gi=0;
      while(gi<norm.length){
        if(isParallelRead(norm[gi])){
          var grp=[];
          while(gi<norm.length&&isParallelRead(norm[gi])&&
                grp.length<((run.modeCfg&&run.modeCfg.maxParallel)||1))
            grp.push(norm[gi++]);
          groups.push(grp);
        }else groups.push([norm[gi++]]);
      }
      var chain=Promise.resolve();
      groups.forEach(function(grp){
        chain=chain.then(function(){
          if(agentRun!==run||run.finished||run.stopped)return;
          return Promise.all(grp.map(executeOne)).then(function(results){
            results.forEach(function(res){
              if(res)msgs.push({role:'tool',tool_call_id:res.n.id,content:res.content});
            });
          });
        });
      });
      chain.then(function(){
        if(typeof persistCheckpoint==='function')persistCheckpoint(run,msgs,'tool-done');
        loop()}).catch(function(e){
        // chain 任何意外抛错都 finish 收尾，队列不被占死
        if(agentRun===run&&!run.finished)
          finishAgent('(Agent 内部错误，已结束本任务：'+((e&&e.message)||e)+')');
      });
    }).catch(function(e){
      run.httpPending=false;run.httpCancelFn=null;
      if(agentRun===run&&!run.finished)
        finishAgent('(Agent 内部错误，已结束本任务：'+((e&&e.message)||e)+')');
    });
  }
}


/* ---- 迭代9 角色模型调用：Planner/Reviewer 独立上下文、独立请求 ----
 * 复用现有 httpStreamTracked（流式）+ httpPostTracked（不支持流式时
 * 回退），不带 tools（角色只规划/审查，写操作只走主 Agent 的串行锁）。
 * 取消注册到 run.httpCancelFn、httpPending 占位，stopAgent 可真取消
 * 并等确认；失败/空响应明示 error，绝不合成成功文本。 */
function callRoleModel(role,sysPrompt,userPrompt,run){
  var rc=(typeof roleModelConfig==='function')?roleModelConfig(role):{cfg:aiConfig(),label:'当前模型'};
  if(rc.error)return Promise.resolve({ok:false,error:rc.error,model:'',label:''});
  var cfg=rc.cfg;
  if(!aiConfigOk(cfg))
    return Promise.resolve({ok:false,model:cfg.model||'',label:rc.label,
      error:'角色 '+role+' 的模型配置不完整（先补 AI 设置），未调用'});
  if(!B||(!B.httpPostStream&&!B.httpPost))
    return Promise.resolve({ok:false,model:cfg.model,label:rc.label,error:'无网络桥，未调用'});
  var msgs=[{role:'system',content:systemPromptVersionLine()+'\n'+sysPrompt},
            {role:'user',content:userPrompt}];
  var payload={model:cfg.model,temperature:0,messages:msgs,stream:true};
  run.httpPending=true;
  function done(res){run.httpPending=false;run.httpCancelFn=null;return res}
  function parseBody(body){
    var d=null;try{d=JSON.parse(body)}catch(e){}
    if(!d)return {ok:false,error:'角色 '+role+' 响应不是 JSON（不报成功）：'+String(body).slice(0,300)};
    var c=aiChoiceOf(d);
    if(c.error)return {ok:false,error:'角色 '+role+' 请求失败：'+c.error.slice(0,300)};
    var t=aiTextOf(c.msg&&c.msg.content);
    if(!t.trim())return {ok:false,error:'角色 '+role+' 空响应（无正文，不报成功）'};
    return {ok:true,text:t};
  }
  var streamP=B.httpPostStream
    ?httpStreamTracked(aiChatUrl(cfg.baseUrl),
       {'Content-Type':'application/json','Authorization':'Bearer '+cfg.key},
       JSON.stringify(payload),
       {onId:function(id){run.httpId=id},
        registerCancel:function(fn){run.httpCancelFn=fn},
        onDelta:function(acc){
          /* 主答 partial 在位时角色半截不覆盖（Reviewer 覆盖主答残留） */
          if(acc.content&&!run.discard&&
             !(typeof currentPartial!=='undefined'&&currentPartial&&
               partialOwner===run&&currentPartial.kind==='agent')){
            /* owner/kind 隔离：角色半截不覆盖主 Agent partial，
             * 恢复时不并入主历史冒充主回答 */
            if(!run._rolePartialOwner||run._rolePartialOwner.role!==role)
              run._rolePartialOwner={run:run,role:role};
            setPartial(run._rolePartialOwner,
              {kind:role,text:run.text,answer:acc.content,at:Date.now()});
            persistPartialThrottled(false);}}})
    :Promise.resolve({ok:false,streamUnsupported:true,body:'无流式桥'});
  return streamP.then(function(r){
    if((r.streamUnsupported||(!r.ok&&!r.gotChunk&&!r.cancelled&&
        [400,404,422].indexOf(r.status)>=0))&&!run.stopped){
      var p2=JSON.parse(JSON.stringify(payload));delete p2.stream;
      return httpPostTracked(aiChatUrl(cfg.baseUrl),
        {'Content-Type':'application/json','Authorization':'Bearer '+cfg.key},
        JSON.stringify(p2),
        {onId:function(id){run.httpId=id},
         registerCancel:function(fn){run.httpCancelFn=fn}})
        .then(function(r2){
          if(run.stopped||r2.cancelled){
            if(r2.unconfirmed)run.unconfirmedStop=true;
            return done({ok:false,cancelled:true,model:cfg.model,label:rc.label,
              unconfirmed:!!r2.unconfirmed,
              error:'角色 '+role+' 调用被停止，未完成'
                +(r2.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'')});}
          if(!r2.ok)return done({ok:false,model:cfg.model,label:rc.label,
            error:'角色 '+role+' 请求失败（HTTP '+r2.status+'）：'+String(r2.body).slice(0,300)});
          var parsed=parseBody(r2.body);
          parsed.model=cfg.model;parsed.label=rc.label;
          return done(parsed);
        });
    }
    if(run.stopped||r.cancelled){
      if(r.unconfirmed)run.unconfirmedStop=true;
      var partial=(r.acc&&r.acc.content)?r.acc.content:'';
      return done({ok:false,cancelled:true,model:cfg.model,label:rc.label,
        unconfirmed:!!r.unconfirmed,
        text:partial,
        error:'角色 '+role+' 调用被停止，未完成'
          +(r.unconfirmed?'（Java 未确认终止，不宣称已确认停止）':'')
          +(partial?'（已收半截 '+partial.length+' 字，未当作完整结果）':'')});
    }
    if(!r.ok)return done({ok:false,model:cfg.model,label:rc.label,
      error:'角色 '+role+' 请求失败（HTTP '+r.status+'）：'+String(r.body).slice(0,300)});
    var parsed2=parseBody(r.body);
    parsed2.model=cfg.model;parsed2.label=rc.label;
    return done(parsed2);
  }).catch(function(e){
    return done({ok:false,model:cfg.model,label:rc.label,
      error:'角色 '+role+' 调用异常：'+((e&&e.message)||e)});
  });
}
/* Planner 步骤解析：只认 JSON 数组（可带代码围栏），元素为字符串或
 * {title,tool,readOnly,dependsOn}；解析不出返回 [] 明示未解析，
 * 不把散文硬拆成假步骤。 */
function parsePlanStepsDetailed(text){
  var t=String(text||'');
  var m=t.match(/```(?:json)?\s*([\s\S]*?)```/);
  var candidates=[];
  if(m)candidates.push(m[1]);
  var a=t.indexOf('['),b=t.lastIndexOf(']');
  if(a>=0&&b>a)candidates.push(t.slice(a,b+1));
  for(var i=0;i<candidates.length;i++){
    var arr=null;try{arr=JSON.parse(candidates[i])}catch(e){continue}
    if(!Array.isArray(arr))continue;
    if(arr.length>100)return {steps:[],error:'Planner 步骤超过 100 步，已拒绝'};
    for(var di=0;di<arr.length;di++){
      var dx=arr[di];
      var dxFields=isObj(dx)?['dependsOn','deps','dependencies']
        .filter(function(k){return dx[k]!==undefined}):[];
      var dxDeps=dxFields.length?dx[dxFields[0]]:undefined;
      if(isObj(dx)&&dxFields.some(function(k){
           return !Array.isArray(dx[k])||
             dx[k].some(function(d){return typeof d!=='string'||!d})}))
        return {steps:[],error:'Planner 步骤 '+(dx.id||('s'+(di+1)))+
          ' 的 dependsOn 须为步骤 id 字符串数组，收到非数组/非字符串已拒绝（不静默丢依赖）'};
      if(dxFields.length>1&&dxFields.some(function(k){
           var a=dx[k],b=dxDeps;return a.some(function(d){return b.indexOf(d)<0})||b.some(function(d){return a.indexOf(d)<0})}))
        return {steps:[],error:'Planner 步骤 '+(dx.id||('s'+(di+1)))+
          ' 同时给了 dependsOn/deps/dependencies 且不一致，已拒绝（不静默丢依赖）'};
    }
    var steps=arr.map(function(x,j){
      if(typeof x==='string')return {id:'s'+(j+1),title:x.slice(0,300)};
      if(isObj(x)&&(x.title||x.text)){
        var tool=String(x.tool||'');
        return {id:String(x.id||('s'+(j+1))),
        title:String(x.title||x.text).slice(0,300),
        tool:tool,
        /* readOnly 按工具规格，不信模型自报；无工具才用自报，未知工具按写 */
        readOnly:tool?!!(typeof TOOL_SPECS!=='undefined'&&TOOL_SPECS[tool]&&TOOL_SPECS[tool].readOnly)
          :x.readOnly===true,
        verify:String(x.verify||x.verification||''),
        artifact:String(x.artifact||''),optional:x.optional===true,
        dependsOn:Array.isArray(x.dependsOn)?x.dependsOn.slice():Array.isArray(x.deps)?x.deps.slice():Array.isArray(x.dependencies)?x.dependencies.slice():[]};
      }
      return null;
    }).filter(Boolean);
    if(!steps.length)continue;
    /* 重复 id/自依赖/缺失依赖/依赖环拒绝：不保存、不宣称已写入 */
    if(typeof TaskEngine!=='undefined'&&TaskEngine.validatePlan){
      var v=TaskEngine.validatePlan(steps.map(function(x){
        return Object.assign({},x,{verification:x.verify||'Planner 步骤',
          expectedArtifacts:x.artifact?[x.artifact]:['计划步骤产物']})}));
      if(!v.ok)return {steps:steps,error:'Planner 计划校验拒绝：'+v.errors.join('；')};
    }else{
      var seen={};
      for(var q=0;q<steps.length;q++){
        if(seen[steps[q].id])return {steps:steps,error:'Planner 计划步骤 id 重复: '+steps[q].id};
        seen[steps[q].id]=1;}
    }
    return {steps:steps,error:''};
  }
  return {steps:[],error:''};
}
function parsePlanSteps(text){return parsePlanStepsDetailed(text).steps}
function runPlanner(run,text,ctx,memoryText){
  var toolNames=(typeof AGENT_TOOLS_V26!=='undefined')
    ?filterToolsForGroups(AGENT_TOOLS_V26,run)
      .map(function(t){return t.function.name}).join(','):'';
  var sys='你是 Planner（规划角色）：只做规划，不执行、不声称已修改任何文件。'+
    '基于任务与上下文给出可执行计划：先只读定位、再写操作串行、最后打包/安装/日志验证；'+
    '标明风险与验证方式。输出先用一小段说明，然后给出 JSON 数组步骤（代码围栏包裹），'+
    '元素为 {"id":"s1","title":"...","tool":"工具名或空","readOnly":true/false,'+
    '"dependsOn":["前置步骤id"],"verify":"验证方式","artifact":"预期产物"}；'+
    'id 必须唯一、dependsOn 只能引用已声明 id 且不得成环，否则计划会被拒绝不保存。'+
    '可用工具：'+toolNames+'。'+
    '工作模式：'+(run.workMode==='inject'?'插件注入（不改包）':'改包')+'；工作区：'+(wsPath||'未选择');
  var hist=(typeof chatHistory!=='undefined'?chatHistory.slice(-6):[])
    .map(function(m){return m.role+': '+String(m.content).slice(0,500)}).join('\n');
  var existing=(typeof taskPlanV35==='function'&&taskPlanV35())
    ?JSON.stringify(taskPlanV35()).slice(0,1500):'（暂无）';
  var user='任务：'+text+'\n'+(ctx||'')+
    '\n当前目标：'+(current?((current.name||'')+' ('+(knownPkg()||'包名待校正')+')'):'未选择')+
    '\n当前打开文件：'+(typeof editPath!=='undefined'&&editPath?editPath:'无')+
    '\n中途插入要求：'+((run.pendingInject||[]).join('；')||'无')+
    '\n已有结构化计划：'+existing+
    '\n最近对话：\n'+(hist||'（无）')+
    '\n项目记忆：'+(memoryText?String(memoryText).slice(0,2000):'（暂无）');
  return callRoleModel('planner',sys,user,run).then(function(r){
    if(!r.ok)return {ok:false,error:r.error,model:r.model||'',steps:[],text:r.text||''};
    var parsed=parsePlanStepsDetailed(r.text);
    return {ok:true,text:r.text,model:r.label||r.model,
      steps:parsed.steps,planError:parsed.error};
  });
}
function runReviewer(run,text,finalText){
  var sys='你是 Reviewer（审查角色）：只审查，不执行修改。核对主 Agent 的结论与工具过程是否一致：'+
    '只有工具结果 verified 才能算已验证；partial/unverified/failed 不得宣称成功；'+
    '检查是否漏了打包/安装/日志验证、是否夸大。输出第一行写 verdict: pass 或 verdict: issues，'+
    '随后列问题（无问题写明依据）。证据不足时判 issues 并说明缺什么。';
  var user='原任务：'+text+'\n【工具过程】\n'+((run.toolLog||[]).join('\n')||'（无工具记录）')+
    '\n【主 Agent 结论】\n'+String(finalText||'').slice(0,6000);
  return callRoleModel('reviewer',sys,user,run).then(function(r){
    if(!r.ok)return {ok:false,error:r.error,model:r.model||'',verdict:''};
    var vm=r.text.match(/verdict\s*[:：]\s*(pass|issues)/i);
    return {ok:true,text:r.text,model:r.label||r.model,
      verdict:vm?vm[1].toLowerCase():'unparsed'};
  });
}
