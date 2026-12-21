package com.lvmancang.apkaistudio;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
/** v4.0 架构整理：进程/调用/HTTP 闸门从 MainActivity 拆出，行为不变。 */
final class ProcessManager {
    static class CallGate {
        static final int CANCEL_NOT_FOUND = 0;
        static final int CANCEL_QUEUED_CLAIMED = 1;
        static final int CANCEL_RUNNING = 2;
        static final class CancelResult {
            final int outcome; final Future<?> future;
            CancelResult(int o, Future<?> f) { outcome = o; future = f; }
        }
        private final java.util.Map<String, String> states =
                new java.util.HashMap<String, String>();
        private final java.util.Map<String, String> kinds =
                new java.util.HashMap<String, String>();
        private final java.util.Map<String, Future<?>> futures =
                new java.util.HashMap<String, Future<?>>();
        private final java.util.Set<String> cancelled =
                new java.util.HashSet<String>();
        synchronized boolean register(String id, String kind, Future<?> f) {
            if (states.containsKey(id)) return false;
            states.put(id, "QUEUED"); kinds.put(id, kind); futures.put(id, f);
            return true;
        }
        synchronized boolean tryStart(String id) {
            if (!"QUEUED".equals(states.get(id))) return false;
            states.put(id, "RUNNING");
            return true;
        }
        synchronized boolean claimFinish(String id) {
            if (states.remove(id) == null) return false;
            kinds.remove(id); futures.remove(id); cancelled.remove(id);
            return true;
        }
        synchronized CancelResult cancel(String id) {
            String state = states.get(id);
            if (state == null) return new CancelResult(CANCEL_NOT_FOUND, null);
            Future<?> f = futures.get(id);
            if ("QUEUED".equals(state)) {
                // 锁内复查+原子认领终结：此后 tryStart 必失败，任务不复活
                states.remove(id); kinds.remove(id); futures.remove(id);
                cancelled.remove(id);
                return new CancelResult(CANCEL_QUEUED_CLAIMED, f);
            }
            cancelled.add(id);
            return new CancelResult(CANCEL_RUNNING, f);
        }
        synchronized boolean isCancelled(String id) {
            return id != null && cancelled.contains(id);
        }
        synchronized java.util.List<String> idsByKind(String kind) {
            java.util.List<String> out = new ArrayList<String>();
            for (java.util.Map.Entry<String, String> e : kinds.entrySet())
                if (e.getValue().equals(kind)) out.add(e.getKey());
            return out;
        }
        synchronized java.util.List<String> allIds() {
            return new ArrayList<String>(states.keySet());
        }
        synchronized int size() { return states.size(); }
    }
    static class WsLocks {
        private final ConcurrentHashMap<String,
                java.util.concurrent.locks.ReentrantLock> locks =
                new ConcurrentHashMap<String,
                        java.util.concurrent.locks.ReentrantLock>();
        java.util.concurrent.locks.ReentrantLock lockFor(String key) {
            java.util.concurrent.locks.ReentrantLock l = locks.get(key);
            if (l == null) {
                java.util.concurrent.locks.ReentrantLock fresh =
                        new java.util.concurrent.locks.ReentrantLock();
                l = locks.putIfAbsent(key, fresh);
                if (l == null) l = fresh;
            }
            return l;
        }
    }
    static class UnconfirmedKills {
        // token 为进程启动时刻：pid 被复用成无关进程时 token 不符，按已死剔除、不误杀
        interface AliveChecker { boolean alive(int pid, long token); }
        /** 未知进程树哨兵 pid：主 pid 读不到/root 子进程不可见等无法
         *  枚举时登记它，闸门照样拦，但只能靠超时/手工确认放行。 */
        static final int UNKNOWN_PID = -1;
        /** 闸门逃生口：登记超过此时长仍未确认，超时放行（明示未确认
         *  全灭），不让一个杀不掉/查不到的 pid 永久堵死下一任务。 */
        static final long MAX_AGE_MS = 120000L;
        private final java.util.Map<Integer, Long> pids =
                new java.util.HashMap<Integer, Long>();
        private final java.util.Map<Integer, Long> since =
                new java.util.HashMap<Integer, Long>();
        /** 未知哨兵 id -> 进程组 pgid（0=未知）：二次确认失败后
         *  killConfirmStatus 可按组复查，不必干等 120 秒/手工放行。 */
        private final java.util.Map<Integer, Integer> unknownPgids =
                new java.util.HashMap<Integer, Integer>();
        private int lastExpired;
        private int nextUnknown = UNKNOWN_PID;
        synchronized void addAll(java.util.Map<Integer, Long> m) {
            addAll(m, System.currentTimeMillis());
        }
        synchronized void addAll(java.util.Map<Integer, Long> m, long now) {
            if (m == null) return;
            for (java.util.Map.Entry<Integer, Long> e : m.entrySet()) {
                pids.put(e.getKey(), e.getValue());
                if (!since.containsKey(e.getKey()))
                    since.put(e.getKey(), Long.valueOf(now));
            }
        }
        /** 每次登记独立哨兵 id 且 since=本次时刻：第二个未知进程树
         *  不共用第一个的计时，不会被提前超时放行。返回哨兵 id，
         *  后续确认成功时按 id 精确清除（不误清他人登记）。 */
        synchronized int addUnknown(long now) {
            return addUnknown(now, 0);
        }
        synchronized int addUnknown(long now, int pgid) {
            int id = nextUnknown--;
            pids.put(Integer.valueOf(id), Long.valueOf(0L));
            since.put(Integer.valueOf(id), Long.valueOf(now));
            if (pgid > 0) unknownPgids.put(Integer.valueOf(id),
                    Integer.valueOf(pgid));
            return id;
        }
        /** 仍登记的未知哨兵 id->pgid 副本（供按组复查）。 */
        synchronized java.util.Map<Integer, Integer> unknownPgids() {
            java.util.Map<Integer, Integer> out =
                    new java.util.HashMap<Integer, Integer>();
            for (java.util.Map.Entry<Integer, Integer> e
                    : unknownPgids.entrySet())
                if (pids.containsKey(e.getKey())) out.put(e.getKey(), e.getValue());
            return out;
        }
        synchronized boolean contains(int pid) {
            return pids.containsKey(Integer.valueOf(pid));
        }
        synchronized boolean remove(int pid) {
            since.remove(Integer.valueOf(pid));
            unknownPgids.remove(Integer.valueOf(pid));
            return pids.remove(Integer.valueOf(pid)) != null;
        }
        synchronized java.util.List<Integer> pruneAndList(AliveChecker chk) {
            return pruneAndList(chk, System.currentTimeMillis(), MAX_AGE_MS);
        }
        synchronized java.util.List<Integer> pruneAndList(AliveChecker chk,
                long now, long maxAgeMs) {
            lastExpired = 0;
            java.util.Iterator<java.util.Map.Entry<Integer, Long>> it =
                    pids.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<Integer, Long> e = it.next();
                int pid = e.getKey().intValue();
                Long t0 = since.get(e.getKey());
                boolean expired = maxAgeMs > 0 && t0 != null
                        && now - t0.longValue() >= maxAgeMs;
                boolean dead = pid > 0
                        && !chk.alive(pid, e.getValue().longValue());
                if (dead || expired) {
                    if (expired && !dead) lastExpired++;
                    it.remove();
                    since.remove(e.getKey());
                    unknownPgids.remove(e.getKey());
                }
            }
            return new ArrayList<Integer>(pids.keySet());
        }
        /** 上次 prune 因超时放行（非确认已死）的条数。 */
        synchronized int lastExpired() { return lastExpired; }
        /** 手工确认逃生口：清空登记并返回清掉条数（调用方明示未确认全灭）。 */
        synchronized int forceClear() {
            int n = pids.size();
            pids.clear(); since.clear(); unknownPgids.clear();
            lastExpired = 0;
            return n;
        }
        synchronized int size() { return pids.size(); }
    }
    static class HttpGate {
        private final java.util.Map<String, Object> tokens =
                new java.util.HashMap<String, Object>();
        private final java.util.Set<Object> cancelled =
                new java.util.HashSet<Object>();
        /** 登记成功返回令牌；id 已在途返回 null（调用方拒绝第二个）。 */
        synchronized Object register(String id) {
            if (id == null || tokens.containsKey(id)) return null;
            Object token = new Object();
            tokens.put(id, token);
            return token;
        }
        synchronized boolean cancel(String id) {
            Object t = tokens.get(id);
            if (t == null) return false;
            cancelled.add(t);
            return true;
        }
        synchronized boolean isCancelled(Object token) {
            return cancelled.contains(token);
        }
        /** 认领终结：只有当前登记的令牌能认领且只认领一次。 */
        synchronized boolean claimFinish(String id, Object token) {
            if (tokens.get(id) != token) return false;
            tokens.remove(id);
            cancelled.remove(token);
            return true;
        }
        synchronized boolean isCurrent(String id, Object token) {
            return tokens.get(id) == token;
        }
        synchronized void clear() { tokens.clear(); cancelled.clear(); }
        synchronized int size() { return tokens.size(); }
    }
}
