package com.lingmao.scm.module.dev.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestColors;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.TestStyleColors;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.dev.dto.SampleColorAlias;
import com.lingmao.scm.module.dev.dto.SampleColorInput;
import com.lingmao.scm.module.dev.dto.SampleCreatedVO;
import com.lingmao.scm.module.dev.dto.SampleDetailVO;
import com.lingmao.scm.module.dev.dto.SampleQuery;
import com.lingmao.scm.module.dev.dto.SampleRowVO;
import com.lingmao.scm.module.dev.dto.SampleSaveReq;
import com.lingmao.scm.module.dev.dto.SampleStyleDraft;
import com.lingmao.scm.module.dev.dto.SampleStyleVO;
import com.lingmao.scm.module.dev.entity.SampleStatus;
import com.lingmao.scm.module.dev.service.SampleService;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.cache.DictCache;
import com.lingmao.scm.module.system.dto.DictDataSaveReq;
import com.lingmao.scm.module.system.service.DictDataService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 样衣在真库上（RFC 021 §8）：一个样衣转两个款（Q06）、款式记下样衣编号；转出的款式删不掉（外键）、转过款的样衣删不掉；
 * 淘汰后恢复回到已转款；列表按转出的款号、上级品类找得到；停用的颜色不进转款预填
 */
@IntegrationTest
class SampleIT {

    private static final long USER = 900_721L;
    private static final List<String> PERMS = List.of("dev:sample:list", "dev:sample:edit", "dev:sample:convert",
            "style:style:add", "style:style:edit", "data:all");

    @Autowired
    private SampleService sampleService;
    @Autowired
    private StyleService styleService;
    @Autowired
    private DictDataService dictDataService;
    @Autowired
    private DictCache dictCache;
    @Autowired
    private JdbcTemplate jdbc;

