package com.enterprise.ai.model.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelCatalogStructuredParserTest {
    @Test
    void unsupportedShapeIsDistinctFromAnExplicitlyEmptyModelArray() {
        var parser = new ModelCatalogStructuredParser(new ObjectMapper());
        var source = new ModelCatalogSourceEntity();
        assertEquals(0, parser.parse(source, "{\"models\":[]}").candidates().size());
        var error = org.junit.jupiter.api.Assertions.assertThrows(ModelCatalogSyncException.class,
                () -> parser.parse(source, "{\"models\":{}}"));
        assertEquals("MODEL_CATALOG_STRUCTURED_SCHEMA_UNSUPPORTED", error.code());
    }


    @Test
    void bailianUsesExactIdAndSeparatesStructuredOutputsFromStrictSchema() {
        var data = new ModelCatalogStructuredParser(new ObjectMapper()).parse(new ModelCatalogSourceEntity(), """
            {"output":{"models":[{"model":"vl-model","name":"Display Name","capabilities":["VU","TG","Reasoning"],
                "features":["function-calling","structured-outputs"],"model_info":{"max_output_tokens":2048}}]}}
            """).candidates().get(0);
        assertEquals("vl-model",data.modelName());
        assertEquals(true,data.capabilities().get("supportsTools"));
        assertEquals(true,data.capabilities().get("supportsVision"));
        assertEquals(true,data.capabilities().get("supportsStructuredOutput"));
        assertEquals(false,data.capabilities().containsKey("supportsJsonSchema"));
        assertEquals(2048L,data.capabilities().get("maxOutputTokens"));
    }

    @Test
    void explicitMediaTypeWinsAndVisionStaysAnIndependentChatCapability() {
        var analysis = new ModelCatalogStructuredParser(new ObjectMapper()).parse(new ModelCatalogSourceEntity(), """
                {"models":[
                  {"id":"read","type":"text-to-speech"},
                  {"id":"meeting","model_type":"speech_to_text"},
                  {"id":"scan-ocr-v2"},
                  {"id":"chat-vl","type":"chat","capabilities":{"supportsVision":true}}
                ]}
                """);
        assertEquals(java.util.List.of("TTS","ASR","OCR","LLM"),
                analysis.candidates().stream().map(ModelCatalogCandidate::modelType).toList());
        assertEquals(Boolean.TRUE,analysis.candidates().get(3).capabilities().get("supportsVision"));
    }

    @Test
    void parsesCommonModelsApiShapesDeterministically() {
        ModelCatalogSourceEntity source = new ModelCatalogSourceEntity();
        source.setProvider("gemini");
        ModelCatalogAnalysis analysis = new ModelCatalogStructuredParser(new ObjectMapper()).parse(source, """
                {"models":[
                  {"name":"models/gemini-3.7-flash","displayName":"Gemini 3.7 Flash",
                   "supportedGenerationMethods":["generateContent"],"inputTokenLimit":1048576},
                  {"name":"models/gemini-embedding-001","supportedGenerationMethods":["embedContent"]}
                ]}
                """);

        assertEquals("DETERMINISTIC", analysis.analysisStatus());
        assertEquals(2, analysis.candidates().size());
        assertEquals("gemini-3.7-flash", analysis.candidates().get(0).modelName());
        assertEquals("LLM", analysis.candidates().get(0).modelType());
        assertEquals("EMBEDDING", analysis.candidates().get(1).modelType());
    }
}
