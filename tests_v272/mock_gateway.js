'use strict';
/* 可控模型网关：按脚本依次回放故障。脚本项为场景名或 [场景名, 参数]，用完后重复最后一项。
 * 也可单独启动给真机或模拟器用：node tests_v272/mock_gateway.js 8099 cut text */
const http = require('http');

const sse = (delta, finish) => 'data: ' + JSON.stringify({ choices: [{ delta, finish_reason: finish || null }] }) + '\n\n';
const full = (message, finish) => JSON.stringify({ choices: [{ message, finish_reason: finish || 'stop' }] });
const call = (name, args, id) => ({ index: 0, id: id || 'c1', type: 'function', function: { name, arguments: args } });

const SCENES = {
  text(req, res, p, text) {
    text = text || '全部完成';
    if (!p.stream) return res.end(full({ content: text }));
    res.setHeader('Content-Type', 'text/event-stream');
    res.write(sse({ content: text })); res.write(sse({}, 'stop')); res.end('data: [DONE]\n\n');
  },
  tool(req, res, p, t) {
    const c = call(t.name, JSON.stringify(t.args || {}), t.id);
    if (!p.stream) return res.end(full({ content: '', tool_calls: [c] }, 'tool_calls'));
    res.setHeader('Content-Type', 'text/event-stream');
    res.write(sse({ tool_calls: [c] })); res.write(sse({}, 'tool_calls')); res.end('data: [DONE]\n\n');
  },
  /* 中途断开 */
  cut(req, res, p, text) {
    res.setHeader('Content-Type', 'text/event-stream');
    res.write(sse({ content: text || '正在分析' })); setTimeout(() => res.destroy(), 20);
  },
  /* 正常关闭，但没有结束标记 */
  noend(req, res, p, text) {
    if (!p.stream) return SCENES.text(req, res, p, text);
    res.setHeader('Content-Type', 'text/event-stream'); res.end(sse({ content: text || '第一步先' }));
  },
  /* 工具参数只到一半就结束 */
  halftool(req, res, p, name) {
    res.setHeader('Content-Type', 'text/event-stream');
    res.end(sse({ tool_calls: [call(name || 'force_stop', '')] }));
  },
  slow(req, res, p, ms) { setTimeout(() => SCENES.text(req, res, p), ms || 300); },
  silent() {},
  /* 有首字节，之后一直没有数据 */
  stall(req, res) { res.setHeader('Content-Type', 'text/event-stream'); res.write(sse({ content: '开头' })); },
  status(req, res, p, a) {
    res.writeHead(a.code, Object.assign({ 'Content-Type': 'application/json' }, a.headers));
    res.end(a.body || JSON.stringify({ error: { message: 'mock ' + a.code } }));
  },
  badjson(req, res) { res.end('{"choices":[{"mess'); },
};

function start(port, script) {
  const log = [], queue = script.slice();
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', d => { body += d; });
    req.on('end', () => {
      if (req.url.endsWith('/models')) { res.end(JSON.stringify({ data: [{ id: 'm1' }, { id: 'm2' }] })); return; }
      const p = JSON.parse(body); log.push(p);
      let s = queue.length > 1 ? queue.shift() : queue[0];
      if (!Array.isArray(s)) s = [s];
      SCENES[s[0]](req, res, p, s[1]);
    });
  });
  return new Promise(r => server.listen(port, () => r({ server, log, port: server.address().port,
    push: (...x) => queue.push(...x), close() { server.closeAllConnections(); server.close(); } })));
}
module.exports = { start };

if (require.main === module) {
  start(+process.argv[2] || 8099, process.argv.slice(3).map(x => x[0] === '[' ? JSON.parse(x) : x))
    .then(g => { console.log('mock gateway on ' + g.port);
      setInterval(() => { while (g.log.length) { const p = g.log.shift();
        console.log(JSON.stringify({ model: p.model, stream: !!p.stream, messages: p.messages.length, last: String(p.messages[p.messages.length - 1].content).slice(0, 80) })); } }, 200); });
}
