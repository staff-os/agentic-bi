-- 旧画像缺少采集时的来源和字段依据，重新采集后才能作为问数提示。
ALTER TABLE field_value_profile ADD COLUMN binding_hash VARCHAR(64);
