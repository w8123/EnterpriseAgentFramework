package com.enterprise.ai.runtime.execution.http;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.net.EgressIpPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Intranet hosts a platform administrator allowed from the console. Most enterprise systems live on
 * private addresses, and an allowlist that only exists in a server environment variable stops a
 * customer at the first step. A host listed here may resolve to a private or loopback address; cloud
 * metadata and link-local addresses stay blocked no matter what is listed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuntimeHttpEgressHostService {

    static final int MAX_HOSTS = 200;
    private static final long CACHE_MS = 5_000;
    private static final Pattern HOST = Pattern.compile(
            "^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$");
    private static final Pattern PROJECT_CODE = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");

    private final RuntimeHttpEgressHostMapper mapper;
    private volatile List<EgressIpPolicy.EgressAllowRule> cachedRules = List.of();
    private volatile Set<String> cached = Set.of();
    private volatile long cachedAt;

    /** Scoped rules allowed right now; other instances pick up a change within the cache time. */
    public List<EgressIpPolicy.EgressAllowRule> rules() {
        refreshCacheIfStale();
        return cachedRules;
    }

    /** Canonical rule strings allowed right now (host[:port][@projectCode]) for cross-service sync. */
    public Set<String> hosts() {
        refreshCacheIfStale();
        return cached;
    }

    private void refreshCacheIfStale() {
        long now = System.currentTimeMillis();
        if (now - cachedAt > CACHE_MS) {
            try {
                List<EgressIpPolicy.EgressAllowRule> freshRules = new java.util.ArrayList<>();
                Set<String> fresh = new LinkedHashSet<>();
                for (RuntimeHttpEgressHostEntity row : mapper.selectList(null)) {
                    if (!StringUtils.hasText(row.getHost())) continue;
                    int port = row.getPort() == null ? 0 : Math.max(0, Math.min(65535, row.getPort()));
                    String projectCode = row.getProjectCode() == null ? "" : row.getProjectCode().trim();
                    EgressIpPolicy.EgressAllowRule rule = new EgressIpPolicy.EgressAllowRule(row.getHost(), port, projectCode);
                    freshRules.add(rule);
                    fresh.add(rule.format());
                }
                cachedRules = List.copyOf(freshRules);
                cached = Set.copyOf(fresh);
            } catch (RuntimeException unavailable) {
                // Before the table exists the environment allowlist alone applies.
                log.debug("HTTP egress host list unavailable: {}", unavailable.getMessage());
            }
            cachedAt = now;
        }
    }

    public List<RuntimeHttpEgressHostEntity> list() {
        return mapper.selectList(Wrappers.<RuntimeHttpEgressHostEntity>lambdaQuery()
                .orderByAsc(RuntimeHttpEgressHostEntity::getHost)
                .orderByAsc(RuntimeHttpEgressHostEntity::getPort)
                .orderByAsc(RuntimeHttpEgressHostEntity::getProjectCode));
    }

    public RuntimeHttpEgressHostEntity add(String rawHost, String note, String actor) {
        return add(rawHost, null, null, note, actor);
    }

    public RuntimeHttpEgressHostEntity add(String rawHost, Integer explicitPort, String rawProjectCode,
                                           String note, String actor) {
        ParsedHostPort parsed = parseHostAndPort(rawHost, explicitPort);
        String host = parsed.host();
        int port = parsed.port();
        String projectCode = normalizeProjectCode(rawProjectCode);
        if (port > 0 && EgressIpPolicy.isReachAiInternalPort(port) && isLoopbackLiteral(host)) {
            throw new IllegalArgumentException("不能放行 ReachAI 平台自身内部端口（" + port + "）");
        }
        RuntimeHttpEgressHostEntity existing = mapper.selectOne(Wrappers.<RuntimeHttpEgressHostEntity>lambdaQuery()
                .eq(RuntimeHttpEgressHostEntity::getHost, host)
                .eq(RuntimeHttpEgressHostEntity::getPort, port)
                .eq(RuntimeHttpEgressHostEntity::getProjectCode, projectCode)
                .last("LIMIT 1"));
        if (existing != null) return existing;
        if (mapper.selectCount(null) >= MAX_HOSTS) {
            throw new IllegalArgumentException("白名单最多 " + MAX_HOSTS + " 个地址");
        }
        RuntimeHttpEgressHostEntity row = new RuntimeHttpEgressHostEntity();
        row.setHost(host);
        row.setPort(port);
        row.setProjectCode(projectCode);
        row.setNote(StringUtils.hasText(note) ? limit(note.trim(), 200) : null);
        row.setCreatedBy(StringUtils.hasText(actor) ? limit(actor.trim(), 128) : null);
        row.setCreatedAt(LocalDateTime.now());
        mapper.insert(row);
        cachedAt = 0;
        return row;
    }

    public void remove(Long id) {
        if (id != null) mapper.deleteById(id);
        cachedAt = 0;
    }

    /** A bare host name or IPv4 address; a pasted URL is reduced to its host. */
    static String normalize(String rawHost) {
        return parseHostAndPort(rawHost, null).host();
    }

    static ParsedHostPort parseHostAndPort(String rawHost, Integer explicitPort) {
        String candidate = rawHost == null ? "" : rawHost.trim().toLowerCase(Locale.ROOT);
        if (candidate.contains("://")) candidate = candidate.substring(candidate.indexOf("://") + 3);
        int slash = candidate.indexOf('/');
        if (slash >= 0) candidate = candidate.substring(0, slash);
        if (candidate.contains("@")) throw new IllegalArgumentException("地址里不要带账号密码");
        Integer extractedPort = null;
        int colon = candidate.lastIndexOf(':');
        if (colon > 0 && candidate.indexOf(':') == colon) {
            String portPart = candidate.substring(colon + 1).trim();
            if (!portPart.isEmpty()) {
                try {
                    extractedPort = Integer.parseInt(portPart);
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("端口号必须是 1–65535 之间的数字");
                }
            }
            candidate = candidate.substring(0, colon);
        }
        if (!HOST.matcher(candidate).matches()) {
            throw new IllegalArgumentException("请填写主机名或 IP，例如 erp.corp.local 或 192.168.1.20");
        }
        if (EgressIpPolicy.isAlwaysDeniedHostLiteral(candidate)) {
            throw new IllegalArgumentException("这个地址是云平台内部地址，不能加入白名单");
        }
        int port = 0;
        if (explicitPort != null && explicitPort != 0) {
            port = explicitPort;
        } else if (extractedPort != null) {
            port = extractedPort;
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("端口号必须是 1–65535 之间的数字");
        }
        return new ParsedHostPort(candidate, port);
    }

    private static String normalizeProjectCode(String rawProjectCode) {
        if (!StringUtils.hasText(rawProjectCode)) {
            return "";
        }
        String trimmed = rawProjectCode.trim();
        if (!PROJECT_CODE.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("业务系统编码格式无效");
        }
        return trimmed;
    }

    private static boolean isLoopbackLiteral(String host) {
        return "localhost".equals(host) || host.startsWith("127.");
    }

    record ParsedHostPort(String host, int port) {
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
