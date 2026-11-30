package com.lingmao.scm.module.contract.service;

import com.lingmao.scm.common.excel.ExcelPreview;
import com.lingmao.scm.module.contract.dto.PlaceholderVO;
import com.lingmao.scm.module.contract.dto.TemplateQuery;
import com.lingmao.scm.module.contract.dto.TemplateRowVO;
import com.lingmao.scm.module.contract.dto.TemplateUploadVO;
import com.lingmao.scm.module.contract.dto.TemplateVersionVO;
import com.lingmao.scm.module.contract.entity.ContractKind;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** 合同模板（RFC 020 §2、PRD §6.11.1） */
public interface ContractTemplateService {

    /** 模板和它在用的版本，按种类、名称排 */
    List<TemplateRowVO> list(TemplateQuery query);

    /** 一个模板的所有版本，新的在前 */
    List<TemplateVersionVO> versions(long id);

    /** 一个版本的文件读成表格数据，在页面里看 */
    ExcelPreview.Book excel(long versionId);

    /** 能写的占位符（PRD §6.11.1 那张表） */
    List<PlaceholderVO> placeholders();

    /** 导入：出 V1。占位符不认识的拒收（1000，data 是不认识的那几个）；同种类重名的拒收 */
    TemplateUploadVO create(MultipartFile file, ContractKind kind, String name, String remark);

    /** 更新：出新版本，旧版本自动停用但留着 */
    TemplateUploadVO newVersion(long id, MultipartFile file, String remark);

    void enable(long id);

    void disable(long id);

    /** 没出过合同的能删；出过的只能停用（1005） */
    void delete(long id);
}
