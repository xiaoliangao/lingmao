-- RFC 035 钉钉机器人：私聊里问数、审单；本人确认绑定；轮到谁审告诉谁、审过了告诉提交的人

-- 1. 对应方式加 CONFIRMED：本人在系统里拿 6 位数字、在钉钉里发给机器人（问数、审单只认它）
ALTER TABLE sys_user DROP CONSTRAINT ck_sys_user_dingtalk_bind;
ALTER TABLE sys_user ADD CONSTRAINT ck_sys_user_dingtalk_bind CHECK (dingtalk_bind IN ('NAME', 'MANUAL', 'CONFIRMED'));
COMMENT ON COLUMN sys_user.dingtalk_bind IS '怎么对上的：NAME 按名字自动 / MANUAL 管理员手动选 / CONFIRMED 本人在钉钉里确认（机器人只认这种）';
-- 一个钉钉号只能本人确认给一个账号；按名字、手动对上的不管（管理员可能有意让两个账号发给同一个人）
CREATE UNIQUE INDEX uk_sys_user_dingtalk_confirmed ON sys_user (dingtalk_user_id)
    WHERE dingtalk_bind = 'CONFIRMED' AND deleted = false;

-- 2. 绑定码：每人同时只有一个，10 分钟有效，用过就删
CREATE TABLE sys_dingtalk_bind_code (
    user_id     BIGINT PRIMARY KEY REFERENCES sys_user (id),
    code        VARCHAR(6)  NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    create_time TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uk_sys_dingtalk_bind_code ON sys_dingtalk_bind_code (code);
COMMENT ON TABLE sys_dingtalk_bind_code IS '绑定钉钉的 6 位数字（RFC 035 §3.2）：系统里给，钉钉里发给机器人';

-- 3. 机器人设置：默认关（钉钉开发者后台把机器人改成 Stream 模式以后再开）；卡片模板默认用钉钉的 AI 卡片模板
INSERT INTO sys_config (config_key, config_value, remark)
VALUES ('dingtalk.robot', '{"enabled": false, "cardTemplateId": "382e4302-551d-4880-bf29-a30acfab2e71.schema"}'::jsonb,
        '钉钉机器人（RFC 035）：enabled 收不收私聊消息（Stream 模式），cardTemplateId 问数用的 AI 卡片模板')
ON CONFLICT (config_key) DO NOTHING;

-- 4. 两种新消息默认开（用户 12-10 要的）：AUDIT_PENDING 待你审核、DOC_APPROVED 审核通过
UPDATE sys_config
SET config_value = config_value || '["AUDIT_PENDING", "DOC_APPROVED"]'::jsonb
WHERE config_key = 'notify.events' AND jsonb_typeof(config_value) = 'array'
  AND NOT config_value ? 'AUDIT_PENDING';
