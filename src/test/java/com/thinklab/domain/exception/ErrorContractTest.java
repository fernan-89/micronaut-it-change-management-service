package com.thinklab.domain.exception;

import com.thinklab.kit.web.GlobalExceptionHandler;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorContractTest {

    private GlobalExceptionHandler exceptionHandler;
    private HttpRequest<?> request;
    private HttpHeaders headers;

    @BeforeEach
    void setUp() {
        exceptionHandler = new GlobalExceptionHandler(List.of());
        request = Mockito.mock(HttpRequest.class);
        headers = Mockito.mock(HttpHeaders.class);
        Mockito.when(request.getPath()).thenReturn("/it-change-management/v1/test");
        Mockito.when(request.getAttribute(Mockito.eq("traceId"), Mockito.eq(String.class))).thenReturn(Optional.empty());
        Mockito.when(request.getHeaders()).thenReturn(headers);
        Mockito.when(headers.get("X-Trace-Id")).thenReturn(null);
    }

    private Map<String, Object> assertProblem(HttpResponse<Map<String, Object>> response, HttpStatus status, String code) {
        assertNotNull(response);
        assertEquals(status, response.getStatus());
        Map<String, Object> body = response.body();
        assertNotNull(body);
        assertEquals(status.getCode(), body.get("status"));
        assertEquals(code, body.get("error_code"));
        assertEquals("/it-change-management/v1/test", body.get("instance"));
        assertNotNull(body.get("timestamp"));
        assertNotNull(body.get("title"));
        assertNotNull(body.get("type"));
        return body;
    }

    @Test
    @DisplayName("FreezeOverrideNotPermittedException maps to 403 with ERR-CHG-00403 and names the role")
    void freezeOverrideNotPermitted() {
        Map<String, Object> body = assertProblem(exceptionHandler.handle(request, new com.thinklab.domain.exception.FreezeOverrideNotPermittedException("OPERATOR")),
                HttpStatus.FORBIDDEN, "ERR-CHG-00403");

        assertTrue(body.get("detail").toString().contains("OPERATOR"));
    }

    @Test
    @DisplayName("ApprovalPolicyNotConfiguredException maps to 422 with ERR-CHG-00422 and says what to configure; ApprovalSettingsNotPermittedException maps to 403")
    void approvalSettings() {
        Map<String, Object> body = assertProblem(exceptionHandler.handle(request, new com.thinklab.domain.exception.ApprovalPolicyNotConfiguredException("ECAB")),
                HttpStatus.UNPROCESSABLE_ENTITY, "ERR-CHG-00422");
        assertTrue(body.get("detail").toString().contains("ECAB"));
        Map<String, Object> denied = assertProblem(exceptionHandler.handle(request, new com.thinklab.domain.exception.ApprovalSettingsNotPermittedException("OPERATOR")),
                HttpStatus.FORBIDDEN, "ERR-CHG-00403");
        assertTrue(denied.get("detail").toString().contains("OPERATOR"));
    }

    @Test
    @DisplayName("ChangeRequestNotFoundException maps to 404 with ERR-CHG-00404")
    void notFound() {
        UUID id = UUID.randomUUID();

        Map<String, Object> body = assertProblem(exceptionHandler.handle(request, new ChangeRequestNotFoundException(id)),
                HttpStatus.NOT_FOUND, "ERR-CHG-00404");

        assertTrue(body.get("detail").toString().contains(id.toString()));
        assertEquals("https://api.thinklab.com/errors/err-chg-00404", body.get("type"));
    }

    @Test
    @DisplayName("InvalidChangeRequestStatusException maps to 409 Conflict with ERR-CHG-00409 (AST-03)")
    void stateConflictIs409() {
        Map<String, Object> body = assertProblem(exceptionHandler.handle(request, new InvalidChangeRequestStatusException("Illegal transition")),
                HttpStatus.CONFLICT, "ERR-CHG-00409");

        assertEquals("Illegal transition", body.get("detail"));
    }

    @Test
    @DisplayName("SchedulingConflictException maps to 409 Conflict with ERR-CHG-00409")
    void schedulingConflict() {
        Map<String, Object> body = assertProblem(exceptionHandler.handle(request, new SchedulingConflictException("Window collision")),
                HttpStatus.CONFLICT, "ERR-CHG-00409");

        assertEquals("Window collision", body.get("detail"));
    }

    @Test
    @DisplayName("ChangeRequestNotFoundException also accepts a message of its own")
    void withItsOwnMessage() {
        assertProblem(exceptionHandler.handle(request, new ChangeRequestNotFoundException("x")), HttpStatus.NOT_FOUND, "ERR-CHG-00404");
    }
}
