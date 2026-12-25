package io.staffos.monitor;

/** 站内消息、邮件及按人绑定的企业推送渠道。 */
public enum Channel {
    INBOX("消息中心"),
    EMAIL("邮件"),
    WECOM("企业微信"),
    DINGTALK("钉钉"),
    FEISHU("飞书"),
    WEBHOOK("Webhook");

    private final String label;

    Channel(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean external() {
        return this != INBOX && this != EMAIL;
    }
}
