package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.common.capability.HttpApiMcpToolContract;
import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.common.capability.InputDefaultPolicy.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

import static com.enterprise.ai.common.capability.InputDefaultPolicy.fingerprint;

/** Optional input-use declaration. Neither source schemas nor employee values are edited here. */
@Service
@RequiredArgsConstructor
public class InputDefaultPolicyService {
    private final CapabilityToolLookupService methods;
    private final HttpApiCatalogService apis;
    private final ObjectMapper json;
    private final JdbcTemplate db;

    private static final Pattern UNSAFE_NAME = Pattern.compile(
            "(?i).*(tenant|owner|user|account|principal|auth|identity|credential|token|secret|passw|apikey|"
            + "accesskey|signature|cookie|header|session|project|role|permission|security|scope|acl|orgid|deptid|"
            + "approval|confirm|url|uri|host|endpoint|route|path|script|expression|command|callback|redirect|"
            + "filter|policy|admin|privilege|datasource|sql|where|bypass|domain|operatorid|clientid|appid|grant|"
            + "employee|impersonate|login|department|organization|bearer|pwd).*");
    private static final Pattern REFERENCE_NAME =
            Pattern.compile("(?:.*(?:Id|ID)s?|.*(?:UUID|Uuid|Ref|Reference|Key)|(?:.*_)?(?i:ids?|uuid|ref|reference|key))");
    private static final Pattern SAFE_LABEL = Pattern.compile("[\\p{L}\\p{N} _./()（）·-]{1,64}");
    private record Source(String assetHash, String environment, String revision, List<Field> fields) {}
    private record Saved(long revision, String contractHash, String fields) {}

    @Transactional(readOnly = true)
    public InputDefaultPolicy read(Request r) {
        checkTarget(r);
        var target = "CAPABILITY".equals(r.sourceKind()) ? method(r, methods.getToolDefinition(r.sourceRef()))
                : api(r, apis.mcpContract(r.sourceRef()));
        var stored = db.query("""
                select revision, contract_hash, fields_json from capability_input_default_policy where source_key=?
                """, (rs,i) -> new Saved(rs.getLong(1), rs.getString(2), rs.getString(3)), sourceKey(r))
                .stream().findFirst().orElse(null);
        return policy(r, target, stored);
    }

    /** Resolve only declarations that exist, using the same owner facts as the reviewed operation. */
    List<InputDefaultPolicy> enabledDefaults(String projectCode, Map<String, Map<String,Object>> methods,
            Map<String, com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView> apis) {
        var requests = new HashMap<String,Request>();
        for (var key : methods.keySet()) {
            var request = new Request(projectCode, "CAPABILITY", key, null);
            requests.put(sourceKey(request), request);
        }
        for (var key : apis.keySet()) {
            var request = new Request(projectCode, "HTTP_API", key, null);
            requests.put(sourceKey(request), request);
        }
        if (requests.isEmpty()) return List.of();
        var stored = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(db).query("""
                select source_key,revision,contract_hash,fields_json from capability_input_default_policy
                where project_code=:code and source_key in (:keys)
                """, Map.of("code", projectCode, "keys", requests.keySet()), (rs,i) ->
                Map.entry(rs.getString(1), new Saved(rs.getLong(2), rs.getString(3), rs.getString(4))));
        var result = new ArrayList<InputDefaultPolicy>();
        for (var row : stored) {
            var request = requests.get(row.getKey());
            checkTarget(request);
            var target = "CAPABILITY".equals(request.sourceKind()) ? method(request, methods.get(request.sourceRef()))
                    : api(request, apis.get(request.sourceRef()));
            var active = policy(request, target, row.getValue()).enabledOnly();
            if (active != null) result.add(active);
        }
        return List.copyOf(result);
    }

    private InputDefaultPolicy policy(Request r, Source target, Saved stored) {
        if (target == null) return new InputDefaultPolicy(r.projectCode(), r.sourceKind(), r.sourceRef(),
                "", "", "", stored == null ? 0 : stored.revision(), List.of());
        String hash = fingerprint(sourceKey(r), target.environment(), target.assetHash(), target.revision());
        List<Selection> selected = List.of();
        if (stored != null && hash.equals(stored.contractHash())) {
            try { selected = json.readValue(stored.fields(), new TypeReference<>() {}); }
            catch (Exception invalid) { throw conflict(); }
        }
        return new InputDefaultPolicy(r.projectCode(), r.sourceKind(), r.sourceRef(), target.environment(),
                target.assetHash(), hash, stored == null ? 0 : stored.revision(), apply(target.fields(), selected));
    }

