package io.staffos.monitor;

/** 站内消息、邮件及按人绑定的企业推送渠道。 */
public enum Channel {
  INBOX,
  EMAIL,
  WECOM,
  DINGTALK,
  FEISHU,
  WEBHOOK;

  public boolean external() {
    return this != INBOX && this != EMAIL;
  }
}
