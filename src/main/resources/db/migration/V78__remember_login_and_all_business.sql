-- RFC 024：旧刷新会话保持原来的到期时间、持久 Cookie；管理层获得全部业务权限。
ALTER TABLE sys_refresh_session ADD COLUMN persistent BOOLEAN NOT NULL DEFAULT true;
COMMENT ON COLUMN sys_refresh_session.persistent IS '刷新 Cookie 是否持久保存；false 为浏览器会话 Cookie';

ALTER TABLE sys_role ADD COLUMN all_business BOOLEAN NOT NULL DEFAULT false;
COMMENT ON COLUMN sys_role.all_business IS '全部业务权限和数据范围，不包含管理后台或超级管理员身份';
UPDATE sys_role SET all_business = true WHERE code = 'manager' AND NOT deleted;

-- Q44：成品库存以外部系统为准；停用整棵成品菜单，超级管理员和全部业务角色也不出。
UPDATE sys_menu SET status = 0 WHERE parent_id = 0 AND type = 1 AND path = '/fg' AND NOT deleted;
