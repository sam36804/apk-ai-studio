package com.lvmancang.apkaistudio;

import java.nio.file.Files;
import java.nio.file.Paths;

/** v9.0.17 Java 台账口径（TaskStore 依赖 Android SQLite，桌面以源码断言核，
 * 真机行为 NOT_TESTED）：operation_id 列/迁移/重复拦截/recoverPlan。 */
public class V9017LedgerTest {
    static int pass;
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++; System.out.println("PASS [v9017] " + m);
    }
    static String src(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), "UTF-8");
    }
    public static void main(String[] a) throws Exception {
        String ts = src("app/src/com/lvmancang/apkaistudio/TaskStore.java");
        ok(ts.contains("VERSION = 3"), "TaskStore schema v3（10.0.0）");
        ok(ts.contains("ALTER TABLE tool_calls ADD COLUMN operation_id"), "v1->v2 迁移加 operation_id");
        ok(ts.contains("idx_tool_op"), "operation_id 索引");
        ok(ts.contains("TOOL_DUPLICATE_REUSE") && ts.contains("TOOL_DUPLICATE_VERIFY"),
                "重复 operationId 复用/核查分开记账");
        ok(ts.contains("case \"recoverPlan\""), "recoverPlan 入口");
        ok(ts.contains("unknownOps") && ts.contains("workspaceExists"), "恢复核对未知操作与工作区");
        ok(ts.contains("checkpointSchemaOk"), "未来检查点 schema 拒绝");
        ok(ts.contains("NEEDS_RECOVERY") && ts.contains("非幂等操作结果未知"),
                "中断含未知非幂等转 NEEDS_RECOVERY");
        String lt = src("app/web/longtask.js");
        ok(lt.contains("v9017OperationId") && lt.contains("begin.duplicate"),
                "JS intent 带 operationId 且重复不执行");
        ok(lt.contains("任务已取消，不能续跑"), "取消终态不可续跑");
        String v16 = src("app/web/v9016.js");
        ok(v16.contains("wasHalfOpen"), "Eva 熔断 half-open 探针失败重开补修在代码");
        System.out.println("V9017_PASS " + pass);
    }
}
