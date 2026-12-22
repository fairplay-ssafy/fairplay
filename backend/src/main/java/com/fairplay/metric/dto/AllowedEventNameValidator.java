package com.fairplay.metric.dto;

import com.fairplay.metric.EventNames;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class AllowedEventNameValidator implements ConstraintValidator<AllowedEventName, String> {

  @Override
  public boolean isValid(String value, ConstraintValidatorContext context) {
    return value == null || value.isBlank() || EventNames.isAllowed(value);
  }
}
