#!/usr/bin/env python3
"""Run four integration checks against a disposable, local ReachAI + Yudao demo."""

import argparse
import http.cookiejar
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib import error, parse, request
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[2]
PROJECT = "yudao-erp"
WRITER = "reachaiwriter"
DENIED = "reachaidenied"
CHECKS = ("STOCK_QUERY", "APPROVED_CUSTOMER_CREATE", "ACCESS_DENIED", "DUPLICATE_SUBMISSION")


class CheckError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise CheckError(message)


def local_url(value):
    url = parse.urlsplit(value)
    local = url.hostname == "localhost"
    if not local and url.hostname:
        try:
            local = ipaddress.ip_address(url.hostname).is_loopback
        except ValueError:
            pass
    if (not local or url.scheme not in {"http", "https"} or not url.port or url.username or url.password
            or url.path not in {"", "/"} or url.query or url.fragment):
        raise argparse.ArgumentTypeError("必须是带端口且没有路径的本机演示地址")
    return value.rstrip("/")


class NoRedirects(request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Http:
    def __init__(self, base):
        self.base = base
        self.headers = {"Origin": base, "Accept": "application/json"}
        self.opener = request.build_opener(request.ProxyHandler({}), NoRedirects(),
                                           request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def send(self, method, path, *, params=None, body=None, headers=None, accept=200):
        url = self.base + path + ("?" + parse.urlencode(params) if params else "")
        sent_headers = {**self.headers, **(headers or {})}
        encoded = None
        if body is not None:
            encoded = json.dumps(body, ensure_ascii=False).encode("utf-8")
            sent_headers["Content-Type"] = "application/json; charset=utf-8"
        req = request.Request(url, data=encoded, headers=sent_headers, method=method)
        try:
            with self.opener.open(req, timeout=90) as response:
                status, raw = response.status, response.read()
        except error.HTTPError as response:
            status, raw = response.code, response.read()
        except (error.URLError, OSError):
            raise CheckError(f"{method} {path} 连接失败，目标演示服务未就绪或响应未知") from None
        allowed = (accept,) if isinstance(accept, int) else accept
        require(status in allowed, f"{method} {path} 返回 HTTP {status}")
        if not raw:
            return {}
        try:
            return json.loads(raw)
        except (UnicodeError, ValueError):
            raise CheckError(f"{method} {path} 未返回 JSON") from None

    def api(self, method, path, **kwargs):
        result = self.send(method, path, **kwargs)
        if isinstance(result, dict) and "code" in result:
            require(result["code"] in (0, 200, "0", "200"),
                    f"{method} {path} 返回业务错误码 {result['code']}")
            return result.get("data")
        return result


def login_platform(base):
    admin = Http(base)
    session = admin.api("POST", "/api/platform/auth/login", body={
        "username": os.getenv("REACHAI_ADMIN_USERNAME", "admin"),
        "password": os.getenv("REACHAI_ADMIN_PASSWORD", "admin123"),
    })
    admin.headers["X-ReachAI-CSRF"] = session["sessionId"]
    return admin


def login_erp(base, username):
    client = Http(base)
    tenant = client.api("GET", "/admin-api/system/tenant/get-id-by-name", params={"name": "芋道源码"})
    require(str(tenant) == "1", "目标芋道租户与一键体验种子不一致")
    client.headers["tenant-id"] = str(tenant)
    login = client.api("POST", "/admin-api/system/auth/login", body={
        "username": username,
        "password": os.getenv("YUDAO_DEMO_PASSWORD", "admin123"),
    })
    client.headers["Authorization"] = "Bearer " + login["accessToken"]
    return client, str(login["userId"])


class Employee:
    def __init__(self, admin, yudao, username):
        erp, self.user_id = login_erp(yudao, username)
        self.external_user_id = f"{erp.headers['tenant-id']}:{self.user_id}"
        token = erp.send("POST", "/reachai/embed/token", body={
            "agentId": "erp-assistant", "pageInstanceId": "launch-" + uuid4().hex, "origin": yudao,
        })["token"]
        self.embed = Http(admin.base)
        self.embed.headers.update({"Authorization": "Bearer " + token, "Origin": yudao})
        opened = self.embed.api("POST", "/api/embed/ai-tool-connections", body={
            "toolKind": "OTHER", "systems": [PROJECT],
        })
        self.connection_id = opened["connection"]["id"]
        config = json.loads(opened["setup"]["content"])["mcpServers"]["reachai"]
        self.mcp = Http(admin.base)
        self.mcp.headers.pop("Origin")
        self.mcp.headers["Authorization"] = config["headers"]["Authorization"]
        self.mcp.headers["Accept"] = "application/json, text/event-stream"
        self.next_id = 0
        try:
            init = self.rpc("initialize", {"protocolVersion": "2025-03-26", "capabilities": {},
                                          "clientInfo": {"name": "ReachAI Yudao integration checks", "version": "1.0"}})
            self.mcp.headers["MCP-Protocol-Version"] = init["result"]["protocolVersion"]
            self.tools = self.rpc("tools/list", {})["result"]["tools"]
        except (CheckError, KeyError, TypeError, ValueError):
            self.close()
            raise

    def rpc(self, method, params):
        self.next_id += 1
        return self.mcp.send("POST", "/mcp/employee", body={
            "jsonrpc": "2.0", "id": self.next_id, "method": method, "params": params,
        })

    def tool(self, method):
        matches = [tool for tool in self.tools if tool["name"].endswith("_" + method)]
        require(len(matches) == 1, f"员工连接没有唯一的 {method} 能力")
        return matches[0]

    def close(self):
        try:
            self.embed.api("DELETE", f"/api/embed/ai-tool-connections/{self.connection_id}", accept=(200, 204))
        except CheckError:
            print("演示员工连接未确认撤销，请在本机管理端核对。", file=sys.stderr)


def demo_project_id(admin):
    projects = admin.api("GET", "/api/scan-projects", params={"keyword": PROJECT})
    require(isinstance(projects, list), "项目列表格式错误")
    project_id = next((item["id"] for item in projects if item.get("projectCode") == PROJECT), None)
    require(project_id is not None, "一键体验的芋道项目尚未完成接入")
    return project_id


def call_log(admin, project_id, employee, tool):
    query = {"connectionId": employee.connection_id, "toolName": tool, "method": "tools/call"}
    page = admin.api("GET", "/api/mcp/call-logs", params=query)
    require(isinstance(page, dict) and isinstance(page.get("items"), list), "MCP 调用日志缺少 items 列表")
    results = page["items"]
    return sorted((row for row in results if str(row.get("projectId")) == str(project_id)),
                  key=lambda row: int(row["id"]))


def trace(result):
    return result.get("_meta", {}).get("reachai/traceId")


def tool_data(result):
    content = result["structuredContent"]
    value = content.get("data", content)
    if isinstance(value, dict) and "code" in value:
        require(value["code"] in (0, 200, "0", "200"), "芋道业务结果失败")
        return value["data"]
    return value


def stock_count(page):
    rows = page["list"]
    require(page["total"] == len(rows) and len(rows) > 0, "库存未返回可完整对照的记录")
    return sorted((int(row["productId"]), int(row["warehouseId"]), float(row["count"])) for row in rows)


def query_customer_rows(args, name):
    require(re.fullmatch(r"ReachAI-launch-(approved|denied)-[a-f0-9]{12}", name), "非法验收客户名")
    statement = (f"SELECT id, creator FROM erp_customer WHERE tenant_id = 1 AND deleted = b'0' "
                 f"AND name = '{name}' ORDER BY id;\n").encode("ascii")
    if args.wsl_socket:
        command = ["wsl.exe", "-d", args.wsl_distro, "-u", "root", "--", "mariadb", "--no-defaults",
                   "--socket=" + args.wsl_socket, "--batch", "--skip-column-names", "--database=yudao"]
    else:
        command = ["docker", "compose", "-p", args.compose_project, "exec", "-T", "mysql", "sh", "-c",
                   'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --batch --skip-column-names --database=yudao']
    try:
        readback = subprocess.run(command, cwd=ROOT / "deploy/quickstart", input=statement, capture_output=True,
                                  timeout=20, check=True).stdout.decode("utf-8")
    except (OSError, subprocess.SubprocessError, UnicodeError):
        raise CheckError("无法独立回读演示芋道的客户表与创建人") from None
    return [line.split("\t") for line in readback.splitlines() if line.strip()]


def check_stock(project_id, admin, yudao, employee):
    stock = employee.tool("erpStockPage")["name"]
    paging = {"productId": 7, "pageNo": 1, "pageSize": 10}
    result = employee.rpc("tools/call", {"name": stock, "arguments": {"pageReqVO": paging}})["result"]
    require(result.get("isError") is not True and trace(result), "员工库存调用失败或缺少 Trace")
    erp, _ = login_erp(yudao, "admin")
    direct = erp.api("GET", "/admin-api/erp/stock/page", params=paging)
    expected = stock_count(direct)
    require(stock_count(tool_data(result)) == expected, "员工调用和独立芋道库存查询不一致")
    logs = call_log(admin, project_id, employee, stock)
    require(len(logs) == 1 and logs[0].get("traceId") == trace(result), "库存调用审计缺失或 Trace 不一致")
    facts = "、".join(f"仓库 {warehouse} 有 {quantity:g} 件" for _, warehouse, quantity in expected)
    return [("TRACE", trace(result)), ("MCP_CALL", logs[0]["id"])], f"独立芋道库存接口产品 7：{facts}。"


def check_denied(args, project_id, admin, employee, name, tool):
    require(query_customer_rows(args, name) == [], "未授权测试客户已存在")
    require(not any(item["name"].endswith("_erpCustomerCreate") for item in employee.tools),
            "未授权员工的工具列表中出现了新建客户")
    response = employee.rpc("tools/call", {"name": tool, "arguments": customer_arguments(name)})
    require(response.get("error", {}).get("code") == -32002, "未授权员工没有收到预期的策略拒绝")
    logs = call_log(admin, project_id, employee, tool)
    require(len(logs) == 1 and logs[0].get("success") is False and logs[0].get("errorCategory") == "POLICY"
            and not logs[0].get("traceId"), "拒绝结果与员工 MCP 项目审计不一致")
    require(query_customer_rows(args, name) == [], "未授权请求产生了客户记录")
    return [("MCP_CALL", logs[0]["id"])], "未授权员工的工具列表不含新建客户，调用被策略拒绝，芋道回读为 0 条。"


def customer_arguments(name):
    return {"createReqVO": {"name": name, "status": 0, "sort": 0}}


def pending(employee, tool, name):
    result = employee.rpc("tools/call", {"name": tool, "arguments": customer_arguments(name)})["result"]
    data = tool_data(result)
    require(data.get("approvalStatus") == "PENDING" and data.get("approvalId"), "写操作未进入待审批")
    return data["approvalId"]


def check_writes(args, project_id, admin, employee, checks, name):
    target = employee.tool("erpCustomerCreate")
    tool = target["name"]
    require(target["annotations"].get("requiresApproval") is True, "演示写工具未强制要求审批")
    require(query_customer_rows(args, name) == [], "批准测试客户已存在")
    approval_id = pending(employee, tool, name)
    require(query_customer_rows(args, name) == [], "审批前产生了客户记录")
    require(pending(employee, tool, name) == approval_id, "相同请求产生了新的审批单")
    require(query_customer_rows(args, name) == [], "重复提交后、审批前产生了客户记录")
    path = f"/api/mcp/write-approvals/{approval_id}"
    approval = admin.api("POST", path + "/approve", body={"comment": "本机芋道 ERP 联测"})
    require(approval.get("state") == "SUCCEEDED" and approval.get("traceId") and approval.get("executedAt")
            and approval.get("decidedBy") and str(approval.get("externalUserId")) == employee.external_user_id,
            "审批未完成、缺少 Trace 或审批记录中的芋道操作人与请求人不一致")
    rows = query_customer_rows(args, name)
    require(len(rows) == 1 and rows[0][1] == employee.user_id, "客户未创建且仅创建一次，或芋道创建人不符")
    customer_id = rows[0][0]
    passed(checks, "APPROVED_CUSTOMER_CREATE", [("MCP_APPROVAL", approval_id), ("TRACE", approval["traceId"])],
           f"审批前 0 条，审批 # {approval_id} 通过后芋道回读客户 {customer_id} 一条，创建人为员工 {employee.user_id}。")
    try:
        duplicate = admin.send("POST", path + "/approve", body={}, accept=(400, 409, 422))
        require(duplicate.get("code") == "MCP_APPROVAL_NOT_PENDING", "重复批准未返回同一审批已执行的明确拒绝")
        require(query_customer_rows(args, name) == rows, "重复批准后芋道客户记录发生变化")
        logs = [row for row in call_log(admin, project_id, employee, tool)
                if row.get("success") is True and not row.get("traceId")]
        require(len(logs) == 2, "两个待批提交没有各自独立的员工 MCP 调用日志")
        passed(checks, "DUPLICATE_SUBMISSION", [("MCP_APPROVAL", approval_id)] + [("MCP_CALL", row["id"]) for row in logs],
               f"两次相同请求得到同一审批 # {approval_id}，重复批准被拒绝，芋道仍只有原客户 {customer_id} 一条。")
    except (CheckError, KeyError, TypeError, ValueError) as exc:
        failed(checks, "DUPLICATE_SUBMISSION", exc)


def passed(checks, key, evidence, note):
    checks[key].update(status="PASSED", evidence=[{"type": kind, "id": str(value)} for kind, value in evidence], note=note)


def failed(checks, key, exc):
    reason = str(exc) if isinstance(exc, CheckError) else f"服务响应与验收契约不符（{type(exc).__name__}）"
    checks[key].update(status="FAILED", note=reason)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-disposable-demo", required=True, action="store_true",
                        help="确认这些本机端口指向隔离的一键体验环境，将创建真实的演示客户。")
    parser.add_argument("--reachai", type=local_url, default="http://localhost:18080")
    parser.add_argument("--yudao", type=local_url, default="http://localhost:48080")
    parser.add_argument("--compose-project", default="reachai-quickstart")
    parser.add_argument("--wsl-distro", help="原生 Windows 芋道环境的本机 WSL 发行版")
    parser.add_argument("--wsl-socket", help="原生环境的隔离芋道数据库 socket")
    parser.add_argument("--out", type=Path, help="把联测结果、证据编号和摘要写入 UTF-8 JSON 文件")
    args = parser.parse_args()
    if bool(args.wsl_distro) != bool(args.wsl_socket):
        parser.error("--wsl-distro 和 --wsl-socket 必须一起使用")

    checks = {key: {"key": key, "status": "NOT_RUN", "evidence": []} for key in CHECKS}
    employees = []
    project_id = None
    tag = uuid4().hex[:12]
    try:
        admin = login_platform(args.reachai)
        project_id = demo_project_id(admin)
        writer = Employee(admin, args.yudao, WRITER)
        employees.append(writer)
        try:
            passed(checks, "STOCK_QUERY", *check_stock(project_id, admin, args.yudao, writer))
        except (CheckError, KeyError, TypeError, ValueError) as exc:
            failed(checks, "STOCK_QUERY", exc)
        try:
            denied = Employee(admin, args.yudao, DENIED)
            employees.append(denied)
            # Only the published name is shared. Both discovery and the call use the denied employee's own connection.
            tool_name = writer.tool("erpCustomerCreate")["name"]
            passed(checks, "ACCESS_DENIED", *check_denied(
                args, project_id, admin, denied, f"ReachAI-launch-denied-{tag}", tool_name))
        except (CheckError, KeyError, TypeError, ValueError) as exc:
            failed(checks, "ACCESS_DENIED", exc)
        try:
            check_writes(args, project_id, admin, writer, checks, f"ReachAI-launch-approved-{tag}")
        except (CheckError, KeyError, TypeError, ValueError) as exc:
            failed(checks, "APPROVED_CUSTOMER_CREATE", exc)
    except (CheckError, KeyError, TypeError, ValueError) as exc:
        reason = str(exc) if isinstance(exc, CheckError) else f"准备阶段响应不符合契约（{type(exc).__name__}）"
        print(reason, file=sys.stderr)
    finally:
        for employee in employees:
            employee.close()

    report = {"projectId": project_id, "checks": list(checks.values())}
    serialized = json.dumps(report, ensure_ascii=False, indent=2)
    if args.out:
        args.out.write_text(serialized + "\n", encoding="utf-8")
    print(serialized)
    return 0 if all(check["status"] == "PASSED" for check in checks.values()) else 1


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
