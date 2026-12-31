"""Exercise all six distributed SDKs against one isolated HTTP contract.

Run python sdks/tests/business_index_loopback.py after packaging. Requires Java 8+,
Node dependencies in sdks/node, dotnet 10, PHP with curl, Go and Python SDK dependencies.
Set MAVEN_REPO to the local Maven repository if not using ~/.m2/repository.
"""
import hashlib
import hmac
import json
import os
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RESOURCES = ROOT / "services/reachai-control-service/src/main/resources/ai-assist"
RELEASES = json.loads((RESOURCES / "sdk-releases.json").read_text(encoding="utf-8"))
ROUTE = "/api/knowledge-ingress/projects/demo/biz-index/orders/"
STEPS = ["declare", "upsert", "batch", "status", "search", "search", "search", "delete", "delete"]
RECORD = {"bizId": "O/1", "revision": 1, "fields": {"name": "采购单"}}


def package(language, prefix=""):
    release = RELEASES[language][0]
    files = release["sha256"]
    name = next(n for n in files if n.startswith(prefix) and not n.endswith(".pom"))
    folder = "dotnet" if language == "csharp" else language
    path = RESOURCES / "artifacts" / (folder + "-sdk") / name
    assert hashlib.sha256(path.read_bytes()).hexdigest() == files[name]
    return path


class Platform(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        raw = self.rfile.read(int(self.headers["Content-Length"]))
        try:
            data = self.handle_index(raw)
            response = json.dumps({"code": 200, "data": data}).encode()
        except Exception as exc:
            self.server.errors.append(exc)
            self.send_error(400)
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(response)))
        self.end_headers()
        self.wfile.write(response)

    def handle_index(self, raw):
        step = len(self.server.calls)
        op = STEPS[step]
        assert self.path == ROUTE + op, (self.path, op)
        headers = self.headers
        digest = hashlib.sha256(raw).hexdigest()
        assert headers["X-ReachAI-App-Key"] == "fixture"
        assert headers["X-ReachAI-Body-SHA256"] == digest
        assert "X-ReachAI-Body-Signature" not in headers
        timestamp, nonce = headers["X-ReachAI-Timestamp"], headers["X-ReachAI-Nonce"]
        assert abs(int(timestamp) - int(time.time() * 1000)) < 300000
        assert nonce and nonce not in self.server.nonces
        self.server.nonces.add(nonce)
        canonical = "\n".join(["REACHAI_PROJECT_REQUEST_V1", "POST", self.path, "demo",
                               "fixture", timestamp, nonce, digest])
        expected = hmac.new(b"fixture-only", canonical.encode(), hashlib.sha256).hexdigest()
        assert hmac.compare_digest(headers["X-ReachAI-Signature"], expected)
        body = json.loads(raw)
        self.server.calls.append(op)
        if op == "declare":
            assert body["indexName"] == "订单" and body["sourceSystem"] == "erp"
            assert json.loads(body["fieldSchema"]) == {
                "fields": [{"name": "name", "type": "string", "semantic": True}]}
            return {"indexCode": "orders", "status": "ACTIVE"}
        if op == "status":
            assert body == {"bizIds": ["O/1", "O/2"]}
            return {"items": [{"bizId": "O/1", "revision": 1, "status": "READY"},
                              {"bizId": "O/2", "revision": None, "status": "MISSING"}]}
        if op == "search":
            limit = [2, 4, 1][step - 4]
            assert body == ({"query": "采购", "topK": limit} if limit != 1 else {"similarBizId": "O/1", "topK": 1})
            return {"results": [{"bizId": str(i), "score": 1.0 - i / 10, "sourceVersion": "v2"}
                                for i in range(limit)], "costMs": 2}
        assert body == {"upsert": RECORD, "batch": {"items": [RECORD]},
                        "delete": {"bizId": "O/1", "revision": 2}}[op]
        if step == 8:
            return {"received": 1, "accepted": 1}  # false positive must not be accepted
        duplicate = op == "batch"
        return {"received": 1, "accepted": int(not duplicate), "unchanged": int(duplicate), "failed": 0,
                "items": [{"bizId": "O/1", "revision": 2 if op == "delete" else 1,
                           "status": "UNCHANGED" if duplicate else "ACCEPTED"}]}


