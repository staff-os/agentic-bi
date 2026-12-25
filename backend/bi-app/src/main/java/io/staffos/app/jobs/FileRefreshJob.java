package io.staffos.app.jobs;

import io.staffos.app.store.FileSources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 仅轮询部署方管理的目录，文件名绑定随机快照标识，删除后重建同名源不会误读旧文件。 */
@Component
public class FileRefreshJob {
    private final FileSources files;
    private final String directory;

    public FileRefreshJob(FileSources files, @Value("${BI_FILE_REFRESH_DIR:}") String directory) {
        this.files = files;
        this.directory = directory;
    }

    @Scheduled(fixedDelayString = "${BI_FILE_REFRESH_INTERVAL:PT1H}")
    @SchedulerLock(name = "file-refresh", lockAtMostFor = "PT30M")
    public void tick() {
        if (directory.isBlank()) {
            return;
        }
        for (var target : files.targets()) {
            try {
                var candidates =
                        List.of(".csv", ".xlsx", ".xls").stream()
                                .map(ext ->
                                        Path.of(directory)
                                                .resolve(
                                                        java.util.UUID.fromString(target.token())
                                                                + ext))
                                .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                                .toList();
                if (candidates.isEmpty()) {
                    continue;
                }
                if (candidates.size() != 1) {
                    throw new IOException("存在多个同名文件");
                }
                Path path = candidates.getFirst();
                try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                    files.refresh(target, path.toString(), in.readNBytes(5242881));
                }
            } catch (IOException | RuntimeException ex) {
                LoggerFactory.getLogger(FileRefreshJob.class)
                        .warn(
                                "文件源 {} 自动刷新失败，保留原数据，错误类型 {}",
                                target.key(),
                                ex.getClass().getSimpleName());
            }
        }
    }
}
