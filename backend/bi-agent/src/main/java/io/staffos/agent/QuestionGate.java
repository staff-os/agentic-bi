package io.staffos.agent;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.OperationContext;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** 同一实例上的一个会话只接受一个进行中的问题，防止两次修改同时使用旧起点。 */
public final class QuestionGate {
    private final ConcurrentHashMap<String, Pending> active = new ConcurrentHashMap<>();

    void run(String session, Runnable task) {
        reserve(session, task).submit(Runnable::run);
    }

    Pending reserve(String session, Runnable task) {
        var pending = new Pending(session, task);
        if (active.putIfAbsent(session, pending) != null) {
            throw new BiException(ErrorCode.CONFLICT, "当前会话还在处理上一条请求，请稍后再试。");
        }
        return pending;
    }

    /** 派发前由请求持有，派发后仅由执行线程释放。身份匹配避免旧任务误释放下一轮。 */
    public final class Pending implements AutoCloseable {
        private final String session;
        private final Runnable task;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private Pending(String session, Runnable task) {
            this.session = session;
            this.task = task;
        }

        public void submit(Executor worker) {
            if (!claimed.compareAndSet(false, true)) {
                throw new IllegalStateException("本次会话请求已关闭或派发");
            }
            boolean handedOff = false;
            try {
                worker.execute(OperationContext.wrap(this::execute));
                handedOff = true;
            } finally {
                if (!handedOff) {
                    active.remove(session, this);
                }
            }
        }

        private void execute() {
            try {
                task.run();
            } finally {
                active.remove(session, this);
            }
        }

        @Override
        public void close() {
            if (claimed.compareAndSet(false, true)) {
                active.remove(session, this);
            }
        }
    }
}
