package com.fairplay.metric.dto;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * {@link com.fairplay.metric.EventNames}에 있는 이름인지 검사한다. null·빈 값은 {@code @NotBlank}가 따로 잡으므로 여기서는
 * 통과시켜 같은 필드에 오류가 두 번 나오지 않게 한다.
 */
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = AllowedEventNameValidator.class)
public @interface AllowedEventName {

  String message() default "정해진 이벤트 이름이 아니에요";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
