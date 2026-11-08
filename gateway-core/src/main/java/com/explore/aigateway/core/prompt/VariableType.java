package com.explore.aigateway.core.prompt;

/**
 * Types a template variable can declare. Deliberately small: every value is substituted as text, so
 * the type exists to validate input, not to drive formatting or logic.
 */
public enum VariableType {
    STRING,
    INTEGER,
    ENUM
}
