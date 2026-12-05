package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.page.PageQuery;
import com.lingmao.scm.module.basic.dto.MaterialPickQuery;
import com.lingmao.scm.module.basic.dto.MaterialPickVO;
import com.lingmao.scm.module.basic.service.MaterialService;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.entity.Attachment;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.style.dto.StyleListVO;
import com.lingmao.scm.module.style.dto.StyleQuery;
import com.lingmao.scm.module.style.entity.StyleStatus;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.techpack.dto.MaterialStyleQuery;
import com.lingmao.scm.module.techpack.dto.MaterialStyleVO;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import com.lingmao.scm.module.techpack.service.TechPackService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** RFC 027：草稿筛选、物料反查和供应商排序的真实 SQL；只连接 IntegrationTest 的 scm_test。 */
@IntegrationTest
class DiscoveryIT {
    private static final long USER = 900_777L;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TechPackService packs;
    @Autowired private StyleService styles;
    @Autowired private MaterialService materials;
    @Autowired private AttachmentService attachments;
    private String prefix;
    private long materialCategory;
    private long styleCategory;
    private long sizeGroup;

    @BeforeEach
    void fixture() {
        prefix = "IT27" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
        TestIdentity.ensureUser(jdbc, USER);
        TestIdentity.login(USER, List.of("line:all"));
        materialCategory = jdbc.queryForObject("INSERT INTO bas_material_category(name,level) VALUES(?,1) RETURNING id",
                Long.class, prefix);
        styleCategory = jdbc.queryForObject("INSERT INTO bas_category(name,level) VALUES(?,1) RETURNING id", Long.class, prefix);
        sizeGroup = jdbc.queryForObject("INSERT INTO bas_size_group(name,base_size) VALUES(?,'M') RETURNING id", Long.class, prefix);
    }

    @AfterEach
    void cleanup() {
        String code = prefix + "%";
        jdbc.update("DELETE FROM tp_bom_item_sku WHERE bom_item_id IN (SELECT b.id FROM tp_bom_item b JOIN tp_tech_pack p "
                + "ON p.id=b.tech_pack_id JOIN sty_style s ON s.id=p.style_id WHERE s.code LIKE ?)", code);
        jdbc.update("DELETE FROM tp_bom_item WHERE tech_pack_id IN (SELECT p.id FROM tp_tech_pack p JOIN sty_style s "
                + "ON s.id=p.style_id WHERE s.code LIKE ?)", code);
        jdbc.update("DELETE FROM tp_tech_pack WHERE style_id IN (SELECT id FROM sty_style WHERE code LIKE ?)", code);
        jdbc.update("DELETE FROM biz_attachment WHERE doc_type='STYLE' AND doc_id IN (SELECT id FROM sty_style WHERE code LIKE ?)", code);
        jdbc.update("DELETE FROM sty_style WHERE code LIKE ?", code);
        jdbc.update("DELETE FROM bas_material_sku WHERE material_id IN (SELECT id FROM bas_material WHERE code LIKE ?)", code);
        jdbc.update("DELETE FROM bas_material WHERE code LIKE ?", code);
        jdbc.update("DELETE FROM sup_supplier WHERE code LIKE ?", code);
        jdbc.update("DELETE FROM bas_material_category WHERE id=?", materialCategory);
        jdbc.update("DELETE FROM bas_category WHERE id=?", styleCategory);
        jdbc.update("DELETE FROM bas_size_group WHERE id=?", sizeGroup);
        TestIdentity.clear();
    }

