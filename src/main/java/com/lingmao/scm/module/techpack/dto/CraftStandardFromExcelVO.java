package com.lingmao.scm.module.techpack.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 从一份工艺单 Excel 取公司标准（POST /api/craft-standard/from-excel，前端 CraftStandardFromExcel）：不写库，看过再保存 */
@Data
public class CraftStandardFromExcelVO {
    /** 认出来的有标准的段，按顺序；没认出来的段不在里面 */
    private List<CraftTextForm> texts = new ArrayList<>();
    /** 认出来的那一栏：哪几段从哪一页读的、哪几段没找到 */
    private List<CraftImportVO.Note> notes = new ArrayList<>();
}
