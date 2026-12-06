package io.github.makimma.exceptions;

public final class LlmBudgetExceededException extends LlmClientException {
    public LlmBudgetExceededException(Throwable cause) {
        super("The LiteLLM budget is exhausted. Try again after the budget resets.", cause);
    }
}
