package com.forgetops.web;

import com.forgetops.adversary.AdversaryController;
import com.forgetops.company.MarketingService;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.lineage.LineageExceptions;
import com.forgetops.notary.Notary;
import com.forgetops.saga.SagaExceptions;
import com.forgetops.security.Caller;
import com.forgetops.security.RequestSizeFilter;
import com.forgetops.subject.SubjectExceptions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.util.List;

/** Turns domain errors into clean HTTP answers (RFC 9457 problem details). */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler({SubjectExceptions.NotFound.class, LineageExceptions.PassportNotFound.class,
            SagaExceptions.NoErasure.class, LegalHoldService.NoSuchHold.class,
            Notary.NoSuchCertificate.class, Notary.EmptyLog.class})
    ProblemDetail notFound(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({LineageExceptions.UnknownStore.class, IllegalArgumentException.class})
    ProblemDetail badRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler({SubjectExceptions.AlreadyExists.class, SubjectExceptions.AlreadyShredded.class,
            AdversaryController.NothingToAttackWith.class,
            LineageExceptions.SourceNotLive.class, LineageExceptions.CopyAlreadyRegistered.class,
            SagaExceptions.AlreadyRunning.class, SagaExceptions.WrongState.class, SagaExceptions.SelfApproval.class,
            MarketingService.Suppressed.class, Notary.NotLoggedYet.class})
    ProblemDetail conflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** Day S: a request claimed to come from someone other than its API key's caller. */
    @ExceptionHandler(Caller.Impersonation.class)
    ProblemDetail impersonation(Caller.Impersonation e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    /**
     * Day S: invalid input. Names each field and what is wrong with it, but never echoes the rejected value
     * (it may be someone's phone number).
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        List<String> problems = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage()).sorted().toList();
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request: " + String.join("; ", problems));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidParameter(HandlerMethodValidationException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request parameter");
    }

    /** Day S: unreadable JSON, or a body cut off by the size limit (413). The parser's message is not echoed. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof RequestSizeFilter.TooLarge tooLarge) {
                return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, tooLarge.getMessage());
            }
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request body is not valid JSON for this endpoint");
    }

    /**
     * Day 11: a service ForgetOps calls (the model, the vector store) can't be reached or timed out. That's a
     * 503 the caller can retry, not a 500. The cause (host names, ports) goes to the log, not to the caller.
     */
    @ExceptionHandler({ResourceAccessException.class, HttpServerErrorException.ServiceUnavailable.class})   // Day 20: a sealed vault says 503
    ResponseEntity<ProblemDetail> dependencyDown(RestClientException e) {
        org.slf4j.LoggerFactory.getLogger(ApiExceptionHandler.class).warn("A dependency is unreachable: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "30")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                        "A service ForgetOps depends on is not reachable right now. Try again shortly."));
    }

    /** Day 19: under load a status question can time out. That is "ask again", not "broken" (it used to be a 500). */
    @ExceptionHandler(SagaExceptions.Busy.class)
    ResponseEntity<ProblemDetail> busy(SagaExceptions.Busy e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "5")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
    }

    /** Two requests raced to register the same copy; the unique index caught it. */
    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail duplicate(DuplicateKeyException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "That copy is already registered");
    }
}
