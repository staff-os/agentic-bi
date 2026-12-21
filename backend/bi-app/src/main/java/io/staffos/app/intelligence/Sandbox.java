package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 仅允许固定协议与部署方指定的无网络计算容器通信。 */
@Component
public class Sandbox {
  private final JsonMapper json;
  private final String socket;
  private final Semaphore permits = new Semaphore(4);

  public Sandbox(JsonMapper json, @Value("${BI_ANALYSIS_SOCKET:}") String socket) {
    this.socket = socket;
    this.json = json;
  }

  public boolean enabled() {
    return !socket.isBlank();
  }

  public SeriesService.Analytics run(List<Double> values, int horizon, int season) {
    if (!enabled()) {
      throw new BiException(
          ErrorCode.INVALID_REQUEST, "未启用 Python 分析沙箱，请联系管理员配置 BI_ANALYSIS_SOCKET");
    }
    if (!permits.tryAcquire()) {
      throw new BiException(ErrorCode.RATE_LIMITED, "分析任务较多，请稍后重试");
    }
    var task = new FutureTask<>(() -> exchange(values, horizon, season));
    try {
      Thread.startVirtualThread(task);
      return task.get(6, TimeUnit.SECONDS);
    } catch (TimeoutException e) {
      throw new BiException(ErrorCode.QUERY_TIMEOUT, "分析计算超时");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BiException(ErrorCode.QUERY_TIMEOUT, "分析计算已中断");
    } catch (ExecutionException e) {
      throw new BiException(ErrorCode.INTERNAL, "分析沙箱不可用或返回格式不正确");
    } finally {
      task.cancel(true);
      permits.release();
    }
  }

  private SeriesService.Analytics exchange(List<Double> values, int horizon, int season)
      throws IOException {
    try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      channel.connect(UnixDomainSocketAddress.of(socket));
      var bytes =
          json.writeValueAsBytes(Map.of("values", values, "horizon", horizon, "season", season));
      var buf = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) 10).flip();
      while (buf.hasRemaining()) {
        channel.write(buf);
      }
      channel.shutdownOutput();
      var response = ByteBuffer.allocate(65536);
      while (response.hasRemaining() && channel.read(response) > 0) {
        if (response.get(response.position() - 1) == 10) {
          break;
        }
      }
      if (!response.hasRemaining()) {
        throw new IOException("分析结果超出上限");
      }
      var result =
          json.readValue(response.array(), 0, response.position(), SeriesService.Analytics.class);
      if (result.forecast().size() != horizon
          || result.anomalies().stream()
              .anyMatch(a -> a.index() < 0 || a.index() >= values.size())) {
        throw new IOException("序列长度不一致");
      }
      return result;
    }
  }
}
