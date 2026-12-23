-- 告警异常的开始、持续和恢复，按规则、收件人和拆分值各记一条；handling 与 note 由收件人填写。
CREATE TABLE alert_incident (
  id          VARCHAR(40)  PRIMARY KEY,
  tenant      VARCHAR(64)  NOT NULL,
  item_id     VARCHAR(40)  NOT NULL,
  user_id     VARCHAR(128) NOT NULL,
  member      VARCHAR(400),
  subject     VARCHAR(600) NOT NULL,
  status      VARCHAR(16)  NOT NULL,
  handling    VARCHAR(16)  NOT NULL,
  note        VARCHAR(400),
  started     DATE         NOT NULL,
  latest      DATE         NOT NULL,
  periods     INT          NOT NULL,
  figure      VARCHAR(400) NOT NULL,
  recovered   DATE,
  analyzed    BOOLEAN      NOT NULL,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_alert_incident_item ON alert_incident (item_id, status);
CREATE INDEX ix_alert_incident_user ON alert_incident (tenant, user_id, created_at);
