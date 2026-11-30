-- V71：合同（甲方 11-27 答 Q22 二期一起做，RFC 020，PRD §6.11，数据库设计 §15）。
-- 模板是甲方自己的 Excel，占位符 {{乙方}} 这样写；采购单、外发加工单、成品采购单审核后生成，导出 Excel 线下签，签回件传回来归档。
-- 文件（模板、生成的 Excel）存上传目录，表里只存不带签名的地址；签回件挂 biz_attachment（CONTRACT / SIGNED）

-- 1. 模板
CREATE TABLE ctr_template (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind        VARCHAR(16)  NOT NULL,                 -- PURCHASE 采购合同 / PRODUCTION 加工合同（外发加工单、成品采购单共用）
    name        VARCHAR(100) NOT NULL,
    status      SMALLINT     NOT NULL DEFAULT 1,       -- 1 启用 0 停用：停用后生成合同时选不到
    remark      VARCHAR(255),
    create_by   BIGINT,
    create_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    update_by   BIGINT,
    update_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_ctr_template_kind CHECK (kind IN ('PURCHASE', 'PRODUCTION')),
    CONSTRAINT ck_ctr_template_status CHECK (status IN (0, 1))
);
CREATE UNIQUE INDEX uk_ctr_template_name ON ctr_template (kind, name);
COMMENT ON TABLE ctr_template IS '合同模板（RFC 020）';

-- 2. 模板版本：上传一次新文件出一个新版本，旧版本自动停用但留着
CREATE TABLE ctr_template_version (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    template_id  BIGINT       NOT NULL REFERENCES ctr_template (id),
    version_no   INT          NOT NULL,
    file_url     VARCHAR(255) NOT NULL,                -- 不带签名的 /files/...
    file_name    VARCHAR(255) NOT NULL,
    placeholders JSONB        NOT NULL,                -- 上传时解析出的占位符（快照）
    status       SMALLINT     NOT NULL DEFAULT 1,      -- 1 在用 0 停用（有了新版本）
    remark       VARCHAR(255),                         -- 这一版改了什么
    create_by    BIGINT,
    create_time  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_ctr_tpl_version_no CHECK (version_no >= 1),
    CONSTRAINT ck_ctr_tpl_version_status CHECK (status IN (0, 1))
);
CREATE UNIQUE INDEX uk_ctr_tpl_version ON ctr_template_version (template_id, version_no);
-- 一个模板同时只有一个在用的版本
CREATE UNIQUE INDEX uk_ctr_tpl_version_live ON ctr_template_version (template_id) WHERE status = 1;
CREATE INDEX idx_ctr_tpl_version_file ON ctr_template_version (file_url);   -- 上传文件清理任务按地址查有没有人用
COMMENT ON TABLE ctr_template_version IS '合同模板版本（RFC 020）';

