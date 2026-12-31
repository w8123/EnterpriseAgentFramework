import copy
import importlib.util
import tempfile
import unittest
from pathlib import Path

from display_check import compare, coverage, summarize


script = (Path(__file__).resolve().parents[2] / "services/reachai-control-service/src/main/resources"
          / "ai-assist/skills/reachai-onboarding/scripts/semantic_inventory.py")
spec = importlib.util.spec_from_file_location("semantic_inventory", script)
helper = importlib.util.module_from_spec(spec)
spec.loader.exec_module(helper)


class SemanticInventoryTest(unittest.TestCase):
    def setUp(self):
        op = dict(qualifiedName="shop:monthly", assetKind="HTTP_API", readOnly=True, evidence=[{"path":"src/Sales.java"}],
                  resultSchema={"type":"object", "properties":{"rows":{"type":"array","items":{
                      "type":"object","properties":{"amount":{"type":"number","description":"当月销售额"},
                                                    "token":{"type":"string","description":"口令"}}}}}})
        old = dict(qualifiedName=op["qualifiedName"], assetKind=op["assetKind"], humanLocked=False, revision=1,
                   fieldSemantics=[dict(path="rows[].code", label="编号")])
        current = dict(projectCode="shop", projectId=4, revision=7, complete=True, cardCount=1,
                       displayCoverage={"total":0}, cards=[old], displayItems=[], glossary=[])
        self.doc = dict(projectCode="shop", projectId=4, current=current, operations=[op])

    def test_incremental_missing_field_retains_old_paths_and_becomes_idempotent(self):
        changes = helper.preview(self.doc)["arguments"]
        self.assertEqual((True,7), (changes["preview"], changes["expectedRevision"]))
        fields = changes["cards"][0]["fieldSemantics"]
        self.assertEqual(["rows[].code","rows[].amount"], [f["path"] for f in fields])
        self.doc["current"]["cards"][0].update(changes["cards"][0])
        self.assertIsNone(helper.preview(self.doc)["arguments"])

    def test_no_backfill_from_partial_cards_or_private_nested_schemas(self):
        for changes in (dict(projectId=9),dict(cardCount=2),dict(displayCoverage={"total":10})):
            doc=copy.deepcopy(self.doc)
            doc["current"].update(changes)
            with self.assertRaises(ValueError):
                helper.preview(doc)
        for flag in ({"x-sensitive":True},{"writeOnly":True},{"anyOf":[]},{"format":"password"}):
            doc=copy.deepcopy(self.doc)
            doc["operations"][0]["resultSchema"]["properties"]["rows"].update(flag)
            self.assertIsNone(helper.preview(doc)["arguments"])
        del self.doc["current"]["cards"][0]["revision"]
        with self.assertRaises(ValueError):
            helper.preview(self.doc)

    def test_do_not_rebind_locked_or_metric_cards_or_guess_string_outputs(self):
        for extra in (dict(humanLocked=True),dict(ioContractHash="b"*64),
                      dict(fieldSemantics=[dict(path="other",termKey="old")])):
            source = copy.deepcopy(self.doc)
            source["current"]["cards"][0].update(extra)
            self.assertIsNone(helper.preview(source)["arguments"])
        self.doc["operations"][0]["resultSchema"] = {"type":"string"}
        self.assertIn("RESPONSE_SCHEMA_REQUIRED",helper.preview(self.doc)["issues"][0])
        self.doc["current"]["complete"] = False
        with self.assertRaises(ValueError):
            helper.preview(self.doc)

    def test_candidate_cannot_silently_bind_incompatible_component(self):
        self.doc["displayItems"] = [dict(key="widget",title="销售额",status="MAPPED",purpose="VALUE",termKey="sales",
                                         bindings=[dict(qualifiedName="shop:monthly",path="rows[].amount")])]
        self.doc["current"]["glossary"] = [dict(key="sales",category="METRIC")]
        self.assertEqual("PENDING",helper.preview(self.doc)["arguments"]["displayItems"][0]["status"])
        self.doc["current"]["displayItems"] = [dict(key="widget",humanLocked=True)]
        self.doc["current"]["displayCoverage"]["total"] = 1
        self.assertNotIn("displayItems",helper.preview(self.doc)["arguments"])

    def test_accepted_binding_does_not_get_replaced_by_each_new_scan(self):
        current=self.doc["current"]
        current["glossary"]=[dict(key="turnover",category="METRIC")]
        current["cards"][0]["fieldSemantics"].append(dict(path="rows[].amount",termKey="turnover",label="当月销售额"))
        item=dict(key="card",status="MAPPED",title="销售额",termKey="turnover",purpose="VALUE",
                  component="total",pageKey="dashboard",sourceRevision="rev",evidence=[dict(path="Sales.vue")],
                  bindings=[dict(qualifiedName="shop:monthly",path="rows[].amount")])
        self.doc["displayItems"]=[item]
        old=copy.deepcopy(item)
        current["displayItems"]=[old]
        current["displayCoverage"]["total"]=1
        old["bindings"][0].update(assetKind="HTTP_API",basisHash="a"*64,contractHash="b"*64)
        self.assertIsNone(helper.preview(self.doc)["arguments"])
        item["status"]="PENDING"
        self.assertIn("REVIEW_STATUS_CHANGE",helper.preview(self.doc)["issues"][0])

    def test_only_literal_unambiguous_slots_can_suggest_a_pair(self):
        with tempfile.TemporaryDirectory() as directory:
            files={"Report.vue":'''
              <el-option :label="entry" :key="entry"/>
              <el-table-column type="selection"></el-table-column>
              <el-table-column label="销量"><template #default="s">{{ s.row.qty }}</template></el-table-column>
              <el-table-column label="销售"><template>{{row.a}}{{row.b}}</template></el-table-column>
              <el-table-column label="金额"><template>{{price(row.amount)}}</template></el-table-column>
              <el-table-column label="备注" prop="note" />
            ''', "Inventory.java":'@Schema(title="销量") private Integer qty;'}
            for name, value in files.items():
                (Path(directory)/name).write_text(value,encoding="utf-8")
            rows=helper.scan(directory,files)
            self.assertEqual(["note","qty","qty"],[r["leaf"] for r in rows])
            self.assertEqual(["UNMATCHED","CANDIDATE"],[r["review"] for r in helper.pair_candidates(rows)])
            self.assertEqual("AMBIGUOUS",helper.pair_candidates(rows+[rows[-1]])[1]["review"])
            rows[-1]["label"]="计划量"
            self.assertEqual("LABEL_CONFLICT",helper.pair_candidates(rows)[1]["review"])

    def test_candidates_do_not_include_raw_code_or_private_fields(self):
        with tempfile.TemporaryDirectory() as directory:
            files = {"Report.vue":'<el-table-column label="金额" prop="sum" />',
                     "Items.tsx":'const cols=[{ title:"费用", dataIndex:"amount"}]',
                     "Account.java":'@Schema(description="金额") private BigDecimal sum;\n'
                                    '@ApiModelProperty("内部密钥") private String password;'}
            for name, source in files.items():
                (Path(directory)/name).write_text(source,encoding="utf-8")
            rows = helper.scan(directory,files)
            self.assertEqual(["sum","amount","sum"],[r["leaf"] for r in rows])
            self.assertNotIn("password",str(rows))
            self.assertNotIn("private",str(rows))
            with self.assertRaises(ValueError):
                helper.scan(directory,[str(Path(__file__).absolute())])