def run(directory, environment, *command):
    subprocess.run(command, cwd=directory, env=environment, check=True, timeout=120)


def java(tmp, env):
    repo = Path(os.environ.get("MAVEN_REPO", Path.home() / ".m2/repository"))
    libs = [package("java", "reachai-capability-sdk")]
    version = RELEASES["java"][0]["requirements"]["jackson-databind"]
    for lib in ("jackson-core", "jackson-annotations", "jackson-databind"):
        ver = version.rsplit(".", 1)[0] if lib == "jackson-annotations" else version
        libs.append(repo / "com/fasterxml/jackson/core" / lib / ver / f"{lib}-{ver}.jar")
    slf = RELEASES["java"][0]["requirements"]["slf4j-api"]
    libs.append(repo / f"org/slf4j/slf4j-api/{slf}/slf4j-api-{slf}.jar")
    cp = os.pathsep.join(map(str, [tmp, *libs]))
    home = Path(env.get("JAVA8_HOME") or env["JAVA_HOME"])
    (tmp / "Probe.java").write_text('''
import java.util.*;
import com.enterprise.ai.reach.sdk.client.*;
import com.enterprise.ai.reach.sdk.bizindex.*;

class Probe {
    public static void main(String[] args) {
        ReachBusinessIndex index = new ReachAiClient(ReachAiClientConfig.builder()
            .endpoint(System.getenv("URL")).projectCode("demo").appKey("fixture").appSecret("fixture-only").build())
            .businessIndex("orders");
        Map<String,Object> definition = new LinkedHashMap<>();
        definition.put("indexName","订单");
        definition.put("sourceSystem","erp");
        definition.put("fieldSchema",System.getenv("SCHEMA"));
        index.declare(definition);
        Map<String,Object> record = ReachBusinessIndex.record("O/1",1L,Collections.singletonMap("name","采购单"));
        index.upsert(record);
        index.batchUpsert(Collections.singletonList(record));
        index.status("O/1","O/2");
        List<String> rows = index.searchVisible("采购",2, ids -> {
            Map<String,String> map = new HashMap<>();
            map.put("3","three"); map.put("2","two"); map.put("outside","never");
            return map;
        });
        if (!rows.equals(Arrays.asList("two","three"))) throw new AssertionError(rows);
        index.similar("O/1",1);
        index.delete("O/1",2);
        try { index.delete("O/1",2); throw new AssertionError(); }
        catch (ReachBusinessIndex.WriteException expected) {}
    }
}
''', encoding="utf-8")
    run(tmp, env, home / "bin/javac", "-encoding", "UTF-8", "-cp", cp, "Probe.java")
    run(tmp, env, home / "bin/java", "-cp", cp, "Probe")


def python(tmp, env):
    env["PYTHONPATH"] = str(package("python"))
    run(tmp, env, sys.executable, "-c", '''
import asyncio, json, os
from reachai_fastapi import ReachAiClient, IndexWriteError
async def main():
    async with ReachAiClient(os.environ["URL"],"demo","fixture","fixture-only") as client:
        index = client.business_index("orders")
        await index.declare(json.loads(os.environ["DEFINITION"]))
        record = json.loads(os.environ["RECORD"])
        await index.upsert(record)
        await index.batch_upsert([record])
        await index.status("O/1","O/2")
        rows = await index.search_visible({"query":"采购","topK":2},
            lambda ids: {"3":"three","2":"two","outside":"never"})
        assert rows == ["two","three"]
        await index.similar("O/1",1)
        await index.delete("O/1",2)
        try:
            await index.delete("O/1",2)
            raise AssertionError()
        except IndexWriteError:
            pass
asyncio.run(main())
''')


