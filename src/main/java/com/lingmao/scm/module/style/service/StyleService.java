package com.lingmao.scm.module.style.service;

import com.lingmao.scm.common.excel.ImportPreview;
import com.lingmao.scm.common.excel.ImportSource;
import com.lingmao.scm.common.excel.ImportResult;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocLogVO;
import com.lingmao.scm.module.style.dto.SkuPriceBatch;
import com.lingmao.scm.module.style.dto.SkuSelection;
import com.lingmao.scm.module.style.dto.StyleColorInput;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.dto.StyleDetailVO;
import com.lingmao.scm.module.style.dto.StyleListVO;
import com.lingmao.scm.module.style.dto.StyleOrderInfo;
import com.lingmao.scm.module.style.dto.StylePackInfo;
import com.lingmao.scm.module.style.dto.StylePickQuery;
import com.lingmao.scm.module.style.dto.StylePickVO;
import com.lingmao.scm.module.style.dto.StyleQuery;
import com.lingmao.scm.module.style.dto.StyleRef;
import com.lingmao.scm.module.style.dto.StyleSaveReq;
import com.lingmao.scm.module.style.dto.StyleSkuSaveReq;
import com.lingmao.scm.module.style.dto.StyleSkuVO;
import com.lingmao.scm.module.style.entity.TechPackStatus;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 款式、颜色、SKU（RFC 005）。款号建好不改；状态照转换表（StyleServiceImpl.FLOW）比较并交换，每个动作写一条操作记录；
 * 颜色只追加；SKU = 启用的颜色 × 尺码组的尺码，一键生成只补缺。
 * <p>
 * 给别的域用的在最后："给别的域"下面。checkUsable、refs 给价格档案；packInfo、packInfos、updateTechPackStatus 给资料包；
 * 需求订单开工时再加 checkOrderable（RFC 005 §4）。
 */
public interface StyleService {

    PageResult<StyleListVO> page(StyleQuery query);

    /** 款式 + 颜色和款色图 + 尺码组 + 其他图片 + 领猫附加属性 + 能做的动作。不存在 404 */
    StyleDetailVO detail(long id);

    /**
     * 自动编号的预览（RFC 005 §3.1）：只看不取，跳过已经被手填占了的号。按适用于这个大类的编码规则（RFC 018 §4），
     * 规则里有哪一段才要哪一个参数：设计师没选、没有设计师编号、品类没填编码、今天的流水用完了 → 1000，提示可以手填
     */
    String codePreview(String styleClass, Long designerId, String brand, Long categoryId, Integer year);

    /** 新建，状态是草稿。带了颜色的同时生成 SKU。返回实际的款号 */
    StyleCreateResult create(StyleCreateReq req);

    /** 样衣转成的款式记下样衣编号（RFC 021 §4，研发打样在同一个事务里调）；款式详情的「样衣编号」显示它 */
    void linkSample(long id, String sampleNo);

    /** 只改款式自己的列，不收款号、状态。已经有 SKU 的换尺码组 → 1000 */
    void update(long id, StyleSaveReq req);

    /** 连同 SKU、颜色、附件、操作记录一起删；被需求订单、资料包、价格档案引用了外键拦住 → 1005，整个回滚 */
    void delete(long id);

    /** 草稿、停用 → 启用：至少有一个启用的 SKU（1000） */
    void enable(long id);

    /** 启用 → 停用 */
    void disable(long id);

    /** 加颜色：追加在后面，要存在、启用；已经有的 → 1000 */
    void addColors(long id, List<StyleColorInput> colors);

    AttachmentVO replaceColorImage(long id, long colorId, AttachmentReq file);

    /** 一批款式的主图，统一处理款色顺序、启用状态和老图回退。 */
    Map<Long, AttachmentVO> mainImages(Collection<Long> styleIds);

    /** 颜色的新顺序：要正好是款式上的全部颜色 */
    void reorderColors(long id, List<Long> colorIds);

    void enableColor(long id, long colorId);

    /** 停用颜色不连带停用它的 SKU（RFC 005 §5） */
    void disableColor(long id, long colorId);

    /** 去掉颜色：生成过 SKU 的只能停用（1000） */
    void removeColor(long id, long colorId);

    /** SKU，按颜色顺序、尺码顺序 */
    List<StyleSkuVO> skus(long id);

    /** 一键生成：选中的启用颜色 × 选中的尺码，各自不选表示全部；已有的跳过。返回新建了几个；调几次结果都一样 */
    int generateSkus(long id, SkuSelection selection);