-- 3. 合同
CREATE TABLE ctr_contract (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    no                  VARCHAR(32)   NOT NULL,                                  -- HT + yyyyMMdd + 4 位
    company_id          BIGINT        NOT NULL REFERENCES bas_company (id),      -- 甲方：源单的主体
    source_type         VARCHAR(32)   NOT NULL,                                  -- PURCHASE_ORDER / PRODUCTION_ORDER
    source_id           BIGINT        NOT NULL,                                  -- 源单 id，类型不固定，没有外键
    source_no           VARCHAR(32)   NOT NULL,
    supplier_id         BIGINT        NOT NULL REFERENCES sup_supplier (id),     -- 乙方
    template_version_id BIGINT        NOT NULL REFERENCES ctr_template_version (id),
    sign_date           DATE          NOT NULL,
    amount              NUMERIC(14,2) NOT NULL,
    file_url            VARCHAR(255)  NOT NULL,                                  -- 生成的 Excel，生成后不再变
    fill_values         JSONB         NOT NULL,                                  -- 每个占位符填的值和明细表（快照，预览用）
    missing             VARCHAR(500),                                            -- 取不到值、留空的占位符，顿号隔开
    status              VARCHAR(16)   NOT NULL DEFAULT 'WAIT_SIGN',
    signed_date         DATE,
    signed_by           BIGINT,
    void_reason         VARCHAR(500),
    void_by             BIGINT,
    void_time           TIMESTAMPTZ,
    version             INT           NOT NULL DEFAULT 0,
    create_by           BIGINT,                                                  -- 生成人
    create_time         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    update_by           BIGINT,
    update_time         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_ctr_contract_source CHECK (source_type IN ('PURCHASE_ORDER', 'PRODUCTION_ORDER')),
    CONSTRAINT ck_ctr_contract_status CHECK (status IN ('WAIT_SIGN', 'SIGNED', 'VOIDED')),
    CONSTRAINT ck_ctr_contract_signed CHECK (status <> 'SIGNED' OR signed_date IS NOT NULL),
    CONSTRAINT ck_ctr_contract_void CHECK (status <> 'VOIDED' OR void_reason IS NOT NULL)
);
CREATE UNIQUE INDEX uk_ctr_contract_no ON ctr_contract (no);
-- 一张单据同时只有一份有效合同（架构 §14.6）：两个人同时生成，后提交的报 1002
CREATE UNIQUE INDEX uk_ctr_contract_source ON ctr_contract (source_type, source_id) WHERE status <> 'VOIDED';
CREATE INDEX idx_ctr_contract_source_all ON ctr_contract (source_type, source_id);
CREATE INDEX idx_ctr_contract_supplier ON ctr_contract (supplier_id);
CREATE INDEX idx_ctr_contract_tpl ON ctr_contract (template_version_id);
CREATE INDEX idx_ctr_contract_company ON ctr_contract (company_id);
CREATE INDEX idx_ctr_contract_date ON ctr_contract (create_time DESC, id DESC);
CREATE INDEX idx_ctr_contract_file ON ctr_contract (file_url);
COMMENT ON TABLE ctr_contract IS '合同（RFC 020）';

-- 4. 菜单：资料 › 合同（供应商、款式之后，物料之前的空位）
WITH page AS (
    INSERT INTO sys_menu (parent_id, name, type, path, component, perms, icon, sort, visible, admin_only)
    SELECT d.id, '合同', 2, '/contracts', 'contract/contract/index', 'contract:contract:list', 'Tickets', 20, true, false
    FROM sys_menu d
    WHERE d.parent_id = 0 AND d.path = '/master' AND d.deleted = false
      AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'contract:contract:list' AND deleted = false)
    RETURNING id
)
INSERT INTO sys_menu (parent_id, name, type, perms, sort, admin_only)
SELECT page.id, b.name, 3, b.perms, b.sort, false
FROM page
JOIN (VALUES ('生成、签回、作废', 'contract:contract:edit', 1),
             ('管理模板', 'contract:template:edit', 2)) AS b(name, perms, sort) ON true;

-- 授权（RFC 020 §7）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id
FROM (VALUES ('contract:contract:list',  ARRAY['buyer', 'order_clerk', 'merchandiser', 'prod_manager', 'finance', 'manager']),
             ('contract:contract:edit',  ARRAY['buyer', 'order_clerk', 'merchandiser', 'prod_manager', 'manager']),
             ('contract:template:edit',  ARRAY['prod_manager', 'manager'])) AS g(perm, roles)
JOIN sys_menu m ON m.perms = g.perm AND m.deleted = false
JOIN sys_role r ON r.code = ANY(g.roles) AND r.deleted = false
ON CONFLICT DO NOTHING;

-- 上级（页面、"资料"目录）
WITH RECURSIVE up (role_id, menu_id) AS (
    SELECT rm.role_id, m.parent_id
    FROM sys_role_menu rm
    JOIN sys_menu m ON m.id = rm.menu_id AND m.perms LIKE 'contract:%' AND m.deleted = false
    WHERE m.parent_id <> 0
    UNION
    SELECT up.role_id, m.parent_id
    FROM up
    JOIN sys_menu m ON m.id = up.menu_id
    WHERE m.parent_id <> 0
)
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT role_id, menu_id FROM up
ON CONFLICT DO NOTHING;
