package com.lingmao.scm.module.contract.service;

import com.lingmao.scm.common.excel.ExcelPreview;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.contract.dto.ContractCreatedVO;
import com.lingmao.scm.module.contract.dto.ContractDetailVO;
import com.lingmao.scm.module.contract.dto.ContractPreviewReq;
import com.lingmao.scm.module.contract.dto.ContractPreviewVO;
import com.lingmao.scm.module.contract.dto.ContractQuery;
import com.lingmao.scm.module.contract.dto.ContractRowVO;
import com.lingmao.scm.module.contract.dto.ContractSignReq;
import com.lingmao.scm.module.contract.entity.ContractSource;

import java.util.List;

/** 合同（RFC 020 §3-§5、PRD §6.11.2） */
public interface ContractService {

    PageResult<ContractRowVO> page(ContractQuery query);

    /** 一张单据的合同（作废的也列）：采购单、生产单详情里显示 */
    List<ContractRowVO> ofSource(ContractSource sourceType, long sourceId);

    ContractDetailVO detail(long id);

    /** 生成的 Excel 读成表格数据，在页面里看全文 */
    ExcelPreview.Book excel(long id);

    /** 生成前预览；不能生成的原因放在 problems 里，不抛 */
    ContractPreviewVO preview(ContractPreviewReq req);

    /** 生成：problems 不空报 1000；同一张单据已有有效合同（两人同时点）报 1002 */
    ContractCreatedVO create(ContractPreviewReq req);

    /** 上传签回件：待签回 → 已签回；已签回的换签回件。返回新的 version */
    int sign(long id, ContractSignReq req);

    /** 作废（原因必填）：之后单据可以重新生成 */
    void voidContract(long id, DocActionReq req);
}
