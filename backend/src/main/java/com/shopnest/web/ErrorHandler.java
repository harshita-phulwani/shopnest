package com.shopnest.web;

import com.shopnest.approval.ApprovalService;
import com.shopnest.chat.ChatService;
import com.shopnest.gateway.WebhookService;
import com.shopnest.policy.Policy;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Maps failures to codes. Details stay in the server log. */
@RestControllerAdvice
class ErrorHandler {
    private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

    private static ResponseEntity<Map<String, String>> body(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("error", code));
    }

    @ExceptionHandler
    ResponseEntity<?> api(ApiException e) {
        return body(e.status, e.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<?> refused(ApprovalService.Refused e) {
        return body(409, e.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<?> policy(Policy.Rejected e) {
        return body(409, e.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<?> policyDown(Policy.Unavailable e) {
        log.warn("policy unavailable: {}", e.getMessage());
        return body(503, "POLICY_UNAVAILABLE");
    }

    @ExceptionHandler
    ResponseEntity<?> stale(ChatService.StaleConversation e) {
        return body(409, "CONVERSATION_CHANGED");
    }

    @ExceptionHandler
    ResponseEntity<?> signature(WebhookService.BadSignature e) {
        log.warn("rejected an event with a bad signature");
        return body(401, "BAD_SIGNATURE");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            HttpMediaTypeNotSupportedException.class, HandlerMethodValidationException.class,
            IllegalArgumentException.class})
    ResponseEntity<?> malformed(Exception e) {
        return body(400, "INVALID_REQUEST");
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    ResponseEntity<?> missing(Exception e) {
        return body(404, "NOT_FOUND");
    }

    @ExceptionHandler
    ResponseEntity<?> unexpected(Exception e) {
        log.error("request failed", e);
        return body(500, "TRY_AGAIN");
    }
}