def node(tmp, env):
    with tarfile.open(package("node")) as tgz:
        tgz.extractall(tmp, filter="data")
    env["NODE_PATH"] = str(ROOT / "sdks/node/node_modules")
    run(tmp, env, "node", "-e", '''
const {ReachAiClient,IndexWriteError}=require('./package');
const assert=require('node:assert/strict');
(async()=>{
  const index=new ReachAiClient({registryUrl:process.env.URL,projectCode:'demo',appKey:'fixture',appSecret:'fixture-only'}).businessIndex('orders');
  await index.declare(JSON.parse(process.env.DEFINITION));
  const record=JSON.parse(process.env.RECORD);
  await index.upsert(record);
  await index.batchUpsert([record]);
  await index.status('O/1','O/2');
  const rows=await index.searchVisible({query:'采购',topK:2},ids=>new Map([['3','three'],['2','two'],['outside','never']]));
  assert.deepEqual(rows,['two','three']);
  await index.similar('O/1',1);
  await index.delete('O/1',2);
  await assert.rejects(()=>index.delete('O/1',2),IndexWriteError);
})().catch(e=>{console.error(e);process.exitCode=1})
''')


def php(tmp, env):
    with zipfile.ZipFile(package("php")) as z:
        z.extractall(tmp)
    (tmp / "probe.php").write_text(r'''<?php
require "reachai-php/autoload.php";
$options = ReachAI\Options::fromArray(["registryUrl"=>getenv("URL"),"projectCode"=>"demo",
    "appKey"=>"fixture","appSecret"=>"fixture-only","baseUrl"=>"http://127.0.0.1"]);
$index = (new ReachAI\ReachAI($options))->businessIndex("orders");
$index->declare(json_decode(getenv("DEFINITION"),true));
$record = json_decode(getenv("RECORD"),true);
$index->upsert($record);
$index->batchUpsert([$record]);
$index->status("O/1","O/2");
$rows = $index->searchVisible(["query"=>"采购","topK"=>2],fn($ids)=>["3"=>"three","2"=>"two","outside"=>"never"]);
if ($rows !== ["two","three"]) throw new Exception("row mismatch");
$index->similar("O/1",1);
$index->delete("O/1",2);
try { $index->delete("O/1",2); throw new Exception("expected rejection"); }
catch (ReachAI\IndexWriteException $e) {}
''', encoding="utf-8")
    run(tmp, env, "php", "probe.php")


def go(tmp, env):
    with zipfile.ZipFile(package("go")) as z:
        z.extractall(tmp)
    module = (tmp / "reachai-go/go.mod").read_text().splitlines()[0].split()[1]
    version = RELEASES["go"][0]["version"]
    (tmp / "go.mod").write_text(f"module example.org/probe\ngo 1.22\nrequire {module} v{version}\nreplace {module} => ./reachai-go\n")
    (tmp / "main.go").write_text('''package main
import ("context"; "os";"reflect";"encoding/json";reachai "MODULE")
func check(err error) {if err!=nil{panic(err)}}
func main(){
  ctx:=context.Background()
  c,err:=reachai.New(reachai.Options{RegistryURL:os.Getenv("URL"),BaseURL:"http://127.0.0.1",
    ProjectCode:"demo",AppKey:"fixture",AppSecret:"fixture-only"},reachai.Dependencies{});check(err)
  index,err:=c.BusinessIndex("orders");check(err)
  var definition map[string]any
  check(json.Unmarshal([]byte(os.Getenv("DEFINITION")),&definition))
  _,err=index.Declare(ctx,definition);check(err)
  row:=map[string]any{"bizId":"O/1","revision":1,"fields":map[string]any{"name":"采购单"}}
  _,err=index.Upsert(ctx,row);check(err)
  _,err=index.BatchUpsert(ctx,[]map[string]any{row});check(err)
  _,err=index.Status(ctx,"O/1","O/2");check(err)
  rows,err:=index.SearchVisible(ctx,map[string]any{"query":"采购","topK":2},func(context.Context,[]string)(map[string]any,error){
      return map[string]any{"3":"three","2":"two","outside":"never"},nil
  });check(err)
  if !reflect.DeepEqual(rows,[]any{"two","three"}){panic("row mismatch")}
  _,err=index.Similar(ctx,"O/1",1);check(err)
  _,err=index.Delete(ctx,"O/1",2);check(err)
  if _,err=index.Delete(ctx,"O/1",2);err==nil{panic("expected rejection")}
}
'''.replace("MODULE", module), encoding="utf-8")
    env["GOPROXY"] = "off"
    run(tmp, env, "go", "run", ".")


