package com.lingmao.scm;

import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.exception.GlobalExceptionHandler;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.dto.MenuVO;
import com.lingmao.scm.module.system.entity.RoleDataScope;
import com.lingmao.scm.module.system.service.PermissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 迁移完的库结构守不守约定（数据库设计 §1、架构 §6）。查的是 pg_catalog，以后每批的新表自动受检查，不用改这个测试：
 * <ul>
 *   <li>每张表有表注释：外键拦住删除时，1005"已被××引用"拿它当中文名；</li>
 *   <li>外键不级联：删除、改主键都是 RESTRICT 或 NO ACTION，"用过的只能停用"靠它；</li>
 *   <li>外键列是某个索引的第一列：删被引用的一方时数据库要按它查，没有索引就是全表扫；</li>
 *   <li>叫 xxx_id 的列都有外键（"一个都不能省"），例外在 {@link #NO_FK} 里一条一条写理由；</li>
 *   <li>逻辑删除只有 sys_ 表；数量、金额不用浮点。</li>
 * </ul>
 * 后半是第 2 批迁移（V10–V16）的预置数据：内置字典项、八个角色模板的数据范围和授权；删被引用的主数据报 23503。
 * <p>
 * 别的 IT 临时建、测完删的表以 it_ 开头（GlobalExceptionHandlerIT、StatusCasIT），不算库结构。
 * 这里建的数据用随机编码，测完按 id 删掉
 */
@IntegrationTest
class SchemaConventionsIT {

    /** 叫 xxx_id、却没有外键的列，每一条都要有理由。以后加的"类型 + id"列、物权 owner_id（自有存 0）照这样加进来 */
    private static final Map<String, String> NO_FK = Map.ofEntries(
            Map.entry("sys_menu.parent_id", "V4 的写法：顶层是 0，0 加不了外键（数据库设计 §3.4）"),
            Map.entry("sys_user_role.user_id", "V5 的关联表没加外键，补外键要先清孤儿数据，不补（数据库设计 §3.6）"),
            Map.entry("sys_user_role.role_id", "同上"),
            Map.entry("sys_role_menu.role_id", "同上"),
            Map.entry("sys_role_menu.menu_id", "同上"),
            Map.entry("sys_oper_log.user_id", "操作日志只插不删，人删了日志照样留着"),
            Map.entry("sys_data_log.row_id", "字段审计 table_name + row_id 指向多种业务表，原行删除后仍保留"),
            Map.entry("sys_data_log.root_id", "根单据 root_table + root_id 是多态审计定位，不受业务行删除影响"),
            Map.entry("sys_data_log.previous_row_id", "删除重建明细的旧行身份，旧行已不存在而审计必须保留"),
            Map.entry("sys_data_log.actor_user_id", "不可变审计的历史操作人，账号删除不能删除或改写记录"),
            Map.entry("sys_data_log.transaction_id", "PostgreSQL 事务编号，不是业务表外键"),
            Map.entry("biz_doc_log.doc_id", "类型 + id 指向各种单据，加不了外键（数据库设计 §1.4）"),
            Map.entry("biz_doc_log.operator_id", "审计人，和 create_by 一样不加外键"),
            Map.entry("biz_attachment.doc_id", "类型 + id"),
            Map.entry("prc_price.source_id", "类型 + id：来源单据"),
            Map.entry("biz_doc_notice.doc_id", "类型 + id：收到提醒的单据"),
            Map.entry("biz_doc_notice.source_id", "类型 + id：引起它的单据"),
            Map.entry("biz_doc_notice.owner_id", "插入时抄下游单据的负责人，同审计人不加外键"),
            Map.entry("biz_approval_step.doc_id", "类型 + id：三种单据"),
            Map.entry("biz_approval_step.role_id", "提交时从规则抄的快照：角色删了，审过的记录照样留着"),
            Map.entry("biz_approval_step.user_id", "同上"),
            Map.entry("inv_doc.source_id", "类型 + id：采购单、生产单"),
            Map.entry("inv_doc_item.source_item_id", "源单明细，源单类型不固定"),
            Map.entry("stl_statement_item.source_id", "类型 + id：入库单、退货单、回货单、扣款（RFC 019 §5.1）"),
            Map.entry("stl_statement_item.source_item_id", "入库、退货的明细，源单类型不固定"),
            Map.entry("ctr_contract.source_id", "类型 + id：采购单或生产单（V71），没有效合同的部分唯一索引管一张单一份；单据反审核由 ContractReferrers 拦"),
            Map.entry("stl_deduction.source_id", "类型 + id：登记它的单据（质检记录，V68），质检记录用 deduction_id 外键指回来"),
            Map.entry("inv_doc_item.owner_id", "物权方：自有存 0，0 加不了外键（数据库设计 §1.5）"),
            Map.entry("inv_stock.owner_id", "同上"),
            Map.entry("inv_stock.location_id", "货位：0 = 不分货位，二期才有货位表（数据库设计 §13.3）"),
            Map.entry("inv_stock_log.owner_id", "物权方，同 inv_stock"),
            Map.entry("inv_stock_log.location_id", "货位，同 inv_stock"),
            Map.entry("inv_count_item.owner_id", "物权方，同 inv_stock"),
            Map.entry("mrp_calc_item.owner_id", "物权方，同 inv_stock：TRADE 关时都是自有 0"),
            Map.entry("pur_order_item.owner_id", "物权方，同 inv_stock"),
            Map.entry("fg_stock.location_id", "货位，同 inv_stock（RFC 008 §2：成品也先不分货位）"),
            Map.entry("fg_stock_log.location_id", "货位，同 inv_stock"));

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private GlobalExceptionHandler handler;

    @Autowired
    private PermissionService permissionService;

    /** 测试里插的行，测完倒着删：后插的引用先插的 */
    private final Deque<String> cleanUps = new ArrayDeque<>();

    @AfterEach
    void cleanUp() {
        while (!cleanUps.isEmpty()) {
            jdbc.update(cleanUps.pop());
        }
    }

    // ---------------- 约定 ----------------

    /** 规则：每张表都写了 COMMENT ON TABLE（已有的 sys_、biz_ 表也是） */
    @Test
    void everyTableHasComment() {
        assertThat(tables()).as("没查到表，查错库或 schema 了").hasSizeGreaterThan(25);

        List<String> missing = jdbc.queryForList("""
                SELECT c.relname FROM pg_class c
                WHERE c.relnamespace = current_schema()::regnamespace AND c.relkind IN ('r', 'p')
                  AND c.relname <> 'flyway_schema_history' AND c.relname NOT LIKE 'it\\_%'
                  AND coalesce(btrim(obj_description(c.oid, 'pg_class')), '') = ''
                ORDER BY 1
                """, String.class);

        assertThat(missing).as("没写表注释的表：1005 的提示会变成\"已被其他数据引用\"").isEmpty();
    }

    /** 规则：外键都不级联。CASCADE 会把引用它的数据一起删掉，SET NULL 会悄悄断开引用，"用过的只能停用"就不成立了 */
    @Test
    void foreignKeysNeverCascade() {
        assertThat(foreignKeyCount()).as("没查到外键").hasSizeGreaterThanOrEqualTo(30);

        List<String> cascading = jdbc.queryForList("""
                SELECT conrelid::regclass::text || ' ' || conname::text || '：删除 ' || confdeltype::text || '，改主键 ' || confupdtype::text
                FROM pg_constraint
                WHERE contype = 'f' AND connamespace = current_schema()::regnamespace
                  AND (confdeltype NOT IN ('a', 'r') OR confupdtype NOT IN ('a', 'r'))
                ORDER BY 1
                """, String.class);

        assertThat(cascading).as("动作不是 NO ACTION（a）、RESTRICT（r）的外键").isEmpty();
    }

    /**
     * 规则：每个外键的列是某个索引的前几列。部分索引只认 WHERE 列 IS NOT NULL 的
     * （uk_bas_warehouse_factory 这种：按 列 = ? 查时用得上），别的条件（WHERE status = 'PENDING'）删除时用不上
     */
    @Test
    void foreignKeyColumnsAreIndexed() {
        List<String> unindexed = jdbc.queryForList("""
                SELECT c.conrelid::regclass::text || '.' || a.attname
                FROM pg_constraint c
                JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
                WHERE c.contype = 'f' AND c.connamespace = current_schema()::regnamespace
                  AND NOT EXISTS (
                      SELECT 1 FROM pg_index i
                      WHERE i.indrelid = c.conrelid
                        AND cardinality(c.conkey) <= i.indnkeyatts
                        AND (SELECT array_agg(i.indkey[k] ORDER BY k)
                             FROM generate_series(0, cardinality(c.conkey) - 1) AS k) = c.conkey
                        AND (i.indpred IS NULL
                             OR pg_get_expr(i.indpred, i.indrelid) = '(' || quote_ident(a.attname) || ' IS NOT NULL)'))
                ORDER BY 1
                """, String.class);

        assertThat(unindexed).as("外键列不是任何索引的第一列").isEmpty();
    }

    /** 规则：外键一个都不能省。叫 xxx_id 的 BIGINT 列都要有外键，没有的必须写进 NO_FK 并说明理由 */
    @Test
    void idColumnsHaveForeignKeys() {
        List<String> withoutFk = jdbc.queryForList("""
                SELECT c.table_name::text || '.' || c.column_name::text
                FROM information_schema.columns c
                WHERE c.table_schema = current_schema() AND c.data_type = 'bigint' AND c.column_name LIKE '%\\_id'
                  AND c.table_name NOT LIKE 'it\\_%' AND c.table_name <> 'flyway_schema_history'
                  AND NOT EXISTS (
                      SELECT 1 FROM pg_constraint k
                      JOIN pg_attribute a ON a.attrelid = k.conrelid AND a.attnum = ANY (k.conkey)
                      WHERE k.contype = 'f' AND k.conrelid = format('%I', c.table_name::text)::regclass
                        AND a.attname::text = c.column_name::text)
                ORDER BY 1
                """, String.class);

        assertThat(withoutFk).as("没有外键的 xxx_id 列（真不要外键的，写进 NO_FK 说明理由）")
                .containsExactlyInAnyOrderElementsOf(NO_FK.keySet());
    }

    /** 规则：新业务表不用逻辑删除（架构 §6），只有 V1–V7 的 sys_ 表有 deleted；数量、单价、金额不用浮点（PRD §7.3） */
    @Test
    void noLogicalDeleteOutsideSys_noFloat() {
        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND column_name = 'deleted' AND table_name NOT LIKE 'sys\\_%'
                """, String.class)).as("sys_ 以外有 deleted 列的表").isEmpty();
        assertThat(jdbc.queryForList("""
                SELECT table_name || '.' || column_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND data_type IN ('real', 'double precision', 'money')
                """, String.class)).as("浮点列").isEmpty();
    }

    // ---------------- 第 2 批的预置数据 ----------------

    /**
     * 规则：数据库设计 §3.2 的字典类型都在；内置项正好是 PRD §6.1.7 规则 2 的那 11 个；
     * 品牌预置为空（甲方的名字不进公开仓库）；V39 去掉的三个字典不在了；物料类型带上了 Q40 的配件、工艺、鞋底，备料比 0（由生产评估后填，V37 撤回 V24 的 3）；款式大类 TS、FS、XZ（V37，Q28）、BH（V47），XZ 是鞋类、BH 是百货、别的是服装（V44、V47）；品类线三项内置（V44）；生产节点带默认天数
     */
    @Test
    void dictPresets() {
        assertThat(jdbc.queryForList("SELECT code FROM sys_dict_type WHERE deleted = false", String.class))
                .contains("style_class", "season", "wave", "style_tag", "brand", "series", "gender", "style_source",
                        "exec_standard", "safety_category", "color_family", "unit", "currency", "tax_rate",
                        "settle_method", "invoice_type", "material_type", "supplier_category", "order_type",
                        "process_mode", "prod_node", "issue_type", "bom_part", "cert_type", "stock_in_reason", "stock_out_reason", "qc_defect_type",
                        "packing_mode")
                // 工序分类、尺寸部位跟着工序、尺寸指示去掉了（V39，RFC 011）；包装方式 V80 随工艺单回来了（RFC 033）
                .doesNotContain("process_category", "size_point");
        assertThat(jdbc.queryForList("SELECT value || '=' || label FROM sys_dict_data WHERE type_code = 'packing_mode' AND deleted = false "
                + "ORDER BY sort", String.class)).containsExactly("FLAT=平铺", "HANGING=挂装");

        assertThat(jdbc.queryForList(
                "SELECT type_code || ':' || value FROM sys_dict_data WHERE builtin AND deleted = false", String.class))
                .containsExactlyInAnyOrder("style_source:CUSTOMER_SAMPLE", "material_type:FABRIC",
                        "material_type:LINING", "supplier_category:GARMENT", "supplier_category:PROCESSOR",
                        "order_type:CUSTOMER", "order_type:REORDER", "process_mode:FULL", "prod_node:CUT", "cert_type:LICENSE",
                        "stock_in_reason:OPENING", "currency:CNY", "unit:PIECE", "style_source:OWN",
                        "bom_owner:DEV", "bom_owner:PROD",    // V42 物料清单谁填（RFC 012 §3）
                        "product_line:APPAREL", "product_line:FOOTWEAR", "product_line:GENERAL");   // V44 品类线（RFC 013 §2）
        // V48（甲方 11-21）：主料和工艺开发填，辅料、标签吊牌、配件、包材生产填
        assertThat(jdbc.queryForList("SELECT value FROM sys_dict_data WHERE type_code = 'material_type' AND text_value = 'PROD' "
                + "AND deleted = false", String.class)).as("物料清单归生产填的物料类型")
                .containsExactlyInAnyOrder("TRIM", "PACKING", "LABEL", "ACCESSORY");
        assertThat(jdbc.queryForList("SELECT value || '=' || label FROM sys_dict_data WHERE type_code = 'bom_owner' AND deleted = false "
                + "ORDER BY sort", String.class)).containsExactly("DEV=开发", "PROD=生产");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM sys_dict_data WHERE type_code = 'brand'", Integer.class))
                .isZero();
        assertThat(jdbc.queryForList("""
                SELECT label || '=' || num_value::int FROM sys_dict_data
                WHERE type_code = 'material_type' AND deleted = false ORDER BY sort
                """, String.class))
                .containsExactly("面料=0", "里料=0", "辅料=0", "包材=0", "标签吊牌=0", "配件=0", "工艺=0", "鞋底=0");   // V37（Q18）
        assertThat(jdbc.queryForList("""
                SELECT value || '=' || label FROM sys_dict_data
                WHERE type_code = 'style_class' AND deleted = false ORDER BY sort
                """, String.class))
                .containsExactly("FS=非通勤裤", "TS=通勤裤", "XZ=鞋子", "BH=百货");   // V37（Q28）、V47
        assertThat(jdbc.queryForList("""
                SELECT value || '=' || text_value FROM sys_dict_data
                WHERE type_code = 'style_class' AND deleted = false ORDER BY sort
                """, String.class))
                .containsExactly("FS=APPAREL", "TS=APPAREL", "XZ=FOOTWEAR", "BH=GENERAL");   // V44 大类定品类线（RFC 013 §2）、V47
        assertThat(jdbc.queryForMap("""
                SELECT t.num_label, d.num_value::int AS days FROM sys_dict_type t
                JOIN sys_dict_data d ON d.type_code = t.code AND d.deleted = false
                WHERE t.code = 'prod_node' AND t.deleted = false AND d.value = 'CUT'
                """)).containsEntry("num_label", "默认天数").containsEntry("days", 4);
    }

    /** RFC 003 §13.2 的表：看 = list、export；改 = 看 + add、edit、remove、import */
    private static final Set<String> BASICS_VIEW = Set.of("basic:basics:list");
    private static final Set<String> BASICS_EDIT = Set.of("basic:basics:list", "basic:basics:add",
            "basic:basics:edit", "basic:basics:remove");
    private static final Set<String> MATERIAL_VIEW = Set.of("basic:material:list", "basic:material:export");
    private static final Set<String> MATERIAL_EDIT = union(MATERIAL_VIEW, Set.of("basic:material:add",
            "basic:material:edit", "basic:material:remove", "basic:material:import"));
    private static final Set<String> SUPPLIER_VIEW = Set.of("supplier:supplier:list", "supplier:supplier:export");
    private static final Set<String> SUPPLIER_EDIT = union(SUPPLIER_VIEW, Set.of("supplier:supplier:add",
            "supplier:supplier:edit", "supplier:supplier:remove", "supplier:supplier:import"));
    private static final Set<String> STYLE_VIEW = Set.of("style:style:list", "style:style:export");
    private static final Set<String> STYLE_EDIT = union(STYLE_VIEW, Set.of("style:style:add", "style:style:edit",
            "style:style:remove", "style:style:import"));
    private static final Set<String> PRICE_VIEW = Set.of("price:price:list");
    private static final Set<String> BANK = Set.of("supplier:supplier:bank");
    private static final Set<String> CONTACT = Set.of("supplier:supplier:contact");
    private static final Set<String> ORDER_PRICE = Set.of("order:price:query");
    private static final Set<String> PRODUCTION_PRICE = Set.of("production:price:query");

    /** 第 3、4 批（V17，docs/api 各模块的菜单一节）照 PRD §3.1：看 = list、export；改 = 看 + 新建、编辑、删除、提交、作废、导入 */
    private static final Set<String> PACK_VIEW = Set.of("techpack:pack:list");
    private static final Set<String> PACK_EDIT = union(PACK_VIEW, Set.of("techpack:pack:add", "techpack:pack:edit",
            "techpack:pack:remove", "techpack:pack:publish"));
    private static final Set<String> COST = Set.of("techpack:cost:query");
    /** RFC 012 §3（V42）：物料清单研发填面辅料、生产填耗材；生产跟单为此多了"编辑" */
    private static final Set<String> BOM_DEV = Set.of("techpack:bom:dev");
    private static final Set<String> BOM_PROD = Set.of("techpack:pack:edit", "techpack:bom:prod");
    /** V50（RFC 016 §1）：能看需求订单的都能看进度总览 */
    private static final Set<String> ORDER_VIEW = Set.of("order:order:list", "order:order:export", "order:progress:list");
    private static final Set<String> ORDER_EDIT = union(ORDER_VIEW, Set.of("order:order:add", "order:order:edit",
            "order:order:remove", "order:order:submit", "order:order:void", "order:order:import"));
    private static final Set<String> CHANGE_VIEW = Set.of("order:change:list");
    private static final Set<String> CHANGE_EDIT = union(CHANGE_VIEW, Set.of("order:change:add", "order:change:edit",
            "order:change:remove", "order:change:submit", "order:change:void"));
    private static final Set<String> PURCHASE_VIEW = Set.of("purchase:mrp:list", "purchase:order:list", "purchase:order:export");
    private static final Set<String> PURCHASE_EDIT = union(PURCHASE_VIEW, Set.of("purchase:mrp:add", "purchase:mrp:edit",
            "purchase:mrp:remove", "purchase:order:add", "purchase:order:edit", "purchase:order:remove",
            "purchase:order:submit", "purchase:order:void"));
    /** 用户 11-15 定：采购单、生产单的结案单独一个码，给经办的（采购、生产跟单）和管理层 */
    private static final Set<String> PURCHASE_CLOSE = Set.of("purchase:order:close");
    private static final Set<String> STOCK_VIEW = Set.of("inventory:doc:list", "inventory:doc:export",
            "inventory:stock:list", "inventory:stock:export");
    private static final Set<String> STOCK_EDIT = union(STOCK_VIEW, Set.of("inventory:doc:add", "inventory:doc:edit",
            "inventory:doc:remove", "inventory:doc:audit"));
    private static final Set<String> COUNT_VIEW = Set.of("inventory:count:list", "inventory:count:export");
    private static final Set<String> COUNT_EDIT = union(COUNT_VIEW, Set.of("inventory:count:add", "inventory:count:edit",
            "inventory:count:remove", "inventory:count:submit", "inventory:count:import"));
    private static final Set<String> PRODUCTION_VIEW = Set.of("production:order:list", "production:order:export",
            "production:board:list");
    private static final Set<String> PRODUCTION_EDIT = union(PRODUCTION_VIEW, Set.of("production:order:add",
            "production:order:edit", "production:order:remove", "production:order:submit", "production:order:void",
            "production:order:close", "production:node:edit", "production:issue:edit", "production:receipt:add",
            "production:receipt:void", "production:mobile:list"));
    // 二期成品（V46）的授权 V48 全收回了：甲方 11-21 答 Q44 成品库存以聚水潭为准，所以下面没有一个角色带 fg:

    private static final Map<String, Set<String>> ROLE_PERMS = new LinkedHashMap<>();

    static {
        // 每行前半是第 2 批（V16），后半是第 3、4 批（V17）
        // V48（甲方 11-21）：开发全员能看成本，和开发主管一样了
        ROLE_PERMS.put("dev", union(BASICS_EDIT, MATERIAL_EDIT, SUPPLIER_VIEW, STYLE_EDIT, PRICE_VIEW,
                PACK_EDIT, BOM_DEV, COST, ORDER_VIEW, CHANGE_VIEW, PRODUCTION_VIEW));
        ROLE_PERMS.put("dev_lead", union(BASICS_EDIT, MATERIAL_EDIT, SUPPLIER_VIEW, STYLE_EDIT, PRICE_VIEW,
                PACK_EDIT, BOM_DEV, COST, ORDER_VIEW, CHANGE_VIEW, PRODUCTION_VIEW));
        ROLE_PERMS.put("sales", union(BASICS_VIEW, MATERIAL_VIEW, SUPPLIER_VIEW, STYLE_VIEW, PRICE_VIEW,
                PACK_VIEW, ORDER_EDIT, CHANGE_EDIT, ORDER_PRICE, PURCHASE_VIEW, PRODUCTION_VIEW));
        // V48：生产跟单看供应商联系方式（找工厂），银行信息不给
        ROLE_PERMS.put("merchandiser", union(BASICS_VIEW, MATERIAL_VIEW, SUPPLIER_VIEW, CONTACT, STYLE_VIEW, PRICE_VIEW,
                Set.of("price:process:edit"),
                PACK_VIEW, BOM_PROD, ORDER_VIEW, CHANGE_EDIT, PURCHASE_VIEW, STOCK_VIEW, PRODUCTION_EDIT, PRODUCTION_PRICE));
        ROLE_PERMS.put("buyer", union(BASICS_VIEW, MATERIAL_EDIT, SUPPLIER_EDIT, BANK, CONTACT, STYLE_VIEW, PRICE_VIEW,
                Set.of("price:material:edit"),
                PACK_VIEW, COST, ORDER_VIEW, CHANGE_VIEW, PURCHASE_EDIT, PURCHASE_CLOSE, STOCK_VIEW, COUNT_VIEW,
                PRODUCTION_VIEW, PRODUCTION_PRICE));
        ROLE_PERMS.put("warehouse", union(BASICS_VIEW, MATERIAL_VIEW, SUPPLIER_VIEW, STYLE_VIEW,
                PACK_VIEW, PURCHASE_VIEW, STOCK_EDIT, COUNT_EDIT, PRODUCTION_VIEW));
        ROLE_PERMS.put("finance", union(BASICS_VIEW, MATERIAL_VIEW, SUPPLIER_VIEW, BANK, CONTACT, STYLE_VIEW, PRICE_VIEW,
                PACK_VIEW, COST, ORDER_VIEW, ORDER_PRICE, CHANGE_VIEW, PURCHASE_VIEW, STOCK_VIEW, COUNT_VIEW, PRODUCTION_VIEW, PRODUCTION_PRICE));
        ROLE_PERMS.put("manager", union(BASICS_VIEW, MATERIAL_VIEW, SUPPLIER_VIEW, Set.of("supplier:supplier:admit"),
                BANK, CONTACT, STYLE_VIEW, PRICE_VIEW, Set.of("price:material:edit", "price:process:edit"),
                PACK_VIEW, COST, ORDER_VIEW, Set.of("order:order:audit"), CHANGE_VIEW,
                Set.of("order:change:audit"), ORDER_PRICE, PURCHASE_VIEW, Set.of("purchase:order:audit"), PURCHASE_CLOSE, STOCK_VIEW,
                COUNT_VIEW, Set.of("inventory:count:audit"), PRODUCTION_VIEW,
                Set.of("production:order:audit", "production:order:close"), PRODUCTION_PRICE));
        // V43（RFC 013 §3，甲方 Q10）：生产经理 = 生产跟单 + 需求订单、变更、采购单、盘点单、生产单的审核，盘点单能看
        // V48：生产经理审单要看得到金额，加看订单销售价、看成本
        ROLE_PERMS.put("prod_manager", union(ROLE_PERMS.get("merchandiser"), COUNT_VIEW, Set.of("order:order:audit", "order:change:audit",
                "purchase:order:audit", "inventory:count:audit", "production:order:audit"), ORDER_PRICE, COST));
        // V48（甲方 11-21）：业务主管 = 业务，数据范围全部
        // V59（甲方 11-27 答 Q14）：业务主管审需求订单、订单变更；生产经理审供应商准入；仓管审盘点单
        ROLE_PERMS.put("sales_lead", union(ROLE_PERMS.get("sales"), Set.of("order:order:audit", "order:change:audit")));
        ROLE_PERMS.put("prod_manager", union(ROLE_PERMS.get("prod_manager"), Set.of("supplier:supplier:admit")));
        ROLE_PERMS.put("warehouse", union(ROLE_PERMS.get("warehouse"), Set.of("inventory:count:audit")));
        // V59：理单 = 生产跟单 + 采购（不看银行全号），加物料入库单、出库单的新建编辑删除，不审
        Set<String> clerk = new java.util.HashSet<>(union(ROLE_PERMS.get("merchandiser"), ROLE_PERMS.get("buyer"),
                Set.of("inventory:doc:add", "inventory:doc:edit", "inventory:doc:remove")));
        clerk.removeAll(BANK);
        ROLE_PERMS.put("order_clerk", Set.copyOf(clerk));
        // V59：物料单审核 = 看物料单、盘点单、库存，审物料单和盘点单（按人勾给甲方点名审核的人）
        ROLE_PERMS.put("stock_auditor", union(STOCK_VIEW, COUNT_VIEW, Set.of("inventory:doc:audit", "inventory:count:audit")));
        // V60：工厂料账（看、导出）给生产经理、生产跟单、仓管、管理层、财务、理单
        for (String code : List.of("prod_manager", "merchandiser", "warehouse", "manager", "finance", "order_clerk")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("production:ledger:list", "production:ledger:export")));
        }
        // V62：工厂产能，理单、生产跟单、生产经理登记，管理层看（甲方 11-27 答 Q60）
        for (String code : List.of("order_clerk", "merchandiser", "prod_manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("production:capacity:list", "production:capacity:edit")));
        }
        ROLE_PERMS.put("manager", union(ROLE_PERMS.get("manager"), Set.of("production:capacity:list")));
        // V63：报表和预警中心（RFC 019 §3）；V64：手机待办和预警中心给同样的岗位（RFC 019 §4）
        for (String code : List.of("dev", "dev_lead", "sales", "sales_lead", "merchandiser", "buyer", "warehouse", "finance", "manager", "prod_manager", "order_clerk")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:alert:list", "report:mobile:list")));
        }
        for (String code : List.of("manager", "prod_manager", "buyer", "merchandiser", "order_clerk", "finance")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:supplier:list")));
        }
        for (String code : List.of("manager", "prod_manager", "merchandiser", "order_clerk", "sales_lead")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:wip:list")));
        }
        for (String code : List.of("manager", "finance")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:margin:list")));
        }
        for (String code : List.of("manager", "prod_manager", "warehouse", "buyer", "order_clerk", "finance")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:stale:list")));
        }
        for (String code : List.of("manager", "prod_manager", "warehouse", "buyer", "order_clerk", "finance")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:stale:export")));
        }
        for (String code : List.of("manager", "prod_manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:stale:edit")));
        }
        // V65：供应商对账（RFC 019 §5），理单、财务、总经理对账，生产经理只看；
        // 跟单只有扣款登记（看、登记），V66 收回了对账单（上面有物料采购价）；采购（本人范围、只看）V66 都收回了
        for (String code : List.of("order_clerk", "finance", "manager", "prod_manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("settle:statement:list", "settle:deduction:list")));
        }
        ROLE_PERMS.put("merchandiser", union(ROLE_PERMS.get("merchandiser"), Set.of("settle:deduction:list")));
        for (String code : List.of("order_clerk", "finance", "manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("settle:statement:edit", "settle:statement:confirm", "settle:deduction:edit")));
        }
        ROLE_PERMS.put("merchandiser", union(ROLE_PERMS.get("merchandiser"), Set.of("settle:deduction:edit")));
        // V68：质检（RFC 019 §6），跟单、仓管、生产经理、理单、总经理验货，财务、采购只看
        for (String code : List.of("merchandiser", "warehouse", "prod_manager", "order_clerk", "manager", "finance", "buyer")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("quality:inspection:list")));
        }
        for (String code : List.of("merchandiser", "warehouse", "prod_manager", "order_clerk", "manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("quality:inspection:edit")));
        }
        // V71：合同（RFC 020 §7），采购、理单、跟单、生产经理、总经理生成，财务只看；模板归生产经理、总经理
        for (String code : List.of("buyer", "order_clerk", "merchandiser", "prod_manager", "finance", "manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("contract:contract:list")));
        }
        for (String code : List.of("buyer", "order_clerk", "merchandiser", "prod_manager", "manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("contract:contract:edit")));
        }
        for (String code : List.of("prod_manager", "manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("contract:template:edit")));
        }
        for (String code : List.of("sales", "sales_lead", "merchandiser", "buyer", "warehouse", "finance",
                "manager", "prod_manager", "order_clerk")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("report:arrival:list")));
        }
        // V72：样衣（RFC 021 §6），开发、开发主管管、转款；业务主管、生产经理、管理层看
        for (String code : List.of("dev", "dev_lead", "sales_lead", "prod_manager", "manager")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("dev:sample:list")));
        }
        for (String code : List.of("dev", "dev_lead")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("dev:sample:edit", "dev:sample:convert")));
        }
        // V80：改工艺单公司标准（RFC 033 §6）给开发、开发主管（管理层由 all_business 带上）
        for (String code : List.of("dev", "dev_lead")) {
            ROLE_PERMS.put(code, union(ROLE_PERMS.get(code), Set.of("techpack:craft:standard")));
        }
        // V78：管理层 all_business，拿全部启用的业务权限；成品目录停用，原授权记录不改。
        Set<String> allBusiness = ROLE_PERMS.values().stream().flatMap(Set::stream).collect(Collectors.toSet());
        ROLE_PERMS.put("manager", Set.copyOf(allBusiness));
    }

    /** 各角色的侧边栏：目录 → 下面看得到的页面（按 sort）。"价格档案""资料包"是 visible = false 的，不出现（"工艺标准" V39 去掉了） */
    private static final List<String> MASTER = List.of("供应商", "物料", "基础");
    /** V71 合同排在供应商后面，看合同的角色才有 */
    private static final List<String> MASTER_CTR = List.of("供应商", "合同", "物料", "基础");
    private static final List<String> ORDERS = List.of("需求订单", "变更", "进度总览");
    private static final List<String> SUPPLY_ALL = List.of("算料", "采购", "物料入库单", "物料出库单", "物料盘点单", "库存");
    private static final List<String> MAKE = List.of("外发加工单", "成品采购单", "看板");
    private static final List<String> MAKE_LEDGER = List.of("外发加工单", "成品采购单", "工厂料账", "看板");
    private static final List<String> MAKE_CAPACITY = List.of("外发加工单", "成品采购单", "工厂料账", "工厂产能", "看板");
    private static final List<String> MAKE_LEDGER_MOBILE = List.of("外发加工单", "成品采购单", "工厂料账", "工厂产能", "看板", "手机报工");
    /** V68 质检排在生产目录最后 */
    private static List<String> qc(List<String> make) {
        return java.util.stream.Stream.concat(make.stream(), java.util.stream.Stream.of("质检")).toList();
    }
    private static final Map<String, Map<String, List<String>>> ROLE_SIDEBARS = Map.ofEntries(
            Map.entry("dev", Map.of("开发", List.of("样衣", "款式", "核价"), "订单", ORDERS, "生产", MAKE, "资料", MASTER, "报表", List.of("预警中心", "手机待办"))),
            Map.entry("dev_lead", Map.of("开发", List.of("样衣", "款式", "核价"), "订单", ORDERS, "生产", MAKE, "资料", MASTER, "报表", List.of("预警中心", "手机待办"))),
            Map.entry("sales", Map.of("开发", List.of("款式"), "订单", ORDERS, "物料", List.of("算料", "采购"), "生产", MAKE, "资料", MASTER, "报表", List.of("预警中心", "手机待办", "采购到货"))),
            Map.entry("sales_lead", Map.of("开发", List.of("样衣", "款式"), "订单", ORDERS, "物料", List.of("算料", "采购"), "生产", MAKE, "资料", MASTER, "报表", List.of("预警中心", "在做件数", "手机待办", "采购到货"))),
            Map.entry("merchandiser", Map.of("开发", List.of("款式"), "订单", ORDERS,
                    "物料", List.of("算料", "采购", "物料入库单", "物料出库单", "库存"),
                    "生产", qc(MAKE_LEDGER_MOBILE), "资料", MASTER_CTR, "报表", List.of("预警中心", "供应商绩效", "在做件数", "手机待办", "采购到货"), "对账结算", List.of("扣款登记"))),
            Map.entry("buyer", Map.of("开发", List.of("款式", "核价"), "订单", ORDERS, "物料", SUPPLY_ALL, "生产", qc(MAKE), "资料", MASTER_CTR, "报表", List.of("预警中心", "供应商绩效", "呆滞料", "手机待办", "采购到货"))),
            Map.entry("warehouse", Map.of("开发", List.of("款式"), "物料", SUPPLY_ALL, "生产", qc(MAKE_LEDGER), "资料", MASTER, "报表", List.of("预警中心", "呆滞料", "手机待办", "采购到货"))),
            Map.entry("finance", Map.of("开发", List.of("款式", "核价"), "订单", ORDERS, "物料", SUPPLY_ALL, "生产", qc(MAKE_LEDGER), "资料", MASTER_CTR, "报表", List.of("预警中心", "供应商绩效", "订单毛利", "呆滞料", "手机待办", "采购到货"), "对账结算", List.of("供应商对账", "扣款登记"))),
            Map.entry("manager", Map.of("开发", List.of("样衣", "款式", "核价"), "订单", ORDERS, "物料", SUPPLY_ALL, "生产", qc(MAKE_LEDGER_MOBILE), "资料", MASTER_CTR, "报表", List.of("预警中心", "供应商绩效", "在做件数", "订单毛利", "呆滞料", "手机待办", "采购到货"), "对账结算", List.of("供应商对账", "扣款登记"))),
            Map.entry("prod_manager", Map.of("开发", List.of("样衣", "款式", "核价"), "订单", ORDERS, "物料", SUPPLY_ALL,
                    "生产", qc(MAKE_LEDGER_MOBILE), "资料", MASTER_CTR, "报表", List.of("预警中心", "供应商绩效", "在做件数", "呆滞料", "手机待办", "采购到货"), "对账结算", List.of("供应商对账", "扣款登记"))),
            Map.entry("order_clerk", Map.of("开发", List.of("款式", "核价"), "订单", ORDERS, "物料", SUPPLY_ALL,
                    "生产", qc(MAKE_LEDGER_MOBILE), "资料", MASTER_CTR, "报表", List.of("预警中心", "供应商绩效", "在做件数", "呆滞料", "手机待办", "采购到货"), "对账结算", List.of("供应商对账", "扣款登记"))),
            Map.entry("stock_auditor", Map.of("物料", List.of("物料入库单", "物料出库单", "物料盘点单", "库存"))));

    /** 数据范围照 PRD §3.2；开发、开发主管给"全部"（RFC 003 §13.2、§17 第 3 条） */
    private static final Map<String, RoleDataScope> ROLE_SCOPES = Map.ofEntries(
            Map.entry("dev", RoleDataScope.ALL), Map.entry("dev_lead", RoleDataScope.ALL), Map.entry("sales", RoleDataScope.SELF),
            Map.entry("merchandiser", RoleDataScope.SELF), Map.entry("buyer", RoleDataScope.SELF), Map.entry("warehouse", RoleDataScope.ALL),
            Map.entry("finance", RoleDataScope.ALL), Map.entry("manager", RoleDataScope.ALL), Map.entry("prod_manager", RoleDataScope.ALL),
            Map.entry("sales_lead", RoleDataScope.ALL), Map.entry("order_clerk", RoleDataScope.SELF), Map.entry("stock_auditor", RoleDataScope.SELF));

    /**
     * 规则：十二个角色模板都在，数据范围对；只给一个人这一个角色，他拿到的业务权限码正好是 PRD §3.1 那一行
     * （第 2 批 RFC 003 §13.2，第 3、4 批 V17），data:all 跟着数据范围走；侧边栏正好是 ROLE_SIDEBARS 那样（目录也授了才挂得上），
     * 管理层 V78 起拿全部启用的业务菜单（成品已停用），其他模板维持原授权；没有"价格档案""资料包"（visible = false，只为在角色页里勾），也没有管理后台的"审批规则"。走的是登录时真正用的 PermissionService
     */
    @Test
    void roleTemplates() {
        Map<String, RoleDataScope> scopes = jdbc.queryForList(
                        "SELECT code, data_scope FROM sys_role WHERE deleted = false AND code IN (" + inList(ROLE_PERMS.keySet()) + ")")
                .stream().collect(Collectors.toMap(row -> (String) row.get("code"),
                        row -> RoleDataScope.valueOf((String) row.get("data_scope"))));
        assertThat(scopes).isEqualTo(ROLE_SCOPES);

        long userId = insertId("INSERT INTO sys_user (username, password, nickname) VALUES (?, '不用登录', '测试')",
                "it_" + UUID.randomUUID().toString().substring(0, 8));
        cleanUps.push("DELETE FROM sys_user WHERE id = " + userId);
        cleanUps.push("DELETE FROM sys_user_role WHERE user_id = " + userId);

        for (Map.Entry<String, Set<String>> role : ROLE_PERMS.entrySet()) {
            jdbc.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
            jdbc.update("INSERT INTO sys_user_role (user_id, role_id) SELECT ?, id FROM sys_role WHERE code = ? AND deleted = false",
                    userId, role.getKey());

            Set<String> perms = permissionService.loadPermissions(userId);
            assertThat(perms.stream().filter(p -> p.matches("(basic|supplier|style|price|techpack|order|purchase|inventory|production|fg|biz|report|settle|quality|contract|dev):.*"))
                    .collect(Collectors.toSet()))
                    .as(role.getKey() + " 的权限码").isEqualTo(role.getValue());
            assertThat(perms.contains(RoleDataScope.ALL_AUTHORITY))
                    .as(role.getKey() + " 有没有 data:all").isEqualTo(ROLE_SCOPES.get(role.getKey()) == RoleDataScope.ALL);

            Map<String, List<String>> sidebar = permissionService.loadMenuTree(userId).stream()
                    .collect(Collectors.toMap(MenuVO::name, dir -> dir.children().stream().map(MenuVO::name).toList()));
            assertThat(sidebar).as(role.getKey() + " 的侧边栏").isEqualTo(ROLE_SIDEBARS.get(role.getKey()));
        }
    }

    /** 规则：删一个被引用的主数据，外键拦住（23503），翻成 1005，提示里是引用方的表注释 */
    @Test
    void deleteReferencedColor_blockedByForeignKey() {
        long colorId = color();
        long skuId = materialSku(colorId);

        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> jdbc.update("DELETE FROM bas_color WHERE id = ?", colorId));

        assertThat(sqlState(e)).isEqualTo("23503");
        R<Void> r = handler.handleDataIntegrity(e, new MockHttpServletRequest("DELETE", "/api/colors/" + colorId));
        assertThat(r.getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);
        assertThat(r.getMsg()).isEqualTo("已被物料 SKU引用，不能删除，只能停用");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bas_material_sku WHERE id = ?", Integer.class, skuId)).isOne();
    }

    /**
     * 规则：几个 Java 之外再兜一层的约束。迁移合进 main 以后一个字都不能改，这里先在真库上试一遍：
     * 同一物料同色同规格只有一个 SKU（颜色、规格都为空也算重复）；工厂仓有且只有它绑工厂；
     * 价格的类型和必填列对得上；设计师编号全表唯一，删了的人的也占着
     */
    @Test
    void batch2Constraints() {
        long skuId = materialSku(null);
        long materialId = jdbc.queryForObject("SELECT material_id FROM bas_material_sku WHERE id = ?", Long.class, skuId);
        assertThat(sqlState(catchThrowableOfType(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO bas_material_sku (material_id, code) VALUES (?, ?)", materialId, "IT-" + random(8)))))
                .as("同一物料第二个不带颜色、规格的 SKU").isEqualTo("23505");

        assertThat(sqlState(catchThrowableOfType(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO bas_warehouse (code, name, type) VALUES (?, '测试', 'FACTORY')", "IT" + random(8)))))
                .as("没绑工厂的工厂仓").isEqualTo("23514");
        long supplierId = insertId("INSERT INTO sup_supplier (code, name, short_name) VALUES (?, '测试供应商', '测试')",
                "IT" + random(8));
        cleanUps.push("DELETE FROM sup_supplier WHERE id = " + supplierId);
        assertThat(sqlState(catchThrowableOfType(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO bas_warehouse (code, name, type, factory_id) VALUES (?, '测试', 'MATERIAL', ?)",
                "IT" + random(8), supplierId))))
                .as("绑了工厂的物料仓").isEqualTo("23514");

        assertThat(sqlState(catchThrowableOfType(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO prc_price (type, supplier_id, material_id, process_mode, price, unit, tax_pct, effective_date)
                VALUES ('PROCESS', ?, ?, 'CMT', 1, 'PIECE', 13, CURRENT_DATE)
                """, supplierId, materialId))))
                .as("加工价带了物料、没带款式").isEqualTo("23514");
        long priceId = insertId("""
                INSERT INTO prc_price (type, supplier_id, material_id, material_sku_id, price, unit, tax_pct, effective_date)
                VALUES ('MATERIAL', ?, ?, ?, 18.5, 'METER', 13, CURRENT_DATE)
                """, supplierId, materialId, skuId);
        cleanUps.push("DELETE FROM prc_price WHERE id = " + priceId);

        DesignerFixture left = deletedDesigner();
        String designerNo = left.number();
        cleanUps.push("DELETE FROM sys_user WHERE id = " + left.id());
        assertThat(sqlState(catchThrowableOfType(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO sys_user (username, password, nickname, designer_no) VALUES (?, 'x', '新来的', ?)",
                "it_" + random(8), designerNo))))
                .as("离职的人的设计师编号").isEqualTo("23505");
    }

    // ---------------- 造数据 ----------------

    private record DesignerFixture(long id, String number) {
    }

    /** 先用真实唯一索引认领未被任何用户（含已删除用户）占用的编号，再测删除后仍不可重用。 */
    private DesignerFixture deletedDesigner() {
        String username = "it_" + UUID.randomUUID();
        for (int value = 1; value <= 99; value++) {
            String number = value < 10 ? "0" + value : Integer.toString(value);
            List<Long> ids = jdbc.queryForList("""
                    INSERT INTO sys_user (username, password, nickname, designer_no, deleted)
                    VALUES (?, 'x', '离职的', ?, true)
                    ON CONFLICT (designer_no) DO NOTHING RETURNING id""", Long.class, username, number);
            if (!ids.isEmpty()) return new DesignerFixture(ids.getFirst(), number);
        }
        throw new IllegalStateException("No unused designer number for test fixture");
    }

    private long color() {
        long id = TestColors.insert(jdbc, "测试色" + random(8));
        cleanUps.push("DELETE FROM bas_color WHERE id = " + id);
        return id;
    }

    /** 一级分类 → 二级分类 → 物料 → 一个 SKU。colorId 为空就是不带颜色的 SKU */
    private long materialSku(Long colorId) {
        String name = "测试" + random(8);
        long parent = insertId("INSERT INTO bas_material_category (name, level) VALUES (?, 1)", name);
        cleanUps.push("DELETE FROM bas_material_category WHERE id = " + parent);
        long category = insertId("INSERT INTO bas_material_category (parent_id, code, name, level) VALUES (?, ?, ?, 2)",
                parent, unusedCategoryCode(), name);
        cleanUps.push("DELETE FROM bas_material_category WHERE id = " + category);
        String code = "IT" + random(8);
        long material = insertId("""
                INSERT INTO bas_material (code, name, category_id, material_type, stock_unit, purchase_unit)
                VALUES (?, ?, ?, 'FABRIC', 'METER', 'METER')
                """, code, name, category);
        cleanUps.push("DELETE FROM bas_material WHERE id = " + material);
        long sku = insertId("INSERT INTO bas_material_sku (material_id, code, color_id) VALUES (?, ?, ?)",
                material, code + "-" + random(3), colorId);
        cleanUps.push("DELETE FROM bas_material_sku WHERE id = " + sku);
        return sku;
    }

    /** 物料分类码只有 2 位字母、全表唯一，随机取一个还没人用的 */
    private String unusedCategoryCode() {
        while (true) {
            String code = Stream.generate(() -> String.valueOf((char) ('A' + ThreadLocalRandom.current().nextInt(26))))
                    .limit(2).collect(Collectors.joining());
            Integer used = jdbc.queryForObject("SELECT count(*) FROM bas_material_category WHERE code = ?", Integer.class, code);
            if (used == 0) {
                return code;
            }
        }
    }

    private long insertId(String sql, Object... args) {
        return jdbc.queryForObject(sql + " RETURNING id", Long.class, args);
    }

    private List<String> tables() {
        return jdbc.queryForList("""
                SELECT relname FROM pg_class
                WHERE relnamespace = current_schema()::regnamespace AND relkind IN ('r', 'p')
                """, String.class);
    }

    private List<String> foreignKeyCount() {
        return jdbc.queryForList(
                "SELECT conname::text FROM pg_constraint WHERE contype = 'f' AND connamespace = current_schema()::regnamespace",
                String.class);
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static String random(int length) {
        return UUID.randomUUID().toString().replace("-", "").substring(0, length).toUpperCase();
    }

    private static String inList(Set<String> codes) {
        return codes.stream().map(code -> "'" + code + "'").collect(Collectors.joining(", "));
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        return Stream.of(sets).flatMap(Set::stream).collect(Collectors.toUnmodifiableSet());
    }
}
