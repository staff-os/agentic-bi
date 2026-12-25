package io.staffos.app.store;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Map;

/** 地址只来自部署配置，禁止重定向。明文 HTTP 限回环联调。 */
final class EnterpriseHttp {
    private EnterpriseHttp() {}

    static byte[] request(String url, Map<String, String> headers, byte[] body, int limit)
            throws IOException {
        var uri = URI.create(url);
        if (uri.getHost() == null
                || uri.getUserInfo() != null
                || !("https".equals(uri.getScheme())
                        || ("http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())))) {
            throw new IOException("请使用 HTTPS");
        }
        var con = (HttpURLConnection) uri.toURL().openConnection();
        try {
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(5000);
            con.setReadTimeout(10000);
            headers.forEach(con::setRequestProperty);
            if (body.length > 0) {
                con.setDoOutput(true);
                con.setFixedLengthStreamingMode(body.length);
                try (var out = con.getOutputStream()) {
                    out.write(body);
                }
            }
            if (con.getResponseCode() / 100 != 2) {
                throw new IOException("请求失败");
            }
            try (var in = con.getInputStream()) {
                var data = in.readNBytes(limit + 1);
                if (data.length > limit) {
                    throw new IOException("响应过大");
                }
                return data;
            }
        } finally {
            con.disconnect();
        }
    }
}
