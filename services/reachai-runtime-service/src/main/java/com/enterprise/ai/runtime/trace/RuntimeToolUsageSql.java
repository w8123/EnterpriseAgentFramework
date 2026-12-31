package com.enterprise.ai.runtime.trace;

public final class RuntimeToolUsageSql {
    static final int PAGE_SIZE = 500;

    private RuntimeToolUsageSql() { }

    public static String page() {
        return "<script>SELECT id, create_time AS created_at, trace_id, intent_type, agent_name "
                + "FROM runtime_tool_call_log "
                + "WHERE create_time &gt;= #{from} AND id &lt;= #{ceiling} "
                + "<if test='afterTime != null'>AND (create_time &gt; #{afterTime} "
                + "OR (create_time = #{afterTime} AND id &gt; #{afterId})) </if>"
                + "ORDER BY create_time, id LIMIT " + PAGE_SIZE + "</script>";
    }
}
