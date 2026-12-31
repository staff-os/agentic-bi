package io.staffos.agent.event;

/** Event types written to the session log. */
public final class EventType {
    public static final String USER_MESSAGE = "user_message";
    public static final String INTENT = "intent";
    public static final String CLARIFICATION = "clarification";
    public static final String BUSINESS_CHOICE = "business_clarification";
    public static final String BUSINESS_PREVIEW = "business_preview";
    public static final String DIALOGUE = "dialogue";
    public static final String GOAL_PROGRESS = "goal_progress";
    public static final String ANSWER = "answer";
    public static final String PLAN_PROPOSED = "plan_proposed";
    public static final String PLAN_CONFIRMED = "plan_confirmed";
    public static final String NODE_STARTED = "node_started";
    public static final String NODE_DONE = "node_done";
    public static final String NODE_FAILED = "node_failed";
    public static final String NODE_ABANDONED = "node_abandoned";
    public static final String REPORT = "report";
    public static final String REVIEW = "review";
    public static final String ERROR = "error";
    public static final String OUT_OF_SCOPE = "out_of_scope";
    public static final String TURN_DONE = "turn_done";

    private EventType() {}
}