    /** 品牌是迁移后要为空的共享字典（SchemaConventionsIT 查），本例建的物理删掉 */
    private final List<Long> brandIds = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        TestIdentity.clear();
        brandIds.forEach(id -> jdbc.update("DELETE FROM sys_dict_data WHERE id = ? AND type_code = 'brand'", id));
        if (!brandIds.isEmpty()) {
            dictCache.evictAfterCommit("brand");
        }
    }

    @Test
    void convertTwice_blocksDeletes_restoreBackToConverted() {
        String s = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L), 36).toUpperCase();
        TestIdentity.grant(jdbc, USER, PERMS);
        TestIdentity.login(USER, PERMS);
        long parent = jdbc.queryForObject("INSERT INTO bas_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT样衣大类" + s);
        long leaf = jdbc.queryForObject("INSERT INTO bas_category (parent_id, name, level) VALUES (?, ?, 2) RETURNING id",
                Long.class, parent, "IT样衣品类" + s);
        long group = jdbc.queryForObject("INSERT INTO bas_size_group (name, base_size) VALUES (?, 'M') RETURNING id", Long.class, "IT样衣尺码" + s);
        jdbc.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M'), (?, 2, 'L')", group, group);
        long red = TestColors.insert(jdbc, "IT样衣红" + s);
        long blue = TestColors.insert(jdbc, "IT样衣蓝" + s);
        DictDataSaveReq brand = new DictDataSaveReq();
        brand.setTypeCode("brand");
        brand.setLabel("IT样衣品牌" + s);
        brand.setValue("ITS" + s);
        brandIds.add(dictDataService.create(brand));

        SampleSaveReq req = new SampleSaveReq();
        req.setName("IT 样衣" + s);
        req.setBrand(brand.getValue());
        req.setCategoryId(leaf);
        req.setYear(2027);
        req.setSeason("SPRING");
        req.setSizeGroupId(group);
        req.setColors(List.of(new SampleColorInput(red, "莓红"), new SampleColorInput(blue, null)));
        SampleCreatedVO created = sampleService.create(req);
        assertThat(created.code()).matches("YY\\d{8}");

        jdbc.update("UPDATE bas_color SET hex = '#AA1122' WHERE id = ?", red);
        jdbc.update("UPDATE bas_color SET name = ? WHERE id = ?", "IT新色名" + s, blue);
        assertThat(sampleService.detail(created.id()).getColors().getFirst().hex()).isEqualTo("#AA1122");
        // 蓝色停用了：转款预填不带它
        jdbc.update("UPDATE bas_color SET status = 0 WHERE id = ?", blue);
        SampleStyleDraft draft = sampleService.styleDraft(created.id());
        assertThat(draft.getColorIds()).containsExactly(red);
        assertThat(draft.getSizeGroupId()).isEqualTo(group);
        assertThat(draft.getRemark()).isEqualTo("来自样衣 " + created.code());
        assertThat(draft.getColors().getFirst().hex()).isEqualTo("#AA1122");
        assertThat(draft.getColors().getFirst().sampleName()).isEqualTo("莓红");
        assertThat(draft.getColors().getFirst().name()).isEqualTo("IT样衣红" + s);
        assertThat(sampleService.colorNames(red)).containsExactly("莓红");
        assertThat(sampleService.detail(created.id()).getColors().getLast().name()).isEqualTo("IT新色名" + s);

        // 第二件样衣复用同一基础颜色，最近起的名字先列。首件重排颜色不更新旧别名的使用时间。
        req.setColors(List.of(new SampleColorInput(red, "暗红")));
        var another = sampleService.create(req);
        req.setVersion(sampleService.detail(created.id()).getVersion());
        req.setColors(List.of(new SampleColorInput(blue, null), new SampleColorInput(red, "莓红")));
        sampleService.update(created.id(), req);
        assertThat(sampleService.colorNames(red)).containsExactly("暗红", "莓红");
        assertThat(sampleService.colorAliases()).contains(new SampleColorAlias(red, "暗红"), new SampleColorAlias(red, "莓红"));
        sampleService.delete(another.id());
        // 一个样衣转两个款
        StyleCreateResult a = sampleService.convert(created.id(), styleReq(draft, "ITSA" + s));
        StyleCreateResult b = sampleService.convert(created.id(), styleReq(draft, "ITSB" + s));
        SampleDetailVO d = sampleService.detail(created.id());
        assertThat(d.getStatus()).isEqualTo(SampleStatus.CONVERTED);
        assertThat(d.getStyles()).extracting(SampleStyleVO::getCode).containsExactly(a.code(), b.code());
        assertThat(d.getActions()).containsExactly("edit", "convert", "eliminate");
        assertThat(jdbc.queryForObject("SELECT sample_no FROM sty_style WHERE id = ?", String.class, a.id())).isEqualTo(created.code());

        // 转出的款式删不掉（外键 → 1005"已被样衣转款记录引用"），转过款的样衣也删不掉
        assertThatThrownBy(() -> styleService.delete(a.id())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> sampleService.delete(created.id()))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);

        // 淘汰 → 恢复：转过款的回到已转款
        sampleService.eliminate(created.id(), new DocActionReq(d.getVersion(), "这季不做了"));
        assertThatThrownBy(() -> sampleService.convert(created.id(), styleReq(draft, "ITSC" + s)))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.STATE_CHANGED);
        sampleService.restore(created.id(), new DocActionReq(d.getVersion() + 1, "下季又要了"));
        SampleDetailVO back = sampleService.detail(created.id());
        assertThat(back.getStatus()).isEqualTo(SampleStatus.CONVERTED);
        assertThat(back.getEliminateReason()).isNull();
        assertThat(back.getLogs()).hasSize(6);

        // 列表：按转出的款号、按上级品类都找得到
        SampleQuery byStyle = new SampleQuery();
        byStyle.setKeyword(b.code().toLowerCase());
        assertThat(sampleService.page(byStyle).getList()).extracting(SampleRowVO::getId).containsExactly(created.id());
        SampleQuery byCategory = new SampleQuery();
        byCategory.setCategoryId(parent);
        assertThat(sampleService.page(byCategory).getList()).extracting(SampleRowVO::getStyleCount).containsExactly(2);
    }

    private static StyleCreateReq styleReq(SampleStyleDraft draft, String code) {
        StyleCreateReq req = new StyleCreateReq();
        req.setCodeMode(StyleCreateReq.CodeMode.MANUAL);
        req.setCode(code);
        req.setName(draft.getName());
        req.setStyleClass("FS");
        req.setBrand(draft.getBrand());
        req.setCategoryId(draft.getCategoryId());
        req.setYear(draft.getYear());
        req.setSeason(draft.getSeason());
        req.setSource(draft.getSource());
        req.setSizeGroupId(draft.getSizeGroupId());
        req.setColors(TestStyleColors.colors(draft.getColorIds().toArray(Long[]::new)));
        req.setRemark(draft.getRemark());
        return req;
    }
}