    @Test
    void packDraft_matchesHomeCountAndIncludesRevisionsWithinVisibleLines() {
        long apparel = style("A", "APPAREL", "ENABLED");
        long footwear = style("B", "FOOTWEAR", "DRAFT");
        long noDraft = style("C", "APPAREL", "DISABLED");
        pack(apparel, 1, "EFFECTIVE");
        pack(apparel, 2, "DRAFT");
        pack(footwear, 1, "DRAFT");
        pack(noDraft, 1, "EFFECTIVE");
        jdbc.update("UPDATE sty_style SET tech_pack_status='PROD' WHERE id=?", apparel);

        for (String line : List.of("line:all", "line:APPAREL", "line:FOOTWEAR")) {
            TestIdentity.login(USER, List.of(line));
            StyleQuery query = new StyleQuery(); query.setPackDraft(true); query.setSize(500);
            assertThat(styles.page(query).getTotal()).isEqualTo(packs.drafts(new PageQuery()).getTotal());
        }
        TestIdentity.login(USER, List.of("line:APPAREL"));
        StyleQuery query = new StyleQuery(); query.setKeyword(prefix); query.setPackDraft(true);
        assertThat(styles.page(query).getList()).extracting(StyleListVO::getId).containsExactly(apparel);
        query.setPackDraft(false);
        assertThat(styles.page(query).getList()).extracting(StyleListVO::getId).containsExactly(noDraft);
        query.setPackDraft(null);
        assertThat(styles.page(query).getTotal()).isEqualTo(2);
    }

    @Test
    void materialStyles_countsBomRowsOnceAndPagesVisibleDraftAndEffectiveVersions() {
        long material = material("M", null);
        long other = material("N", null);
        long sku = sku(material, "M-RED");
        long apparel = style("A", "APPAREL", "DISABLED");
        long footwear = style("B", "FOOTWEAR", "ENABLED");
        long unrelated = style("C", "APPAREL", "DRAFT");
        long old = pack(apparel, 1, "VOIDED"); bom(old, 1, material);
        long effective = pack(apparel, 2, "EFFECTIVE");
        long row = bom(effective, 1, material);
        jdbc.update("INSERT INTO tp_bom_item_sku(bom_item_id,size_code,material_sku_id) VALUES(?,'M',?),(?,'L',?)", row, sku, row, sku);
        long skuOnlyRow = bom(effective, 2, other);
        jdbc.update("INSERT INTO tp_bom_item_sku(bom_item_id,material_sku_id) VALUES(?,?)", skuOnlyRow, sku);
        long draft = pack(apparel, 3, "DRAFT"); bom(draft, 1, material);
        bom(pack(footwear, 1, "DRAFT"), 1, material);
        bom(pack(unrelated, 1, "DRAFT"), 1, other);
        AttachmentReq image = new AttachmentReq(); image.setUrl("/files/" + prefix + ".jpg"); image.setName("主图.jpg");
        attachments.replace(BizType.STYLE, apparel, Attachment.IMAGE, List.of(image));

        TestIdentity.login(USER, List.of("line:APPAREL"));
        MaterialStyleQuery query = new MaterialStyleQuery(); query.setSize(1);
        var first = packs.materialStyles(material, query);
        assertThat(first.getTotal()).isEqualTo(2);
        assertThat(first.getList()).singleElement().satisfies(found -> {
            assertThat(found.getStyleId()).isEqualTo(apparel);
            assertThat(found.getStyleStatus()).isEqualTo(StyleStatus.DISABLED);
            assertThat(found.getPackId()).isEqualTo(draft);
            assertThat(found.getPackStatus()).isEqualTo(PackStatus.DRAFT);
            assertThat(found.getUsedRows()).isEqualTo(1);
            assertThat(found.getImage().url()).startsWith(image.getUrl() + "?");
        });
        query.setPage(2);
        assertThat(packs.materialStyles(material, query).getList()).singleElement().satisfies(found -> {
            assertThat(found.getPackId()).isEqualTo(effective);
            assertThat(found.getPackStatus()).isEqualTo(PackStatus.EFFECTIVE);
            assertThat(found.getUsedRows()).isEqualTo(2);
        });
        query.setPage(1); query.setKeyword((prefix + "-A").toLowerCase());
        assertThat(packs.materialStyles(material, query).getTotal()).isEqualTo(2);
        query.setKeyword("款名" + prefix + "-A");
        assertThat(packs.materialStyles(material, query).getTotal()).isEqualTo(2);
        query.setKeyword(prefix + "-A OTHER-UNKNOWN");
        assertThat(packs.materialStyles(material, query).getTotal()).isEqualTo(2);
        query.setKeyword("%");
        assertThat(packs.materialStyles(material, query).getTotal()).isZero();
        query.setKeyword(null);
        TestIdentity.login(USER, List.of("line:FOOTWEAR"));
        assertThat(packs.materialStyles(material, query).getList()).extracting(MaterialStyleVO::getStyleId).containsExactly(footwear);
    }

