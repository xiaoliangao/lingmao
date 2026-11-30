package com.lingmao.scm.module.dev.dto;

import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocLogVO;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/** 样衣详情 */
@Data
@EqualsAndHashCode(callSuper = true)
public class SampleDetailVO extends SampleRowVO {
    private List<SampleColorVO> colors;
    private List<AttachmentVO> images;
    /** 转出的款式，先转的在前 */
    private List<SampleStyleVO> styles;
    /** 能做的：edit 改、convert 转成款式、eliminate 淘汰、restore 恢复、delete 删除（已和权限取过交集） */
    private List<String> actions;
    private List<DocLogVO> logs;
}
