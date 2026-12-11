package com.fairplay.global.error;

import com.fairplay.global.response.ApiResponse;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 모든 오류를 ApiResponse { code, message, data }로 바꾼다. 컨트롤러에서 try-catch로 응답을 만들지 않는다. */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

  @ExceptionHandler(BusinessException.class)
  public ResponseEntity<ApiResponse<Object>> handleBusiness(BusinessException e) {
    ErrorCode code = e.getErrorCode();
    return ResponseEntity.status(code.getStatus()).body(ApiResponse.error(code, e.getData()));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ApiResponse<InvalidInputData>> handleValidation(
      MethodArgumentNotValidException e) {
    List<InvalidInputData.FieldMessage> fields =
        e.getBindingResult().getFieldErrors().stream()
            .map(f -> new InvalidInputData.FieldMessage(f.getField(), f.getDefaultMessage()))
            .toList();
    return ResponseEntity.status(ErrorCode.INVALID_INPUT.getStatus())
        .body(ApiResponse.error(ErrorCode.INVALID_INPUT, new InvalidInputData(fields)));
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException e) {
    return ResponseEntity.status(ErrorCode.INVALID_INPUT.getStatus())
        .body(ApiResponse.error(ErrorCode.INVALID_INPUT));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<ApiResponse<Void>> handleNotFound(NoResourceFoundException e) {
    return ResponseEntity.status(ErrorCode.NOT_FOUND.getStatus())
        .body(ApiResponse.error(ErrorCode.NOT_FOUND));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception e) {
    log.error("unexpected error", e);
    return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.getStatus())
        .body(ApiResponse.error(ErrorCode.INTERNAL_ERROR));
  }
}
