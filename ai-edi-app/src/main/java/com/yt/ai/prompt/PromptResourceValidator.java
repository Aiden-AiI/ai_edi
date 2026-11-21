package com.yt.ai.prompt;

import org.springframework.stereotype.Component;

/** Fail application startup if a reviewed prompt is missing, empty or has a variable typo. */
@Component
public final class PromptResourceValidator {
    public PromptResourceValidator() {
        PromptCatalog.values();
    }
}
