package com.lingmao.scm.module.quality.dto;

import com.lingmao.scm.common.page.PageQuery;
import com.lingmao.scm.module.quality.entity.QcKind;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/** 待检：最近 30 天已审核还没验的采购入库单、回货单，加上返修完成等再验的回货单 */
@Data
@EqualsAndHashCode(callSuper = true)
public class QcPendingQuery extends PageQuery {
    /** INCOMING 只看来料 / FINAL 只看回货；不传是全部 */
    private QcKind kind;
    private Long companyId;
    /** 对方 id：来料的供应商 / 回货的加工厂；不传是全部 */
    private Long partnerId;
    /** 到货日期起（含）：来料按入库日期，回货按回货日期；仍限于现有待检来源 */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate dateFrom;
    /** 到货日期止（含）：来料按入库日期，回货按回货日期 */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate dateTo;
    /** 来源单号、生产单号、供应商的编码名称简称、货品（包含） */
    private String keyword;
}
