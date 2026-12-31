"""验证体验初始化的 Agent 修订协议；所有 API 均为内存夹具，不连接服务。"""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch


class QuickstartAgentRevisionTest(unittest.TestCase):
    def test_local_ports_and_explicit_proxy_origins(self):
        with patch.dict("os.environ", {"REACHAI_PORT": "38180", "REACHAI_PUBLIC_URL": "",
                                       "YUDAO_PORT": "39180", "YUDAO_PUBLIC_URL": ""}):
            self.assertEqual(self.bootstrap.public_url("REACHAI", 18080), "http://localhost:38180")
            self.assertEqual(self.bootstrap.public_url("YUDAO", 48080), "http://localhost:39180")
            with patch.dict("os.environ", {"REACHAI_PUBLIC_URL": "https://example.org/"}):
                self.assertEqual(self.bootstrap.public_url("REACHAI", 18080), "https://example.org")
            with patch.dict("os.environ", {"REACHAI_PUBLIC_URL": "http://localhost:18080"}):
                with patch.object(self.bootstrap, "log") as log:
                    self.bootstrap.show_browser_addresses()
                    self.assertIn("38180", str(log.call_args_list))

    def setUp(self):
        source = Path(__file__).resolve().parents[2] / "deploy/quickstart/init/bootstrap.py"
        spec = importlib.util.spec_from_file_location("reachai_bootstrap_fixture", source)
        self.bootstrap = importlib.util.module_from_spec(spec)
        with patch.dict("os.environ", {"LLM_API_KEY": "", "REACHAI_ADMIN_PASSWORD": "test-only"}):
            spec.loader.exec_module(self.bootstrap)
        self.calls = []
        self.project = {"id": 7}
        self.agent = {"id": "agent-fixture", "keySlug": self.bootstrap.AGENT_SLUG}
        self.fail_path = None
        self.bad_context = False
        self.bad_save = False
        self.bad_publish = False
        self.review_versions = {}
        self.review_business = None
        self.bootstrap.log = lambda message: None
        self.bootstrap.call = self.call

    def test_lists_require_the_contract_of_the_selected_endpoint(self):
        rows = [{"id": 7}]
        self.assertEqual(self.bootstrap.items_of(rows), rows)
        for expected in ("items", "records"):
            self.assertEqual(self.bootstrap.items_of({expected: rows}, expected), rows)
            for bad in (None, rows, {"content": rows}, {"data": rows}, {expected: [None]}):
                with self.assertRaises(self.bootstrap.ApiError):
                    self.bootstrap.items_of(bad, expected)
        with self.assertRaises(self.bootstrap.ApiError):
            self.bootstrap.items_of({"records": rows})

    def test_business_methods_use_registered_project_and_records(self):
        project = {"id": 7, "projectCode": self.bootstrap.PROJECT_CODE, "projectKind": "REGISTERED"}
        def read(method, path, params=None, **kwargs):
            self.assertEqual(method, "GET")
            if path == "/api/scan-projects":
                return [project]
            if path == "/api/business-methods":
                self.assertEqual(params, {"projectId": 7, "size": 100, "current": 1})
                return {"records": [{"methodCode": code} for code in self.bootstrap.READ_METHODS]}
            self.assertTrue(path.endswith("/changes"))
            return {"records": []}

        self.bootstrap.call = read
        self.bootstrap.wait_for = lambda _, fn, **kwargs: fn()
        selected, methods = self.bootstrap.sync_business_methods()
        self.assertEqual(selected, project)
        self.assertEqual(set(methods), set(self.bootstrap.READ_METHODS))

    def test_workflow_binding_requires_active_version_id(self):
        spec = self.bootstrap.TOOL_WORKFLOWS[0]
        self.bootstrap.TOOL_WORKFLOWS = [spec]
        def read(method, path, **kwargs):
            self.assertEqual(method, "GET")
            if path == "/api/workflows":
                return [{"keySlug": spec["slug"], "id": "workflow"}]
            return {"activeVersion": version}

        self.bootstrap.call = read
        for version in ({"versionId": 7}, {}, {"id": True}, {"id": 0}):
            with self.assertRaises(self.bootstrap.ApiError):
                self.bootstrap.ensure_tool_workflows(self.project)
        version = {"id": 7, "version": "1.0.0"}
        self.assertEqual(self.bootstrap.ensure_tool_workflows(self.project)[0]["workflowVersionId"], 7)

    def view(self, revision, status=None):
        return {"agentId": "agent-fixture", "projectId": 7, "projectCode": self.bootstrap.PROJECT_CODE,
                "revision": revision * 64,
                "base": None if status is None else {"agentId": "agent-fixture", "id": 4, "versionNo": 1, "status": status}}

    def call(self, method, path, body=None, **kwargs):
        self.calls.append((method, path, body))
        if path == self.fail_path:
            raise self.bootstrap.ApiError(409, "配置已被其他人修改")
        if path == "/api/agents":
            return [self.agent]
        if path.endswith("/config-versions"):
            return []
        if path.endswith("/draft-context"):
            context = self.view("a")
            if self.bad_context:
                context["projectCode"] = "foreign-project"
            return context
        if path.endswith("/draft-if-unchanged"):
            return {} if self.bad_save else self.view("b", "DRAFT")
        if path.endswith("/publication-context"):
            return dict(self.view("d", "DRAFT"), workflowVersions=self.review_versions,
                        businessReview=self.review_business)
        if path.endswith("/publish-if-unchanged"):
            return self.view("c", "DRAFT" if self.bad_publish else "ACTIVE")
        raise AssertionError("unexpected fixture request: " + path)

    def test_saves_and_publishes_with_the_exact_revisions_returned_by_the_server(self):
        result = self.bootstrap.ensure_agent(self.project, "model", [])
        self.assertEqual(self.agent, result)
        writes = [call for call in self.calls if call[0] != "GET"]
        self.assertEqual(3, len(writes))
        self.assertTrue(writes[0][1].endswith("/draft-if-unchanged"))
        self.assertEqual("a" * 64, writes[0][2]["baseRevision"])
        self.assertEqual("model", writes[0][2]["changes"]["modelInstanceId"])
        self.assertTrue(writes[1][1].endswith("/4/publication-context"))
        self.assertEqual({"baseRevision": "b" * 64}, writes[1][2])
        self.assertTrue(writes[2][1].endswith("/4/publish-if-unchanged"))
        self.assertEqual({"baseRevision": "d" * 64, "workflowVersions": {}}, writes[2][2])

    def test_uses_reviewed_workflow_versions_and_stops_on_unexpected_scope(self):
        tools = [{"workflowId": "inventory", "workflowVersionId": 23}]
        self.review_versions = {"inventory": 23}
        self.bootstrap.ensure_agent(self.project, "model", tools)
        self.assertEqual({"inventory": 23}, self.calls[-1][2]["workflowVersions"])
        for versions, business in (({"inventory": 24}, None), ({"inventory": 23}, {"digest": "unexpected"})):
            self.calls.clear()
            self.review_versions, self.review_business = versions, business
            with self.assertRaises(self.bootstrap.ApiError):
                self.bootstrap.ensure_agent(self.project, "model", tools)
            self.assertTrue(self.calls[-1][1].endswith("/publication-context"))

    def test_conflict_stops_without_rereading_or_replaying_a_write(self):
        for suffix, expected_writes in (("draft-if-unchanged", 1), ("4/publication-context", 2),
                                        ("4/publish-if-unchanged", 3)):
            with self.subTest(suffix=suffix):
                self.calls.clear()
                self.fail_path = "/api/agents/agent-fixture/config-versions/" + suffix
                with self.assertRaises(self.bootstrap.ApiError) as failure:
                    self.bootstrap.ensure_agent(self.project, "model", [])
                self.assertEqual(409, failure.exception.status)
                self.assertEqual(1, sum(path.endswith("/draft-context") for _, path, _ in self.calls))
                self.assertEqual(expected_writes, sum(method != "GET" for method, _, _ in self.calls))

    def test_wrong_scope_or_unconfirmed_results_never_continue_to_the_next_write(self):
        for flag, expected_writes in (("bad_context", 0), ("bad_save", 1), ("bad_publish", 3)):
            with self.subTest(flag=flag):
                self.calls.clear()
                setattr(self, flag, True)
                with self.assertRaises(self.bootstrap.ApiError):
                    self.bootstrap.ensure_agent(self.project, "model", [])
                self.assertEqual(expected_writes, sum(method != "GET" for method, _, _ in self.calls))
                setattr(self, flag, False)

    def test_without_a_model_it_saves_a_draft_but_does_not_publish(self):
        self.bootstrap.ensure_agent(self.project, None, [])
        self.assertEqual(1, sum(method != "GET" for method, _, _ in self.calls))
        self.assertFalse(any(path.endswith("/publish-if-unchanged") for _, path, _ in self.calls))


class YudaoAcceptanceContractTest(unittest.TestCase):
    def test_project_and_call_log_use_distinct_shapes(self):
        from unittest.mock import Mock

        source = Path(__file__).with_name("verify-yudao-launch-acceptance.py")
        spec = importlib.util.spec_from_file_location("acceptance_fixture", source)
        acceptance = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(acceptance)
        admin, employee = Mock(), Mock(connection_id=4)
        projects = [{"projectCode": acceptance.PROJECT, "id": 7}]
        admin.api.return_value = projects
        self.assertEqual(acceptance.demo_project_id(admin), 7)
        admin.api.return_value = {"records": projects}
        with self.assertRaises(acceptance.CheckError):
            acceptance.demo_project_id(admin)
        log = {"projectId": 7, "id": 1}
        admin.api.return_value = {"items": [log, {"projectId": 8, "id": 2}]}
        self.assertEqual(acceptance.call_log(admin, 7, employee, "tool"), [log])
        for invalid in ([log], {"records": [log]}, {"content": [log]}, {}):
            admin.api.return_value = invalid
            with self.assertRaises(acceptance.CheckError):
                acceptance.call_log(admin, 7, employee, "tool")


if __name__ == "__main__":
    unittest.main()
