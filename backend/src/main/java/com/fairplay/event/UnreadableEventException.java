package com.fairplay.event;

/**
 * 다시 읽어도 결과가 같은, 읽을 수 없는 메시지. 처리기가 던진 예외와 섞이지 않게 {@link EventMessageParser}만 던지고, 컴파일러가 확인하도록
 * checked 예외로 둔다.
 */
class UnreadableEventException extends Exception {

  UnreadableEventException(String reason) {
    super(reason);
  }

  UnreadableEventException(String reason, Throwable cause) {
    super(reason, cause);
  }
}
