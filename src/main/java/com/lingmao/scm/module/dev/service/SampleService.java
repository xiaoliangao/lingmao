package com.lingmao.scm.module.dev.service;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.dev.dto.SampleColorAlias;
import com.lingmao.scm.module.dev.dto.SampleCreatedVO;
import com.lingmao.scm.module.dev.dto.SampleDetailVO;
import com.lingmao.scm.module.dev.dto.SampleQuery;
import com.lingmao.scm.module.dev.dto.SampleRowVO;
import com.lingmao.scm.module.dev.dto.SampleSaveReq;
import com.lingmao.scm.module.dev.dto.SampleStyleDraft;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;

import java.util.List;

/** 研发打样精简版：样衣档案 + 转成款式（RFC 021） */
public interface SampleService {

    PageResult<SampleRowVO> page(SampleQuery query);

    List<String> colorNames(long colorId);

    /** 所有样衣上给颜色起过的名字（启用的颜色），最近的在前，最多 2000 条（RFC 024 §9） */
    List<SampleColorAlias> colorAliases();

    /** 不存在、不在数据范围里都是 404 */
    SampleDetailVO detail(long id);

    /** 新建：编 YY 号，开发中 */
    SampleCreatedVO create(SampleSaveReq req);

    /** 修改（整体覆盖，颜色整组替换）；已淘汰的先恢复；返回新版本号 */
    int update(long id, SampleSaveReq req);

    /** 没转过款的才能删（转过的外键拦住，1005 只能淘汰） */
    void delete(long id);

    /** 淘汰，原因必填 */
    void eliminate(long id, DocActionReq req);

    /** 恢复：转过款的回到已转款，没转过的回到开发中 */
    void restore(long id, DocActionReq req);

    /** 换图（整组替换） */
    List<AttachmentVO> replaceImages(long id, List<AttachmentReq> files);

    /** "新建款式"表单的预填 */
    SampleStyleDraft styleDraft(long id);

    /** 转成款式：照新建款式建一个款，记下样衣编号和关联，样衣变已转款。一个样衣能转几次（Q06） */
    StyleCreateResult convert(long id, StyleCreateReq req);
}
