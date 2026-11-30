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

    /** 管理后台的"最近的识别"，新的在前 */
    @Select("SELECT t.id, t.statement_id, s.no AS statement_no, p.name AS partner_name, t.pages, t.model, t.status, t.error, "
            + "t.edited_cells, t.input_tokens, t.output_tokens, t.duration_ms, u.nickname AS create_by_name, t.create_time "
            + "FROM stl_ocr_task t JOIN stl_statement s ON s.id = t.statement_id JOIN sup_supplier p ON p.id = s.partner_id "
            + "LEFT JOIN sys_user u ON u.id = t.create_by ORDER BY t.create_time DESC, t.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<OcrTaskRow> selectRows(@Param("limit") int limit, @Param("offset") long offset);
}
