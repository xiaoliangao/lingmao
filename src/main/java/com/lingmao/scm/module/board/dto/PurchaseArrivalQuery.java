package com.lingmao.scm.module.board.dto;

import com.lingmao.scm.common.page.PageQuery;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 已审核采购行；state 不传时查全部。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class PurchaseArrivalQuery extends PageQuery {
    /** 采购单号、物料编码和名称。 */
    private String keyword;
    /** 供应商 id。 */
    private Long supplierId;
    /** 采购员 id。 */
    private Long buyerId;
    /** 采购主体 id。 */
    private Long companyId;
    /** 下单日期起止，含两端。 */
    private LocalDate dateFrom;
    private LocalDate dateTo;
    /** OPEN 未到齐，DONE 已到齐。 */
    @Pattern(regexp = "OPEN|DONE", message = "到货筛选只能是 OPEN 或 DONE")
    private String state;
}
