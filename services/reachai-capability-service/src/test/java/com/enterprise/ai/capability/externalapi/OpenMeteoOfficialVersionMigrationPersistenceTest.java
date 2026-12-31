package com.enterprise.ai.capability.externalapi;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.capability.catalog.httpapi.*;
import com.enterprise.ai.common.capability.HttpApiFirstCallPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Exercise the current installation seed twice in an empty catalog. */
class OpenMeteoOfficialVersionMigrationPersistenceTest {
    private DriverManagerDataSource source;
    private JdbcTemplate jdbc;
    private SqlSessionTemplate session;
    private final ObjectMapper json = new ObjectMapper();
    private static final String VERSION = "official-930063f12047-scalar-query-20261009";

    @BeforeEach
    void freshCatalog() throws Exception {
        source = new DriverManagerDataSource("jdbc:h2:mem:openmeteo_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        String baseline = Files.readString(Path.of("../../sql/initV2.sql"));
        for (String table : List.of("capability_external_api_entry", "capability_external_api_version",
                "capability_external_api_operation")) {
            var matcher = Pattern.compile("(?ism)CREATE TABLE IF NOT EXISTS `" + table + "`\\s*\\(.*?^\\)\\s*ENGINE=[^\\r\\n]*;").matcher(baseline);
            assertTrue(matcher.find(), "Missing current owning table " + table);
            jdbc.execute(matcher.group().replaceAll("(?im)^\\)\\s*ENGINE=[^\\r\\n]*;", ");")
                    .replaceAll("(?i)COLLATE \\w+", "")
                    .replaceAll("(?i)KEY `([^`]+)`", "KEY `" + table + "_$1`"));
        }
        jdbc.update("INSERT INTO capability_external_api_entry (id,entry_key,provider_id,source_id,title,summary,docs_url,auth_type,publication_status) VALUES (1,'open-meteo',1,1,'Open-Meteo','Public catalog fixture','https://open-meteo.com/en/docs','NONE','PUBLISHED')");
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        for (var mapper : List.of(ExternalApiEntryMapper.class, ExternalApiVersionMapper.class, ExternalApiOperationMapper.class)) configuration.addMapper(mapper);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setConfiguration(configuration); factory.setDataSource(source);
        session = new SqlSessionTemplate(factory.getObject());
    }

    @AfterEach
    void close() {
        if (jdbc != null) jdbc.execute("SHUTDOWN");
    }

    @Test
    void seedsOnlyOneOfficialCoordinateVersionAndRequiresIndependentProofToMount() throws Exception {
        installSeed();
        installSeed();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_external_api_version WHERE entry_id=1", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_external_api_operation", Integer.class));
        var entry = session.getMapper(ExternalApiEntryMapper.class).selectById(1L);
        Long versionId = jdbc.queryForObject("SELECT id FROM capability_external_api_version WHERE version_key=?", Long.class, VERSION);
        var version = session.getMapper(ExternalApiVersionMapper.class).selectById(versionId);
        var operation = session.getMapper(ExternalApiOperationMapper.class).selectById(
                jdbc.queryForObject("SELECT id FROM capability_external_api_operation WHERE version_id=?", Long.class, versionId));
        var owner = new ApiMarketHttpApiBindingService(new HttpApiContractCanonicalizer(json), json);
        var contract = owner.applicationOperation(entry, version, operation).acceptedContract();
        assertFalse(contract.has("scope"));
        assertNull(HttpApiFirstCallPolicy.unsupportedReason(contract));
        assertEquals("NONE", contract.path("authentication").path("state").asText());
        assertEquals("200", contract.path("responses").get(0).path("status").asText());
        var request = HttpApiFirstCallPolicy.bind(contract, Map.of(), Map.of("latitude", "52.52", "longitude", "13.41"), json);
        assertEquals("/v1/forecast", request.encodedRoute());
        assertEquals(Map.of("latitude", "52.52", "longitude", "13.41"), request.queryParams());
        assertThrows(IllegalArgumentException.class, () -> HttpApiFirstCallPolicy.bind(contract, Map.of(), Map.of("latitude", "52.52"), json));
        assertTrue(version.getOpenapiUrl().contains("930063f12047363861f775c685c16a98b52dbfe4"));
        var snapshot = json.readTree(Files.readAllBytes(Path.of("../../docs/integrations/api-market/open-meteo-forecast-scalar-20261009.json")));
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(snapshot))), version.getSpecHash());

        // Even a verified listing cannot supply the connectivity proof of this exact version.
        entry.setHttpsSupported(true);
        entry.setVerificationStatus("VERIFIED");
        var entries = mock(ExternalApiEntryMapper.class);
        when(entries.selectById(1L)).thenReturn(entry);
        var sources = mock(ExternalApiSourceMapper.class);
        var providers = mock(ExternalApiProviderMapper.class);
        var activeSource = new ExternalApiSourceEntity();
        activeSource.setStatus("ACTIVE");
        var activeProvider = new ExternalApiProviderEntity();
        activeProvider.setStatus("ACTIVE");
        when(sources.selectById(1L)).thenReturn(activeSource);
        when(providers.selectById(1L)).thenReturn(activeProvider);
        var proofs = mock(ExternalApiVerificationMapper.class);
        var catalog = new ExternalApiCatalogService(sources, providers, entries,
                session.getMapper(ExternalApiVersionMapper.class), session.getMapper(ExternalApiOperationMapper.class),
                proofs, json, owner);
        assertEquals("API_MARKET_VERIFICATION_REQUIRED",
                assertThrows(ExternalApiCatalogException.class, () -> catalog.executionContext(operation.getId())).code());
        verify(proofs).selectOne(any());
    }

    @Test
    void doesNotInstallOfficialNoAuthProfileWhenThePublicEntryRequiresCredentials() throws Exception {
        jdbc.update("UPDATE capability_external_api_entry SET auth_type='BEARER' WHERE id=1");
        installSeed();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_external_api_version", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_external_api_operation", Integer.class));
    }

    private void installSeed() throws Exception {
        String baseline = Files.readString(Path.of("../../sql/initV2.sql"), StandardCharsets.UTF_8);
        String begin = "-- BEGIN seed: open-meteo-official-version";
        String end = "-- END seed: open-meteo-official-version";
        int start = baseline.indexOf(begin);
        int finish = baseline.indexOf(end, start + begin.length());
        assertTrue(start >= 0 && finish > start, "Missing current Open-Meteo baseline seed section");
        byte[] sql = baseline.substring(start + begin.length(), finish).getBytes(StandardCharsets.UTF_8);
        try (var connection = source.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new EncodedResource(new ByteArrayResource(sql), StandardCharsets.UTF_8));
        }
    }
}
