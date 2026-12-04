-- SKU 保留独立的行级改动记录，沿用受控审计查询、字段遮挡与事务上下文。
CREATE TRIGGER field_audit AFTER INSERT OR UPDATE OR DELETE ON sty_style_sku
    FOR EACH ROW EXECUTE FUNCTION scm_capture_field_diff();

-- 详情、待到料、采购到货报表（含分组汇总）都直接取同一个未入库数。
ALTER TABLE pur_order_item ADD COLUMN pending_qty NUMERIC GENERATED ALWAYS AS
    (greatest(0, qty - received_qty + returned_qty - offset_in_qty + offset_out_qty)) STORED;

-- 保留旧报工历史，将现有裁剪节点对齐到明细上登记的裁床数。
-- 一个裁床数都没登记过的单不动：节点上报过的件数是唯一的记录，清成 0 就丢了；下次报裁剪时按颜色尺码填，自然对齐。
UPDATE prd_node n SET done_qty = (SELECT sum(i.cut_qty) FROM prd_order_item i WHERE i.prd_order_id = n.prd_order_id)
WHERE n.node_code = 'CUT'
  AND EXISTS (SELECT 1 FROM prd_order_item i WHERE i.prd_order_id = n.prd_order_id AND i.cut_qty IS NOT NULL);

-- 别名按被选用的时间排；修改样衣备注、转换状态或调整颜色顺序不改变这个时间。
ALTER TABLE dev_sample_color ADD COLUMN name_used_at TIMESTAMPTZ NOT NULL DEFAULT now();
UPDATE dev_sample_color sc SET name_used_at = s.update_time
FROM dev_sample s WHERE s.id = sc.sample_id AND sc.name IS NOT NULL;
