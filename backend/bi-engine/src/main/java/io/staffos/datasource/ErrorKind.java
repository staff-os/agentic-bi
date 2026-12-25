package io.staffos.datasource;

/** Why a connection failed, with what the user can do about it. */
public enum ErrorKind {
    NETWORK("网络不通", "核对主机与端口；确认数据库已把平台的出口地址加入白名单，且防火墙放行该端口。"),
    TIMEOUT("连接超时", "地址可达但没有响应：检查网络连通性，或在高级选项中调大连接超时。"),
    AUTH("认证失败", "用户名或密码错误：核对账号密码，注意大小写与首尾空格。"),
    DATABASE_NOT_FOUND("数据库不存在", "核对数据库名称的拼写与大小写。"),
    PRIVILEGE("权限不足", "账号无权访问该数据库：为账号授予该库的只读权限（见右侧授权示例）。"),
    SSL("SSL 握手失败", "证书或 SSL 模式与服务端不匹配：在高级选项中调整 SSL 模式。"),
    BLOCKED("地址被禁止", "该地址在平台的禁止连接列表中，请联系平台管理员。"),
    DRIVER("缺少驱动", "平台未安装该类型的驱动，请联系平台管理员。"),
    UNKNOWN("连接失败", "请核对连接信息和数据库服务状态；如无法判断原因，请联系数据库管理员。");

    private final String label;
    private final String hint;

    ErrorKind(String label, String hint) {
        this.label = label;
        this.hint = hint;
    }

    public String label() {
        return label;
    }

    public String hint() {
        return hint;
    }
}