class DisplayEvidenceTest(unittest.TestCase):
    def setUp(self):
        ident = dict(projectCode="shop",projectId=4,revision=6,assistant="sales",agentVersion=3,subject="anon-a",
                     environment="test",mode="FIXTURE",batch="q1",scope="all")
        pin = dict(qualifiedName="shop:sales",path="rows[].total",contractHash="a"*64,basisHash="b"*64)
        row = dict(key="sales",purpose="VALUE",status="MAPPED",batch="q1",unit="元",sourceRevision="v1",
                   termKey="sales",evidence=[{"path":"Sales.vue"}],bindings=[pin])
        self.inventory = dict(projectCode="shop",projectId=4,revision=6,displayCoverage=dict(total=2),
                              displayItems=[row,dict(key="gap",batch="q1",status="UNMAPPED")])
        grant = dict(**ident,**pin,displayKey="sales",allowed=True,readOnly=True,sourceReady=True)
        outcome = dict(conditionsDigest="a"*64,snapshotDigest="e"*64,valueDigest="c"*64,unit="元")
        check = dict(**ident,**pin,scenario="period",displayKey="sales",status="SUCCESS",purpose="VALUE",
                     readOnly=True,sourceRevision="v1",complete=True,trace="a",pageEvidence="b",
                     page=dict(outcome),receipt=dict(outcome))
        self.sample = dict(**ident,completeGrants=True,grants=[grant],checks=[check])

    def test_denominator_includes_gaps_no_internal_references_are_exported(self):
        report = coverage(self.inventory,self.sample)
        self.assertEqual("FIXTURE",report["mode"])
        self.assertEqual([True,False],[r["verified"] for r in report["items"]])
        self.assertNotIn("contractHash",str(report))
        self.assertNotIn("trace",str(report))

    def test_incomplete_or_derived_mappings_cannot_count_as_executable(self):
        for patch in (dict(termKey=""), dict(sourceRevision=""), dict(evidence=[]),
                      dict(transform="FORMULA"), dict(formula="x")):
            with self.subTest(patch=patch):
                inventory = copy.deepcopy(self.inventory)
                inventory["displayItems"][0].update(patch)
                item = coverage(inventory, self.sample)["items"][0]
                self.assertFalse(item["executable"])
                self.assertFalse(item["verified"])

    def test_inventory_total_requires_an_integer(self):
        self.inventory["displayCoverage"]["total"] = 2.0
        with self.assertRaisesRegex(ValueError, "complete inventory"):
            coverage(self.inventory, self.sample)

    def test_only_authorized_attested_and_complete_evidence_can_count(self):
        for row,key,value in (("checks","complete",False),("checks","sourceRevision","old"),
                              ("grants","allowed",False),("grants","readOnly",False),("checks","path","other"),
                              ("checks","pageEvidence","a"),("grants","basisHash","0"*64)):
            data=copy.deepcopy(self.sample)
            data[row][0][key]=value
            self.assertFalse(coverage(self.inventory,data)["items"][0]["verified"])
        for key in ("unit","valueDigest","conditionsDigest","snapshotDigest"):
            data=copy.deepcopy(self.sample)
            data["checks"][0]["receipt"][key]="f"*64
            self.assertFalse(coverage(self.inventory,data)["items"][0]["verified"])

    def test_mixed_runs_or_missing_inventory_fail_closed(self):
        for field,value in (("agentVersion",4),("projectId",7),("subject","anon-h"),("mode","LIVE")):
            data=copy.deepcopy(self.sample)
            data["checks"][0][field]=value
            with self.assertRaises(ValueError):
                coverage(self.inventory,data)
        self.inventory["displayItems"].pop()
        with self.assertRaises(ValueError):
            coverage(self.inventory,self.sample)

    def test_metrics_keep_unknown_costs_and_correct_abstentions_separate(self):
        stats=summarize([dict(case="a",mode="FIXTURE",expected="ANSWER",outcome="ANSWER",checked=True,
                              source="s",candidates=["s"],elapsedMs=1),
                         dict(case="b",mode="FIXTURE",expected="CLARIFY",outcome="CLARIFY",checked=True,elapsedMs=3)])
        self.assertEqual((2,1,1,1,2,3,None),tuple(stats[k] for k in
                         ("cases","answerable","top3","correctNonAnswers","medianMs","p95Ms","cost")))

    def test_compare_keeps_per_question_regressions_and_rejects_mismatched_runs(self):
        row=dict(case="scenario-01",mode="LIVE",expected="ANSWER",outcome="ANSWER",checked=True,
                 source="s",candidates=["s"],elapsedMs=7,runScopeDigest="a"*64)
        new=dict(row,outcome="ABSTAIN",checked=False,candidates=[])
        result=compare([row],[new])
        self.assertTrue(result["cases"][0]["before"]["correct"])
        self.assertFalse(result["cases"][0]["after"]["top3"])
        self.assertNotIn("runScopeDigest",str(result))
        for change in (dict(runScopeDigest="b"*64),dict(mode="FIXTURE"),dict(case="other"),
                       dict(source="wrong"),dict(expected="INVALID"),dict(candidates="s")):
            with self.assertRaises(ValueError):
                compare([row],[{**new,**change}])

    def test_live_requires_real_read_and_an_independent_reference(self):
        for row in (self.sample,*self.sample["checks"],*self.sample["grants"]):
            row["mode"]="LIVE"
        check=self.sample["checks"][0]
        self.assertFalse(coverage(self.inventory,self.sample)["items"][0]["verified"])
        check["realRead"]=True
        self.assertTrue(coverage(self.inventory,self.sample)["items"][0]["verified"])
        check["trace"]=" "
        self.assertFalse(coverage(self.inventory,self.sample)["items"][0]["verified"])