    @Transactional
    public InputDefaultPolicy replace(Request r) {
        checkTarget(r);
        Change change = r.change();
        if (change == null || change.revision() == null || change.fields() == null || change.fields().size() > 24)
            throw invalid();
        // Serialize with source review before reading the owner or an old form could recreate its policy.
        if ("CAPABILITY".equals(r.sourceKind()) && !db.queryForList(
                "SELECT project_code FROM capability_scan_project WHERE project_code=? FOR UPDATE",
                String.class, r.projectCode()).equals(List.of(r.projectCode()))) throw conflict();
        var policy = read(r);
        if (policy.contractHash().isBlank() || change.revision() != policy.revision()
                || !policy.contractHash().equals(change.contractHash())) throw conflict();
        var verified = apply(policy.fields(), change.fields());
        if (verified.equals(policy.fields())) return policy;
        String fields;
        try { fields = json.writeValueAsString(change.fields()); }
        catch (Exception malformed) { throw invalid(); }
        try {
            var now = Timestamp.from(Instant.now());
            if (policy.revision() == 0) {
                db.update("""
                        insert into capability_input_default_policy
                        (project_code,source_kind,source_ref,source_key,contract_hash,environment,revision,fields_json,updated_at)
                        values (?,?,?,?,?,?,1,?,?)
                        """, r.projectCode(),r.sourceKind(),r.sourceRef(),sourceKey(r),policy.contractHash(),
                        policy.environment(),fields,now);
            } else if (db.update("""
                    update capability_input_default_policy set contract_hash=?, environment=?, revision=revision+1,
                    fields_json=?, updated_at=? where source_key=? and revision=?
                    """, policy.contractHash(),policy.environment(),fields,now,sourceKey(r),policy.revision()) != 1)
                throw conflict();
        } catch (DuplicateKeyException race) { throw conflict(); }
        var after = read(r);
        if (!after.contractHash().equals(policy.contractHash()) || !after.fields().equals(verified)) throw conflict();
        return after;
    }

    private static List<Field> apply(List<Field> fields, List<Selection> selections) {
        var allowed = new HashMap<String,Selection>();
        for (var s : selections) {
            if (s == null || s.key() == null || s.affectsScope() == null || s.label() == null || !SAFE_LABEL.matcher(s.label()).matches()
                    || s.label().isBlank() || allowed.put(s.key(), s) != null) throw invalid();
        }
        var result = new ArrayList<Field>();
        for (var field : fields) {
            var selection = allowed.remove(field.key());
            result.add(selection == null
                    ? new Field(field.key(), field.key(), field.values(), false, true)
                    : new Field(field.key(), selection.label(), field.values(), true, selection.affectsScope()));
        }
        if (!allowed.isEmpty()) throw invalid();
        return List.copyOf(result);
    }

    private Source method(Request r, Map<String,Object> def) {
        if (!r.projectCode().equals(def.get("projectCode")) || !r.sourceRef().equals(def.get("qualifiedName"))
                || !"BUSINESS_METHOD".equals(def.get("assetType")) || !"READY".equals(def.get("sourceAvailability"))
                || !Boolean.TRUE.equals(def.get("enabled")) || !(def.get("contractHash") instanceof String hash)
                || !hash.matches("[a-f0-9]{64}") || !(def.get("executionRevision") instanceof String revision)
                || !revision.matches("[a-f0-9]{64}") || !"READ_ONLY".equals(def.get("sideEffect"))) return null;
        JsonNode params;
        try { params = json.readTree((String)def.get("parametersJson")); }
        catch (Exception invalid) { return null; }
        if (!params.isArray()) return null;
        var fields = new ArrayList<Field>();
        var seen = new HashSet<String>();
        for (var p : params) {
            String key = p.path("name").asText("");
            if (!seen.add(key)) return null;
            if (!Set.of("QUERY", "BODY").contains(p.path("location").asText("").toUpperCase(Locale.ROOT))
                    || p.path("required").asBoolean() || !p.path("children").isEmpty()) continue;
            add(fields, key, p.path("type").asText(""), p.path("metadata"));
        }
        // Business methods have one accepted execution binding per project. Its revision changes on rebinding.
        return new Source(hash,"project",revision,fields);
    }

