package com.lingmao.scm.module.techpack.service;

import com.lingmao.scm.module.techpack.dto.CraftStandardForm;
import com.lingmao.scm.module.techpack.dto.CraftStandardFromExcelVO;
import com.lingmao.scm.module.techpack.dto.CraftStandardVO;

import java.io.InputStream;

/**
 * 工艺单的公司标准（RFC 033 §6，docs/api/01 §3.17.5）：全公司一份。各段标准文字在 tp_craft_standard，标题格式在
 * sys_config（craft.title_format），logo 和两份参考文件挂 biz_attachment（CRAFT_STANDARD，doc_id 0）。
 * 草稿里用标准的段显示、导出时取现在的；生效时存进那一版，以后改标准不影响生效过的
 */
public interface CraftStandardService {

    CraftStandardVO get();

    /** 整份保存：没发的段存成空；段名不对、发了没有标准的段、同一段发两次 400；logo 不是图片、参考文件不是 xls / xlsx / pdf 1000 */
    void save(CraftStandardForm form);

    /** 从一份工艺单 Excel 认出各段文字（不认尺寸表），不写库。文件打不开、不是 Excel 1000 */
    CraftStandardFromExcelVO fromExcel(InputStream file);
}
