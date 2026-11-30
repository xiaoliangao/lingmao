-- V75：AI 功能和对账单识别合成一个开关、一个模型服务（RFC 022 §7，用户 11-30："Ai功能和识别功能是一个开关（同一个key）"）。
-- 写法见 V10 开头。

-- 1. 模型服务的参数从"识别服务"那一行改成 AI 功能共用的一行：地址、Key 一套，模型名分两个——
--    助手用的（问答、调工具）和识别用的（要能看图）。原来识别服务填的模型名挪到 visionModel
ALTER TABLE sys_integration DROP CONSTRAINT ck_sys_integration_code;
UPDATE sys_integration
SET code = 'AI',
    settings = jsonb_strip_nulls(jsonb_build_object('baseUrl', settings ->> 'baseUrl', 'visionModel', settings ->> 'model'))
WHERE code = 'OCR';
ALTER TABLE sys_integration ADD CONSTRAINT ck_sys_integration_code CHECK (code IN ('DINGTALK', 'AI'));
COMMENT ON COLUMN sys_integration.code IS 'DINGTALK 钉钉 / AI 模型服务（助手和对账单识别共用，V75 前叫 OCR）';
COMMENT ON COLUMN sys_integration.settings IS '不是密钥的参数：钉钉 {clientId, agentId, robotCode}；模型服务 {baseUrl, assistantModel, visionModel}';
COMMENT ON COLUMN sys_integration.secret IS '密钥的密文 v1:<base64>：钉钉的 Client Secret、模型服务的 API Key';

-- 2. "识别服务"一页并进"AI 功能"：菜单停用（sys_menu 是逻辑删除；admin_only 的页面不分给角色，sys_role_menu 里本来就没有）
UPDATE sys_menu SET deleted = true WHERE perms = 'system:ocr:edit' AND deleted = false;
