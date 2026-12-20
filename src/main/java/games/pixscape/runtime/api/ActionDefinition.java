package games.pixscape.runtime.api;

/**
 * Reusable action description created by {@link ActionsAPI}. Contains no entity, clock
 * or starting values of its own. Supplied curves and callbacks are shared by all starts.
 */
public interface ActionDefinition {
    /** Duration in seconds, zero for instantaneous work or positive infinity for an endless plan. */
    float duration();
}
