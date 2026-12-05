-- RFC 024：旧刷新会话保持原来的到期时间、持久 Cookie；管理层获得全部业务权限。
ALTER TABLE sys_refresh_session ADD COLUMN persistent BOOLEAN NOT NULL DEFAULT true;
COMMENT ON COLUMN sys_refresh_session.persistent IS '刷新 Cookie 是否持久保存；false 为浏览器会话 Cookie';

ALTER TABLE sys_role ADD COLUMN all_business BOOLEAN NOT NULL DEFAULT false;
COMMENT ON COLUMN sys_role.all_business IS '全部业务权限和数据范围，不包含管理后台或超级管理员身份';
UPDATE sys_role SET all_business = true WHERE code = 'manager' AND NOT deleted;
