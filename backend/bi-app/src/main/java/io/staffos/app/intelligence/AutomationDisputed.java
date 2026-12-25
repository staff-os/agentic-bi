package io.staffos.app.intelligence;

import io.staffos.app.intelligence.AutomationAdmissions.Capability;

/** 已启用的自动化能力刚收到一次否定：选用的数据被换掉，或结论被评为不准确。 */
record AutomationDisputed(String tenant, Capability capability) {}