    private Source api(Request r, com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView def) {
        if (def == null || !r.projectCode().equals(def.projectCode()) || !r.sourceRef().equals(def.qualifiedName())
                || !r.sourceRef().startsWith("http-api:") || r.sourceRef().contains(":market:")
                || !def.sourceConfirmed() || !"ACCEPTED".equals(def.sourceStatus()) || !def.mcpCallSupported()
                || def.acceptedContractHash() == null || !def.acceptedContractHash().matches("[a-f0-9]{64}")
                || !def.acceptedContractHash().equals(def.candidateContractHash())
                || def.environment() == null || def.environment().isBlank() || def.environment().length() > 128
                || def.sourceSetRevision() == null || def.sourceSetRevision().isBlank() || def.acceptedContract() == null
                || !"READ".equals(HttpApiMcpToolContract.riskLevel(def.acceptedContract()))) return null;
        var contract = def.acceptedContract();
        JsonNode props = HttpApiMcpToolContract.inputSchema(contract, Map.of(), json).path("properties");
        // Only unambiguous flat query arguments. Never project request headers, path or transport credentials.
        var fields = new ArrayList<Field>();
        var seen = new HashSet<String>();
        for (var p : contract.path("parameters")) {
            String key = p.path("name").asText("");
            if (!seen.add(key)) return null;
            if (!"QUERY".equals(p.path("location").asText()) || p.path("required").asBoolean()
                    || !props.has(key) || sensitive(p)) continue;
            add(fields, key, props.path(key).path("type").asText(""), props.path(key));
        }
        return new Source(def.acceptedContractHash(),def.environment(),def.sourceSetRevision(),fields);
    }

    private static boolean sensitive(JsonNode field) {
        for (String flag : List.of("sensitive","x-sensitive","writeOnly","readOnly")) {
            if (field.has(flag) && !"false".equalsIgnoreCase(field.path(flag).asText())) return true;
        }
        return false;
    }

    /** Values are supplied by the accepted contract alone. Restrict the first release to finite domains. */
    private static void add(List<Field> fields, String key, String type, JsonNode schema) {
        if (!key.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || UNSAFE_NAME.matcher(key.replace("_","")).matches()
                || Set.of("body","queryParams","pathParams","constructor","prototype").contains(key)
                || REFERENCE_NAME.matcher(key).matches() || sensitive(schema)
                || !schema.path("dictType").asText("").isBlank() || schema.has("properties") || schema.has("items")
                || schema.has("format") || schema.has("pattern") || schema.has("const")
                || schema.has("$ref") || schema.has("oneOf") || schema.has("anyOf") || schema.has("allOf")
                || schema.has("not") || schema.has("exclusiveMinimum") || schema.has("exclusiveMaximum")
                || schema.has("multipleOf") || schema.has("minLength") || schema.has("maxLength")) return;
        var choices = new LinkedHashSet<Object>();
        if (schema.has("enum")) {
            JsonNode values = schema.get("enum");
            if (!values.isArray() || values.size() > 64) return;
            for (JsonNode v : values) {
                if ("string".equals(type) && v.isTextual() && SAFE_LABEL.matcher(v.textValue()).matches()
                        && !v.textValue().isBlank()) choices.add(v.textValue());
                else if ("integer".equals(type) && v.isIntegralNumber() && v.canConvertToInt()
                        && !schema.has("minimum") && !schema.has("maximum")) choices.add(v.intValue());
                else if ("boolean".equals(type) && v.isBoolean()) choices.add(v.booleanValue());
                else return;
            }
        } else if ("boolean".equals(type)) {
            choices.add(false);
            choices.add(true);
        } else if ("integer".equals(type) && schema.path("minimum").isIntegralNumber()
                && schema.path("maximum").isIntegralNumber() && schema.path("minimum").canConvertToInt()
                && schema.path("maximum").canConvertToInt()) {
            long low = schema.path("minimum").intValue(), high = schema.path("maximum").intValue();
            if (high - low >= 64) return;
            for (long i=low; i<=high; i++) choices.add((int)i);
        }
        if (choices.size() > 1) fields.add(new Field(key,key,List.copyOf(choices),false,true));
    }

    private static void checkTarget(Request r) {
        if (r == null || r.projectCode() == null || !r.projectCode().matches("[a-z0-9._:-]{1,96}")
                || !("CAPABILITY".equals(r.sourceKind()) || "HTTP_API".equals(r.sourceKind()))
                || r.sourceRef() == null || r.sourceRef().isBlank() || r.sourceRef().length() > 512) throw invalid();
    }

    private static String sourceKey(Request r) { return fingerprint(r.projectCode(),r.sourceKind(),r.sourceRef()); }
    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择允许使用的只读可选参数");
    }
    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"契约或个人默认值声明已变化，请刷新后重新核对");
    }
}
