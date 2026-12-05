package com.lingmao.scm.module.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.config.TradeFeature;
import com.lingmao.scm.module.system.cache.DictCache;
import com.lingmao.scm.module.system.dto.DictDataSaveReq;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.entity.DictData;
import com.lingmao.scm.module.system.entity.DictType;
import com.lingmao.scm.module.system.mapper.DictDataMapper;
import com.lingmao.scm.module.system.mapper.DictTypeMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DictDataServiceImplTest {

    @Mock
    private DictDataMapper dictDataMapper;

    @Mock
    private DictTypeMapper dictTypeMapper;

    @Mock
    private DictCache dictCache;

    /** 代工开关用真的，按默认关着（RFC 003 §3.3） */
    @Spy
    private TradeFeature tradeFeature = new TradeFeature(false);

    @InjectMocks
    private DictDataServiceImpl dictDataService;

    /** 修改用 Updates.replaceById，要先建表信息（见 RoleServiceImplTest） */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), DictData.class);
    }

    @Test
    void createOptionRejectsTrimmedNameEvenWhenDisabled() {
        DictType type = new DictType(); type.setStatus(1);
        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        DictData old = new DictData();
        old.setValue("OLD"); old.setLabel(" 袋盖 "); old.setStatus(0); old.setSort(4);
        when(dictDataMapper.selectList(any())).thenReturn(List.of(old));

        assertThatThrownBy(() -> dictDataService.createOption("bom_part", " 袋盖 ", null, "部位"))
                .isInstanceOf(BizException.class).hasMessage("部位「袋盖」已经有了");
        verify(dictDataMapper, never()).insert(any(DictData.class));
    }

    @Test
    void createOptionGeneratesValueAppendsSortAndEvictsCache() {
        DictType type = new DictType(); type.setStatus(1);
        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        DictData old = new DictData();
        old.setValue("OLD"); old.setLabel("原部位"); old.setSort(7);
        when(dictDataMapper.selectList(any())).thenReturn(List.of(old));

        DictOption result = dictDataService.createOption("bom_part", " 袋盖 ", null, "部位");

        assertThat(result.value()).startsWith("CUSTOM_");
        assertThat(result.label()).isEqualTo("袋盖");
        ArgumentCaptor<DictData> added = ArgumentCaptor.forClass(DictData.class);
        verify(dictDataMapper).insert(added.capture());
        assertThat(added.getValue().getSort()).isEqualTo(8);
        verify(dictCache).evictAfterCommit("bom_part");
    }

    @Test
    void updateOptionAllowsBuiltinRenameAndEvictsCache() {
        DictType type = new DictType(); type.setStatus(1);
        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        DictData old = new DictData();
        old.setValue("BODY"); old.setLabel("大身"); old.setBuiltin(true);
        when(dictDataMapper.selectList(any())).thenReturn(List.of(old));

        dictDataService.updateOption("bom_part", "BODY", " 衣身 ", 2, "部位");

        verify(dictDataMapper).update(any(DictData.class), any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        verify(dictCache).evictAfterCommit("bom_part");
    }

    /** 规则：字典类型不存在，不能往它下面加数据 */
    @Test
    void create_typeNotExists_throwsAndNotInsert() {
        when(dictTypeMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> dictDataService.create(req("season", "1")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("字典类型不存在");
        verify(dictDataMapper, never()).insert(any(DictData.class));
    }

    /** 规则：同一类型下 value 不能重复 */
    @Test
    void create_valueExists_throwsAndNotInsert() {
        when(dictTypeMapper.selectOne(any())).thenReturn(type("season", null, null));
        when(dictDataMapper.exists(any())).thenReturn(true);

        assertThatThrownBy(() -> dictDataService.create(req("season", "1")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("存储值已存在");
        verify(dictDataMapper, never()).insert(any(DictData.class));
    }

    /** 规则：两项检查都通过才插入，返回数据库生成的 id */
    @Test
    void create_ok_returnsGeneratedId() {
        when(dictTypeMapper.selectOne(any())).thenReturn(type("season", null, null));
        when(dictDataMapper.exists(any())).thenReturn(false);
        doAnswer(inv -> {
            DictData entity = inv.getArgument(0);
            entity.setId(7L);
            return 1;
        }).when(dictDataMapper).insert(any(DictData.class));

        Long id = dictDataService.create(req("season", "1"));

        assertThat(id).isEqualTo(7L);
    }

    /** 规则：修改不存在的记录报 404，不发 update */
    @Test
    void update_notFound_throws404AndNotUpdate() {
        when(dictDataMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> dictDataService.update(99L, req("season", "1")))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(404);
        verify(dictDataMapper, never()).update(any(DictData.class), any());
    }

    private DictDataSaveReq req(String typeCode, String value) {
        DictDataSaveReq req = new DictDataSaveReq();
        req.setTypeCode(typeCode);
        req.setLabel("春季");
        req.setValue(value);
        return req;
    }

    /** 规则：缓存里有，直接返回，不查库 */
    @Test
    void listByType_cacheHit_noDbQuery() {
        List<DictOption> cached = List.of(new DictOption("春季", "1", 1));
        when(dictCache.getOrLoad(eq("season"), any())).thenReturn(cached);

        assertThat(dictDataService.listByType("season")).isEqualTo(cached);
        verify(dictDataMapper, never()).selectList(any());
    }

    /**
     * 规则：缓存里没有，查库，取 label、value、status，再放进缓存。
     * 停用的也要（旧数据里存着停用的值，显示时要翻成文字），查询条件里不能有 status
     */
    @Test
    void listByType_cacheMiss_includesDisabledWithStatus() {
        DictData spring = new DictData();
        spring.setLabel("春季");
        spring.setValue("1");
        spring.setStatus(1);
        DictData old = new DictData();
        old.setLabel("旧款季");
        old.setValue("9");
        old.setStatus(0);
        when(dictCache.getOrLoad(eq("season"), any()))
                .thenAnswer(inv -> inv.<Supplier<List<DictOption>>>getArgument(1).get());
        when(dictDataMapper.selectList(any())).thenReturn(List.of(spring, old));

        List<DictOption> options = dictDataService.listByType("season");

        assertThat(options).containsExactly(new DictOption("春季", "1", 1), new DictOption("旧款季", "9", 0));
        assertThat(options).extracting(DictOption::enabled).containsExactly(true, false);
        verify(dictDataMapper).selectList(any());
    }

    /** 规则：字典项不能挪到别的类型（挪了等于改了它的身份，和改 value 一样，RFC 003 §4.2） */
    @Test
    void update_typeChanged_rejected() {
        when(dictDataMapper.selectById(5L)).thenReturn(item(5L, "season", "SPRING", false));
        DictDataSaveReq req = req("color_family", "SPRING");

        assertThatThrownBy(() -> dictDataService.update(5L, req))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不能挪到别的类型");
        verify(dictDataMapper, never()).update(any(DictData.class), any());
    }

    /** 规则：value 建好以后不能改，所有项都是，不只内置项（RFC 003 §4.2） */
    @Test
    void update_valueChanged_rejected() {
        when(dictDataMapper.selectById(5L)).thenReturn(item(5L, "season", "SPRING", false));

        assertThatThrownBy(() -> dictDataService.update(5L, req("season", "SPRING2")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("存储值建好就不能改");
        verify(dictDataMapper, never()).update(any(DictData.class), any());
    }

    /** 规则：内置项的名称、排序、数值能改，改完删这个类型的缓存 */
    @Test
    void update_builtinLabel_savedAndEvicts() {
        when(dictDataMapper.selectById(5L)).thenReturn(item(5L, "unit", "PIECE", true));
        when(dictTypeMapper.selectOne(any())).thenReturn(type("unit", null, null));
        DictDataSaveReq req = req("unit", "PIECE");
        req.setLabel("件（成衣）");

        dictDataService.update(5L, req);

        verify(dictDataMapper).update(any(DictData.class), any());
        verify(dictCache).evictAfterCommit("unit");
    }

    /** 规则：内置项不能停用 */
    @Test
    void update_builtinDisabled_rejected() {
        when(dictDataMapper.selectById(5L)).thenReturn(item(5L, "unit", "PIECE", true));
        DictDataSaveReq req = req("unit", "PIECE");
        req.setStatus(0);

        assertThatThrownBy(() -> dictDataService.update(5L, req))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("内置项，不能停用");
        verify(dictDataMapper, never()).update(any(DictData.class), any());
    }

    /** 规则：内置项不能删；普通项照旧逻辑删除 */
    @Test
    void delete_builtin_rejected() {
        when(dictDataMapper.selectById(5L)).thenReturn(item(5L, "style_source", "OWN", true));

        assertThatThrownBy(() -> dictDataService.delete(5L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("内置项，不能删除");
        verify(dictDataMapper, never()).deleteById(any(Long.class));
    }

    /** 规则：TRADE 关时，下拉选项里没有"客户来样"（缓存里是全的，取出来再滤） */
    @Test
    void listByType_tradeOff_hidesCustomerSample() {
        when(dictCache.getOrLoad(eq("style_source"), any())).thenReturn(List.of(
                new DictOption("自主开发", "OWN", 1), new DictOption("客户来样", "CUSTOMER_SAMPLE", 1)));

        assertThat(dictDataService.listByType("style_source")).extracting(DictOption::value).containsExactly("OWN");
    }

    /**
     * 规则（RFC 012 §3）：类型有 text_dict 的，文字只能是那个字典里启用的值（物料类型的"物料清单谁填"只收研发、生产）；
     * 类型没有 text_label 的，传了文字也不存
     */
    @Test
    void textValue_mustComeFromTextDict() {
        when(dictTypeMapper.selectOne(any())).thenReturn(type("material_type", "物料清单谁填", "bom_owner"));
        when(dictCache.getOrLoad(eq("bom_owner"), any())).thenReturn(List.of(new DictOption("研发", "DEV", 1), new DictOption("生产", "PROD", 1)));
        DictDataSaveReq wrong = req("material_type", "THREAD");
        wrong.setTextValue("耗材");
        assertThatThrownBy(() -> dictDataService.create(wrong)).isInstanceOf(BizException.class).hasMessageContaining("「物料清单谁填」只能从字典里选");
        verify(dictDataMapper, never()).insert(any(DictData.class));

        DictDataSaveReq ok = req("material_type", "THREAD");
        ok.setTextValue(" PROD ");
        dictDataService.create(ok);
        ArgumentCaptor<DictData> saved = ArgumentCaptor.captor();
        verify(dictDataMapper).insert(saved.capture());
        assertThat(saved.getValue().getTextValue()).isEqualTo("PROD");

        when(dictTypeMapper.selectOne(any())).thenReturn(type("season", null, null));
        DictDataSaveReq plain = req("season", "WINTER");
        plain.setTextValue("随便写");
        dictDataService.create(plain);
        verify(dictDataMapper, org.mockito.Mockito.times(2)).insert(saved.capture());
        assertThat(saved.getValue().getTextValue()).isNull();
    }

    @Test
    void addingExistingBomPartReusesItsCode() {
        DictType parts = type("bom_part", null, null);
        parts.setStatus(1);
        DictData pocket = item(4L, "bom_part", "POCKET", false);
        pocket.setLabel("袋盖");
        when(dictTypeMapper.selectOne(any())).thenReturn(parts);
        DictData inactive = item(2L, "bom_part", "OLD_POCKET", false);
        inactive.setLabel("袋盖");
        inactive.setStatus(0);
        when(dictDataMapper.selectList(any())).thenReturn(List.of(inactive), List.of(inactive, pocket));
        assertThat(dictDataService.findOrCreateOption("bom_part", "袋盖")).isEqualTo(new DictOption("袋盖", "OLD_POCKET", 0));
        assertThat(dictDataService.findOrCreateOption("bom_part", " 袋盖 ")).isEqualTo(new DictOption("袋盖", "POCKET", 1));
        verify(dictDataMapper, never()).insert(any(DictData.class));
    }

    private static DictType type(String code, String textLabel, String textDict) {
        DictType t = new DictType();
        t.setCode(code);
        t.setTextLabel(textLabel);
        t.setTextDict(textDict);
        return t;
    }

    private static DictData item(Long id, String typeCode, String value, boolean builtin) {
        DictData d = new DictData();
        d.setId(id);
        d.setTypeCode(typeCode);
        d.setLabel("名称");
        d.setValue(value);
        d.setStatus(1);
        d.setBuiltin(builtin);
        return d;
    }
}
