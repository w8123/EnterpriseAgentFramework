package com.enterprise.ai.capability.externalapi;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExternalApiCatalogServiceTest {

    private final ExternalApiSourceMapper sourceMapper = mock(ExternalApiSourceMapper.class);
    private final ExternalApiProviderMapper providerMapper = mock(ExternalApiProviderMapper.class);
    private final ExternalApiEntryMapper entryMapper = mock(ExternalApiEntryMapper.class);
    private final ExternalApiVersionMapper versionMapper = mock(ExternalApiVersionMapper.class);
    private final ExternalApiOperationMapper operationMapper = mock(ExternalApiOperationMapper.class);
    private final ExternalApiVerificationMapper verificationMapper = mock(ExternalApiVerificationMapper.class);
    private final ApiMarketHttpApiBindingService apiBindings = mock(ApiMarketHttpApiBindingService.class);
    private final ExternalApiCatalogService service = new ExternalApiCatalogService(
            sourceMapper,
            providerMapper,
            entryMapper,
            versionMapper,
            operationMapper,
            verificationMapper,
            new ObjectMapper(), apiBindings
    );

    @Test
    void returnsPublishedCatalogEntriesWithProductMetadata() {
        ExternalApiEntryEntity entry = entry();
        Page<ExternalApiEntryEntity> page = new Page<>(1, 24, 1);
        page.setRecords(List.of(entry));
        when(entryMapper.selectPage(any(), any())).thenReturn(page);

        ExternalApiCatalogViews.PageView result = service.listEntries(
                1, 24, null, null, null, null, null, null, null);

        assertEquals(1, result.total());
        assertEquals("open-meteo", result.records().get(0).entryKey());
        assertEquals(List.of("天气", "预报"), result.records().get(0).tags());
        assertEquals("VERIFIED", result.records().get(0).verificationStatus());
    }

    @Test
    void returnsBoundedVerificationEvidenceWithoutResponseBodies() {
        ExternalApiVerificationEntity verification = new ExternalApiVerificationEntity();
        verification.setId(51L);
        verification.setEntryId(11L);
        verification.setVersionId(21L);
        verification.setVerificationType("CONNECTIVITY");
        verification.setStatus("VERIFIED");
        verification.setHttpStatus(200);
        verification.setLatencyMs(128L);
        verification.setCheckedUrl("https://api.open-meteo.com/v1/forecast");
        verification.setEvidenceSummary("只读请求返回 HTTP 200；未保存响应正文。");

        when(entryMapper.selectOne(any())).thenReturn(entry());
        when(versionMapper.selectList(any())).thenReturn(List.of(version()));
        when(operationMapper.selectList(any())).thenReturn(List.of(operation()));
        when(verificationMapper.selectList(any())).thenReturn(List.of(verification));

        ExternalApiCatalogViews.EntryDetail result = service.getEntry("open-meteo");

        assertEquals(1, result.verifications().size());
        assertEquals(200, result.verifications().get(0).httpStatus());
        assertEquals("只读请求返回 HTTP 200；未保存响应正文。",
                result.verifications().get(0).evidenceSummary());
    }

    @Test
    void applicationResolutionRequiresCurrentSourceAndExactVersionProofWithoutProjectIdentity() {
        var source = new ExternalApiSourceEntity();
        source.setStatus("ACTIVE");
        var provider = new ExternalApiProviderEntity();
        provider.setStatus("ACTIVE");
        var entry = entry();
        entry.setSourceId(1L);
        entry.setProviderId(2L);
        var version = version();
        version.setBaseUrl("https://weather.example/region/");
        version.setSpecHash("a".repeat(64));
        var op = operation();
        op.setResponseContentType("application/json");
        op.setResponseStatus(200);
        op.setRequestSchemaJson("{\"type\":\"object\",\"properties\":{}}");
        op.setResponseSchemaJson("{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}");
        var proof = new ExternalApiVerificationEntity();
        proof.setCheckedAt(java.time.LocalDateTime.now());
        proof.setCheckedUrl("https://weather.example/region/v1/forecast");
        proof.setStatus("VERIFIED");
        proof.setHttpStatus(200);
        when(sourceMapper.selectById(1L)).thenReturn(source);
        when(providerMapper.selectById(2L)).thenReturn(provider);
        when(entryMapper.selectById(11L)).thenReturn(entry);
        when(versionMapper.selectById(21L)).thenReturn(version);
        when(operationMapper.selectById(41L)).thenReturn(op);
        var json = new ObjectMapper();
        var binding = new ApiMarketHttpApiBindingService(
                new com.enterprise.ai.capability.catalog.httpapi.HttpApiContractCanonicalizer(json), json);
        var catalog = new ExternalApiCatalogService(sourceMapper,providerMapper,entryMapper,versionMapper,operationMapper,
                verificationMapper,json,binding);
        assertEquals("API_MARKET_VERIFICATION_REQUIRED",
                assertThrows(ExternalApiCatalogException.class, () -> catalog.executionContext(41L)).code());
        when(verificationMapper.selectOne(any())).thenReturn(proof);
        var resolved = catalog.executionContext(41L);
        assertEquals("https://weather.example",resolved.origin());
        assertEquals("/region/v1/forecast",resolved.acceptedContract().path("identity").path("routeTemplate").asText());
        assertEquals("NONE",resolved.acceptedContract().path("authentication").path("state").asText());
        org.junit.jupiter.api.Assertions.assertFalse(resolved.acceptedContract().has("scope"));
        version.setSpecHash("b".repeat(64));
        org.junit.jupiter.api.Assertions.assertNotEquals(resolved.sourceRevision(),catalog.executionContext(41L).sourceRevision());
        entry.setAuthType("BEARER");
        assertEquals("API_MARKET_AUTH_CONTRACT_UNSUPPORTED",
                assertThrows(ExternalApiCatalogException.class, () -> catalog.executionContext(41L)).code());
        entry.setAuthType("NONE");
        source.setStatus("DISABLED");
        assertThrows(ExternalApiCatalogException.class,() -> catalog.executionContext(41L));
        source.setStatus("ACTIVE");
        op.setHttpMethod("POST");
        assertThrows(ExternalApiCatalogException.class,() -> catalog.executionContext(41L));
        op.setHttpMethod("GET");
        version.setBaseUrl("https://other.example/path");
        assertThrows(ExternalApiCatalogException.class,() -> catalog.executionContext(41L));
    }

    private ExternalApiEntryEntity entry() {
        ExternalApiEntryEntity entry = new ExternalApiEntryEntity();
        entry.setId(11L);
        entry.setEntryKey("open-meteo");
        entry.setTitle("Open-Meteo");
        entry.setSummary("全球天气预报");
        entry.setCategoryCode("WEATHER");
        entry.setTagsJson("[\"天气\",\"预报\"]");
        entry.setAuthType("NONE");
        entry.setPricingType("FREE");
        entry.setHttpsSupported(true);
        entry.setPublicationStatus("PUBLISHED");
        entry.setVerificationStatus("VERIFIED");
        entry.setSpecStatus("VALID");
        entry.setFeatured(true);
        entry.setPopularityScore(95);
        return entry;
    }

    private ExternalApiVersionEntity version() {
        ExternalApiVersionEntity version = new ExternalApiVersionEntity();
        version.setId(21L);
        version.setEntryId(11L);
        version.setVersionKey("v1");
        version.setBaseUrl("https://api.open-meteo.com");
        version.setPublicationStatus("PUBLISHED");
        return version;
    }

    private ExternalApiOperationEntity operation() {
        ExternalApiOperationEntity operation = new ExternalApiOperationEntity();
        operation.setId(41L);
        operation.setVersionId(21L);
        operation.setOperationKey("forecast");
        operation.setTitle("天气预报");
        operation.setHttpMethod("GET");
        operation.setPath("/v1/forecast");
        operation.setSideEffect("READ_ONLY");
        operation.setAuthRequired(false);
        operation.setExampleParamsJson("{\"latitude\":39.9,\"longitude\":116.4}");
        operation.setStatus("ACTIVE");
        return operation;
    }
}
