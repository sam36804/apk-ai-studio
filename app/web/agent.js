function updatePendingInjects(run){
  var pt=pendingTask();
  if(pt&&pt.kind==='agent'&&pt.text===run.text){
    pt.injects=(run.pendingInject||[]).slice();persistPendingTask(pt)}
}
function sendAgent(text,s){
  var queueReason=agentRun?'Agent 已在跑/停止确认中':
    stopGateBlocked?'未确认停止：进程树可能仍在运行':
    unpackInFlight>0?'解包中':
    manualBusy>0?'手工修改进行中':
    termBusyNow()?'终端命令运行中':
    (typeof editSaving!=='undefined'&&editSaving)?'编辑器保存中':'';
  if(queueReason){chatQueue.push(text);renderQueue();
    toast(queueReason+'，已排队，完成后自动开始（快照不抢跑）');return}
  chatSink.html='<div class="chat-me">'+esc(text)+'</div>';
  var ctx=(report&&reportForWs===wsPath)?(reportRestored?'当前 APK 报告（恢复的旧报告，可能已过期）：':'当前 APK 报告：')+trunc(JSON.stringify(report),6000):'';
  var skill=SKILLS[$('skillSel').value]||'';
  var memoryText=projectMemory();
  var mandatory='【运行环境与硬性规则】你运行在用户手机的「APK AI 工坊」App 内，拥有真实工具，可直接读写工作区（'+(wsPath||'未选择')+'）、执行 shell/root、搜 Dex（classes 含已定义与仅引用类；per-dex errors 时 total 为部分总数）、改 Manifest（versionName 任意长度/权限/exported，warnings 须转告用户）、dex/arsc 字符串整串精确匹配等长替换（非子串）、打包、安装、启动、抓崩溃日志（grab_logcat 结果已附带崩溃段标注：无 FATAL 时明示未见崩溃，不要把错误段当崩溃）。图标替换/split 合并为实验功能，split 不合并 arsc/dex，须向用户明示限制。禁止声称不能写入/只能给脚本。局部文本修改优先 replace_text（精确旧文本+命中次数校验+原子写入），仅新增文件/整文件重写用 write_file；不得用猜测旧文本强行补丁，匹配失败先重读文件。修改类任务必须实际调用工具完成并回报产物路径大小。改包闭环：改→pack_apk→install_apk（已含启动探活）→看结果，失败读崩溃段继续修。工具结果首行[状态: verified/unverified/partial/failed]是档位：只有 verified 可宣称成功且已验证，unverified/partial 必须明示未验证/部分完成，failed 读原因修复。快照状态见系统消息末尾标注：只有标注快照成功才可宣称可回滚，无快照时明示不可回滚。多步先 todo_write 建结构化计划并维护状态；开始前读 project_memory_read（系统提示已注入当前记忆），结束前把新确认的架构/构建命令/决策/未解决问题用 project_memory_write mode=append 写回，不确定标待确认、不覆盖已有有效信息，禁止保存密钥/口令。加固厂商只能引用分析报告 packer/packerEvidence 原文：报告未给出或与特征文件对不上时只报特征文件、明示厂商未确认，禁止凭 so 名自行归属厂商。边界：脱壳改 isVIP 解锁会员类不做。'+(typeof Loop34!=='undefined'?'\n'+Loop34.loopSystemPrompt():'');
  var msgs=[{role:'system',content:($('sysPrompt').value.trim()||'你是 Android APK 分析修改助手。')+'\n'+mandatory+'\n'+skill+'\n【当前项目长期记忆】\n'+(memoryText||'（暂无；多步开发任务请先检查项目结构并逐步建立）')+'\n当前分析目标：'+(current?((current.name||'')+' ('+(knownPkg()||'包名待分析校正')+')'):'未选择')+'\n工作区：'+wsPath+'\n'+ctx}]
    .concat(chatHistory.slice(-10).map(function(m){
      return {role:m.role,content:summarizeToolText(m.content,1500)}}))
    .concat([{role:'user',content:text}]);
  // run 对象全程捕获：所有回调先比对 agentRun===run，旧 run 回调绝不碰新 run
  var run={stopped:false,stopping:false,httpId:'',httpCancelFn:null,httpPending:false,toolPending:0,
    currentCallId:'',mcpHttpId:'',step:0,phase:'snapshot',paused:false,discard:false,
    finished:false,toolLog:[],finish:null,snapId:'',snapWs:'',snapOwner:'r'+(++seq)+'_'+Date.now(),
    unconfirmedStop:false,pendingBridge:{},statusEl:null,stopTimer:null,
    text:text,pendingInject:[],resume:null};
  agentRun=run;
  run.task=createTaskRecord(text,wsPath,knownPkg());run.pauseRequested=false;run.pauseWait=null;
  run.pauseTask=function(){if(run.finished||run.stopped)return;run.pauseRequested=true;
    run.task.status='paused';persistTask(run.task);renderTaskCard(run);
    statusEl.textContent='⏸ 任务已暂停（在途工具完成后停在边界，点继续恢复）'};
  run.resumeTask=function(){if(run.finished)return;run.pauseRequested=false;
    run.task.status='running';persistTask(run.task);renderTaskCard(run);
    if(run.pauseWait){var w=run.pauseWait;run.pauseWait=null;w()}};
  run.waitIfPaused=function(){if(!run.pauseRequested||run.stopped)return Promise.resolve();
    return new Promise(function(res){run.pauseWait=res})};
  persistPendingTask({kind:'agent',text:text,wsPath:wsPath,pkg:knownPkg(),
    startedAt:Date.now(),agent:true,snapId:'',injects:[]});
  setChatBusy(true);
  var statusEl=document.createElement('div');statusEl.className='queue-item';
  statusEl.textContent='🤖 Agent 执行中…（快照中，可点停止）';
  $('chatLog').appendChild(statusEl);
  run.statusEl=statusEl;renderTaskCard(run);
  function finishAgent(finalText){
    if(run.finished)return;
    run.finished=true;run.phase='done';
    if(run.stopTimer)clearInterval(run.stopTimer);
    if(agentRun!==run)return; // 旧 run 迟到收尾：不碰全局、不 pump、不清新 run 的 active
    statusEl.textContent=run.unconfirmedStop
      ?'⏹ 未确认停止：进程树可能仍在运行，已完成步骤与已改文件保留；确认终止前不会开始下一任务'
      :(run.aborted?'⛔ Agent 已中止（快照创建失败，未执行任何修改，无快照不可回滚）'
      :(run.stopped?'⏹ Agent 已停止（已完成步骤与已改文件保留）':(run.truncated?'⚠️ Agent 回复被截断':'✅ Agent 完成')));
    var discard=run.discard,toolLog=run.toolLog.slice(),mySnap=run.snapId;
    var pt=pendingTask();
    if(pt&&pt.kind==='agent'&&pt.text===text)persistPendingTask(null);
    if(!discard&&(run.stopped||run.aborted||run.unconfirmedStop)&&
       run.pendingInject&&run.pendingInject.length){
      // 插入要求还没带入就停止：转到队首，不丢失
      var injects=run.pendingInject.splice(0).map(function(x){
        return '【中途插入要求，请结合原任务继续】'+x});
      chatQueue.splice.apply(chatQueue,[insertHeadCount,0].concat(injects));
      insertHeadCount+=injects.length;renderQueue();
    }
    try{
      var tsk=run.task;
      tsk.status=run.unconfirmedStop?'failed':run.aborted?'failed':run.stopped?'cancelled':'done';
      if(run.aborted||run.unconfirmedStop)tsk.error=String(finalText||'').slice(0,500);
      taskSetStep(tsk,'validate',tsk.status==='done'?'done':'skipped');
      taskSetStep(tsk,'report','done');
      tsk.steps.forEach(function(st){if(st.status==='running'||st.status==='pending')
        st.status=tsk.status==='done'?'done':'skipped'});
      var rep=taskReport(tsk,finalText);
      var repEl=document.createElement('div');repEl.className='chat-ai';
      repEl.textContent=taskReportText(rep);$('chatLog').appendChild(repEl);
      renderTaskCard(run);archiveTask(tsk);
    }catch(e){}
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
      card.innerHTML='↩️ 本任务快照 '+esc(mySnap)+'（'+esc(snapWsAtFinish)+'） <button class="ghost">看变更/回滚</button>';
      card.querySelector('button').onclick=function(){
        if(wsPath!==snapWsAtFinish){
          toast('快照在工作区 '+snapWsAtFinish+'，先切回该工作区再回滚（防回滚错区）');return}
        switchPage('files');snapChanges(mySnap,snapWsAtFinish)};
      $('chatLog').appendChild(card);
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
  snapPromise.then(function(snapId){
    var snapParsed=parseResult(snapId);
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
      msgs[0].content+='\n【快照】未选择工作区，本任务无工作区快照，修改不可回滚，须向用户明示。';
      var warnEl=document.createElement('div');warnEl.className='queue-item';
      warnEl.textContent='⚠️ 未选择工作区：本任务无快照，修改不可回滚';
      $('chatLog').appendChild(warnEl);
      taskSetStep(run.task,'snapshot','skipped');renderTaskCard(run);loop();return;
    }
    if(!snapOk){snapAbort(snapParsed.message||'快照创建返回空');return}
    run.snapId=snapId;lastSnapId=snapId;lastSnapWs=snapWs;
    run.task.snapshotId=snapId;taskSetStep(run.task,'snapshot','done');taskSetStep(run.task,'plan','running');renderTaskCard(run);
    var pt2=pendingTask();
    if(pt2&&pt2.kind==='agent'&&pt2.text===text){pt2.snapId=snapId;pt2.wsPath=snapWs;
      persistPendingTask(pt2)}
    msgs[0].content+='\n【快照】本任务快照 '+snapId+' 已创建，改坏可回滚。';
    loop();
  }).catch(function(e){
    // 快照链抛错同 begin 失败：中止任务，不挂死也不照常改
    if(agentRun!==run||run.finished)return;
    if(run.stopped){finishAgent('(被用户停止)');return}
    if(!snapWs){loop();return}
    snapAbort(String((e&&e.message)||e));
  });
  function loop(){
    if(run.pauseRequested&&!run.stopped&&!run.finished){
      run.waitIfPaused().then(function(){loop()});return}
    try{loopInner()}catch(e){
      run.httpPending=false;
      if(agentRun===run&&!run.finished)
        finishAgent('(Agent 内部错误，已结束本任务：'+((e&&e.message)||e)+')');
    }
  }
  function loopInner(){
    if(agentRun!==run||run.finished)return;
    if(run.unconfirmedStop){finishAgent('(未确认停止：进程树终止未确认，确认前不开始下一任务)');return}
    if(run.stopped){finishAgent('(被用户停止)');return}
    if(run.pendingInject&&run.pendingInject.length){
      var injects=run.pendingInject.splice(0);
      injects.forEach(function(x){
        msgs.push({role:'user',content:'【中途插入要求，请结合已完成步骤继续，不要重做已完成修改】'+x});
        if(run.toolLog.length<100)run.toolLog.push('- 中途插入：'+x.slice(0,120));
      });
      updatePendingInjects(run);
      statusEl.textContent='🤖 已带入 '+injects.length+' 条中途插入要求，继续执行…';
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
    run.phase='model';run.httpPending=true;
    statusEl.textContent='🤖 Agent 第 '+run.step+' 步：等待模型…';
    if(!B||!B.httpPost){run.httpPending=false;finishAgent('(无网络桥)');return}
    httpPostTracked(aiChatUrl(s.baseUrl),
      {'Content-Type':'application/json','Authorization':'Bearer '+s.key},
      JSON.stringify({model:s.model,temperature:0,messages:compressMsgs(msgs),
        tools:agentToolsAll(),tool_choice:'auto'}),
      {onId:function(id){run.httpId=id},
       registerCancel:function(fn){run.httpCancelFn=fn}})
    .then(function(r){
      run.httpPending=false;run.httpCancelFn=null;
      if(agentRun!==run||run.finished)return;
      run.phase='tool';
      if(run.stopped||r.cancelled){finishAgent('(被用户停止，模型请求已确认终止)');return}
      if(!r.ok&&(r.status===429||r.status>=500||(!r.status&&!r.timedOut&&!r.cancelled&&!run.stopped))&&(run.retries||0)<3){
        run.retries=(run.retries||0)+1;run.step--;
        statusEl.textContent='🤖 HTTP '+r.status+'，第 '+run.retries+' 次重试…';
        setTimeout(loop,2000*Math.pow(2,run.retries-1));return;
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
      if(choice.error){
        var errEl2=document.createElement('div');errEl2.className='chat-ai';
        errEl2.textContent='Agent 请求失败（HTTP 200 错误/空响应，不报成功）：'+choice.error.slice(0,500);
        $('chatLog').appendChild(errEl2);
        finishAgent('(请求失败：'+choice.error.slice(0,200)+')');return}
      var msg=choice.msg||{};
      var contentText=aiTextOf(msg.content);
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
      msgs.push({role:'assistant',content:contentText,
        tool_calls:norm.map(function(n){return n.call})});
      var chain=Promise.resolve();
      norm.forEach(function(n){
        chain=chain.then(function(){return run.waitIfPaused()}).then(function(){
          if(agentRun!==run||run.finished||run.stopped)return;
          if(n.error){
            var badCard=document.createElement('div');badCard.className='queue-item';
            badCard.textContent='⚠️ 畸形 tool_call 已跳过未执行：'+n.error;
            $('chatLog').appendChild(badCard);
            if(run.toolLog.length<100)
              run.toolLog.push('- 畸形 tool_call 已跳过：'+n.error);
            msgs.push({role:'tool',tool_call_id:n.id,
              content:'ERROR: 畸形 tool_call 已跳过、未执行：'+n.error+
                '。请重新以合法 tool_calls 调用（function.name 必填，arguments 须为合法 JSON 对象字符串），或直接文字回答。'});
            return;
          }
          var card=document.createElement('div');card.className='queue-item';
          var t0=Date.now();
          card.textContent='🔧 '+n.name+' '+JSON.stringify(n.args).slice(0,120)+' · 执行中 0s';
          $('chatLog').appendChild(card);
          var timer=setInterval(function(){
            card.textContent='🔧 '+n.name+' · 执行中 '+Math.round((Date.now()-t0)/1000)+'s（可点停止）';
          },500);
          run.toolPending++;
          return Promise.resolve().then(function(){return runToolAsync(n.name,n.args,run)})
          .then(function(result){
            run.toolPending--;clearInterval(timer);
            card.textContent='🔧 '+n.name+' · '+Math.round((Date.now()-t0)/1000)+'s · '+String(result).slice(0,160);
            if(run.toolLog.length<100)run.toolLog.push('- '+n.name+'：'+
              String(result).replace(/\s+/g,' ').slice(0,160));
            var env=taskRecordTool(run.task,n.name,result,Date.now()-t0);
            renderTaskCard(run);
            msgs.push({role:'tool',tool_call_id:n.id,content:(String(result).slice(0,5500)+'\n【工具结果】'+JSON.stringify(env)).slice(0,6000)});
          },function(e){
            // 工具层拒绝：ERROR 回模型继续，不挂死 chain
            run.toolPending--;clearInterval(timer);
            var errText='ERROR: 工具执行失败：'+((e&&e.message)||e);
            card.textContent='🔧 '+n.name+' · '+errText.slice(0,160);
            if(run.toolLog.length<100)run.toolLog.push('- '+n.name+'：'+errText.slice(0,160));
            var env2=taskRecordTool(run.task,n.name,errText,Date.now()-t0);
            msgs.push({role:'tool',tool_call_id:n.id,content:(errText.slice(0,5500)+'\n【工具结果】'+JSON.stringify(env2)).slice(0,6000)});
          });
        });
      });
      chain.then(function(){loop()}).catch(function(e){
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

