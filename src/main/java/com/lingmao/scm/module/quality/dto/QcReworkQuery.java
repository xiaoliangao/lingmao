package com.lingmao.scm.module.quality.dto;

import com.lingmao.scm.common.page.PageQuery;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 尾期验货不合格的回货：待安排返修、返修中分别分页 */
@Data
@EqualsAndHashCode(callSuper = true)
public class QcReworkQuery extends PageQuery {
    public enum Status { PENDING, REWORKING }

    /** PENDING 待安排返修（默认，和首页计数一致）；REWORKING 已安排但未完成 */
    private Status status = Status.PENDING;
    /** 主体 id；不传是全部主体 */
    private Long companyId;
}
