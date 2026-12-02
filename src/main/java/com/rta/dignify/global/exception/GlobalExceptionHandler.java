package com.rta.dignify.global.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /// 커버 사진이 multipart 한도를 넘었거나 `file` 칸이 없을 때. 안 잡으면 맨 아래 Exception 핸들러가 500으로 삼킨다.
    @ExceptionHandler({MaxUploadSizeExceededException.class, MissingServletRequestPartException.class, MultipartException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleMultipartException(Exception e) {
        return ErrorResponse.from(ErrorCode.PICK_COVER_INVALID);
    }

    @ExceptionHandler
    public ResponseEntity<ErrorResponse> handleDataIntegrityViolationException(DataIntegrityViolationException e) {
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause instanceof java.sql.SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ErrorResponse.from(ErrorCode.DATA_INTEGRITY_VIOLATION));
            }
            cause = cause.getCause();
        }
        log.error("Data integrity violation", e);
        return ResponseEntity.internalServerError()
                .body(ErrorResponse.from(ErrorCode.INTERNAL_SERVER_ERROR));
    }

    /**
     *
     * @param e MethodArgumentNotValid 예외
     * @return 400 응답
     */
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler
    public ErrorResponse handleMethodArgumentException(MethodArgumentNotValidException e) {
        return ErrorResponse.from(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
    }

    /**
     *
     * @param e 비즈니스 로직 예외, 런타임에 명시적으로 BusinessException 생성 후 예외로 던짐
     * @return 각 BusinessException 내의 ErrorCode를 가지고 동적으로 상태코드 응답
     */
    @ExceptionHandler
    public ResponseEntity<ErrorResponse> handleBusinessException(BusinessException e) {
        ErrorResponse errorResponse = new ErrorResponse(e.getErrorCode().name(), e.getMessage());
        return new ResponseEntity<>(errorResponse, e.getErrorCode().getHttpStatus());
    }

    /**
     *
     * @param e POST 요청에서 메시지 바디가 비어있을때 발생하는 예외 처리
     * @return HttpMessageNotReadableException
     */
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ErrorResponse handleHttpMessageNotReadableException(HttpMessageNotReadableException e) {
        return ErrorResponse.from(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
    }

    /// X-Cron-Secret을 빼먹고 부른 /internal/* 요청이 500으로 떨어지던 걸 400으로 돌린다.
    /// 500이면 서버가 터진 줄 알고 배포부터 뒤지게 된다.
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ErrorResponse handleMissingRequestHeaderException(MissingRequestHeaderException e) {
        return ErrorResponse.from(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
    }

    /**
     *
     * @param e 알 수 없는 서버 예외
     * @return 500 예외
     */
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    @ExceptionHandler
    public ErrorResponse handleInternalServerException(Exception e) {
        log.error("Unhandled exception", e);
        return ErrorResponse.from(ErrorCode.INTERNAL_SERVER_ERROR);
    }
}
