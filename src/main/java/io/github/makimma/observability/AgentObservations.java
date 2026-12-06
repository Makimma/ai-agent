package io.github.makimma.observability;

import io.github.makimma.exceptions.LlmBudgetExceededException;
import io.micrometer.observation.Observation;

import java.util.function.Supplier;

public final class AgentObservations {
    private AgentObservations() {
    }

    public static <T> T record(Observation observation, Supplier<T> action) {
        observation.start();
        try (var scope = observation.openScope()) {
            return action.get();
        } catch (RuntimeException | Error failure) {
            fail(observation, failure instanceof LlmBudgetExceededException
                    ? "budget_exceeded" : failure.getClass().getSimpleName());
            throw failure;
        } finally {
            observation.stop();
        }
    }

    public static void fail(Observation observation, String type) {
        observation.lowCardinalityKeyValue("outcome", "failure")
                .lowCardinalityKeyValue("error.type", type)
                .error(new ObservationFailure(type));
    }

    private static final class ObservationFailure extends RuntimeException {
        private ObservationFailure(String type) {
            // Exception bodies and causes can contain user data or raw gateway responses.
            super(type, null, false, false);
        }
    }
}
