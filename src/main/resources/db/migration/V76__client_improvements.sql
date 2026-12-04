-- RFC 023：只改系统预置角色的原名，测试单据保留原字典值。
UPDATE sys_role SET name = '商品' WHERE code = 'sales' AND name = '业务' AND NOT deleted;
UPDATE sys_role SET name = '商品主管' WHERE code = 'sales_lead' AND name = '业务主管' AND NOT deleted;

UPDATE sys_dict_data d SET label = v.label
FROM (VALUES ('style_source', 'OWN', '自营'), ('process_mode', 'FULL', '经销'),
             ('process_mode', 'CMT', '加工')) v(type_code, value, label)
WHERE (d.type_code, d.value) = (v.type_code, v.value) AND NOT deleted;
UPDATE sys_dict_data SET status = 0
WHERE NOT deleted AND (type_code, value) IN (('style_source', 'SELECTED'), ('style_source', 'MODIFIED'),
    ('order_type', 'STOCK'), ('order_type', 'REPLENISH'), ('order_type', 'REPEAT'), ('process_mode', 'HALF'));
INSERT INTO sys_dict_data(type_code, value, label, sort, builtin)
VALUES ('style_source', 'SUPPLIED', '外供', 2, false), ('style_source', 'DROPSHIP', '一件代发', 3, false),
       ('order_type', 'FIRST', '首单', 1, false), ('order_type', 'REORDER', '返单', 2, true)
ON CONFLICT (type_code, value) WHERE deleted = false
DO UPDATE SET label = excluded.label, sort = excluded.sort, builtin = excluded.builtin, status = 1;
UPDATE sys_dict_type SET remark = '经销排成成品采购单，加工排成外发加工单'
WHERE code = 'process_mode' AND NOT deleted;

ALTER TABLE sty_style_sku
    ADD COLUMN list_price NUMERIC(14,2), ADD COLUMN cost_price NUMERIC(14,2),
    ADD COLUMN agent_price NUMERIC(14,2), ADD COLUMN bare_price NUMERIC(14,2),
    ADD COLUMN base_sale_price NUMERIC(14,2), ADD COLUMN guide_price NUMERIC(14,2);
UPDATE sty_style_sku k SET tag_price = COALESCE(k.tag_price, s.tag_price), cost_price = s.ref_cost
FROM sty_style s WHERE s.id = k.style_id;
UPDATE sty_style s SET tag_price = (SELECT min(k.tag_price) FROM sty_style_sku k
                                     WHERE k.style_id = s.id AND k.status = 1);

ALTER TABLE dev_sample_color ADD COLUMN name VARCHAR(50);
ALTER TABLE prd_node_report ADD COLUMN cut_items JSONB;

CREATE TABLE tp_ocr_task (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    pack_id BIGINT NOT NULL REFERENCES tp_tech_pack(id),
    files JSONB NOT NULL,
    pages INT NOT NULL,
    model VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('DONE', 'FAILED', 'CONFIRMED')),
    result JSONB,
    confirmed JSONB,
    edited_cells INT,
    error VARCHAR(500),
    input_tokens INT,
    output_tokens INT,
    duration_ms INT,
    create_by BIGINT,
    create_time TIMESTAMPTZ NOT NULL DEFAULT now(),
    confirm_time TIMESTAMPTZ
);
COMMENT ON TABLE tp_ocr_task IS 'BOM 表识别';
CREATE INDEX idx_tp_ocr_task_pack ON tp_ocr_task(pack_id);
CREATE INDEX idx_tp_ocr_task_list ON tp_ocr_task(create_time DESC, id DESC);

WITH page AS (
    INSERT INTO sys_menu(parent_id, name, type, path, component, perms, icon, sort, visible, admin_only)
    SELECT id, '采购到货', 2, '/purchase-arrival', 'report/arrival/index', 'report:arrival:list', 'Van', 60, true, false
    FROM sys_menu WHERE parent_id = 0 AND path = '/report' AND NOT deleted
    RETURNING id, parent_id
)
INSERT INTO sys_role_menu(role_id, menu_id)
SELECT rm.role_id, granted.id
FROM sys_role_menu rm JOIN sys_menu m ON m.id = rm.menu_id
JOIN sys_role r ON r.id = rm.role_id AND NOT r.deleted
CROSS JOIN page CROSS JOIN LATERAL (VALUES (page.id), (page.parent_id)) granted(id)
WHERE m.perms = 'purchase:order:list' AND NOT m.deleted
  AND r.code IN ('dev', 'dev_lead', 'sales', 'sales_lead', 'merchandiser', 'buyer', 'warehouse',
                 'finance', 'manager', 'prod_manager', 'order_clerk', 'stock_auditor')
ON CONFLICT DO NOTHING;
