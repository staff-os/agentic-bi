package io.staffos.monitor;

import java.time.Instant;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** 只记录周期、状态与预期的渠道份数。订阅、告警的收件明细不进入运行诊断。 */
public final class TaskCycle {
    public record Key(
            String tenant,
            String task,
            String kind,
            Instant due,
            boolean manual,
            Instant first,
            String cron,
            String zone) {}

    public record Event(Key key, String phase, int requested, int inbox) {}

    private static final ThreadLocal<TaskCycle> ACTIVE = new ThreadLocal<>();
    private final Key key;
    private final Consumer<Event> observer;
    private int requested;
    private int inbox;

    public TaskCycle(Key key, Consumer<Event> observer) {
        this.key = key;
        this.observer = observer;
    }

    public void members(int count) {
        requested = count;
        record("MEMBERS");
    }

    public void record(String phase) {
        try {
            observer.accept(new Event(key, phase, requested, inbox));
        } catch (RuntimeException ignored) {
            // 诊断失败不能引起重新发送。
        }
    }

    public <T> T during(Supplier<T> body) {
        TaskCycle prior = ACTIVE.get();
        ACTIVE.set(this);
        try {
            return body.get();
        } finally {
            if (prior == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(prior);
            }
        }
    }

    public static @Nullable Key current(String item) {
        var cycle = ACTIVE.get();
        return cycle != null && cycle.key.task().equals(item) ? cycle.key : null;
    }

    /** 同一机器人合并后仅计一份。渠道未配置也保留应投份数。 */
    public static void expect(int count) {
        TaskCycle current = ACTIVE.get();
        if (current != null) {
            current.requested += count;
        }
    }

    static void deposited() {
        TaskCycle current = ACTIVE.get();
        if (current != null) {
            current.inbox++;
        }
    }
}
