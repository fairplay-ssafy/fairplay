package com.fairplay.global.error;

import java.util.List;

/** 400 INVALID_INPUT 응답의 data: { "fields": [{ "field", "message" }] } */
public record InvalidInputData(List<FieldMessage> fields) {

  public record FieldMessage(String field, String message) {}
}
