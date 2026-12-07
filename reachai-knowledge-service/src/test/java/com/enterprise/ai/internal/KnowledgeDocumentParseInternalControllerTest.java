package com.enterprise.ai.internal;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.pipeline.document.DocumentFormat;
import com.enterprise.ai.pipeline.document.DocumentParseErrorCode;
import com.enterprise.ai.pipeline.document.DocumentParseException;
import com.enterprise.ai.pipeline.document.DocumentParseRequest;
import com.enterprise.ai.pipeline.document.DocumentParseResult;
import com.enterprise.ai.pipeline.document.DocumentParseRouter;
import com.enterprise.ai.pipeline.document.DocumentProviderType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeDocumentParseInternalControllerTest {

    @Test
    void parsesBinaryPdfThroughDocumentParseRouterAndInfersExtension() throws Exception {
        DocumentParseRouter router = mock(DocumentParseRouter.class);
        DocumentParseResult parsed = DocumentParseResult.builder()
                .format(DocumentFormat.PDF)
                .providerType(DocumentProviderType.DOCLING)
                .normalizedText("合同总金额 12800 元")
                .markdown("# 合同\n\n合同总金额 **12800** 元")
                .elements(List.of())
                .build();
        when(router.parse(any())).thenReturn(parsed);

        KnowledgeDocumentParseInternalController controller = new KnowledgeDocumentParseInternalController(router);
        String pdfBase64 = Base64.getEncoder().encodeToString("%PDF-1.7 sample".getBytes(StandardCharsets.UTF_8));
        ApiResult<KnowledgeDocumentParseInternalController.EphemeralParseData> response =
                controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                        null, "application/pdf", pdfBase64));

        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("合同总金额 12800 元", response.getData().normalizedText());
        assertEquals("# 合同\n\n合同总金额 **12800** 元", response.getData().markdown());
        assertEquals("PDF", response.getData().format());
        assertEquals("DOCLING", response.getData().providerType());

        ArgumentCaptor<DocumentParseRequest> captor = ArgumentCaptor.forClass(DocumentParseRequest.class);
        verify(router).parse(captor.capture());
        assertEquals("document.pdf", captor.getValue().getFileName());
        assertEquals("application/pdf", captor.getValue().getDeclaredContentType());
        assertEquals("%PDF-1.7 sample", new String(captor.getValue().openStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void mapsDistinctDocumentParseErrorCodesForDoclingDisabledTimeoutTooLargeAndGenericErrors() {
        DocumentParseRouter router = mock(DocumentParseRouter.class);
        KnowledgeDocumentParseInternalController controller = new KnowledgeDocumentParseInternalController(router);

        ApiResult<KnowledgeDocumentParseInternalController.EphemeralParseData> badBase64 =
                controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                        "a.pdf", "application/pdf", "@@not-base64@@"));
        assertEquals(400, badBase64.getCode());

        String validBase64 = Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8));

        doThrow(new DocumentParseException(DocumentParseErrorCode.DOCLING_DISABLED, "Docling 未启用"))
                .when(router).parse(any());
        var disabled = controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                "a.pdf", "application/pdf", validBase64));
        assertEquals(5031, disabled.getCode());
        assertEquals("Docling 未启用", disabled.getMessage());

        doThrow(new DocumentParseException(DocumentParseErrorCode.DOCLING_UNAVAILABLE, "Docling 服务不可达"))
                .when(router).parse(any());
        var unavailable = controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                "a.pdf", "application/pdf", validBase64));
        assertEquals(5032, unavailable.getCode());
        assertEquals("Docling 服务不可达", unavailable.getMessage());

        doThrow(new DocumentParseException(DocumentParseErrorCode.DOCLING_TIMEOUT, "Docling 解析超时"))
                .when(router).parse(any());
        var timeout = controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                "a.pdf", "application/pdf", validBase64));
        assertEquals(5032, timeout.getCode());

        doThrow(new DocumentParseException(DocumentParseErrorCode.FILE_TOO_LARGE, "文件超过限制"))
                .when(router).parse(any());
        var tooLarge = controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                "a.pdf", "application/pdf", validBase64));
        assertEquals(4130, tooLarge.getCode());

        doThrow(new DocumentParseException(DocumentParseErrorCode.UNSUPPORTED_FORMAT, "不支持的文件格式"))
                .when(router).parse(any());
        var unsupported = controller.parseEphemeral(new KnowledgeDocumentParseInternalController.EphemeralParseRequest(
                "a.bin", "application/octet-stream", validBase64));
        assertEquals(400, unsupported.getCode());
    }
}
