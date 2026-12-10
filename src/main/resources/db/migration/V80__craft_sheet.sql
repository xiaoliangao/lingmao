-- V80：工艺单（RFC 033，用户 12-10 定）。上传甲方现有的工艺单 Excel 认出尺寸表和工艺说明，在页面上改，按原来的模板导出 Excel、PDF。
-- 尺寸表、工艺说明跟着资料包的版本走：草稿能改，生效以后只读，修订、复制成新款带过去。公司标准（各段标准文字）全公司一份。
-- 这几张表现在没有数据；试用环境、测试服务器上已有的资料包没有尺寸表，页面上就是空的，不用补数据。

-- 1. 尺寸表：一行一个部位。部位存名字（不建部位表，RFC 033 §4.4）；公差上下可以不一样（+1 / -0.5），都存正数，没写两个都是空
CREATE TABLE tp_size_chart_row (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tech_pack_id   BIGINT        NOT NULL REFERENCES tp_tech_pack (id),
    seq            INT           NOT NULL,
    part_name      VARCHAR(32)   NOT NULL,
    tol_plus       NUMERIC(6, 2),
    tol_minus      NUMERIC(6, 2),
    measure_method VARCHAR(100),
    CONSTRAINT ck_tp_size_row_tol CHECK ((tol_plus IS NULL) = (tol_minus IS NULL)
        AND (tol_plus IS NULL OR (tol_plus >= 0 AND tol_minus >= 0)))
);
CREATE UNIQUE INDEX uk_tp_size_row_part ON tp_size_chart_row (tech_pack_id, part_name);
CREATE INDEX idx_tp_size_row_part ON tp_size_chart_row (part_name);
COMMENT ON TABLE tp_size_chart_row IS '资料包尺寸表的部位';
COMMENT ON COLUMN tp_size_chart_row.part_name IS '部位，名字照上传的工艺单（去掉首尾空白、全角括号改半角、末尾的(cm)）';
COMMENT ON COLUMN tp_size_chart_row.tol_plus IS '公差往上多少，cm；空 = 没写';
COMMENT ON COLUMN tp_size_chart_row.tol_minus IS '公差往下多少（存正数），cm；空 = 没写';

-- 2. 尺寸表的格子：没填就没有这一行。外键不级联（SchemaConventionsIT）：删部位前先删它的格子
CREATE TABLE tp_size_chart_value (
    row_id       BIGINT       NOT NULL REFERENCES tp_size_chart_row (id),
    size_code    VARCHAR(16)  NOT NULL,
    value        NUMERIC(8, 2),
    na           BOOLEAN      NOT NULL DEFAULT false,
    split_before BOOLEAN      NOT NULL DEFAULT false,
    PRIMARY KEY (row_id, size_code),
    CONSTRAINT ck_tp_size_value CHECK ((na AND value IS NULL) OR (NOT na AND value > 0 AND value < 1000))
);
COMMENT ON TABLE tp_size_chart_value IS '资料包尺寸表的格子';
COMMENT ON COLUMN tp_size_chart_value.value IS '尺寸，cm，两位小数';
COMMENT ON COLUMN tp_size_chart_value.na IS '写的是"/"：这个码没有这个部位';
COMMENT ON COLUMN tp_size_chart_value.split_before IS '页面上"拆开"过：和尺码组里前一个码数一样也不合成一格（RFC 033 §3.5）';

-- 3. 工艺说明：草稿里只存本款填的、本款改过的段；生效时把用公司标准的各段也存进来（is_standard = true），以后标准再改，生效过的版本不变
CREATE TABLE tp_craft_text (
    tech_pack_id BIGINT       NOT NULL REFERENCES tp_tech_pack (id),
    section      VARCHAR(32)  NOT NULL,
    content      TEXT         NOT NULL,
    is_standard  BOOLEAN      NOT NULL DEFAULT false,
    PRIMARY KEY (tech_pack_id, section),
    CONSTRAINT ck_tp_craft_text_section CHECK (section IN ('CUT', 'SEW', 'DETAIL', 'QUALITY', 'BUTTON', 'PRESS', 'LABEL',
                                                           'LABEL_POS', 'HEAT_LABEL', 'PACK_NOTE', 'NOTE'))
);
COMMENT ON TABLE tp_craft_text IS '资料包工艺说明的段落';
COMMENT ON COLUMN tp_craft_text.section IS 'CUT 裁剪要求 / SEW 缝制要求 / DETAIL 部位工艺细则 / QUALITY 做工品质 / BUTTON 锁钉要求 / PRESS 整烫说明 / LABEL 缝制唛 / LABEL_POS 洗唛位置 / HEAT_LABEL 烫标 / PACK_NOTE 包装说明 / NOTE 注意';
COMMENT ON COLUMN tp_craft_text.is_standard IS '生效时存下的公司标准文字；false = 本款填的、本款改过的';

