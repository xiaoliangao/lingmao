package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.system.dto.DictDataQuery;
import com.lingmao.scm.module.system.dto.DictDataSaveReq;
import com.lingmao.scm.module.system.dto.DictDataVO;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.entity.DictData;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public interface DictDataService {

    /** 字典页：带 trade（代工保留值）标记 */
    PageResult<DictDataVO> page(DictDataQuery query);

    DictData getById(Long id);

    /**
     * 某个类型下的全部选项（停用的也在，带 status），按 sort 排好。走 Redis 缓存。
     * 下拉框只列启用的，显示文字用全部；后端校验新数据的值时也只认启用的（DictOption.enabled）。
     * TRADE 关时滤掉代工的保留值（客户来样、客户订单，RFC 003 §3.3）：缓存里是全的，取出来以后再滤
     */
    List<DictOption> listByType(String typeCode);

    /** value → label，停用的也翻（提示里显示品类线的名字） */
    default Map<String, String> labels(String typeCode) {
        return listByType(typeCode).stream().collect(Collectors.toMap(DictOption::value, DictOption::label, (a, b) -> a));
    }

    /**
     * 多选的字典值（人、供应商的品类线，RFC 013 §2）：去掉空的、去重、按字典顺序排好返回。新选的要是启用的项，
     * previous（修改前的值，新建传空）里原来就有的停用了也照样留着。一个都没有、有不在字典里的报 400，提示里用 what
     */
    List<String> requireValues(String typeCode, Collection<String> values, Collection<String> previous, String what);

    DictOption findOrCreateOption(String typeCode, String label);

    /** 全部选项（含停用、内置标记），按 sort、value 排序；资料页管理部位用。 */
    List<DictData> listOptions(String typeCode);

    /** 按显示名称新建选项；自动编值，sort 为空排最后，同名（含停用）报 1000。 */
    DictOption createOption(String typeCode, String label, Integer sort, String what);

    /** 只改名称和排序；允许内置项改名，同类型去首尾空格后名称唯一。 */
    void updateOption(String typeCode, String value, String label, int sort, String what);

    /** 启停选项，不改其存储值；旧业务数据仍能按原值显示。 */
    void setOptionStatus(String typeCode, String value, int status);

    Long create(DictDataSaveReq req);

    /** value、类型建好不改；内置项不能停用（RFC 003 §4.2） */
    void update(Long id, DictDataSaveReq req);

    /** 内置项不能删 */
    void delete(Long id);

    /**
     * 一个类型下的全部项（停用的也在），带 text_value（长文字：尺寸部位的默认测量方法），按 sort 排。
     * 不走缓存：缓存里的 DictOption 不带长文字；用它的只有工艺标准抽屉、资料包详情，量也小
     */
    List<DictData> listWithText(String typeCode);

    /** 只改几项的 text_value（工艺标准里改部位的测量方法）。texts：value → 新文字，空白存 null；类型下没有的 value 报 1000 */
    void updateTextValues(String typeCode, Map<String, String> texts);

    /** 只改几项的数值列（算料页改物料类型的备料比）。nums：value → 新数值；类型下没有的 value 报 1000。数值不进缓存，不用清 */
    void updateNumValues(String typeCode, Map<String, BigDecimal> nums);
}
