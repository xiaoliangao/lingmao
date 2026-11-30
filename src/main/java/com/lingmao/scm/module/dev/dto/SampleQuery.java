package com.lingmao.scm.module.dev.dto;

import com.lingmao.scm.common.page.PageQuery;
import com.lingmao.scm.module.dev.entity.SampleStatus;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/** 样衣列表（docs/api/12 §2） */
@Data
@EqualsAndHashCode(callSuper = true)
public class SampleQuery extends PageQuery {
    /** 状态，几个一起查：DEVELOPING 开发中 / CONVERTED 已转款 / ELIMINATED 已淘汰；不传是全部 */
    private List<SampleStatus> status;
    /** 品类：选上级的连下级一起查 */
    private Long categoryId;
    private Integer year;
    /** 季节，字典 season 的值 */
    private String season;
    private Long designerId;
    /** 样衣编号、名称、面料说明、转出的款号（包含） */
    private String keyword;
    /** true = 只看我建的、我是设计师的 */
    private boolean mine;
}