-- 4. 资料包上：包装方式（V39 删过同名列，这里重新加）、生效时用的公司标准是哪天改的
ALTER TABLE tp_tech_pack ADD COLUMN packing_mode VARCHAR(64);
ALTER TABLE tp_tech_pack ADD COLUMN craft_standard_time TIMESTAMPTZ;
COMMENT ON COLUMN tp_tech_pack.packing_mode IS '包装方式，字典 packing_mode';
COMMENT ON COLUMN tp_tech_pack.craft_standard_time IS '生效时用的工艺单公司标准最后改的时间；草稿、没设过公司标准、V80 以前生效的是空';

-- 5. 公司标准：各段的标准文字，一段一行（部位工艺细则、洗唛位置、包装说明没有标准）。改的人和 create_by 一样不加外键
CREATE TABLE tp_craft_standard (
    section     VARCHAR(32)  PRIMARY KEY,
    content     TEXT         NOT NULL,
    update_by   BIGINT,
    update_time TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_tp_craft_standard_section CHECK (section IN ('CUT', 'SEW', 'QUALITY', 'BUTTON', 'PRESS', 'LABEL',
                                                               'HEAT_LABEL', 'NOTE'))
);
COMMENT ON TABLE tp_craft_standard IS '工艺单的公司标准文字';

-- 6. 字典：包装方式（V39 停用过，值重新编；管理员能加）
INSERT INTO sys_dict_type (code, name, remark)
VALUES ('packing_mode', '包装方式', '工艺单的包装方式（RFC 033 §2）')
ON CONFLICT (code) WHERE deleted = false DO NOTHING;

INSERT INTO sys_dict_data (type_code, label, value, sort)
VALUES ('packing_mode', '平铺', 'FLAT', 1),
       ('packing_mode', '挂装', 'HANGING', 2)
ON CONFLICT (type_code, value) WHERE deleted = false DO NOTHING;

-- 7. 系统设置：工艺单标题格式。{yy} 款式年份后两位，{season} 季节的名字
INSERT INTO sys_config (config_key, config_value, remark)
VALUES ('craft.title_format', '"{yy}{season}工艺单"'::jsonb, '工艺单导出的标题格式：{yy} 款式年份后两位、{season} 季节（RFC 033 §6）')
ON CONFLICT (config_key) DO NOTHING;

-- 8. 附件分组：资料包的工艺图 CRAFT_IMAGE；公司标准的 logo、两份参考文件挂 CRAFT_STANDARD（doc_id 固定 0）
COMMENT ON COLUMN biz_attachment.category IS '分组：IMAGE 图片 / FILE 文件；款式设计附件 DESIGN；资料包 CRAFT_SHEET 导入的工艺单 / PATTERN 纸样和其他 / BOM_SOURCE 导入的 BOM 表 / CRAFT_IMAGE 工艺图；工艺单公司标准 LOGO / REF_MEASURE 测量方法 / REF_NEEDLE 用针与针距';

-- 9. 按钮权限：改工艺单公司标准，挂在"资料包"下面、跟着"填物料清单生产的行"排。看谁都能看（有资料包的查看就行）
INSERT INTO sys_menu (parent_id, name, type, perms, sort, admin_only)
SELECT e.parent_id, '改工艺单公司标准', 3, 'techpack:craft:standard', 8, false
FROM sys_menu e
WHERE e.perms = 'techpack:pack:edit' AND e.deleted = false
  AND NOT EXISTS (SELECT 1 FROM sys_menu x WHERE x.perms = 'techpack:craft:standard' AND x.deleted = false);

-- 10. 授权：开发、开发主管、管理层（RFC 033 §6）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id
FROM sys_role r
JOIN sys_menu m ON m.perms = 'techpack:craft:standard' AND m.deleted = false
WHERE r.code IN ('dev', 'dev_lead', 'manager') AND r.deleted = false
ON CONFLICT DO NOTHING;
