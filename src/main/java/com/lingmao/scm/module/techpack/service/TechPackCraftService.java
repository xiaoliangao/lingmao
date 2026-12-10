package com.lingmao.scm.module.techpack.service;

import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.SizePartOption;
import com.lingmao.scm.module.techpack.dto.SizePartSuggest;

import java.io.InputStream;
import java.util.List;

/**
 * 资料包的工艺单（RFC 033，docs/api/01 §3.17）：从工艺单 Excel 认、导出 Excel 和 PDF、部位从哪来。
 * 存、取（详情、保存里的 craft）在 TechPackService 里，跟着整版走
 */
public interface TechPackCraftService {

    /** 导出的文件 */
    record Download(String fileName, byte[] content) {
    }

    /**
     * 从工艺单 Excel 认出尺寸表、工艺说明、包装方式：只解析、不写库（§3.17.2）。只有草稿能调（不是草稿 1002，款式停用 1000）；
     * table 用第几张（null = 0）。文件打不开、不是 Excel 1000；认不出尺寸表不报错，notes 里说为什么。不存在 404
     */
    CraftImportVO craftImport(long id, InputStream file, String fileName, Integer table);

    /** 导出 Excel（三页），按已保存的内容。不存在 404 */
    Download craftExcel(long id);

    /** 导出 PDF（三页，withBom 时最后加物料清单、不带价格）。不存在 404；没有字体文件 500 */
    Download craftPdf(long id, boolean withBom);

    /** 加部位的下拉：以前尺寸表里用过的部位，用过的款数倒排，最多 50 个（§3.17.4） */
    List<SizePartOption> sizeParts(String keyword);

    /** 同品类（没有往上一级找）上一款的部位、方法、公差；一款都没有是 null（§3.17.4）。不存在 404 */
    SizePartSuggest sizePartsSuggest(long id);
}
