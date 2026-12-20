package com.enterprise.ai.model.instance;

public enum ModelType {
    LLM,
    EMBEDDING,
    RERANKER,
    OCR,
    TTS,
    ASR;

    public boolean media() {
        return this == OCR || this == TTS || this == ASR;
    }

    public String mediaPath() {
        return switch (this) {
            case OCR -> "/chat/completions";
            case TTS -> "/audio/speech";
            case ASR -> "/audio/transcriptions";
            default -> throw new IllegalStateException("Not a media model");
        };
    }
}
