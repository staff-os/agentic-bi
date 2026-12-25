package io.staffos.app.intelligence;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.AgentService;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 统计限定一份数据的提问为什么没有回答，用来决定下一步补哪类问法。只记原因码，不含问句、数据集和用户。 */
@Component
class UnclearQuestions {
    private final MeterRegistry meters;

    UnclearQuestions(MeterRegistry meters) {
        this.meters = meters;
    }

    /** 启动时接入问数服务。 */
    @Autowired
    void serve(AgentService agent) {
        agent.counting(reason ->
                meters.counter(
                                "bi.question.unclear",
                                "reason",
                                reason.name().toLowerCase(Locale.ROOT))
                        .increment());
    }
}
