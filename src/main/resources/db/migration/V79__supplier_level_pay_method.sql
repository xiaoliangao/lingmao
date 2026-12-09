-- 12-09 用户：供应商等级是 A / B / C / N（领猫里就是 N、A、B、C 级）；结算方式里不该有"银行转账"，那是付款方式（还有线上支付这种）。
-- 结算方式管什么时候付（月结、现结、货到付款、预付，账期另记），付款方式管怎么付（银行转账、线上支付、现金、承兑）。
-- 等级只改程序里的取值（A / B / C / N），列不用动：库里没有 D。

-- 1. 字典：付款方式。不是内置项，管理员在字典里能增删改
INSERT INTO sys_dict_type (code, name, remark)
VALUES ('pay_method', '付款方式', '怎么付钱；什么时候付是结算方式（settle_method）')
ON CONFLICT (code) WHERE deleted = false DO NOTHING;

INSERT INTO sys_dict_data (type_code, label, value, sort)
VALUES ('pay_method', '银行转账', 'TRANSFER',   1),
       ('pay_method', '线上支付', 'ONLINE',     2),
       ('pay_method', '现金',     'CASH',       3),
       ('pay_method', '承兑',     'ACCEPTANCE', 4)
ON CONFLICT (type_code, value) WHERE deleted = false DO NOTHING;

-- 2. 结算方式：银行转账、承兑挪去付款方式，这边停用不删（旧的采购单、生产单上存着，显示时还要翻成文字，
--    原来就是这个值的照样能原样保存）；加"现结"（PRD §6.11 合同占位符那节写的"月结、现结、货到付款"）
UPDATE sys_dict_data SET status = 0, update_time = now()
WHERE type_code = 'settle_method' AND value IN ('TRANSFER', 'ACCEPTANCE') AND deleted = false;

INSERT INTO sys_dict_data (type_code, label, value, sort)
VALUES ('settle_method', '现结', 'SPOT', 6)
ON CONFLICT (type_code, value) WHERE deleted = false DO NOTHING;

-- 3. 供应商：付款方式，和结算方式一样是关键字段（★，合作中的改了要审批，RFC 004 §4）
ALTER TABLE sup_supplier ADD COLUMN pay_method VARCHAR(64);
COMMENT ON COLUMN sup_supplier.pay_method IS '付款方式，字典 pay_method；关键字段，改了要审批';

-- 4. 已有供应商的结算方式填的是银行转账、承兑的（领猫导出来就是这么填的），挪到付款方式，结算方式空出来再补
UPDATE sup_supplier SET pay_method = settle_method, settle_method = NULL, update_time = now()
WHERE settle_method IN ('TRANSFER', 'ACCEPTANCE');
