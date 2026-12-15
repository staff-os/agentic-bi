package io.aibi.agent.plan;

/** Task node states, after QwenPaw's TaskGraph. */
public enum NodeStatus {
  TODO,
  IN_PROGRESS,
  DONE,
  FAILED,
  ABANDONED
}