    /**
     * 一步换尺码组（RFC 033 §3.1，docs/api/01 §3.17.6）：一个事务里删掉全部 SKU（有一个被引用、删不掉的，整个回滚，
     * 1000"175/84 黑色 已经下过单，不能换尺码组"）→ 换尺码组 → 启用的颜色 × 新尺码组重新生成 SKU → 每个颜色原来几个 SKU
     * 哪一项价格都一样的照带、不一样的空着 → 刷新吊牌价 → 写操作记录。返回新生成的 SKU 个数。
     * 尺码组停用了、和现在的一样 1000；不存在 404
     */
    int switchSizeGroup(long id, long sizeGroupId);

    int updatePrices(long id, SkuPriceBatch req);

    /** 整体覆盖条码和 SKU 价格。条码重复 → 1000 */
    void updateSku(long id, long skuId, StyleSkuSaveReq req);

    /** 被需求订单引用了外键拦住 → 1005 */
    void deleteSku(long id, long skuId);

    void enableSku(long id, long skuId);

    void disableSku(long id, long skuId);

    /** 款式图整组替换，没有可用款色图时取第一张作为主图（RFC 003 §2） */
    List<AttachmentVO> replaceImages(long id, List<AttachmentReq> files);

    /** 设计附件整组替换 */
    List<AttachmentVO> replaceFiles(long id, List<AttachmentReq> files);

    /** 操作记录，新的在前 */
    List<DocLogVO> logs(long id);

    /** 选款式（DataPick）：启用的款式 */
    PageResult<StylePickVO> pick(StylePickQuery query);

    byte[] importTemplate();

    /** 导入（RFC 005 §8）：只新增；有一处不对整批不导（1003） */
    ImportResult importExcel(ImportSource source);

    /** 导入前预览（RFC 034）：认表、照导入的规则查一遍，不写库 */
    ImportPreview importPreview(ImportSource source);

    /** 导出：款式一张表 + SKU 一张表，条件同列表 */
    byte[] export(StyleQuery query);

    byte[] exportPrices(StyleQuery query);

    // ---------- 给别的域 ----------

    /**
     * 能不能录加工价：没停用就行，草稿也能录（打样阶段工厂就报价，原型只滤掉停用的，RFC 006 §3）。
     * 不存在抛 404；停用抛 1000。以后的单据要"启用"才能选的，到时候加一个用途参数（照 SupplierService.Usage）
     */
    void checkUsable(long id);

    /** 这个款式在不在、当前用户能不能看（品类线，RFC 013 §2）：资料包、按款看成本跟着款式隔开 */
    boolean visible(long id);

    /** 款式的品类线：几个款一起查，订单、生产单按它定自己的线；查不到的不在 map 里 */
    Map<Long, String> productLines(Collection<Long> ids);

    /** 一批款式的 id、款号、名称，给列表显示用。id → StyleRef；查不到的（被删了）不在 map 里；get(null) 返回 null，不抛 */
    Map<Long, StyleRef> refs(Collection<Long> ids);

    /** 资料包用的款式：款号款名、尺码组、启用的颜色、吊牌价、默认加工厂、状态。不存在、不在我的品类线里 404 */
    StylePackInfo packInfo(long id);

    /** 批量版（按款看成本一页几十个款）；查不到的不在 map 里 */
    Map<Long, StylePackInfo> packInfos(Collection<Long> ids);

    /** 需求订单用的款式：主图、状态、尺码、全部颜色和 SKU（停用的也在）。按请求的顺序；查不到的（被删了）不在 map 里 */
    Map<Long, StyleOrderInfo> orderInfos(Collection<Long> ids);

    /** 几个款式 SKU 各是哪个款的：SKU id → 款式 id；查不到的不在 map 里（订单保存时按 SKU 找款） */
    Map<Long, Long> styleIdsOfSkus(Collection<Long> skuIds);

    /** 款号 → 款式 id（导入订单时按款号找款，不分大小写）：key 是大写的款号；查不到的不在 map 里 */
    Map<String, Long> idsByCodes(Collection<String> codes);

    /** SKU 码 → 款式 id（订单 Excel 填数，不分大小写）；调用方照品类线过滤，查不到的不在 map 里。 */
    Map<String, Long> idsBySkuCodes(Collection<String> codes);

    /** 资料包生效时回写款式上的资料包状态（列表能按它筛，选款式时看它）。不存在 404；不写操作记录（资料包那边记了） */
    void updateTechPackStatus(long styleId, TechPackStatus status);
}
