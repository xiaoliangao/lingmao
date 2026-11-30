-- V73：外部服务在管理后台配（钉钉、识别服务）+ 对方对账单的照片、PDF 识别（RFC 022；PRD §9.5、Q68）。
-- 写法见 V10 开头。

-- 1. 外部服务配置：一种服务一行，没有这一行的用部署配置（.env）里的（钉钉的 SCM_DINGTALK_*；识别服务只在这里配）。
--    密钥加密存：AES-GCM，钥匙由 JWT_SECRET 派生（SecretBox）。库、备份里拿不到明文；页面上只显示后 4 位，接口不回原文。
--    换了 JWT_SECRET（迁到新服务器时 .env 不带过去）存的密钥解不开，管理后台提示重填
CREATE TABLE sys_integration (
    code        VARCHAR(32)  PRIMARY KEY,                     -- DINGTALK 钉钉 / OCR 识别服务
    settings    JSONB        NOT NULL DEFAULT '{}'::jsonb,    -- 不是密钥的参数：钉钉 {clientId, agentId, robotCode}；识别服务 {baseUrl, model}
    secret      TEXT,                                         -- 密钥的密文 v1:<base64>：钉钉的 Client Secret、识别服务的 API Key
    secret_hint VARCHAR(16),                                  -- 密钥的后 4 位，页面上显示"****abcd"
    update_by   BIGINT,
    update_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_sys_integration_code CHECK (code IN ('DINGTALK', 'OCR'))
);
COMMENT ON TABLE sys_integration IS '外部服务配置';

-- 2. 对账单识别：一次识别一行（几张照片、一份 PDF 一起识别成一张表）。
--    认出的表、人核对改过的表都留着（PRD §9.5：原件、识别结果、人改过的地方都留）；比对结果照旧存对账单上（compare_result）。
--    数据库设计 §19.2 原来的 stl_ocr_row、stl_ocr_match 不建：认出的行放 result，比对结果和 Excel 比对一样存在对账单上
CREATE TABLE stl_ocr_task (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    statement_id  BIGINT        NOT NULL REFERENCES stl_statement (id),
    files         JSONB         NOT NULL,             -- 传的原件 [{url, name, size}]
    pages         INT           NOT NULL,             -- 交给识别服务的页数：照片一张一页，PDF 按页
    model         VARCHAR(64)   NOT NULL,             -- 用的模型名
    status        VARCHAR(16)   NOT NULL,             -- DONE 识别完 / FAILED 识别失败 / COMPARED 核对完拿去比对了
    result        JSONB,                              -- 认出的表 {rows: [[格子…]…], unclear: [拿不准的地方]}
    confirmed     JSONB,                              -- 人核对、改过后拿去比对的表 {rows}
    edited_cells  INT,                                -- 人改了几个格子（加、删一行按格子数算）
    error         VARCHAR(500),                       -- 识别失败的原因
    input_tokens  INT,                                -- 用量（按 token 计费的服务对账用）
    output_tokens INT,
    duration_ms   INT,
    create_by     BIGINT,
    create_time   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    compare_time  TIMESTAMPTZ,
    CONSTRAINT ck_stl_ocr_task_status CHECK (status IN ('DONE', 'FAILED', 'COMPARED'))
);
CREATE INDEX idx_stl_ocr_task_statement ON stl_ocr_task (statement_id);
CREATE INDEX idx_stl_ocr_task_list ON stl_ocr_task (create_time DESC, id DESC);
COMMENT ON TABLE stl_ocr_task IS '对账单识别';

-- 3. 管理后台 › 系统管理 加"识别服务"：填模型服务的地址、Key、模型名，试一下通不通，看最近的识别和用量。
--    只给超级管理员（admin_only，接口另用 @superAdmin 兜底）；放在"消息推送"后面
WITH dir AS (
    SELECT id FROM sys_menu WHERE parent_id = 0 AND path = '/system' AND deleted = false ORDER BY id LIMIT 1
)
INSERT INTO sys_menu (parent_id, name, type, path, component, perms, icon, sort, visible, admin_only)
SELECT dir.id, '识别服务', 2, 'ocr', 'system/ocr/index', 'system:ocr:edit', 'Camera', 10, true, true
FROM dir
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'system:ocr:edit' AND deleted = false);
