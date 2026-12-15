package io.aibi.skill;

/**
 * Skill tiers, from QwenPaw's skill hub. Atomic skills wrap one tool; composite skills chain a few;
 * scenario skills are end-to-end business analyses with a plan template; meta skills steer the
 * agent itself (routing, planning, review).
 */
public enum SkillTier {
  ATOMIC,
  COMPOSITE,
  SCENARIO,
  META
}
