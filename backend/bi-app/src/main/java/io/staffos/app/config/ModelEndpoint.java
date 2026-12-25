package io.staffos.app.config;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.net.URI;
import java.util.Set;

/** 聊天和向量模型共用的地址与文本校验。 */
public final class ModelEndpoint {
    private ModelEndpoint() {}

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    public static String required(String value, int max) {
        if (value == null
                || value.isBlank()
                || value.length() > max
                || value.chars().anyMatch(Character::isISOControl)) {
            throw invalid("请检查必填字段、长度及特殊字符");
        }
        return value.strip();
    }

    public static URI endpoint(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getHost() != null
                    && Set.of("http", "https").contains(uri.getScheme())
                    && uri.getRawUserInfo() == null
                    && uri.getQuery() == null
                    && uri.getFragment() == null
                    && uri.getPort() != 0
                    && uri.getPort() <= 65535) {
                return uri;
            }
        } catch (IllegalArgumentException ex) {
            throw invalid("模型地址格式有误");
        }
        throw invalid("请输入 HTTP 或 HTTPS 地址，不能包含账号、参数或片段");
    }
}
