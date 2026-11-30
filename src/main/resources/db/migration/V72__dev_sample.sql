-- V72：研发打样精简版——样衣档案 + 转成款式（RFC 021，PRD §6.3；甲方 11-18 答 Q26 要精简、Q06 一个样衣能转几个款）。
-- 打样单、节点、评审等面谈（docs/二期确认问题.md Q26 的 7 问）以后再加表，挂 dev_sample.id；数据库设计 §16 原来的那几张不建。
-- 图片挂 biz_attachment（SAMPLE / IMAGE）

-- 1. 样衣
CREATE TABLE dev_sample (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code              VARCHAR(32)   NOT NULL,            -- YY + yyMM + 4 位，按月流水；只在插入时写
    name              VARCHAR(100)  NOT NULL,
    brand             VARCHAR(64)   NOT NULL,            -- 字典 brand
    category_id       BIGINT        NOT NULL REFERENCES bas_category (id),  -- 品类，选启用的叶子
    year              SMALLINT      NOT NULL,
    season            VARCHAR(64)   NOT NULL,            -- 字典 season
    wave              VARCHAR(64),                       -- 字典 wave
    designer_id       BIGINT        REFERENCES sys_user (id),
    pattern_maker_id  BIGINT        REFERENCES sys_user (id),
    source            VARCHAR(64)   NOT NULL,            -- 字典 style_source
    size_group_id     BIGINT        REFERENCES bas_size_group (id),  -- 研发阶段选填，转款时带过去
    sample_factory_id BIGINT        REFERENCES sup_supplier (id),    -- 打样工厂，待准入的也能选；转款时带成默认加工厂
    fabric_desc       VARCHAR(255),                      -- 面料说明，还没建物料档案的面料也能记
    sample_date       DATE,                              -- 打样日期
    status            VARCHAR(16)   NOT NULL DEFAULT 'DEVELOPING',  -- DEVELOPING 开发中 / CONVERTED 已转款 / ELIMINATED 已淘汰；动作改
    eliminate_reason  VARCHAR(255),                      -- 淘汰原因；恢复时清掉
    remark            VARCHAR(500),
    version           INT           NOT NULL DEFAULT 0,  -- 乐观锁：改、淘汰、恢复带上
    create_by         BIGINT,
    create_time       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    update_by         BIGINT,
    update_time       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_dev_sample_status CHECK (status IN ('DEVELOPING', 'CONVERTED', 'ELIMINATED')),
    CONSTRAINT ck_dev_sample_eliminate CHECK (status <> 'ELIMINATED' OR eliminate_reason IS NOT NULL)
);
CREATE UNIQUE INDEX uk_dev_sample_code ON dev_sample (code);
CREATE INDEX idx_dev_sample_category ON dev_sample (category_id);
CREATE INDEX idx_dev_sample_designer ON dev_sample (designer_id);
CREATE INDEX idx_dev_sample_pattern_maker ON dev_sample (pattern_maker_id);
CREATE INDEX idx_dev_sample_size_group ON dev_sample (size_group_id);
CREATE INDEX idx_dev_sample_factory ON dev_sample (sample_factory_id);
CREATE INDEX idx_dev_sample_list ON dev_sample (create_time DESC, id DESC);
COMMENT ON TABLE dev_sample IS '样衣';

-- 2. 样衣颜色：跟着样衣整组替换
CREATE TABLE dev_sample_color (
    sample_id BIGINT NOT NULL REFERENCES dev_sample (id),
    color_id  BIGINT NOT NULL REFERENCES bas_color (id),
    seq       INT    NOT NULL,
    PRIMARY KEY (sample_id, color_id)
);
CREATE INDEX idx_dev_sample_color_color ON dev_sample_color (color_id);
COMMENT ON TABLE dev_sample_color IS '样衣颜色';

-- 3. 样衣转出的款式：一个样衣能转几个款（Q06），一个款只来自一个样衣。
--    外键让转出来的款式删不掉（PRD §6.3.3），转过款的样衣也删不掉（只能淘汰）
CREATE TABLE dev_sample_style (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sample_id   BIGINT      NOT NULL REFERENCES dev_sample (id),
    style_id    BIGINT      NOT NULL REFERENCES sty_style (id),
    create_by   BIGINT,
    create_time TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uk_dev_sample_style ON dev_sample_style (style_id);
CREATE INDEX idx_dev_sample_style_sample ON dev_sample_style (sample_id);
COMMENT ON TABLE dev_sample_style IS '样衣转款记录';

-- 4. 菜单：开发 › 样衣（款式前面：先有样衣再转款）
WITH page AS (
    INSERT INTO sys_menu (parent_id, name, type, path, component, perms, icon, sort, visible, admin_only)
    SELECT d.id, '样衣', 2, '/samples', 'dev/sample/index', 'dev:sample:list', 'Scissor', 20, true, false
    FROM sys_menu d
    WHERE d.parent_id = 0 AND d.path = '/dev' AND d.deleted = false
      AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'dev:sample:list' AND deleted = false)
    RETURNING id
)
INSERT INTO sys_menu (parent_id, name, type, perms, sort, admin_only)
SELECT page.id, b.name, 3, b.perms, b.sort, false
FROM page
JOIN (VALUES ('新建、改、淘汰', 'dev:sample:edit', 1),
             ('转成款式', 'dev:sample:convert', 2)) AS b(name, perms, sort) ON true;

-- 授权（RFC 021 §6）：开发、开发主管管样衣；业务主管、生产经理、管理层看
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id
FROM (VALUES ('dev:sample:list',    ARRAY['dev', 'dev_lead', 'sales_lead', 'prod_manager', 'manager']),
             ('dev:sample:edit',    ARRAY['dev', 'dev_lead']),
             ('dev:sample:convert', ARRAY['dev', 'dev_lead'])) AS g(perm, roles)
JOIN sys_menu m ON m.perms = g.perm AND m.deleted = false
JOIN sys_role r ON r.code = ANY(g.roles) AND r.deleted = false
ON CONFLICT DO NOTHING;

-- 上级（页面、"开发"目录）
WITH RECURSIVE up (role_id, menu_id) AS (
    SELECT rm.role_id, m.parent_id
    FROM sys_role_menu rm
    JOIN sys_menu m ON m.id = rm.menu_id AND m.perms LIKE 'dev:sample:%' AND m.deleted = false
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
