-- 钉钉按名字找人（RFC 022 §3.1，用户 11-30）：不再按手机号查。
-- 系统里的名字（sys_user.nickname）和应用通讯录范围里的钉钉名字一样、两边都只有一个，就对上（NAME）；
-- 对不上、重名的，管理员在 管理后台 › 消息推送 手动选（MANUAL）。对上的记在 dingtalk_user_id
ALTER TABLE sys_user ADD COLUMN dingtalk_name VARCHAR(64);
ALTER TABLE sys_user ADD COLUMN dingtalk_bind VARCHAR(16);
ALTER TABLE sys_user ADD CONSTRAINT ck_sys_user_dingtalk_bind CHECK (dingtalk_bind IN ('NAME', 'MANUAL'));

COMMENT ON COLUMN sys_user.dingtalk_user_id IS '钉钉 userid：按名字自动对上，或管理员手动选的';
COMMENT ON COLUMN sys_user.dingtalk_name IS '对上时钉钉里的名字';
COMMENT ON COLUMN sys_user.dingtalk_bind IS '怎么对上的：NAME 按名字自动 / MANUAL 管理员手动选';
COMMENT ON COLUMN sys_user.dingtalk_mobile IS '不再使用：V64 按手机号查 userid 时记的号（11-30 改成按名字对应）';

-- 以前按手机号查到的 userid 是缓存，清掉按名字重新对（应用一直没开手机号查人的权限，实际没有这种数据）
UPDATE sys_user SET dingtalk_user_id = NULL, dingtalk_mobile = NULL
WHERE dingtalk_user_id IS NOT NULL OR dingtalk_mobile IS NOT NULL;
