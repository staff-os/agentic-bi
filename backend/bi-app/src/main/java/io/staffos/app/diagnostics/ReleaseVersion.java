package io.staffos.app.diagnostics;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.stereotype.Component;

/** 同一包回滚可使用不同的上线批次。只读包本身，不读取环境变量清单或目录内容。 */
@Component
public final class ReleaseVersion {
    public record BuildRef(String version, String rollout, String digest) {}

    private final BuildRef current;

    public ReleaseVersion(
            @Value("${BI_RELEASE_ID:}") String version,
            @Value("${BI_ROLLOUT_ID:}") String rollout) {
        String digest = artifact();
        String label = safe(version);
        current =
                new BuildRef(
                        label.isEmpty() && !digest.isEmpty()
                                ? "jar-" + digest.substring(0, 12)
                                : label,
                        safe(rollout),
                        digest);
    }

    private static String safe(@Nullable String id) {
        return id != null && id.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,62}") ? id : "";
    }

    private static String artifact() {
        try {
            var jar = new ApplicationHome(ReleaseVersion.class).getSource();
            if (jar == null || !jar.isFile() || !jar.getName().endsWith(".jar")) {
                return "";
            }
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (var in =
                    new java.security.DigestInputStream(
                            java.nio.file.Files.newInputStream(jar.toPath()), sha)) {
                in.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (IOException | NoSuchAlgorithmException | RuntimeException ex) {
            // 无法核验时不推算构建号；保留正常的业务和诊断能力。
            return "";
        }
    }

    public BuildRef current() {
        return current;
    }
}
