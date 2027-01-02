#!/usr/bin/env python3
"""Eva 侧经中转站调用手机 APK AI 工坊 MCP（v6.9.0，信封 v2 HMAC）。

用法：
  HUB=https://hub.example.com MCP_TOKEN=ws-xxx \
    python3 tools/workshop_mcp_client.py tools/list
  ... python3 tools/workshop_mcp_client.py tools/call \
    '{"name":"workshop_status","arguments":{}}'
  可选 HUB_TOKEN=中转站令牌（免口令留空）

原理：MCP JSON-RPC 请求作为条目上传中转站（tag=mcp-ws-req-v1），
手机工坊轮询执行后回传响应条目（tag=mcp-ws-resp-v1），本脚本轮询取回
并验响应签名。令牌只走环境变量，绝不进条目名/note/打印。

双中转站自动识别（v9.1.3 阶段4）：13 站分块协议
（POST /api/uploads + PUT chunks + complete，条目 tags+req 字段）
与旧 hub 协议（POST /api/upload?note=）都支持，HUB 填哪个都行；
HUB_PROTOCOL=chunked|legacy 可强制，默认 auto 先分块、404/405 回退旧。
"""
import gzip
import http.client
import hashlib
import hmac
import ipaddress
import json
import os
import secrets
import sys
import time
import urllib.parse
import urllib.request

REQ_TAG = "mcp-ws-req-v1"
RESP_TAG = "mcp-ws-resp-v1"


def hub() -> str:
    h = os.environ.get("HUB", "").strip().rstrip("/")
    if not h:
        sys.exit("未设置 HUB 环境变量（中转站地址）")
    u = urllib.parse.urlparse(h)
    if (u.scheme not in ("http", "https") or not u.hostname
            or u.username or u.password or u.query or u.fragment):
        sys.exit("HUB 地址不合法（须 http/https、无账号/query/fragment）")
    try:
        _ = u.port
    except ValueError:
        sys.exit("HUB 地址端口不合法")
    if u.scheme == "http":
        host = u.hostname.lower()
        ok = host in ("localhost", "::1")
        if not ok:
            try:
                ip = ipaddress.ip_address(host)
                ok = ip.is_private or ip.is_loopback
            except ValueError:
                ok = False
        if not ok:
            sys.exit("HUB 公网地址必须用 https（响应含工作区内容）")
    return h


def _read_capped(resp, cap: int) -> bytes:
    data = resp.read(cap + 1)
    if resp.headers.get("Content-Encoding") == "gzip":
        data = gzip.decompress(data)
    if len(data) > cap:
        raise ValueError(f"响应超限（>{cap}B）")
    return data


def headers() -> dict:
    t = os.environ.get("HUB_TOKEN", "").strip()
    h = {"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) "
         "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36",
         "Accept-Encoding": "gzip"}
    if t:
        h["X-Token"] = t
    return h


_protocol = None  # None 未知 / "chunked" 13站 / "legacy" 旧hub


def _forced_protocol():
    v = os.environ.get("HUB_PROTOCOL", "auto").strip().lower()
    return v if v in ("chunked", "legacy") else None


def _http(method, path, body=None, ctype="application/json", timeout=60):
    req = urllib.request.Request(
        f"{hub()}{path}", data=body, method=method,
        headers={**headers(), "Content-Type": ctype})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return _read_capped(r, 1024 * 1024)


def _is_not_found(e) -> bool:
    return getattr(e, "code", None) in (404, 405, 501)


