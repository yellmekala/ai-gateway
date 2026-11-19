// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.error;

import com.explore.aigateway.core.eval.EvalRuleViolation;
import com.explore.aigateway.core.prompt.ConcurrentPromptChangeException;
import com.explore.aigateway.core.prompt.PromptRuleViolation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps exceptions to {@link ApiError}.
 * <p>
 * Messages for client errors name the field but never echo the submitted value: a rejected value can
 * be a fragment of a prompt. The catch-all at the bottom logs the exception type and returns a fixed
 * sentence; it re-throws security exceptions so that a 403 raised inside a controller stays a 403
 * instead of being flattened into a 500.
 */
@RestControllerAdvice
public class GatewayExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

    /**
     * Every error body is JSON whatever the client's Accept header says. Without an explicit content type, a
     * client that sent {@code Accept: text/event-stream} to the stream endpoint (every EventSource does) would
     * get a 406 instead of the refusal it earned.
     */
    private static ResponseEntity.BodyBuilder jsonStatus(org.springframework.http.HttpStatusCode status) {
        return ResponseEntity.status(status).contentType(org.springframework.http.MediaType.APPLICATION_JSON);
    }

    @ExceptionHandler(GatewayException.class)
    ResponseEntity<ApiError> gateway(GatewayException ex) {
        ResponseEntity.BodyBuilder response = jsonStatus(ex.status());
        if (ex.retryAfterSeconds() != null) {
            response.header("Retry-After", Long.toString(ex.retryAfterSeconds()));
        }
        return response.body(ex.toApiError());
    }

    /** Registry and template rules. Core builds these messages without echoing submitted values. */
    @ExceptionHandler(PromptRuleViolation.class)
    ResponseEntity<ApiError> promptRule(PromptRuleViolation ex) {
        return badRequest(ex.rule().name(), ex.getMessage());
    }

    /** Dataset, assertion and policy rules. Messages never echo a submitted value. */
    @ExceptionHandler(EvalRuleViolation.class)
    ResponseEntity<ApiError> evalRule(EvalRuleViolation ex) {
        return badRequest(ex.rule().name(), ex.getMessage());
    }

    @ExceptionHandler(ConcurrentPromptChangeException.class)
    ResponseEntity<ApiError> concurrentPromptChange(ConcurrentPromptChangeException ex) {
        return jsonStatus(HttpStatus.CONFLICT)
                .body(ApiError.of("PROMPT_CHANGED_CONCURRENTLY", ex.getMessage()));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ApiError> missingParameter(MissingServletRequestParameterException ex) {
        return badRequest("MISSING_PARAMETER", "The " + ex.getParameterName() + " parameter is required.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalidBody(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .orElse("Request body is not valid.");
        return badRequest("INVALID_REQUEST", detail);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ApiError> invalidParameter(HandlerMethodValidationException ex) {
        return badRequest("INVALID_REQUEST", "A request parameter or header is not valid.");
    }

    /**
     * A class-level {@code @Validated} controller validates its parameters through the method-validation
     * interceptor, which throws this rather than {@link HandlerMethodValidationException}. Without this mapping a
     * seven-character {@code Idempotency-Key} was a 500. The rejected value is never echoed.
     */
    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    ResponseEntity<ApiError> constraintViolation(jakarta.validation.ConstraintViolationException ex) {
        return badRequest("INVALID_REQUEST", "A request parameter or header is not valid.");
    }

    /**
     * Unreadable JSON, a wrong enum value, or an unknown field. Unknown fields are refused on
     * purpose (see application.yml), which is what turns a {@code tenantId} smuggled into the body
     * into a 400 rather than a silently ignored property.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException ex) {
        return badRequest("INVALID_REQUEST", "Request body is not valid JSON for this endpoint, "
                + "or contains a field this endpoint does not accept.");
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ApiError> missingHeader(MissingRequestHeaderException ex) {
        return badRequest("MISSING_HEADER", "The " + ex.getHeaderName() + " header is required.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> typeMismatch(MethodArgumentTypeMismatchException ex) {
        if (ex.getParameter().hasParameterAnnotation(org.springframework.web.bind.annotation.RequestParam.class)) {
            // A query parameter is not an id: a bad one is the caller's input error, said plainly.
            return badRequest("INVALID_PARAMETER", "The " + ex.getName() + " parameter has an invalid value.");
        }
        // A malformed id is answered like a missing one, so the response says nothing about which ids exist.
        return jsonStatus(HttpStatus.NOT_FOUND).body(ApiError.of("NOT_FOUND", "Resource not found."));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiError> noResource(NoResourceFoundException ex) {
        return jsonStatus(HttpStatus.NOT_FOUND).body(ApiError.of("NOT_FOUND", "Resource not found."));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiError> method(HttpRequestMethodNotSupportedException ex) {
        return jsonStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiError.of("METHOD_NOT_ALLOWED", "This method is not supported here."));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> mediaType(HttpMediaTypeNotSupportedException ex) {
        return jsonStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiError.of("UNSUPPORTED_MEDIA_TYPE", "Send application/json."));
    }

    /**
     * The client went away from an open stream (a closed console tab, a reconnect, a curl that timed out; the socket write
     * then fails with a plain IOException, found in plan 13.1's capture). Nobody is left to answer, so
     * nothing is written and nothing is logged as an error: it is the normal end of a live feed.
     */
    @ExceptionHandler({org.springframework.web.context.request.async.AsyncRequestNotUsableException.class,
            java.io.IOException.class})
    void clientGone(Exception ex) {
        log.debug("Stream client disconnected ({})", ex.getClass().getSimpleName());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception ex) throws Exception {
        if (ex instanceof AccessDeniedException || ex instanceof AuthenticationException) {
            throw ex;
        }
        // Type only: an exception message can carry SQL or request content.
        log.error("Unhandled {}", ex.getClass().getName(), ex);
        return jsonStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of("INTERNAL_ERROR", "Something went wrong on our side."));
    }

    private static ResponseEntity<ApiError> badRequest(String code, String message) {
        return jsonStatus(HttpStatus.BAD_REQUEST).body(ApiError.of(code, message));
    }
}
