package games.pixscape.runtime.api;

/**
 * Reusable action description created by {@link ActionsAPI}. May borrow a destination but never owns
 * a mobile, clock or captured starting pose. Supplied curves and callbacks are shared by all starts.
 */
public interface ActionDefinition {
    /** Duration in seconds, zero for instantaneous work or positive infinity for endless or data-dependent work. */
    float duration();
}
