package com.warehouseos.foundation;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.validation.method.ParameterErrors;

@RestControllerAdvice
@Profile("local")
public class CatalogErrors {

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestProblem(ResponseStatusException exception) {
        return exception.getBody();
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail staleWrite() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.PRECONDITION_FAILED,
                "This record changed. Reload it before saving.");
    }

    @ExceptionHandler(CatalogNotFound.class)
    ProblemDetail notFound(CatalogNotFound exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidObject(MethodArgumentNotValidException exception) {
        Map<String, String> errors = new LinkedHashMap<>();
        exception.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return validation(errors);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidMethod(HandlerMethodValidationException exception) {
        Map<String, String> errors = new LinkedHashMap<>();
        exception.getParameterValidationResults().forEach(result -> {
            if (result instanceof ParameterErrors binding) {
                binding.getFieldErrors()
                        .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
            } else {
                result.getResolvableErrors()
                        .forEach(error -> errors.putIfAbsent(result.getMethodParameter().getParameterName(),
                                error.getDefaultMessage()));
            }
        });
        return validation(errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidType(MethodArgumentTypeMismatchException exception) {
        return validation(Map.of(exception.getName(), "Value is not in the required format."));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail invalidJson() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Provide a valid JSON request body.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrityConflict(DataIntegrityViolationException exception) {
        String sqlState = exception.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : "";
        String detail = switch (sqlState) {
            case "23505" -> "This code is already in use in the required scope.";
            case "23001", "23503" -> "The parent is unavailable or this record still has child records.";
            case null, default -> "This change conflicts with a database constraint.";
        };
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
    }

    private ProblemDetail validation(Map<String, String> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Check the supplied fields.");
        problem.setProperty("errors", errors);
        return problem;
    }
}