def _upload_chunked(name, title, tag, req_id, body: bytes) -> str:
    chunk = 1024 * 1024  # 13 站 chunk_size 最小 1MB（实测）
    meta = {"filename": name, "size": len(body), "title": title,
            "author": "Eva", "tags": tag, "req": req_id,
            "chunk_size": chunk}
    data = json.loads(_http("POST", "/api/uploads",
                            json.dumps(meta).encode()).decode())
    upload_id = data.get("upload_id")
    if not upload_id:
        raise ValueError(f"分块上传未确认（无 upload_id）：{str(data)[:200]}")
    server_chunk = int(data.get("chunk_size") or chunk)
    if server_chunk < 65536:
        server_chunk = chunk
    count = max(1, (len(body) + server_chunk - 1) // server_chunk)
    for i in range(count):
        part = body[i * server_chunk:(i + 1) * server_chunk]
        _http("PUT", f"/api/uploads/{upload_id}/chunks/{i}", part,
              "application/octet-stream", timeout=180)
    sha = hashlib.sha256(body).hexdigest()
    receipt = json.loads(_http(
        "POST", f"/api/uploads/{upload_id}/complete",
        json.dumps({"sha256": sha}).encode(), timeout=180).decode())
    if not receipt.get("id"):
        raise ValueError(f"分块上传完成未确认（无条目 ID）：{str(receipt)[:200]}")
    if receipt.get("sha256") and receipt["sha256"] != sha:
        raise ValueError("分块上传落盘哈希不一致")
    return receipt["id"]


def _upload_legacy(name, title, note, body: bytes) -> str:
    q = urllib.parse.urlencode(
        {"name": name, "title": title, "author": "Eva", "note": note})
    req = urllib.request.Request(
        f"{hub()}/api/upload?{q}", data=body, method="POST",
        headers={**headers(), "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as r:
        data = json.loads(_read_capped(r, 65536).decode())
    if not data.get("id"):
        raise ValueError(f"上传未确认（响应未带条目 ID）：{str(data)[:200]}")
    return data["id"]


def upload(name: str, title: str, note: str, body: bytes) -> str:
    # 同一 req 信封重试：手机 seen 去重，重复条目不会重复执行
    global _protocol
    parts = dict(kv.split("=", 1) for kv in note.split() if "=" in kv)
    tag, req_id = parts.get("tag", ""), parts.get("req", "")
    last = None
    for attempt in range(4):
        try:
            proto = _forced_protocol() or _protocol
            if proto != "legacy":
                try:
                    item_id = _upload_chunked(name, title, tag, req_id, body)
                    _protocol = "chunked"
                    return item_id
                except Exception as e:
                    if proto == "chunked" or not _is_not_found(e):
                        raise
                    _protocol = "legacy"  # 不是分块站，回退旧 hub
            item_id = _upload_legacy(name, title, note, body)
            _protocol = "legacy"
            return item_id
        except Exception as e:  # 网络抖动/回执丢失重试，退避 2/4/8s
            last = e
            if attempt < 3:
                time.sleep(2 * (2 ** attempt))
    sys.exit(f"上传重试 4 次仍失败：{last}")


def items(req_id: str = "") -> list:
    q = urllib.parse.urlencode(
        {"tag": RESP_TAG, "req": req_id, "limit": 5, "slim": 1})
    req = urllib.request.Request(f"{hub()}/api/items?{q}", headers=headers())
    with urllib.request.urlopen(req, timeout=30) as r:
        data = json.loads(_read_capped(r, 8 * 1024 * 1024).decode())
        lst = data.get("items", []) if isinstance(data, dict) else []
        return lst if isinstance(lst, list) else []


def download(item_id: str) -> str:
    # 13 站：/api/items/{id}/download；旧 hub：/api/download?id=（Range 续传）
    global _protocol
    proto = _forced_protocol() or _protocol
    if proto != "legacy":
        try:
            data = _http("GET",
                         f"/api/items/{urllib.parse.quote(item_id, safe='')}"
                         "/download", timeout=120)
            if len(data) > 5 * 1024 * 1024:
                raise ValueError("响应超限（>5MB）")
            _protocol = "chunked"
            return data.decode()
        except Exception as e:
            if proto == "chunked" or not _is_not_found(e):
                raise
            _protocol = "legacy"
    q = urllib.parse.urlencode({"id": item_id})
    out = bytearray(); total = None
    while total is None or len(out) < total:
        start = len(out); end = start + 64 * 1024 - 1
        last = None
        for attempt in range(25):
            try:
                req = urllib.request.Request(
                    f"{hub()}/api/download?{q}",
                    headers={**headers(), "Range": f"bytes={start}-{end}"})
                try:
                    with urllib.request.urlopen(req, timeout=30) as r:
                        cr = r.headers.get("Content-Range", "")
                        if "/" in cr:
                            total = int(cr.rsplit("/", 1)[1])
                        elif total is None:
                            total = int(r.headers.get("Content-Length", "0"))
                        data = r.read()
                except http.client.IncompleteRead as e:
                    # CF 截断：已读部分不丢弃，下一轮 Range 从断点续
                    data = e.partial or b""
                    if not data:
                        raise
                if not data and (total is None or start < total):
                    raise ValueError("空分块")
                out += data; last = None; break
            except Exception as e:
                last = e; time.sleep(1 + attempt)
        if last is not None:
            raise last
        if len(out) > 5 * 1024 * 1024:
            raise ValueError("响应超限（>5MB）")
    return bytes(out).decode()


def call(method: str, params: dict | None, timeout_s: int = 700) -> dict:
    token = os.environ.get("MCP_TOKEN", "").strip()
    if not token:
        sys.exit("未设置 MCP_TOKEN（工坊远程接入令牌，必填）")
    req_id = "eva" + secrets.token_hex(8)
    ts = int(time.time() * 1000)
    if method == "tools/call" and isinstance(params, dict):
        alias = {"list_projects": "workshop_list_projects",
                 "list_apps": "workshop_list_apps",
                 "select_workspace": "workshop_select_workspace",
                 "status": "workshop_status"}
        if params.get("name") in alias:
            params = {**params, "name": alias[params["name"]]}
    if method == "tools/list" and not (params or {}).get("limit"):
        params = {**(params or {}), "limit": 20}
    message = {"jsonrpc": "2.0", "id": 1, "method": method,
               **({"params": params} if params is not None else {})}
    message_json = json.dumps(message, ensure_ascii=False,
                              separators=(",", ":"))
    sig = hmac.new(token.encode(),
                   f"mcp-ws-req-v2\n{req_id}\n{ts}\n{message_json}".encode(),
                   hashlib.sha256).hexdigest()
    envelope = {"v": 2, "req": req_id, "ts": ts, "sig": sig,
                "messageJson": message_json}
    upload(f"mcp-ws-req-{req_id}.json", f"[mcp-ws] request {req_id}",
           f"tag={REQ_TAG} req={req_id}",
           json.dumps(envelope).encode())
    deadline = time.time() + timeout_s
    error_payload = None
    error_since = None
    while time.time() < deadline:
        try:
            entries = items(req_id)
        except Exception:
            time.sleep(3)
            continue
        for it in entries:
            if not isinstance(it, dict):
                continue
            parts = dict(kv.split("=", 1)
                         for kv in str(it.get("note", "")).split()
                         if "=" in kv)
            tag = parts.get("tag")
            if not tag:  # 13 站条目：tags + req 字段（或 filename 推导）
                tags = it.get("tags") or []
                if isinstance(tags, str):
                    tags = [t for t in tags.replace(",", " ").split() if t]
                tag = RESP_TAG if RESP_TAG in tags else None
                parts = {"tag": tag, "req": str(it.get("req", ""))}
                if not parts["req"]:
                    fn = str(it.get("filename") or it.get("name") or "")
                    if fn.startswith("mcp-ws-resp-") and fn.endswith(".json"):
                        parts["req"] = fn[12:-5]
                        parts["tag"] = parts["tag"] or RESP_TAG
            if parts.get("tag") != RESP_TAG or parts.get("req") != req_id:
                continue
            if (isinstance(it.get("size"), (int, float))
                    and not isinstance(it.get("size"), bool)
                    and it["size"] > 5 * 1024 * 1024):
                continue
            try:
                env = json.loads(download(it["id"]))
            except Exception:
                continue
            if (not isinstance(env, dict) or env.get("v") != 2
                    or env.get("req") != req_id):
                continue
            if (not isinstance(env.get("payload"), str)
                    or not isinstance(env.get("ts"), int)
                    or isinstance(env.get("ts"), bool)):
                continue
            age_ms = int(time.time() * 1000) - env["ts"]
            if age_ms < -120_000 or age_ms > (timeout_s + 120) * 1000:
                continue
            expect = hmac.new(
                token.encode(),
                f"mcp-ws-resp-v2\n{req_id}\n{env['ts']}\n{env['payload']}"
                .encode(), hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expect, str(env.get("sig", ""))):
                continue
            try:
                payload = json.loads(env["payload"])
            except Exception:
                continue
            if not isinstance(payload, dict):
                continue
            # 回传重试可能留下多条响应：真响应优先，错误条目
            # （如回传未确认通知）不得遮住已落盘的真结果；
            # 只见错误时再等一轮确认无真响应才返回错误。
            if "response" in payload or "notification" in payload:
                return payload
            if error_payload is None:
                error_payload = payload
                error_since = time.time()
        if error_payload is not None and time.time() - error_since > 6:
            return error_payload
        time.sleep(3)
    sys.exit(f"超时 {timeout_s}s 未收到工坊响应（req={req_id}）："
             "确认手机工坊已开远程接入、地址/令牌正确、App 保持打开")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    method = sys.argv[1]
    try:
        params = json.loads(sys.argv[2]) if len(sys.argv) > 2 else None
    except json.JSONDecodeError as e:
        sys.exit(f"params 不是合法 JSON：{e}")
    if params is not None and not isinstance(params, dict):
        sys.exit("params 必须是 JSON 对象")
    to = int(os.environ.get("MCP_TIMEOUT", "700"))
    print(json.dumps(call(method, params, to), ensure_ascii=False, indent=2))
