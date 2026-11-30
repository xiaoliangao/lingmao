package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocLogVO;
import com.lingmao.scm.module.contract.entity.ContractFill;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** 合同详情（docs/api/11 §2.2） */
@Data
@EqualsAndHashCode(callSuper = true)
public class ContractDetailVO extends ContractRowVO {
    /** 每个占位符填的值（模板用到的，按模板里出现的顺序）；乙方账号没有银行权限的遮成前 4 后 4 */
    private Map<String, String> values;
    /** {{明细}} 展开的表；模板里没写 {{明细}} 的是 null */
    private ContractFill.Table detail;
    /** 取不到值、留空待手填的占位符 */
    private List<String> missing;
    /** 生成的 Excel，带签名 */
    private String fileUrl;
    private String fileName;
    /** 签回件 */
    private List<AttachmentVO> signedFiles;
    private Long signedBy;
    private String signedByName;
    private String voidReason;
    private Long voidBy;
    private String voidByName;
    private OffsetDateTime voidTime;
    private Integer version;
    /** 现在能做的动作：sign 上传签回件、void 作废 */
    private List<String> actions;
    private List<DocLogVO> logs;
}
