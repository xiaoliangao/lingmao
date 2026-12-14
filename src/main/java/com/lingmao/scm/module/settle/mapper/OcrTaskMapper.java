package com.lingmao.scm.module.settle.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lingmao.scm.module.settle.dto.OcrTaskRow;
import com.lingmao.scm.module.settle.entity.OcrTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 对账单识别 */
@Mapper
public interface OcrTaskMapper extends BaseMapper<OcrTask> {

    @Select("SELECT (SELECT count(*) FROM stl_ocr_task) + (SELECT count(*) FROM tp_ocr_task)")
    long countAllKinds();

    /** 管理后台的"最近的识别"，新的在前。BOM 的"已导入"（tp_ocr_task 的 CONFIRMED）对外和对账单一样写 COMPARED，前端一套状态 */
    @Select("""
            SELECT id, statement_id, statement_no, partner_name, pages, model, status,
                   CASE WHEN error IS NULL OR error LIKE '识别失败：%' THEN error ELSE '识别失败，请重新识别' END AS error,
                   edited_cells, input_tokens, output_tokens, duration_ms, create_by_name, create_time, kind, style_id, style_code, tech_pack_id
            FROM (
                SELECT t.id, t.statement_id, s.no AS statement_no, p.name AS partner_name, t.pages, t.model, t.status, t.error,
                       t.edited_cells, t.input_tokens, t.output_tokens, t.duration_ms, u.nickname AS create_by_name, t.create_time,
                       'STATEMENT' AS kind, NULL::bigint AS style_id, NULL AS style_code, NULL::bigint AS tech_pack_id
                FROM stl_ocr_task t JOIN stl_statement s ON s.id = t.statement_id JOIN sup_supplier p ON p.id = s.partner_id
                LEFT JOIN sys_user u ON u.id = t.create_by
                UNION ALL
                SELECT t.id, NULL, NULL, NULL, t.pages, t.model,
                       CASE t.status WHEN 'CONFIRMED' THEN 'COMPARED' ELSE t.status END, t.error, t.edited_cells,
                       t.input_tokens, t.output_tokens, t.duration_ms, u.nickname, t.create_time, 'BOM', s.id, s.code, p.id
                FROM tp_ocr_task t JOIN tp_tech_pack p ON p.id = t.pack_id JOIN sty_style s ON s.id = p.style_id
                LEFT JOIN sys_user u ON u.id = t.create_by
            ) tasks ORDER BY create_time DESC, id DESC, kind LIMIT #{limit} OFFSET #{offset}
            """)
    List<OcrTaskRow> selectRows(@Param("limit") int limit, @Param("offset") long offset);
}
