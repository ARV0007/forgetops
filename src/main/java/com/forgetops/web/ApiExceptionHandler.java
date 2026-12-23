package com.forgetops.web;

import com.forgetops.company.MarketingService;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.lineage.LineageExceptions;
import com.forgetops.saga.SagaExceptions;
import com.forgetops.subject.SubjectExceptions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns domain errors into clean HTTP answers (RFC 9457 problem details). */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler({SubjectExceptions.NotFound.class, LineageExceptions.PassportNotFound.class,
            SagaExceptions.NoErasure.class, LegalHoldService.NoSuchHold.class})
    ProblemDetail notFound(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({LineageExceptions.UnknownStore.class, IllegalArgumentException.class})
    ProblemDetail badRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler({SubjectExceptions.AlreadyExists.class, SubjectExceptions.AlreadyShredded.class,
            LineageExceptions.SourceNotLive.class, LineageExceptions.CopyAlreadyRegistered.class,
            SagaExceptions.AlreadyRunning.class, SagaExceptions.WrongState.class, SagaExceptions.SelfApproval.class,
            MarketingService.Suppressed.class})
    ProblemDetail conflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** Two requests raced to register the same copy; the unique index caught it. */
    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail duplicate(DuplicateKeyException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "That copy is already registered");
    }
}
