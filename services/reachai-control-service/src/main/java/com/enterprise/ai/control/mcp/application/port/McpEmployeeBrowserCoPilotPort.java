package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService.EmployeeCallResult;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService.EmployeeSession;

import java.util.List;
import java.util.Map;

/**
 * Port allowing {@code McpEmployeeProtocolService} to expose built-in browser co-pilot tools
 * ({@code reachai_my_systems}, {@code reachai_page_action_dispatch}, {@code reachai_browser_action_report})
 * without {@code mcp} depending on {@code platform} or {@code pageworkbench}.
 */
public interface McpEmployeeBrowserCoPilotPort {

    boolean handles(String toolName);

    List<Map<String, Object>> tools(EmployeeSession session);

    String instructions(EmployeeSession session);

    EmployeeCallResult call(EmployeeSession session, String toolName, Map<String, Object> arguments);
}
