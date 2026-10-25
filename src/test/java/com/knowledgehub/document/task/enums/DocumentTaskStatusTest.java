package com.knowledgehub.document.task.enums;

import com.knowledgehub.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 任务状态机的纯单测。
 */
class DocumentTaskStatusTest {

    @Test
    void terminalStatusesAreRecognized() {
        assertTrue(DocumentTaskStatus.SUCCEEDED.isTerminal());
        assertTrue(DocumentTaskStatus.FAILED.isTerminal());
        assertFalse(DocumentTaskStatus.PENDING.isTerminal());
        assertFalse(DocumentTaskStatus.PROCESSING.isTerminal());
        assertFalse(DocumentTaskStatus.RETRY_WAIT.isTerminal());
    }

    @Test
    void parseReturnsMatchingEnum() {
        assertSame(DocumentTaskStatus.PENDING, DocumentTaskStatus.parse("PENDING"));
        assertSame(DocumentTaskStatus.RETRY_WAIT, DocumentTaskStatus.parse("RETRY_WAIT"));
    }

    @Test
    void parseUnknownValueThrows() {
        assertThrows(BusinessException.class,
                () -> DocumentTaskStatus.parse("NOT_A_STATUS"));
    }

    @Test
    void parseNullThrows() {
        assertThrows(BusinessException.class,
                () -> DocumentTaskStatus.parse(null));
    }
}