    @Test
    void materialPick_supplierPriorityAppliesBeforePagingAndDoesNotFilterOtherSuppliers() {
        long preferred = supplier("S1");
        long another = supplier("S2");
        long first = material("A", another);
        long second = material("B", null);
        long last = material("Z", preferred);
        long a = sku(first, "A-1");
        long b = sku(second, "B-1");
        long z1 = sku(last, "Z-1");
        long z2 = sku(last, "Z-2");
        long disabled = material("D", preferred); sku(disabled, "D-1");
        jdbc.update("UPDATE bas_material SET status=0 WHERE id=?", disabled);
        long disabledSku = sku(last, "Z-3");
        jdbc.update("UPDATE bas_material_sku SET status=0 WHERE id=?", disabledSku);
        MaterialPickQuery query = new MaterialPickQuery(); query.setCategoryId(materialCategory);

        var original = materials.pick(query);
        assertThat(original.getList()).extracting(MaterialPickVO::getSkuId).containsExactly(a, b, z1, z2);
        assertThat(original.getList()).allMatch(found -> !found.isSupplierMatch());
        query.setSupplierId(preferred); query.setSize(1);
        List<Long> order = new ArrayList<>();
        for (int page = 1; page <= 4; page++) {
            query.setPage(page);
            var found = materials.pick(query);
            assertThat(found.getTotal()).isEqualTo(4);
            assertThat(found.getList()).hasSize(1);
            order.add(found.getList().getFirst().getSkuId());
            assertThat(found.getList().getFirst().isSupplierMatch()).isEqualTo(page <= 2);
        }
        assertThat(order).containsExactly(z1, z2, a, b);
        query.setPage(1); query.setKeyword(prefix + "-A");
        assertThat(materials.pick(query).getList()).singleElement().satisfies(found -> {
            assertThat(found.getSkuId()).isEqualTo(a);
            assertThat(found.isSupplierMatch()).isFalse();
        });
    }

    private long style(String suffix, String line, String status) {
        return jdbc.queryForObject("""
                INSERT INTO sty_style(code,name,style_class,product_line,brand,category_id,year,season,source,size_group_id,status)
                VALUES(?,?,'FS',?,'IT',?,2026,'AUTUMN','OWN',?,?) RETURNING id
                """, Long.class, prefix + "-" + suffix, "款名" + prefix + "-" + suffix, line, styleCategory, sizeGroup, status);
    }

    private long material(String suffix, Long supplier) {
        return jdbc.queryForObject("""
                INSERT INTO bas_material(code,name,category_id,material_type,stock_unit,purchase_unit,default_supplier_id)
                VALUES(?, ?,?,'FABRIC','METER','METER',?) RETURNING id
                """, Long.class, prefix + "-" + suffix, prefix + "物料" + suffix, materialCategory, supplier);
    }

    private long sku(long material, String suffix) {
        return jdbc.queryForObject("INSERT INTO bas_material_sku(material_id,code,spec,spec_code) VALUES(?,?,?,?) RETURNING id",
                Long.class, material, prefix + "-" + suffix, suffix, suffix);
    }

    private long supplier(String suffix) {
        return jdbc.queryForObject("INSERT INTO sup_supplier(code,name,short_name,status) VALUES(?,?,?,'ACTIVE') RETURNING id",
                Long.class, prefix + "-" + suffix, prefix + suffix, prefix + suffix);
    }

    private long pack(long style, int version, String status) {
        return jdbc.queryForObject("INSERT INTO tp_tech_pack(style_id,stage,version,status) VALUES(?,'PROD',?,?) RETURNING id",
                Long.class, style, version, status);
    }

    private long bom(long pack, int seq, long material) {
        return jdbc.queryForObject("INSERT INTO tp_bom_item(tech_pack_id,seq,part,material_id,unit) VALUES(?,?,'BODY',?,'METER') RETURNING id",
                Long.class, pack, seq, material);
    }
}
