package com.jevra.server.ai.dto;

/**
 * AI가 HR 검토로 넘긴 사유.
 */
public enum AiHrReason {
    NEW,
    UNDECIDABLE,
    LOW_CONFIDENCE,
    ERROR
}
