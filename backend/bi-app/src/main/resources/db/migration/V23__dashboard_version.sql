-- 看板每次发布的内容。只保存查询和布局，不保存数据，预览时按查看人的权限重新取数。
-- 每个看板保留最近 30 版，发布时清理更早的版本。删除看板时一并删除。
CREATE TABLE dashboard_version (
 dashboard_id VARCHAR(40) NOT NULL REFERENCES dashboard(id) ON DELETE CASCADE,
 version_no INTEGER NOT NULL,
 content TEXT NOT NULL,
 published_by VARCHAR(128) NOT NULL,
 published_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY (dashboard_id, version_no)
);
-- 升级前只留有当前已发布的内容，补成一条历史记录。更早的版本无法找回。
INSERT INTO dashboard_version (dashboard_id, version_no, content, published_by, published_at)
SELECT id, published_version, published, COALESCE(published_by, owner), COALESCE(published_at, updated_at)
FROM dashboard
WHERE published IS NOT NULL;