def csharp(tmp, env):
    nupkg = package("csharp")
    version = RELEASES["csharp"][0]["version"]
    (tmp / "probe.csproj").write_text(f'''<Project Sdk="Microsoft.NET.Sdk">
<PropertyGroup><TargetFramework>net10.0</TargetFramework><OutputType>Exe</OutputType>
<ImplicitUsings>enable</ImplicitUsings><Nullable>enable</Nullable></PropertyGroup>
<ItemGroup><FrameworkReference Include="Microsoft.AspNetCore.App"/>
<PackageReference Include="ReachAI.AspNetCore" Version="[{version}]"/></ItemGroup></Project>''')
    (tmp / "Program.cs").write_text('''
using ReachAI.AspNetCore;
using System.Text.Json;
var client=ReachAiBusinessIndexClient.WithCredentials(new ReachAiOptions {
    RegistryUrl=Environment.GetEnvironmentVariable("URL")!, ProjectCode="demo",
    AppKey="fixture",AppSecret="fixture-only"
});
var index=client.Index("orders");
await index.DeclareAsync(JsonDocument.Parse(Environment.GetEnvironmentVariable("DEFINITION")!).RootElement);
var record=new {bizId="O/1", revision=1, fields=new {name="采购单"}};
await index.UpsertAsync(record);
await index.BatchUpsertAsync([record]);
await index.StatusAsync("O/1","O/2");
var rows=await index.SearchVisibleAsync(new {query="采购",topK=2},(ids,ct)=>
    Task.FromResult<IReadOnlyDictionary<string,string>>(new Dictionary<string,string>{
        ["3"]="three",["2"]="two",["outside"]="never"}));
if (!rows.SequenceEqual(["two","three"])) throw new Exception("row mismatch");
await index.SimilarAsync("O/1",1);
await index.DeleteAsync("O/1",2);
try {await index.DeleteAsync("O/1",2);throw new Exception("expected rejection");}
catch (IndexWriteException) {}
''', encoding="utf-8")
    run(tmp, env, "dotnet", "restore", "--source", nupkg.parent, "--packages", tmp / "packages")
    run(tmp, env, "dotnet", "run", "--no-restore")


def main():
    if not __debug__:
        raise SystemExit("Run without -O")
    with ThreadingHTTPServer(("127.0.0.1", 0), Platform) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        server.nonces = set()
        schema = {"fields": [{"name": "name", "type": "string", "semantic": True}]}
        definition = {"indexName": "订单", "sourceSystem": "erp", "fieldSchema": schema}
        failures = []
        for consumer in (java, python, node, php, go, csharp):
            if len(sys.argv) > 1 and consumer.__name__ not in sys.argv[1:]:
                continue
            server.errors, server.calls = [], []
            env = dict(os.environ, URL=f"http://127.0.0.1:{server.server_port}", RECORD=json.dumps(RECORD),
                       SCHEMA=json.dumps(schema), DEFINITION=json.dumps(definition), NO_PROXY="127.0.0.1",
                       no_proxy="127.0.0.1")
            try:
                with tempfile.TemporaryDirectory(prefix="reachai-index-") as temp:
                    consumer(Path(temp), env)
                assert server.calls == STEPS
            except Exception:
                import traceback
                traceback.print_exc()
                for error in server.errors:
                    traceback.print_exception(error)
                failures.append(consumer.__name__)
            else:
                print(consumer.__name__, len(server.calls), "signed requests verified", flush=True)
        server.shutdown()
        if failures:
            raise SystemExit("Failed: " + ", ".join(failures))


if __name__ == "__main__":
    main()
