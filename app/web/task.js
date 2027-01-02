/* task.js — APK AI 工坊任务引擎（纯逻辑，无 DOM / 无桥接依赖）
 *
 * 双兼容：浏览器里挂全局 TaskEngine（assemble 拼接后与 core/chat/agent 同作用域，
 * 因此只暴露这一个名字，避免与现有全局冲突）；Node 里 module.exports 导出同一对象，
 * 供 tests_v272/task_engine_test.js 直接 require。
 *
 * 档位约定与现有前端一致（chat.js parseResult）：verified / unverified / partial / failed。
 * 本模块的硬规矩：partial / unverified 不算 success；没有证据的需求条目一律 unverified，
 * 绝不报已验证；截断必须明示 truncated，绝不掐头去尾冒充完整。
 *
 * 接线：assemble 顺序 core.js -> task.js -> chat.js -> agent.js，本模块不依赖
 * core 的任何全局，后续文件可直接用 TaskEngine。
 */
var TaskEngine = (function () {
  'use strict';

  /* ---------------- 基础工具 ---------------- */
  function isObj(v) { return !!v && typeof v === 'object' && !Array.isArray(v); }
  function str(v, d) { return typeof v === 'string' ? v : (d || ''); }
  function trim(v) { return str(v).replace(/^\s+|\s+$/g, ''); }
  function arr(v) { return Array.isArray(v) ? v : []; }
  function clone(v) {
    if (v === null || v === undefined) return v;
    try { return JSON.parse(JSON.stringify(v)); } catch (e) { return v; }
  }
  function assign(dst) {
    for (var i = 1; i < arguments.length; i++) {
      var src = arguments[i]; if (!isObj(src)) continue;
      for (var k in src) if (Object.prototype.hasOwnProperty.call(src, k)) dst[k] = src[k];
    }
    return dst;
  }
  function nowMs(opts) {
    if (opts && typeof opts.now === 'number') return opts.now;
    if (opts && typeof opts.now === 'function') return opts.now();
    return Date.now();
  }
  function iso(ms) { try { return new Date(ms).toISOString(); } catch (e) { return ''; } }
  function makeError(code, message, extra) {
    var e = new Error(message); e.code = code;
    if (isObj(extra)) assign(e, extra);
    return e;
  }
  /* FNV-1a 32 位：纯 JS、无 crypto 依赖。只作变更检测，不是安全哈希。 */
  function hashString(s) {
    var h = 0x811c9dc5, t = String(s == null ? '' : s);
    for (var i = 0; i < t.length; i++) {
      h ^= t.charCodeAt(i);
      h = (h * 0x01000193) >>> 0;
    }
    var hex = h.toString(16);
    while (hex.length < 8) hex = '0' + hex;
    return 'fnv1a:' + hex;
  }
  function safeStringify(v) {
    var seen = [];
    try {
      return JSON.stringify(v, function (k, val) {
        if (val && typeof val === 'object') {
          if (seen.indexOf(val) >= 0) return '[Circular]';
          seen.push(val);
        }
        if (typeof val === 'function') return '[Function]';
        if (val instanceof Error) return { message: val.message, code: val.code || null };
        return val;
      });
    } catch (e) { return JSON.stringify(String(v)); }
  }

  /* ---------------- 5. 三种模式 ---------------- */
  var MODES = {
    auto: {
      name: 'auto', label: '全自动', description: '自主规划执行验证；同批连续只读工具真并行（上限 3），写工具 FIFO 串行锁；破坏性操作仍需确认。',
      maxFixRounds: 5, stepTimeoutMs: 120000, taskTimeoutMs: 1800000, maxParallel: 3,
      confirmBeforeWrite: false, confirmBeforeDestructive: true, autoRetryTransient: true, verbose: false
    },
    collab: {
      name: 'collab', label: '协作', description: '写操作前先确认（计划/diff），只读同批并行上限 2，其余自动推进。',
      maxFixRounds: 5, stepTimeoutMs: 180000, taskTimeoutMs: 3600000, maxParallel: 2,
      confirmBeforeWrite: true, confirmBeforeDestructive: true, autoRetryTransient: true, verbose: true
    },
    expert: {
      name: 'expert', label: '专家', description: '单步串行（并行上限 1）、写前确认、修复轮数/单工具超时按配置。',
      maxFixRounds: 5, stepTimeoutMs: 300000, taskTimeoutMs: 0, maxParallel: 1,
      confirmBeforeWrite: true, confirmBeforeDestructive: true, autoRetryTransient: false, verbose: true
    }
  };
  var DEFAULT_MODE = 'collab';
  function resolveModeName(name) {
    var n = trim(name).toLowerCase();
    return MODES[n] ? n : DEFAULT_MODE;
  }
  function getModeConfig(name, overrides) {
    var n = trim(name).toLowerCase();
    if (name !== undefined && name !== null && name !== '' && !MODES[n])
      throw makeError('UNKNOWN_MODE', '未知模式: ' + name + '（可选 auto/collab/expert）');
    var cfg = assign({}, MODES[n || DEFAULT_MODE]);
    if (isObj(overrides)) assign(cfg, overrides);
    cfg.name = n || DEFAULT_MODE;
    cfg.maxFixRounds = normalizeMaxRounds(cfg.maxFixRounds);
    cfg.maxParallel = Math.max(1, Math.floor(+cfg.maxParallel) || 1);
    cfg.stepTimeoutMs = Math.max(0, Math.floor(+cfg.stepTimeoutMs) || 0);
    cfg.taskTimeoutMs = Math.max(0, Math.floor(+cfg.taskTimeoutMs) || 0);
    return cfg;
  }
  function normalizeMaxRounds(v) {
    if (v === undefined || v === null) return 5;
    var n = Math.floor(+v);
    if (!(n >= 0)) throw makeError('INVALID_CONFIG', 'maxFixRounds 必须是非负整数，收到: ' + v);
    return n;
  }
  function createTaskConfig(input) {
    input = isObj(input) ? input : {};
    var cfg = getModeConfig(input.mode, input);
    delete cfg.mode;
    return cfg;
  }

  /* ---------------- 7. 工具注册表 + 统一信封 ---------------- */
  var KNOWN_READONLY_TOOLS = {analyze:1,read_file:1,read_hex:1,list_dir:1,search_workspace:1,dex_search:1,arsc_strings:1,manifest_info:1,grab_logcat:1,project_memory_read:1,result_validate:1}; if(typeof TOOL_SPECS!=='undefined'){KNOWN_READONLY_TOOLS={result_validate:1};Object.keys(TOOL_SPECS).forEach(function(n){if(TOOL_SPECS[n].readOnly)KNOWN_READONLY_TOOLS[n]=1})}
  var STATUS_TIERS = ['verified', 'unverified', 'partial', 'failed'];

  function createToolRegistry() {
    var tools = {};
    var registry = {
      /* registerTool(name, category, schema, timeout, readOnly[, {overwrite}])
       * 或 registerTool({name, category, schema, timeoutMs|timeout, readOnly, overwrite}) */
      registerTool: function (name, category, schema, timeout, readOnly, opts) {
        var spec;
        if (isObj(name)) {
          spec = name; opts = isObj(category) ? category : {};
        } else {
          spec = { name: name, category: category, schema: schema, timeout: timeout, readOnly: readOnly };
        }
        var toolName = trim(spec.name);
        if (!/^[A-Za-z][A-Za-z0-9_.-]*$/.test(toolName))
          throw makeError('INVALID_TOOL', '工具名不合法: ' + spec.name);
        if (tools[toolName] && !(spec.overwrite || (opts && opts.overwrite)))
          throw makeError('DUPLICATE_TOOL', '工具已注册: ' + toolName + '（覆盖需 overwrite:true）');
        var timeoutMs = spec.timeoutMs !== undefined ? spec.timeoutMs : spec.timeout;
        if (timeoutMs !== undefined && timeoutMs !== null && !(+timeoutMs > 0))
          throw makeError('INVALID_TOOL', '工具超时必须是正数毫秒或 null: ' + toolName);
        var tool = {
          name: toolName,
          category: trim(spec.category) || 'general',
          schema: isObj(spec.schema) ? clone(spec.schema) : { type: 'object', properties: {} },
          timeoutMs: (timeoutMs === undefined || timeoutMs === null) ? null : Math.floor(+timeoutMs),
          readOnly: spec.readOnly === true, /* 未声明一律按写处理（安全侧） */
          description: str(spec.description)
        };
        tools[toolName] = tool;
        return clone(tool);
      },
      getTool: function (name) { return tools[name] ? clone(tools[name]) : null; },
      hasTool: function (name) { return !!tools[name]; },
      listTools: function (category) {
        var out = [];
        for (var k in tools) if (!category || tools[k].category === category) out.push(clone(tools[k]));
        out.sort(function (a, b) { return a.name < b.name ? -1 : 1; });
        return out;
      },
      unregisterTool: function (name) {
        if (!tools[name]) return false;
        delete tools[name]; return true;
      },
      clearTools: function () { tools = {}; },
      isReadOnly: function (name) {
        if (tools[name]) return tools[name].readOnly === true;
        return !!KNOWN_READONLY_TOOLS[name];
      },
      validateArgs: function (name, args) {
        var tool = tools[name];
        if (!tool) return { ok: false, errors: ['工具未注册: ' + name], category: 'tool_missing' };
        var errors = [], schema = tool.schema || {}, a = isObj(args) ? args : {};
        if (args !== undefined && !isObj(args)) errors.push('参数必须是对象');
        arr(schema.required).forEach(function (field) {
          if (a[field] === undefined || a[field] === null || a[field] === '')
            errors.push('缺少必填参数: ' + field);
        });
        var props = isObj(schema.properties) ? schema.properties : {};
        Object.keys(props).forEach(function (field) {
          if (a[field] === undefined || a[field] === null) return;
          var t = props[field] && props[field].type, v = a[field], ok = true;
          if (t === 'string') ok = typeof v === 'string';
          else if (t === 'number') ok = typeof v === 'number' && isFinite(v);
          else if (t === 'integer') ok = typeof v === 'number' && Math.floor(v) === v;
          else if (t === 'boolean') ok = typeof v === 'boolean';
          else if (t === 'array') ok = Array.isArray(v);
          else if (t === 'object') ok = isObj(v);
          if (!ok) errors.push('参数类型不对: ' + field + ' 应为 ' + t);
        });
        return { ok: errors.length === 0, errors: errors, category: errors.length ? 'input' : null };
      }
    };
    return registry;
  }
  var defaultRegistry = createToolRegistry();
  function isReadOnlyTool(name, registry) {
    if (!name) return false;
    if (registry && typeof registry.isReadOnly === 'function') return registry.isReadOnly(name);
    return defaultRegistry.isReadOnly(name);
  }

  function normalizeError(error) {
    if (error === null || error === undefined || error === '') return null;
    if (typeof error === 'string') return { message: error, code: null, category: classifyError(error).category };
    if (error instanceof Error)
      return { message: error.message || String(error), code: error.code || null, category: classifyError(error).category };
    if (isObj(error)) {
      var msg = str(error.message) || safeStringify(error);
      return { message: msg, code: error.code || null,
               category: error.category || classifyError(error).category };
    }
    return { message: String(error), code: null, category: 'unclear' };
  }

  /* makeEnvelope(success, operation, data, error[, options])
   * 或 makeEnvelope({success, operation, data, error, status, verified, maxLength, now})
   * 规则：只有 status=verified（或显式 verified:true 且无 error）才 success:true；
   * partial/unverified/failed 一律 success:false。长结果截断后仍是合法 JSON 且
   * JSON.stringify(envelope).length <= maxLength（maxLength 下限 256），并标注 truncated。 */
  function makeEnvelope(success, operation, data, error, options) {
    var input;
    if (isObj(success) && operation === undefined) { input = success; options = input; }
    else input = { success: success, operation: operation, data: data, error: error };
    options = isObj(options) ? options : {};
    var maxLength = Math.max(256, Math.floor(+options.maxLength) || 8000);
    var err = normalizeError(input.error);
    var status = STATUS_TIERS.indexOf(input.status) >= 0 ? input.status
      : (isObj(input.data) && STATUS_TIERS.indexOf(input.data.status) >= 0 ? input.data.status : null);
    var explicitStatus = !!status;
    if (err) status = 'failed';
    else if (!status) status = (input.success && (input.verified || options.verified)) ? 'verified' : 'unverified';
    /* 显式档位优先（unverified/partial 本来就 success:false，不能再降成 failed） */
    if (input.success === false && !err && !explicitStatus) status = 'failed';
    var env = {
      success: status === 'verified' && !err,
      operation: trim(input.operation) || 'unknown',
      status: status,
      data: input.data === undefined ? null : input.data,
      error: err,
      truncated: false,
      ts: iso(nowMs(options))
    };
    if (status === 'unverified' && input.success)
      env.note = '操作完成但未验证，success 按 false 计（unverified 不算成功）';
    if (status === 'partial') env.note = '部分完成，success 按 false 计（partial 不算成功）';
    return fitEnvelope(env, maxLength);
  }
  function fitEnvelope(env, maxLength) {
    var json = safeStringify(env);
    if (json.length <= maxLength) { env.data = clone(env.data); return env; }
    env.truncated = true;
    env.originalLength = json.length;
    if (typeof env.data === 'string') {
      env.data = env.data.slice(0, Math.max(0, env.data.length - (json.length - maxLength) - 32));
    } else if (env.data !== null && env.data !== undefined) {
      env.data = { preview: safeStringify(env.data), truncated: true,
                   note: 'data 过长已截断为预览，完整结果未随信封返回' };
    }
    if (env.error && env.error.message.length > 512)
      env.error = assign({}, env.error, { message: env.error.message.slice(0, 512) + '…（错误信息已截断）' });
    /* 迭代收缩，保证最终 JSON 合法且不超长：data/preview/note/error/
     * operation 逐个收缩，任一字段过长都不能突破 maxLength */
    for (var guard = 0; guard < 128; guard++) {
      json = safeStringify(env);
      if (json.length <= maxLength) break;
      var excess = json.length - maxLength + 16;
      if (typeof env.data === 'string' && env.data.length) {
        env.data = env.data.slice(0, Math.max(0, env.data.length - excess));
      } else if (isObj(env.data) && typeof env.data.preview === 'string' && env.data.preview.length) {
        env.data.preview = env.data.preview.slice(0, Math.max(0, env.data.preview.length - excess));
      } else if (env.note) { delete env.note; }
      else if (env.error && env.error.message && env.error.message.length > 32) {
        env.error = assign({}, env.error,
          { message: env.error.message.slice(0, Math.max(32, env.error.message.length - excess)) });
      } else if (env.operation && env.operation.length > 32) {
        env.operation = env.operation.slice(0, Math.max(32, env.operation.length - excess));
      } else if (env.data !== null && env.data !== undefined) { env.data = null; }
      else if (env.originalLength !== undefined) { delete env.originalLength; }
      else break;
    }
    env.data = clone(env.data);
    return env;
  }
  function envelopeToJson(env, maxLength) {
    var fitted = fitEnvelope(clone(env), Math.max(256, Math.floor(+maxLength) || 8000));
    return safeStringify(fitted);
  }
  /* 把现有工具的原始结果（结构化 JSON / OK / PARTIAL / ERROR 文本）包成信封，
   * 档位判定与 chat.js parseResult 同口径：无 status 的旧格式绝不报 verified。 */
  function wrapToolResult(operation, raw, options) {
    var text = typeof raw === 'string' ? raw : safeStringify(raw);
    var status = null, data = raw;
    if (isObj(raw) && STATUS_TIERS.indexOf(raw.status) >= 0) status = raw.status;
    else if (typeof raw === 'string' && trim(raw).charAt(0) === '{') {
      try {
        var parsed = JSON.parse(trim(raw));
        if (isObj(parsed) && STATUS_TIERS.indexOf(parsed.status) >= 0) { status = parsed.status; data = parsed; }
      } catch (e) { /* 不是 JSON，按文本档位走 */ }
    }
    if (!status) {
      if (/^ERROR/.test(text)) status = 'failed';
      else if (/^PARTIAL/.test(text)) status = 'partial';
      else status = 'unverified';
    }
    return makeEnvelope({
      success: status === 'verified', operation: operation, data: data,
      error: status === 'failed' ? text.replace(/^ERROR:?\s*/, '') : null,
      status: status
    }, options);
  }

  /* ---------------- 3. 错误分类与修复轮次 ---------------- */
  var ERROR_CATEGORIES = ['transient', 'input', 'tool_missing', 'build', 'runtime', 'unclear'];
  function classifyError(error, context) {
    var message = '', code = '', status = null;
    if (typeof error === 'string') message = error;
    else if (error instanceof Error) { message = error.message || ''; code = str(error.code); }
    else if (isObj(error)) {
      message = str(error.message) || str(error.error);
      code = str(error.code); status = +error.status || +error.statusCode || null;
    }
    if (isObj(context)) {
      if (context.tool && context.toolMissing) return verdict('tool_missing', '工具未注册/不存在: ' + context.tool);
      if (!status && context.status) status = +context.status || null;
    }
    var t = (code + ' ' + message).toLowerCase();
    function verdict(category, reason) {
      return {
        category: category,
        retryable: category === 'transient', /* 原样重试只对瞬时错误成立 */
        fixable: category !== 'unclear',     /* 其余类别靠改输入/改代码/补工具后再试 */
        reason: reason,
        suggestedAction: {
          transient: '退避后原样重试',
          input: '修正参数/输入后再试，不要原样重试',
          tool_missing: '确认工具名与注册表，补注册或换工具，不要原样重试',
          build: '读构建日志定位后改代码/资源，再重新打包',
          runtime: '读崩溃日志定位后修复，再重新安装/启动验证',
          unclear: '先收集日志与上下文再决定，不要盲目重试'
        }[category]
      };
    }
    if (/unknown tool|tool (not found|missing|unregistered)|no such tool|工具(未注册|不存在|未找到)|未注册的?工具/.test(t))
      return verdict('tool_missing', '工具不存在或未注册');
    if (status === 429 || status === 502 || status === 503 || status === 504 ||
        /timeout|timed out|econnreset|econnrefused|etimedout|network|rate.?limit|too many requests|temporar|connection (reset|closed|refused)|超时|网络|限流|稍后再试/.test(t))
      return verdict('transient', '超时/网络/限流等瞬时故障');
    if (/aapt|apksig|gradle|compile|compilation|dex.*(error|fail)|pack(_apk)? (failed|error)|build (failed|error)|signing|signature.*(mismatch|conflict)|打包失败|编译(失败|错误)|签名(冲突|失败)|资源(链接|编译)失败/.test(t))
      return verdict('build', '构建/打包/签名阶段失败');
    if (/fatal exception|anr|crash|process (died|has died)|install.*(failed|error)|launch.*(failed|error)|崩溃|闪退|安装失败|启动失败|探活失败|进程(已)?(死亡|退出)/.test(t))
      return verdict('runtime', '安装/启动/运行期失败');
    if (status === 400 || status === 404 || status === 422 ||
        /invalid (argument|parameter|input|json)|missing (required|parameter|argument)|no such file|file not found|not a directory|permission denied|参数(错误|不合法|缺失)|缺少(必填)?参数|文件不存在|路径不存在|格式(错误|不合法)|无权限|权限不足/.test(t))
      return verdict('input', '参数/路径/权限等输入问题');
    return verdict('unclear', '无法从错误信息判定类别');
  }
  function isRetryable(error, attempt, maxRounds) {
    var v = isObj(error) && ERROR_CATEGORIES.indexOf(error.category) >= 0
      ? { category: error.category, retryable: error.category === 'transient', fixable: error.category !== 'unclear' }
      : classifyError(error);
    var max = normalizeMaxRounds(maxRounds);
    var used = Math.max(0, Math.floor(+attempt) || 0);
    return used < max && (v.retryable || v.fixable);
  }
  function createRecovery(options) {
    options = isObj(options) ? options : {};
    var cfg = options.mode ? getModeConfig(options.mode, options) : null;
    var maxRounds = normalizeMaxRounds(
      options.maxRounds !== undefined ? options.maxRounds
        : (options.maxFixRounds !== undefined ? options.maxFixRounds
          : (cfg ? cfg.maxFixRounds : 5)));
    var rounds = [];
    var recovery = {
      maxRounds: maxRounds,
      rounds: function () { return clone(rounds); },
      usedRounds: function () { return rounds.length; },
      remainingRounds: function () { return Math.max(0, maxRounds - rounds.length); },
      exhausted: function () { return rounds.length >= maxRounds; },
      canRetry: function (error) {
        if (recovery.exhausted()) return false;
        if (error === undefined) return true;
        return isRetryable(error, rounds.length, maxRounds);
      },
      shouldRetry: function (error) { return recovery.canRetry(error); },
      nextBackoffMs: function (error) {
        var v = classifyError(error);
        if (v.category !== 'transient') return 0; /* 非瞬时错误先修复，退避无意义 */
        return Math.min(30000, 1000 * Math.pow(2, rounds.length));
      },
      /* 记录一轮修复。超上限仍记录（overLimit:true）但 canRetry 从此为 false，
       * 保证失败历史完整、不假装没超。 */
      recordRound: function (entry) {
        entry = isObj(entry) ? entry : { error: entry };
        var v = classifyError(entry.error, entry.context);
        var record = {
          round: rounds.length + 1,
          at: iso(nowMs(entry)),
          category: v.category,
          retryable: v.retryable,
          message: normalizeError(entry.error) ? normalizeError(entry.error).message : '',
          action: str(entry.action),
          outcome: STATUS_TIERS.indexOf(entry.outcome) >= 0 ? entry.outcome
            : (entry.outcome === 'success' ? 'verified' : str(entry.outcome, 'failed')),
          overLimit: rounds.length >= maxRounds
        };
        rounds.push(record);
        return clone(record);
      },
      reset: function () { rounds = []; },
      summary: function () {
        if (!rounds.length) return '未发生错误修复轮次（上限 ' + maxRounds + ' 轮）';
        var lines = ['错误修复记录：已用 ' + rounds.length + '/' + maxRounds + ' 轮' +
          (recovery.exhausted() ? '（已达上限，停止自动修复）' : '')];
        rounds.forEach(function (r) {
          lines.push('第' + r.round + '轮 [' + r.category + '] ' + r.message +
            (r.action ? '；修复动作：' + r.action : '') + '；结果：' + r.outcome +
            (r.overLimit ? '（超上限记录）' : ''));
        });
        return lines.join('\n');
      }
    };
    return recovery;
  }

  /* ---------------- 1. TaskPlanner ---------------- */
  var RISK_LEVELS = ['low', 'medium', 'high'];
  var VERIFY_HINTS = {
    analyze: '核对报告关键字段（包名/版本/加固特征）与工作区一致',
    replace_text: '回读改动处，确认命中次数与预期一致且未误伤别处',
    write_file: '回读文件并核对大小/内容',
    delete_file: '确认目标已不存在且未删错路径',
    manifest_edit: '回读 Manifest 校验字段与 warnings',
    pack_apk: '确认产物存在、大小合理且签名校验通过',
    install_apk: '启动探活：新进程存活且无新崩溃才算 verified',
    launch_app: '确认新 pid 存活且无新崩溃',
    grab_logcat: '确认崩溃段标注与原文一致，无 FATAL 时明示未见崩溃'
  };
  function inferRisk(step) {
    var t = (str(step.title) + ' ' + str(step.tool)).toLowerCase();
    if (/delete|uninstall|remove|force_stop|rm\s|删除|卸载|清空|覆盖/.test(t)) return 'high';
    if (step.readOnly) return 'low';
    return 'medium';
  }
  function normalizeStep(raw, index, registry) {
    raw = isObj(raw) ? raw : { title: String(raw == null ? '' : raw) };
    var tool = trim(raw.tool) || null;
    var depFields = ['dependsOn', 'deps', 'dependencies']
      .filter(function (k) { return raw[k] !== undefined; });
    var rawDeps = depFields.length ? raw[depFields[0]] : undefined;
    if (depFields.some(function (k) {
          return !Array.isArray(raw[k]) ||
            raw[k].some(function (d) { return typeof d !== 'string' || !d; });
        }))
      throw makeError('INVALID_PLAN',
        '步骤 ' + (trim(raw.id) || ('s' + (index + 1))) +
        ' 的 dependsOn 须为步骤 id 字符串数组，收到非数组/非字符串已拒绝（不静默丢依赖）');
    if (depFields.length > 1 && depFields.some(function (k) {
          var a = raw[k], b = rawDeps;
          return a.some(function (d) { return b.indexOf(d) < 0; })
            || b.some(function (d) { return a.indexOf(d) < 0; });
        }))
      throw makeError('INVALID_PLAN',
        '步骤 ' + (trim(raw.id) || ('s' + (index + 1))) +
        ' 同时给了 dependsOn/deps/dependencies 且不一致，已拒绝（不静默丢依赖）');
    /* readOnly 按工具规格，不信模型自报；无工具才用自报，未知工具按写 */
    var readOnly = tool ? isReadOnlyTool(tool, registry)
      : raw.readOnly === true;
    var step = {
      id: trim(raw.id) || ('s' + (index + 1)),
      title: trim(raw.title) || trim(raw.text) || trim(raw.name) || ('步骤 ' + (index + 1)),
      description: str(raw.description),
      dependsOn: arr(rawDeps).slice(),
      tool: tool,
      readOnly: readOnly,
      risk: RISK_LEVELS.indexOf(raw.risk) >= 0 ? raw.risk : null,
      verification: trim(raw.verification) || trim(raw.verify) || (tool && VERIFY_HINTS[tool]) || '',
      expectedArtifacts: arr(raw.expectedArtifacts || raw.artifacts).map(function (a) { return String(a); }),
      resources: arr(raw.resources || raw.targets || raw.files).map(function (r) { return String(r); }),
      optional: raw.optional === true,
      status: STEP_STATES.indexOf(raw.status) >= 0 ? raw.status : (!raw.status||raw.status==='pending') ? 'queued' : 'needs_recovery' /* 9.0.14 未知旧状态不回 queued 盲目重跑 */
    };
    if (!step.risk) step.risk = inferRisk(step);
    return step;
  }
  function stepsOf(planOrSteps) {
    if (Array.isArray(planOrSteps)) return planOrSteps;
    if (isObj(planOrSteps) && Array.isArray(planOrSteps.steps)) return planOrSteps.steps;
    return [];
  }
  /* 依赖校验：重复 id / 缺失依赖 / 自依赖 / 环（给出环路径）；无验证方式等只警告。 */
  function validatePlan(planOrSteps, options) {
    options = isObj(options) ? options : {};
    var steps = stepsOf(planOrSteps), errors = [], warnings = [], byId = {};
    if (!steps.length) errors.push('计划没有步骤');
    steps.forEach(function (s) {
      if (!s || !trim(s.id)) { errors.push('存在无 id 的步骤'); return; }
      if (byId[s.id]) errors.push('步骤 id 重复: ' + s.id);
      byId[s.id] = s;
      if (!trim(s.title)) errors.push('步骤 ' + s.id + ' 无标题');
      if (s.dependsOn !== undefined &&
          (!Array.isArray(s.dependsOn) ||
           s.dependsOn.some(function (d) { return typeof d !== 'string' || !d; })))
        errors.push('步骤 ' + s.id + ' 的 dependsOn 须为步骤 id 字符串数组');
      if (s.risk && RISK_LEVELS.indexOf(s.risk) < 0) errors.push('步骤 ' + s.id + ' 风险等级不合法: ' + s.risk);
      if (!trim(s.verification)) warnings.push('步骤 ' + s.id + '（' + s.title + '）未声明验证方式，完成后只能报 unverified');
      if (!s.readOnly && !arr(s.expectedArtifacts).length)
        warnings.push('写步骤 ' + s.id + '（' + s.title + '）未声明预期产物');
      if (options.knownTools && s.tool && arr(options.knownTools).indexOf(s.tool) < 0)
        errors.push('步骤 ' + s.id + ' 使用未知工具: ' + s.tool);
    });
    steps.forEach(function (s) {
      arr(s.dependsOn).forEach(function (dep) {
        if (dep === s.id) errors.push('步骤 ' + s.id + ' 依赖自身');
        else if (!byId[dep]) errors.push('步骤 ' + s.id + ' 依赖不存在的步骤: ' + dep);
      });
    });
    var cycle = findCycle(steps, byId);
    if (cycle) errors.push('依赖成环: ' + cycle.join(' -> '));
    var order = [];
    if (!errors.length) { try { order = topoSort(steps).map(function (s) { return s.id; }); } catch (e) { errors.push(e.message); } }
    return { ok: errors.length === 0, errors: errors, warnings: warnings, order: order };
  }
  function findCycle(steps, byId) {
    var state = {}, stack = [], found = null;
    function visit(id) {
      if (found) return;
      state[id] = 1; stack.push(id);
      var deps = arr(byId[id] && byId[id].dependsOn);
      for (var i = 0; i < deps.length; i++) {
        var dep = deps[i];
        if (!byId[dep]) continue;
        if (state[dep] === 1) {
          found = stack.slice(stack.indexOf(dep)).concat([dep]);
          return;
        }
        if (!state[dep]) visit(dep);
        if (found) return;
      }
      stack.pop(); state[id] = 2;
    }
    for (var i = 0; i < steps.length && !found; i++)
      if (steps[i] && byId[steps[i].id] && !state[steps[i].id]) visit(steps[i].id);
    return found;
  }
  /* Kahn 拓扑排序，同层保持原顺序（稳定）。环/缺失依赖抛带 code 的 Error。 */
  function topoSort(planOrSteps) {
    var steps = stepsOf(planOrSteps), byId = {}, indegree = {}, indexOf = {};
    steps.forEach(function (s, i) {
      if (byId[s.id]) throw makeError('DUPLICATE_STEP', '步骤 id 重复: ' + s.id);
      byId[s.id] = s; indegree[s.id] = 0; indexOf[s.id] = i;
    });
    steps.forEach(function (s) {
      arr(s.dependsOn).forEach(function (dep) {
        if (!byId[dep]) throw makeError('MISSING_DEPENDENCY', '步骤 ' + s.id + ' 依赖不存在的步骤: ' + dep, { stepId: s.id, dependency: dep });
        indegree[s.id]++;
      });
    });
    var ready = steps.filter(function (s) { return indegree[s.id] === 0; });
    var out = [];
    while (ready.length) {
      ready.sort(function (a, b) { return indexOf[a.id] - indexOf[b.id]; });
      var cur = ready.shift(); out.push(cur);
      steps.forEach(function (s) {
        if (arr(s.dependsOn).indexOf(cur.id) >= 0 && --indegree[s.id] === 0) ready.push(s);
      });
    }
    if (out.length !== steps.length) {
      var cycle = findCycle(steps, byId);
      throw makeError('DEPENDENCY_CYCLE', '依赖成环: ' + (cycle ? cycle.join(' -> ') : '（无法定位）'), { cycle: cycle });
    }
    return out;
  }
  function normalizeRequirements(raw) {
    return arr(raw).map(function (r, i) {
      if (typeof r === 'string') return { id: 'r' + (i + 1), text: r };
      r = isObj(r) ? r : {};
      return { id: trim(r.id) || ('r' + (i + 1)), text: trim(r.text) || trim(r.title) || ('需求 ' + (i + 1)) };
    }).filter(function (r) { return !!r.text; });
  }
  /* createPlan(goal, context[, options])
   * context: {steps?, requirements?, mode?, workspace?, pkg?, knownTools?}
   * 给了 steps 就规范化校验；没给就按目标关键词生成保守的默认流水线
   * （分析 -> 修改 -> 打包 -> 安装探活 -> 对照需求验证），不臆造具体文件。 */
  function createPlan(goal, context, options) {
    var goalText = trim(goal);
    if (!goalText) throw makeError('EMPTY_GOAL', '目标为空，无法生成计划');
    context = isObj(context) ? context : {};
    options = isObj(options) ? options : {};
    var modeCfg = getModeConfig(context.mode || options.mode, options.config);
    var registry = options.registry || context.registry || null;
    var rawSteps = arr(context.steps).length ? context.steps : defaultSteps(goalText);
    var steps = rawSteps.map(function (s, i) { return normalizeStep(s, i, registry); });
    var knownTools = context.knownTools || options.knownTools ||
      (registry ? registry.listTools().map(function (t) { return t.name; }) : null);
    var validation = validatePlan(steps, { knownTools: knownTools && knownTools.length ? knownTools : null });
    var created = nowMs(options);
    return {
      id: trim(options.id) || ('plan-' + hashString(goalText + '@' + created).slice(6)),
      goal: goalText,
      mode: modeCfg.name,
      config: modeCfg,
      context: { workspace: str(context.workspace), pkg: str(context.pkg) },
      requirements: normalizeRequirements(context.requirements),
      steps: steps,
      order: validation.order,
      validation: validation,
      createdAt: iso(created)
    };
  }
  function defaultSteps(goal) {
    var g = goal.toLowerCase();
    var wantsWrite = /修改|改名|改包|修复|替换|删除|添加|新增|注入|patch|fix|modify|replace|delete|add|edit/.test(g);
    var wantsBuild = wantsWrite || /打包|构建|签名|pack|build|sign/.test(g);
    var wantsInstall = /安装|启动|运行|真机|install|launch|run/.test(g) || wantsWrite;
    var steps = [{
      id: 'inspect', title: '分析现状（报告/文件/相关代码）', tool: 'analyze', readOnly: true,
      verification: VERIFY_HINTS.analyze, expectedArtifacts: ['分析结论（引用报告原文，不臆测）']
    }];
    var last = 'inspect';
    if (wantsWrite) {
      steps.push({
        id: 'modify', title: '实施修改（局部改动优先精确替换）', tool: 'replace_text',
        dependsOn: [last], verification: VERIFY_HINTS.replace_text,
        expectedArtifacts: ['修改后的文件（回读确认）']
      });
      last = 'modify';
    }
    if (wantsBuild) {
      steps.push({
        id: 'build', title: '打包并校验签名', tool: 'pack_apk', dependsOn: [last],
        verification: VERIFY_HINTS.pack_apk, expectedArtifacts: ['打包产物 APK（路径+大小）']
      });
      last = 'build';
    }
    if (wantsInstall && wantsBuild) {
      steps.push({
        id: 'install', title: '安装并启动探活', tool: 'install_apk', dependsOn: [last],
        verification: VERIFY_HINTS.install_apk, expectedArtifacts: ['探活结果（新 pid/崩溃段）']
      });
      last = 'install';
    }
    steps.push({
      id: 'verify', title: '对照需求逐项验证并出报告', tool: 'result_validate', readOnly: true,
      dependsOn: [last], verification: '每条需求有证据才标 verified，无证据明示 unverified',
      expectedArtifacts: ['验证报告']
    });
    return steps;
  }

  /* ---------------- 2. TaskScheduler / 状态机 ---------------- */
  var STEP_STATES = ['queued', 'running', 'paused', 'done', 'partial', 'unverified', 'failed', 'skipped', 'cancelled', 'interrupted', 'needs_recovery'];
  /* 9.0.14 与 chat.js TASK_STATE_TRANSITIONS 同表（queued 直达 done 须 complete 收到 verified，
   * done 仅 retry 回 queued；partial/unverified/needs_recovery 独立态） */
  var TRANSITIONS = {
    queued: ['running', 'paused', 'skipped', 'cancelled', 'done', 'partial', 'unverified', 'failed', 'needs_recovery'],
    running: ['paused', 'done', 'partial', 'unverified', 'failed', 'cancelled', 'interrupted', 'needs_recovery'],
    paused: ['queued', 'running', 'skipped', 'cancelled', 'failed', 'needs_recovery'],
    done: ['queued'],
    partial: ['queued', 'skipped', 'needs_recovery'],
    unverified: ['queued', 'skipped', 'needs_recovery'],
    failed: ['queued', 'skipped'],
    skipped: ['queued'],
    cancelled: ['queued'],
    interrupted: ['queued', 'skipped', 'cancelled', 'needs_recovery'],
    needs_recovery: ['queued', 'skipped', 'cancelled']
  };
  function resolveReadOnly(stepOrTool, registry) {
    if (typeof stepOrTool === 'string') return isReadOnlyTool(stepOrTool, registry);
    if (!isObj(stepOrTool)) return false;
    /* 有工具按规格判，不信步骤自报 readOnly（write_file 报 true 仍串行） */
    if (stepOrTool.tool) return isReadOnlyTool(stepOrTool.tool, registry);
    return stepOrTool.readOnly === true;
  }
  function resourcesOf(step) {
    return isObj(step) ? arr(step.resources || step.targets || step.files).map(String) : [];
  }
  /* 串行写 / 并行只读：两者皆只读才可并行；任一写（含未声明 readOnly 的未知工具）
   * 一律串行。资源重叠且含写同样串行（已被写串行规则覆盖，保留明示原因）。 */
  function canRunParallelDetail(a, b, registry) {
    if (a && b && isObj(a) && isObj(b) && a.id && a.id === b.id)
      return { ok: false, reason: '同一步骤不能与自身并行' };
    var ra = resolveReadOnly(a, registry), rb = resolveReadOnly(b, registry);
    var overlap = resourcesOf(a).filter(function (r) { return resourcesOf(b).indexOf(r) >= 0; });
    if (overlap.length && !(ra && rb))
      return { ok: false, reason: '资源重叠且含写操作: ' + overlap.join(', ') };
    if (ra && rb) return { ok: true, reason: '两者皆只读，可并行' };
    return { ok: false, reason: '含写步骤，写必须串行' };
  }
  function canRunParallel(a, b, registry) { return canRunParallelDetail(a, b, registry).ok; }

  function createScheduler(planOrSnapshot, options) {
    options = isObj(options) ? options : {};
    var source = isObj(planOrSnapshot) ? planOrSnapshot : { steps: arr(planOrSnapshot) };
    var modeCfg = getModeConfig(options.mode || source.mode, options.config);
    var maxParallel = Math.max(1, Math.floor(+options.maxParallel) || modeCfg.maxParallel);
    var registry = options.registry || null;
    var depSatisfiedBySkipped = options.depSatisfiedBySkipped === true;
    var steps = arr(source.steps).map(function (s, i) {
      var step = normalizeStep(s, i, registry);
      step.attempts = Math.max(0, Math.floor(+s.attempts) || 0);
      step.retryCount = Math.max(0, Math.floor(+s.retryCount) || 0);
      step.verified = s.verified === true;
      step.resultStatus = STATUS_TIERS.indexOf(s.resultStatus) >= 0 ? s.resultStatus : null;
      step.error = s.error ? clone(s.error) : null;
      step.pausedFrom = STEP_STATES.indexOf(s.pausedFrom) >= 0 ? s.pausedFrom : null;
      step.startedAt = str(s.startedAt) || null;
      step.finishedAt = str(s.finishedAt) || null;
      return step;
    });
    var byId = {};
    steps.forEach(function (s) {
      if (byId[s.id]) throw makeError('DUPLICATE_STEP', '步骤 id 重复: ' + s.id);
      byId[s.id] = s;
    });
    var events = arr(source.events).map(clone);
    var scheduler = {
      planId: str(source.id) || str(source.planId),
      goal: str(source.goal),
      mode: modeCfg.name,
      config: modeCfg,
      paused: source.paused === true,

      listSteps: function () { return clone(steps); },
      getStep: function (id) { return byId[id] ? clone(byId[id]) : null; },
      events: function () { return clone(events); },

      canRun: function (id) {
        var step = byId[id], reasons = [];
        if (!step) return { ok: false, reasons: ['步骤不存在: ' + id] };
        if (scheduler.paused) reasons.push('调度器已暂停');
        if (step.status !== 'queued') reasons.push('步骤状态为 ' + step.status + '，不在 queued');
        arr(step.dependsOn).forEach(function (depId) {
          var dep = byId[depId];
          if (!dep) reasons.push('依赖不存在: ' + depId);
          else if (dep.status === 'done') { /* 满足 */ }
          else if (dep.status === 'skipped' && (depSatisfiedBySkipped || dep.optional)) { /* 满足 */ }
          else reasons.push('依赖 ' + depId + ' 状态为 ' + dep.status + '，未完成');
        });
        var running = steps.filter(function (s) { return s.status === 'running'; });
        if (running.length >= maxParallel) reasons.push('已达并行上限 ' + maxParallel);
        running.forEach(function (r) {
          var d = canRunParallelDetail(step, r, registry);
          if (!d.ok) reasons.push('与运行中步骤 ' + r.id + ' 冲突：' + d.reason);
        });
        return { ok: reasons.length === 0, reasons: reasons };
      },
      /* 下一批可运行步骤：按拓扑序贪心选取，批内两两可并行且不超上限。 */
      nextRunnable: function (limit) {
        var want = (limit === undefined || limit === null)
          ? maxParallel : Math.max(0, Math.floor(+limit) || 0);
        /* 上限计 running：已在跑的占名额，下一批只能补到 maxParallel */
        var runningCount = steps.filter(function (s) {
          return s.status === 'running'; }).length;
        var cap = Math.min(want, Math.max(0, maxParallel - runningCount));
        var ordered;
        try { ordered = topoSort(steps); } catch (e) { ordered = steps; }
        var picked = [];
        for (var i = 0; i < ordered.length && picked.length < cap; i++) {
          var step = ordered[i];
          if (!scheduler.canRun(step.id).ok) continue;
          var fits = picked.every(function (p) { return canRunParallel(step, p, registry); });
          if (fits) picked.push(step);
        }
        return clone(picked);
      },

      transition: function (id, to, opts) {
        opts = isObj(opts) ? opts : {};
        var step = mustStep(id);
        if (STEP_STATES.indexOf(to) < 0) throw makeError('INVALID_STATE', '未知状态: ' + to);
        if (TRANSITIONS[step.status].indexOf(to) < 0)
          throw makeError('INVALID_TRANSITION',
            '步骤 ' + id + ' 不能从 ' + step.status + ' 转到 ' + to,
            { stepId: id, from: step.status, to: to });
        var from = step.status;
        step.status = to;
        if (to === 'running') { step.attempts++; step.startedAt = iso(nowMs(opts)); step.error = null; }
        if (to === 'paused') step.pausedFrom = from;
        if (to === 'queued') { step.pausedFrom = null; step.finishedAt = null; }
        if (['done', 'partial', 'unverified', 'failed', 'skipped', 'cancelled', 'needs_recovery'].indexOf(to) >= 0) step.finishedAt = iso(nowMs(opts));
        events.push({ at: iso(nowMs(opts)), stepId: id, from: from, to: to, reason: str(opts.reason), evidenceRef: str(opts.evidenceRef) });
        return clone(step);
      },
      start: function (id, opts) {
        mustStep(id);
        opts = isObj(opts) ? opts : {};
        if (!opts.force) {
          var check = scheduler.canRun(id);
          if (!check.ok)
            throw makeError('NOT_RUNNABLE', '步骤 ' + id + ' 现在不能运行：' + check.reasons.join('；'),
              { stepId: id, reasons: check.reasons });
        }
        return scheduler.transition(id, 'running', opts);
      },
      /* 9.0.14: 只有 verified 落 done；partial->partial、unverified/无结果
       * ->unverified、failed->failed。partial/unverified 不满足依赖、不计进度。 */
      complete: function (id, result, opts) {
        var step = mustStep(id);
        var status = null;
        if (isObj(result) && STATUS_TIERS.indexOf(result.status) >= 0) status = result.status;
        else if (typeof result === 'string') status = wrapToolResult(step.tool || id, result).status;
        status = status || 'unverified';
        step.resultStatus = status;
        step.verified = status === 'verified';
        if (status !== 'verified')
          step.error = { message: '结果为 ' + status + '，不算完成',
                         category: 'unclear', code: null };
        return scheduler.transition(id,
          status === 'verified' ? 'done' : status,
          assign({}, opts, { reason: 'complete 收到 ' + status }));
      },
      fail: function (id, error, opts) {
        var step = mustStep(id);
        step.resultStatus = 'failed';
        step.verified = false;
        step.error = normalizeError(error) || { message: '未知错误', category: 'unclear', code: null };
        return scheduler.transition(id, 'failed', opts);
      },
      pause: function (id, opts) {
        if (id === undefined || id === null) {
          scheduler.paused = true;
          steps.filter(function (s) { return s.status === 'running'; })
            .forEach(function (s) { scheduler.transition(s.id, 'paused', assign({}, opts, { reason: '全局暂停' })); });
          return scheduler.summary();
        }
        return scheduler.transition(id, 'paused', opts);
      },
      resume: function (id, opts) {
        if (id === undefined || id === null) {
          scheduler.paused = false;
          steps.filter(function (s) { return s.status === 'paused'; }).forEach(function (s) {
            scheduler.transition(s.id, 'queued',
              assign({}, opts, { reason: '全局继续（回 queued 待调度，不直接假装在跑）' }));
          });
          return scheduler.summary();
        }
        var step = mustStep(id);
        if (step.status !== 'paused')
          throw makeError('INVALID_TRANSITION', '步骤 ' + id + ' 状态为 ' + step.status + '，不在 paused 无法继续',
            { stepId: id, from: step.status, to: 'queued' });
        scheduler.paused = false;
        return scheduler.transition(id, 'queued', assign({}, opts, { reason: '继续（回 queued 待调度）' }));
      },
      cancel: function (id, opts) {
        if (id === undefined || id === null) {
          steps.filter(function (s) { return ['queued', 'running', 'paused', 'interrupted'].indexOf(s.status) >= 0; })
            .forEach(function (s) { scheduler.transition(s.id, 'cancelled', assign({}, opts, { reason: '全局取消' })); });
          return scheduler.summary();
        }
        return scheduler.transition(id, 'cancelled', opts);
      },
      skip: function (id, opts) { return scheduler.transition(id, 'skipped', opts); },
      interrupt: function (id, opts) {
        return scheduler.transition(id, 'interrupted', assign({}, opts, { reason: str(opts && opts.reason) || '进程重启/中断' }));
      },
      retry: function (id, opts) {
        var step = mustStep(id);
        if (['failed', 'partial', 'unverified', 'needs_recovery', 'interrupted', 'cancelled', 'done', 'skipped'].indexOf(step.status) < 0)
          throw makeError('INVALID_TRANSITION', '步骤 ' + id + ' 状态为 ' + step.status + '，不能重试',
            { stepId: id, from: step.status, to: 'queued' });
        step.retryCount++;
        step.error = null; step.resultStatus = null; step.verified = false;
        return scheduler.transition(id, 'queued', assign({}, opts, { reason: '重试第 ' + step.retryCount + ' 次' }));
      },

      summary: function () {
        var counts = {};
        STEP_STATES.forEach(function (s) { counts[s] = 0; });
        steps.forEach(function (s) { counts[s.status]++; });
        var terminal = counts.done + counts.skipped + counts.cancelled;
        return {
          total: steps.length, counts: counts, paused: scheduler.paused,
          finished: steps.length > 0 && terminal + counts.failed === steps.length,
          allDone: steps.length > 0 && counts.done === steps.length,
          verifiedDone: steps.filter(function (s) { return s.status === 'done' && s.verified; }).length,
          unverifiedDone: steps.filter(function (s) { return s.status === 'done' && !s.verified; }).length,
          /* 进度只计真 done：failed/cancelled/skipped 不凑 100%（finished 另看） */
          progress: steps.length ? Math.round(counts.done / steps.length * 100) : 0
        };
      },
      snapshot: function (opts) {
        return {
          version: 1, planId: scheduler.planId, goal: scheduler.goal, mode: scheduler.mode,
          paused: scheduler.paused, steps: clone(steps), events: clone(events),
          savedAt: iso(nowMs(opts))
        };
      }
    };
    function mustStep(id) {
      if (!byId[id]) throw makeError('STEP_NOT_FOUND', '步骤不存在: ' + id, { stepId: id });
      return byId[id];
    }
    return scheduler;
  }
  /* 重启恢复标记（纯函数）：快照里 running 的步骤一律改 interrupted——
   * 进程都重启了，不能假装它还在跑或已完成。返回新快照，不改原对象。 */
  function markInterrupted(snapshot, opts) {
    var snap = clone(isObj(snapshot) ? snapshot : { steps: [] });
    snap.steps = arr(snap.steps);
    snap.events = arr(snap.events);
    var marked = [];
    snap.steps.forEach(function (s) {
      if (s.status === 'running') {
        s.status = 'interrupted';
        marked.push(s.id);
        snap.events.push({ at: iso(nowMs(opts)), stepId: s.id, from: 'running', to: 'interrupted', reason: '重启恢复标记' });
      }
    });
    snap.interruptedSteps = marked;
    if (marked.length) snap.paused = true; /* 恢复后先停住，等用户决定重试/跳过 */
    return snap;
  }
  function restoreScheduler(snapshot, options) {
    return createScheduler(markInterrupted(snapshot, options), options);
  }

  /* ---------------- 4. ResultValidator ---------------- */
  /* evidence: {需求id: {status, detail, evidence}} 或 [{id, status, detail, evidence}]
   * 判定：failed 证据 -> failed；声称 verified 但无证据细节 -> 降 unverified；
   * 无证据 -> unverified。ok 只在全部 verified 时为 true。 */
  function validateRequirements(requirements, evidence, options) {
    options = isObj(options) ? options : {};
    var reqs = normalizeRequirements(requirements);
    var byId = {};
    if (Array.isArray(evidence)) evidence.forEach(function (e) { if (isObj(e) && e.id) byId[e.id] = e; });
    else if (isObj(evidence)) byId = evidence;
    var items = reqs.map(function (req, i) {
      var rawReq = arr(requirements)[i];
      var ev = byId[req.id] || {};
      if (isObj(rawReq) && typeof rawReq.verify === 'function' && !ev.status) {
        try {
          var r = rawReq.verify(ev);
          ev = isObj(r) ? assign({}, ev, r) : assign({}, ev, { status: r === true ? 'verified' : 'failed' });
        } catch (e) { ev = assign({}, ev, { status: 'failed', detail: '验证函数抛错: ' + (e && e.message) }); }
      }
      var detail = trim(ev.detail) || trim(ev.message);
      var proof = trim(ev.evidence) || trim(ev.proof) || detail;
      var status;
      if (ev.status === 'failed' || ev.pass === false) status = 'failed';
      else if ((ev.status === 'verified' || ev.pass === true) && proof) status = 'verified';
      else status = 'unverified';
      var note = '';
      if (status === 'unverified' && (ev.status === 'verified' || ev.pass === true))
        note = '声称已验证但无证据细节，降为 unverified';
      else if (status === 'unverified' && !ev.status) note = '无验证证据，未验证';
      return { id: req.id, text: req.text, status: status, detail: detail, evidence: proof, note: note };
    });
    var counts = { verified: 0, unverified: 0, failed: 0, total: items.length };
    items.forEach(function (it) { counts[it.status]++; });
    var result = {
      items: items, counts: counts,
      ok: items.length > 0 && counts.verified === items.length,
      hasFailed: counts.failed > 0,
      hasUnverified: counts.unverified > 0,
      checkedAt: iso(nowMs(options))
    };
    result.report = formatValidationReport(result, options);
    return result;
  }
  function formatValidationReport(result, options) {
    options = isObj(options) ? options : {};
    var items = isObj(result) ? arr(result.items) : arr(result);
    var counts = { verified: 0, unverified: 0, failed: 0 };
    items.forEach(function (it) { if (counts[it.status] !== undefined) counts[it.status]++; });
    var marks = { verified: '✓ 已验证', unverified: '? 未验证', failed: '✗ 失败' };
    var lines = ['需求验证报告（共 ' + items.length + ' 项：已验证 ' + counts.verified +
      '，未验证 ' + counts.unverified + '，失败 ' + counts.failed + '）'];
    if (!items.length) lines.push('（无需求条目，无法判定完成）');
    items.forEach(function (it) {
      lines.push('[' + (marks[it.status] || it.status) + '] ' + it.id + ' ' + it.text +
        (it.detail ? ' — ' + it.detail : '') + (it.note ? '（' + it.note + '）' : ''));
    });
    if (counts.failed > 0) lines.push('结论：存在失败项，任务未完成。');
    else if (counts.unverified > 0 || !items.length)
      lines.push('结论：尚有未验证项，不得宣称全部完成；未验证项见上（? 未验证）。');
    else lines.push('结论：全部需求已验证。');
    return lines.join('\n');
  }
  function requirementsFromPlan(plan) {
    if (isObj(plan) && arr(plan.requirements).length) return normalizeRequirements(plan.requirements);
    return stepsOf(plan).map(function (s, i) {
      return { id: 'r' + (i + 1), text: s.title + (s.verification ? '（验证：' + s.verification + '）' : '') };
    });
  }

  /* ---------------- 6. 真实 Diff（LCS 行级，unified 风格） ---------------- */
  function splitLines(text) {
    var t = String(text == null ? '' : text);
    if (t === '') return [];
    var lines = t.split('\n');
    if (lines[lines.length - 1] === '') lines.pop(); /* 末尾换行不算多一行 */
    return lines.map(function (l) { return l.replace(/\r$/, ''); });
  }
  /* diffLines(oldText, newText[, options])
   * options: {contextLines=3, maxLines=10000, maxCells=4000000, maxOutputLines=1000,
   *           oldLabel='a', newLabel='b', onTooLarge='summary'|'prefix'}
   * 公共前后缀只用来缩小 LCS 规模，中间段做真 LCS 对齐（不是掐头去尾冒充 diff）。
   * 超限一律 truncated:true 并在 text 里明示，绝不静默截断。 */
  function diffLines(oldText, newText, options) {
    options = isObj(options) ? options : {};
    var contextLines = Math.max(0, Math.floor(+options.contextLines) || 0);
    if (options.contextLines === undefined) contextLines = 3;
    var maxLines = Math.max(1, Math.floor(+options.maxLines) || 10000);
    var maxCells = Math.max(1, Math.floor(+options.maxCells) || 4000000);
    var maxOutputLines = Math.max(10, Math.floor(+options.maxOutputLines) || 1000);
    var oldLabel = str(options.oldLabel, 'a'), newLabel = str(options.newLabel, 'b');
    var aAll = splitLines(oldText), bAll = splitLines(newText);
    var tooLarge = aAll.length > maxLines || bAll.length > maxLines;
    var a = aAll, b = bAll, truncated = false, notices = [];
    if (tooLarge && options.onTooLarge !== 'prefix') {
      return {
        ops: [], hunks: [], added: null, deleted: null, unchanged: null,
        oldLines: aAll.length, newLines: bAll.length,
        truncated: true, alignmentSkipped: true,
        text: '（文件过大，未做 diff：旧 ' + aAll.length + ' 行 / 新 ' + bAll.length +
          ' 行，上限 ' + maxLines + ' 行。缩小范围或提高 maxLines 后再比对。）'
      };
    }
    if (tooLarge) {
      a = aAll.slice(0, maxLines); b = bAll.slice(0, maxLines);
      truncated = true;
      notices.push('（已截断：仅比对前 ' + maxLines + ' 行，旧文件共 ' + aAll.length +
        ' 行、新文件共 ' + bAll.length + ' 行，其余未比对）');
    }
    var p = 0, q = 0;
    while (p < a.length && p < b.length && a[p] === b[p]) p++;
    while (q < a.length - p && q < b.length - p && a[a.length - 1 - q] === b[b.length - 1 - q]) q++;
    var am = a.slice(p, a.length - q), bm = b.slice(p, b.length - q);
    var ops = [], added = 0, deleted = 0, alignmentSkipped = false;
    var i, j;
    for (i = 0; i < p; i++) ops.push({ type: ' ', text: a[i], oldLine: i + 1, newLine: i + 1 });
    if (am.length * bm.length <= maxCells) {
      var dp = [];
      for (i = 0; i <= am.length; i++) dp.push(new Int32Array(bm.length + 1));
      for (i = am.length - 1; i >= 0; i--)
        for (j = bm.length - 1; j >= 0; j--)
          dp[i][j] = am[i] === bm[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1]);
      var x = 0, y = 0;
      while (x < am.length && y < bm.length) {
        if (am[x] === bm[y]) { ops.push({ type: ' ', text: am[x], oldLine: p + x + 1, newLine: p + y + 1 }); x++; y++; }
        else if (dp[x + 1][y] >= dp[x][y + 1]) { ops.push({ type: '-', text: am[x], oldLine: p + x + 1, newLine: null }); deleted++; x++; }
        else { ops.push({ type: '+', text: bm[y], oldLine: null, newLine: p + y + 1 }); added++; y++; }
      }
      while (x < am.length) { ops.push({ type: '-', text: am[x], oldLine: p + x + 1, newLine: null }); deleted++; x++; }
      while (y < bm.length) { ops.push({ type: '+', text: bm[y], oldLine: null, newLine: p + y + 1 }); added++; y++; }
    } else {
      alignmentSkipped = true; truncated = true;
      notices.push('（变更段过大，未做行级对齐：旧段 ' + am.length + ' 行 / 新段 ' + bm.length +
        ' 行，整段删/增显示，增删计数准确但不对齐）');
      am.forEach(function (line, k) { ops.push({ type: '-', text: line, oldLine: p + k + 1, newLine: null }); deleted++; });
      bm.forEach(function (line, k) { ops.push({ type: '+', text: line, oldLine: null, newLine: p + k + 1 }); added++; });
    }
    for (i = 0; i < q; i++)
      ops.push({ type: ' ', text: a[a.length - q + i], oldLine: a.length - q + i + 1, newLine: b.length - q + i + 1 });
    var hunks = buildHunks(ops, contextLines);
    var textLines = notices.slice();
    if (added === 0 && deleted === 0) {
      textLines.push('（无差异）');
    } else {
      textLines.push('--- ' + oldLabel);
      textLines.push('+++ ' + newLabel);
      hunks.forEach(function (h) {
        textLines.push('@@ -' + h.oldStart + ',' + h.oldCount + ' +' + h.newStart + ',' + h.newCount + ' @@');
        h.lines.forEach(function (op) { textLines.push(op.type + op.text); });
      });
    }
    if (textLines.length > maxOutputLines) {
      var total = textLines.length;
      textLines = textLines.slice(0, maxOutputLines);
      textLines.push('…（diff 输出已截断：共 ' + total + ' 行，只显示前 ' + maxOutputLines +
        ' 行；删 ' + deleted + ' 行、增 ' + added + ' 行）');
      truncated = true;
    }
    return {
      ops: ops, hunks: hunks, added: added, deleted: deleted,
      unchanged: ops.length - added - deleted,
      oldLines: aAll.length, newLines: bAll.length,
      truncated: truncated, alignmentSkipped: alignmentSkipped,
      text: textLines.join('\n')
    };
  }
  function buildHunks(ops, contextLines) {
    var changedIdx = [];
    ops.forEach(function (op, i) { if (op.type !== ' ') changedIdx.push(i); });
    if (!changedIdx.length) return [];
    var ranges = [];
    changedIdx.forEach(function (idx) {
      var start = Math.max(0, idx - contextLines), end = Math.min(ops.length - 1, idx + contextLines);
      if (ranges.length && start <= ranges[ranges.length - 1][1] + 1)
        ranges[ranges.length - 1][1] = Math.max(ranges[ranges.length - 1][1], end);
      else ranges.push([start, end]);
    });
    return ranges.map(function (range) {
      var lines = ops.slice(range[0], range[1] + 1);
      var oldCount = lines.filter(function (o) { return o.type !== '+'; }).length;
      var newCount = lines.filter(function (o) { return o.type !== '-'; }).length;
      var firstOld = null, firstNew = null;
      lines.forEach(function (o) {
        if (firstOld === null && o.oldLine !== null) firstOld = o.oldLine;
        if (firstNew === null && o.newLine !== null) firstNew = o.newLine;
      });
      /* unified 约定：计数为 0 时起始行是插入点前一行 */
      var prevOld = 0, prevNew = 0;
      for (var i = range[0] - 1; i >= 0; i--) {
        if (prevOld === 0 && ops[i].oldLine !== null) prevOld = ops[i].oldLine;
        if (prevNew === 0 && ops[i].newLine !== null) prevNew = ops[i].newLine;
        if (prevOld && prevNew) break;
      }
      return {
        oldStart: oldCount ? firstOld : prevOld, oldCount: oldCount,
        newStart: newCount ? firstNew : prevNew, newCount: newCount,
        lines: lines
      };
    });
  }

  /* ---------------- 9. 写操作串行锁（多 Agent 共用） ----------------
   * FIFO 公平锁：同一时刻至多一个持有者；后来者排队等待，不抢占、不超时
   * 强夺（强夺会破坏串行保证）。release 幂等：重复释放不误放下一个。
   * acquire(owner,label[,onWait]) -> Promise<releaseFn>；onWait 在需要排队
   * 时同步回调一次，供 UI 明示「等待写锁」，不静默假装已执行。 */
  function createWriteLock() {
    var holder = null; // {owner,label,since,token}
    var queue = [];    // [{owner,label,resolve,reject,cancelled}]
    function grant(entry) {
      if (entry.timer) { clearTimeout(entry.timer); entry.timer = null; }
      var token = {};
      holder = { owner: entry.owner, label: entry.label, since: Date.now(), token: token };
      var released = false;
      entry.resolve(function release() {
        if (released) return false;
        released = true;
        /* 按 token 认持有者：同 owner 多次 acquire 时旧 release 不误放新持有者 */
        if (holder && holder.token === token) holder = null;
        else return true; /* 已不是持有者，不推进队列，防双持有 */
        var next = queue.shift();
        if (next) grant(next);
        return true;
      });
    }
    return {
      /* acquire(owner,label[,onWait]) -> Promise<releaseFn>，Promise 带
       * .cancel()：排队等待时可取消（移出队列并 reject LOCK_CANCELLED，
       * 未执行）；已持有时 cancel 返回 false（不强夺）。FIFO：后来者
       * 不得越过队列，即使锁恰好空闲但队列非空也排队。 */
      acquire: function (owner, label, onWait, opts) {
        var entry = { owner: String(owner || 'anon'), label: String(label || ''),
          resolve: null, reject: null, cancelled: false };
        var promise = new Promise(function (resolve, reject) {
          entry.resolve = resolve; entry.reject = reject;
          if (!holder && !queue.length) { grant(entry); return; }
          queue.push(entry);
          /* 10.0.0 锁等待超时：只取消等待者不强夺持有者，未执行明示 */
          var timeoutMs = opts && +opts.timeoutMs > 0 ? +opts.timeoutMs : 0;
          if (timeoutMs) entry.timer = setTimeout(function () {
            var idx = queue.indexOf(entry);
            if (idx < 0 || entry.cancelled) return;
            entry.cancelled = true; queue.splice(idx, 1);
            entry.reject(makeError('LOCK_TIMEOUT',
              '等待写串行锁超时 ' + timeoutMs + 'ms，未执行: ' + entry.label));
          }, timeoutMs);
          if (typeof onWait === 'function') {
            try { onWait({ holder: holder ? assign({}, holder) : null, queueLength: queue.length }); } catch (e) {}
          }
        });
        promise.cancel = function () {
          var idx = queue.indexOf(entry);
          if (idx < 0 || entry.cancelled) return false;
          if (entry.timer) clearTimeout(entry.timer);
          entry.cancelled = true;
          queue.splice(idx, 1);
          entry.reject(makeError('LOCK_CANCELLED',
            '等待写串行锁时已取消，未执行: ' + entry.label));
          return true;
        };
        return promise;
      },
      /* 同步尝试：拿到返回 release，拿不到返回 null（不排队） */
      tryAcquire: function (owner, label) {
        if (holder || queue.length) return null;
        var token = {};
        holder = { owner: String(owner || 'anon'), label: String(label || ''),
          since: Date.now(), token: token };
        var released = false;
        return function release() {
          if (released) return false;
          released = true;
          if (holder && holder.token === token) holder = null;
          else return true;
          var next = queue.shift();
          if (next) grant(next);
          return true;
        };
      },
      state: function () {
        return {
          locked: !!holder,
          holder: holder ? { owner: holder.owner, label: holder.label, since: holder.since } : null,
          queueLength: queue.length,
          queued: queue.map(function (q) { return { owner: q.owner, label: q.label }; })
        };
      }
    };
  }

  /* ---------------- 8. ProjectMemory（.ai/ 七文件，纯函数） ---------------- */
  var MEMORY_FILES = [
    '.ai/project.json', '.ai/architecture.md', '.ai/file_index.json',
    '.ai/symbol_index.json', '.ai/task_history.md', '.ai/decisions.md', '.ai/known_issues.md'
  ];
  function computeSourceHash(source) {
    var entries = [];
    if (typeof source === 'string') return source;
    if (Array.isArray(source)) {
      source.forEach(function (f) {
        if (isObj(f)) entries.push(str(f.path) + ':' + (str(f.hash) || (+f.size || 0)));
        else entries.push(String(f));
      });
    } else if (isObj(source)) {
      if (source.sourceHash) return str(source.sourceHash);
      Object.keys(source).sort().forEach(function (k) { entries.push(k + ':' + source[k]); });
    }
    entries.sort();
    return hashString(entries.join('\n'));
  }
  function mdCell(v) { return String(v == null ? '' : v).replace(/\r?\n/g, ' ').replace(/\|/g, '\\|'); }
  function mdHeader(title, generatedAt, sourceHash) {
    return '# ' + title + '\n\n<!-- 生成时间: ' + generatedAt + '；源hash: ' + sourceHash +
      '；由 TaskEngine.ProjectMemory 生成，源变化后失效 -->\n';
  }
  /* buildProjectMemory(input[, options{now}])
   * input: {project:{name,pkg,workspace,version,mode}, architecture: string|{summary,modules,
   *   entryPoints,buildCommands,notes}, files:[{path,size,hash,language}],
   *   symbols:[{name,kind,file,line}], taskHistory:[{at,goal,status,summary}],
   *   decisions:[{at,title,decision,reason}], knownIssues:[{title,detail,severity,status}],
   *   sourceHash?（不给则由 files 计算）}
   * 缺失信息一律写「未确认/暂无记录」，不臆造。返回 {files:{路径:内容}, meta}。 */
  function buildProjectMemory(input, options) {
    input = isObj(input) ? input : {};
    options = isObj(options) ? options : {};
    var generatedAt = iso(nowMs(options));
    var project = isObj(input.project) ? input.project : {};
    var files = arr(input.files).filter(isObj).map(function (f) {
      return { path: str(f.path), size: +f.size || 0, hash: str(f.hash), language: str(f.language) };
    }).filter(function (f) { return !!f.path; })
      .sort(function (a, b) { return a.path < b.path ? -1 : 1; });
    var symbols = arr(input.symbols).filter(isObj).map(function (s) {
      return { name: str(s.name), kind: str(s.kind), file: str(s.file), line: +s.line || null };
    }).filter(function (s) { return !!s.name; });
    var sourceHash = str(input.sourceHash) || computeSourceHash(files);
    var out = {};

    out['.ai/project.json'] = JSON.stringify({
      schemaVersion: 1,
      name: str(project.name) || null,
      pkg: str(project.pkg) || null,
      workspace: str(project.workspace) || null,
      version: str(project.version) || null,
      mode: project.mode ? resolveModeName(project.mode) : null,
      generatedAt: generatedAt,
      sourceHash: sourceHash,
      note: 'null 表示未确认，不要据此臆测'
    }, null, 2) + '\n';

    var arch = input.architecture, archLines = [mdHeader('架构', generatedAt, sourceHash)];
    if (typeof arch === 'string' && trim(arch)) archLines.push(trim(arch));
    else if (isObj(arch)) {
      archLines.push('## 概述\n\n' + (trim(arch.summary) || '未确认'));
      [['模块', arch.modules], ['入口', arch.entryPoints], ['构建命令', arch.buildCommands], ['备注', arch.notes]]
        .forEach(function (pair) {
          archLines.push('\n## ' + pair[0] + '\n');
          var items = arr(pair[1]);
          archLines.push(items.length ? items.map(function (x) { return '- ' + mdCell(x); }).join('\n') : '未确认');
        });
    } else archLines.push('未确认（尚无架构记录，分析后补充，不要臆测）');
    out['.ai/architecture.md'] = archLines.join('\n') + '\n';

    out['.ai/file_index.json'] = JSON.stringify({
      schemaVersion: 1, generatedAt: generatedAt, sourceHash: sourceHash,
      count: files.length, files: files
    }, null, 2) + '\n';
    out['.ai/symbol_index.json'] = JSON.stringify({
      schemaVersion: 1, generatedAt: generatedAt, sourceHash: sourceHash,
      count: symbols.length, symbols: symbols
    }, null, 2) + '\n';

    var history = arr(input.taskHistory).filter(isObj);
    out['.ai/task_history.md'] = mdHeader('任务历史', generatedAt, sourceHash) + '\n' +
      (history.length ? history.map(function (h) {
        return '- [' + (str(h.at) || '时间未记录') + '] ' + mdCell(h.goal) +
          '（' + (STATUS_TIERS.indexOf(h.status) >= 0 ? h.status : 'unverified') + '）' +
          (h.summary ? '：' + mdCell(h.summary) : '');
      }).join('\n') : '暂无记录') + '\n';

    var decisions = arr(input.decisions).filter(isObj);
    out['.ai/decisions.md'] = mdHeader('决策记录', generatedAt, sourceHash) + '\n' +
      (decisions.length ? decisions.map(function (d) {
        return '## ' + (mdCell(d.title) || '未命名决策') + '\n\n' +
          (d.at ? '- 时间：' + mdCell(d.at) + '\n' : '') +
          '- 决定：' + (mdCell(d.decision) || '未记录') + '\n' +
          '- 原因：' + (mdCell(d.reason) || '未记录');
      }).join('\n\n') : '暂无记录') + '\n';

    var issues = arr(input.knownIssues).filter(isObj);
    out['.ai/known_issues.md'] = mdHeader('已知问题', generatedAt, sourceHash) + '\n' +
      (issues.length ? issues.map(function (issue) {
        return '- [' + (mdCell(issue.severity) || '未定级') + '/' + (mdCell(issue.status) || 'open') + '] ' +
          mdCell(issue.title) + (issue.detail ? '：' + mdCell(issue.detail) : '');
      }).join('\n') : '暂无记录（不代表没有问题，只代表未记录）') + '\n';

    return {
      files: out,
      meta: { generatedAt: generatedAt, sourceHash: sourceHash, fileCount: files.length, symbolCount: symbols.length }
    };
  }
  /* 失效判定：meta 可为 buildProjectMemory 的 meta、project.json 解析结果或其文本；
   * current 可为 hash 字符串 / files 数组 / {path:hash} / {sourceHash}。
   * 缺 hash 一律判失效（宁可重建，不拿旧记忆冒充现状）。 */
  function isMemoryStale(meta, current, options) {
    options = isObj(options) ? options : {};
    var m = meta;
    if (typeof meta === 'string') { try { m = JSON.parse(meta); } catch (e) { m = null; } }
    var storedHash = isObj(m) ? str(m.sourceHash) : '';
    var currentHash = computeSourceHash(current);
    if (!storedHash) return { stale: true, reason: '记忆缺少 sourceHash，无法确认未失效', storedHash: null, currentHash: currentHash };
    if (storedHash !== currentHash)
      return { stale: true, reason: '源文件 hash 已变化', storedHash: storedHash, currentHash: currentHash };
    if (options.maxAgeMs > 0 && isObj(m) && m.generatedAt) {
      var age = nowMs(options) - Date.parse(m.generatedAt);
      if (!(age >= 0) || age > options.maxAgeMs)
        return { stale: true, reason: '记忆超过最大年龄 ' + options.maxAgeMs + 'ms', storedHash: storedHash, currentHash: currentHash, ageMs: age };
    }
    return { stale: false, reason: '源 hash 一致', storedHash: storedHash, currentHash: currentHash };
  }
  function appendTaskHistory(history, entry, cap) {
    var list = arr(history).filter(isObj).map(clone);
    entry = isObj(entry) ? entry : {};
    list.push({
      at: str(entry.at) || iso(nowMs(entry)),
      goal: str(entry.goal),
      status: STATUS_TIERS.indexOf(entry.status) >= 0 ? entry.status : 'unverified',
      summary: str(entry.summary)
    });
    var limit = Math.max(1, Math.floor(+cap) || 100);
    return list.slice(-limit);
  }

  /* ---------------- 导出 ---------------- */
  var api = {
    version: '1.0.0',
    MODES: clone(MODES), DEFAULT_MODE: DEFAULT_MODE,
    getModeConfig: getModeConfig, resolveModeName: resolveModeName, createTaskConfig: createTaskConfig,
    TaskPlanner: {
      createPlan: createPlan, validatePlan: validatePlan, topoSort: topoSort,
      normalizeStep: normalizeStep, normalizeRequirements: normalizeRequirements, RISK_LEVELS: RISK_LEVELS.slice()
    },
    createPlan: createPlan, validatePlan: validatePlan, topoSort: topoSort,
    TaskScheduler: {
      create: createScheduler, restore: restoreScheduler, markInterrupted: markInterrupted,
      canRunParallel: canRunParallel, canRunParallelDetail: canRunParallelDetail,
      STEP_STATES: STEP_STATES.slice(), TRANSITIONS: clone(TRANSITIONS)
    },
    createScheduler: createScheduler, restoreScheduler: restoreScheduler, markInterrupted: markInterrupted,
    canRunParallel: canRunParallel, canRunParallelDetail: canRunParallelDetail,
    ErrorRecovery: {
      classifyError: classifyError, isRetryable: isRetryable, create: createRecovery,
      CATEGORIES: ERROR_CATEGORIES.slice(), DEFAULT_MAX_ROUNDS: 5
    },
    classifyError: classifyError, isRetryable: isRetryable, createRecovery: createRecovery,
    ResultValidator: {
      validate: validateRequirements, validateRequirements: validateRequirements,
      formatReport: formatValidationReport, requirementsFromPlan: requirementsFromPlan
    },
    validateRequirements: validateRequirements, formatValidationReport: formatValidationReport,
    Diff: { diffLines: diffLines, splitLines: splitLines },
    diffLines: diffLines,
    ToolRegistry: {
      create: createToolRegistry, registerTool: defaultRegistry.registerTool,
      getTool: defaultRegistry.getTool, hasTool: defaultRegistry.hasTool,
      listTools: defaultRegistry.listTools, unregisterTool: defaultRegistry.unregisterTool,
      clearTools: defaultRegistry.clearTools, validateArgs: defaultRegistry.validateArgs,
      isReadOnlyTool: isReadOnlyTool
    },
    registerTool: defaultRegistry.registerTool, getTool: defaultRegistry.getTool,
    listTools: defaultRegistry.listTools, makeEnvelope: makeEnvelope,
    envelopeToJson: envelopeToJson, wrapToolResult: wrapToolResult,
    ProjectMemory: {
      build: buildProjectMemory, buildProjectMemory: buildProjectMemory,
      isStale: isMemoryStale, isMemoryStale: isMemoryStale,
      computeSourceHash: computeSourceHash, appendTaskHistory: appendTaskHistory,
      FILES: MEMORY_FILES.slice()
    },
    buildProjectMemory: buildProjectMemory, isMemoryStale: isMemoryStale,
    createWriteLock: createWriteLock,
    hashString: hashString, STATUS_TIERS: STATUS_TIERS.slice()
  };
  return api;
})();

if (typeof module !== 'undefined' && module.exports) module.exports = TaskEngine;
