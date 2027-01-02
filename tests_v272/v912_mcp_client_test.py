#!/usr/bin/env python3
"""v9.1.3 阶段4追加：workshop_mcp_client 双中转站本地回归。
本地起假 13 站（分块）与假旧 hub，模拟手机端回响应，验信封 HMAC。
真实 13 站公网往返另见 releases/9.1.3/mcp_13_relay_report.md。"""
import hashlib
import hmac
import json
import os
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "tools"))
import workshop_mcp_client as client  # noqa: E402

TOKEN = "ws-test-token-912"
PASS = FAIL = 0


def check(name, cond, extra=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS [v912mcp-py] {name}")
    else:
        FAIL += 1
        print(f"FAIL [v912mcp-py] {name} :: {extra}")


def phone_respond(req_id, store, chunked):
    payload = json.dumps({"response": {"jsonrpc": "2.0", "id": 1,
                                        "result": {"ok": True}}})
    ts = int(time.time() * 1000)
    sig = hmac.new(TOKEN.encode(),
                   f"mcp-ws-resp-v2\n{req_id}\n{ts}\n{payload}".encode(),
                   hashlib.sha256).hexdigest()
    body = json.dumps({"v": 2, "req": req_id, "ts": ts,
                       "payload": payload, "sig": sig}).encode()
    item = {"id": "resp1", "size": len(body),
            "sha256": hashlib.sha256(body).hexdigest()}
    if chunked:
        item.update({"filename": f"mcp-ws-resp-{req_id}.json",
                     "tags": "mcp-ws-resp-v1", "req": req_id,
                     "created_at_ms": ts})
    else:
        item.update({"name": f"mcp-ws-resp-{req_id}.json",
                     "note": f"tag=mcp-ws-resp-v1 req={req_id}",
                     "time": ts // 1000})
    store["items"].append(item)
    store["bodies"]["resp1"] = body


def make_server(chunked):
    store = {"items": [], "bodies": {}, "uploads": {}, "seen_req": None}

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def _send(self, code, obj):
            data = obj if isinstance(obj, bytes) else json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            if u.path == "/api/items":
                tag = q.get("tag", [""])[0]
                items = [i for i in store["items"]
                         if tag in str(i.get("tags", ""))
                         or f"tag={tag}" in str(i.get("note", ""))]
                return self._send(200, {"items": items, "count": len(items)})
            if chunked and u.path.startswith("/api/items/") \
                    and u.path.endswith("/download"):
                iid = u.path.split("/")[3]
                body = store["bodies"].get(iid)
                return self._send(200 if body else 404, body or {"error": "nf"})
            if not chunked and u.path == "/api/download":
                body = store["bodies"].get(q.get("id", [""])[0])
                if not body:
                    return self._send(404, {"error": "nf"})
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            return self._send(404, {"error": "nf"})

        def do_POST(self):
            u = urllib.parse.urlparse(self.path)
            n = int(self.headers.get("Content-Length", 0))
            raw = self.rfile.read(n)
            if chunked and u.path == "/api/uploads":
                meta = json.loads(raw)
                assert meta["tags"] == "mcp-ws-req-v1", meta
                assert meta["chunk_size"] >= 1048576, meta
                store["uploads"]["up1"] = {"meta": meta, "chunks": {}}
                return self._send(200, {"upload_id": "up1",
                                        "chunk_size": meta["chunk_size"],
                                        "chunk_count": 1})
            if chunked and u.path == "/api/uploads/up1/complete":
                up = store["uploads"]["up1"]
                body = b"".join(up["chunks"][i] for i in sorted(up["chunks"]))
                sha = hashlib.sha256(body).hexdigest()
                assert json.loads(raw)["sha256"] == sha
                env = json.loads(body)
                store["seen_req"] = env["req"]
                # 验请求 HMAC（手机端逻辑）
                expect = hmac.new(
                    TOKEN.encode(),
                    f"mcp-ws-req-v2\n{env['req']}\n{env['ts']}\n"
                    f"{env['messageJson']}".encode(),
                    hashlib.sha256).hexdigest()
                assert hmac.compare_digest(expect, env["sig"]), "req sig"
                phone_respond(env["req"], store, True)
                return self._send(200, {"id": "req1", "sha256": sha,
                                        "size": len(body)})
            if not chunked and u.path == "/api/upload":
                q = urllib.parse.parse_qs(u.query)
                assert "tag=mcp-ws-req-v1" in q["note"][0]
                env = json.loads(raw)
                store["seen_req"] = env["req"]
                phone_respond(env["req"], store, False)
                return self._send(200, {"id": "req1"})
            return self._send(404, {"error": "nf"})

        def do_PUT(self):
            u = urllib.parse.urlparse(self.path)
            n = int(self.headers.get("Content-Length", 0))
            raw = self.rfile.read(n)
            if chunked and u.path.startswith("/api/uploads/up1/chunks/"):
                idx = int(u.path.rsplit("/", 1)[1])
                store["uploads"]["up1"]["chunks"][idx] = raw
                return self._send(200, {"index": idx})
            return self._send(404, {"error": "nf"})

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, store


def run_case(name, chunked):
    srv, store = make_server(chunked)
    os.environ["HUB"] = f"http://127.0.0.1:{srv.server_address[1]}"
    os.environ["MCP_TOKEN"] = TOKEN
    os.environ.pop("HUB_PROTOCOL", None)
    client._protocol = None
    try:
        out = client.call("tools/call",
                          {"name": "status", "arguments": {}}, timeout_s=30)
        check(name + " 信封往返+HMAC",
              out.get("response", {}).get("result", {}).get("ok") is True,
              str(out)[:200])
        check(name + " 协议识别",
              client._protocol == ("chunked" if chunked else "legacy"),
              str(client._protocol))
        check(name + " 请求已达手机端", bool(store["seen_req"]))
    finally:
        srv.shutdown()


run_case("假13站分块", True)
run_case("假旧hub回退", False)
print(f"v912mcp-py {PASS}/{PASS + FAIL}")
sys.exit(1 if FAIL else 0)
