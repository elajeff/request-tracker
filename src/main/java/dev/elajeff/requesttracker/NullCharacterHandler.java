package dev.elajeff.requesttracker;

import java.sql.SQLException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class NullCharacterHandler {
    // PostgreSQL text can't hold U+0000 and rejects it with this SQL state, whichever field or search sent it.
    @ExceptionHandler
    ProblemDetail reject(DataIntegrityViolationException error) {
        if (error.getMostSpecificCause() instanceof SQLException cause && "22021".equals(cause.getSQLState())) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Text cannot contain a null character");
        }
        throw error;
    }
}
