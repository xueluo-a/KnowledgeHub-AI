package com.knowledgehub.common.api;


public record FieldViolation (
    String field,
    String reason

)
{}
