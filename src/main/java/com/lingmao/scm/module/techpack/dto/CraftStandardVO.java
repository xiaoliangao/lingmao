package com.lingmao.scm.module.techpack.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.lingmao.scm.module.system.dto.FileVO;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/** 工艺单的公司标准（GET /api/craft-standard，前端 CraftStandard，RFC 033 §6） */
@Data
public class CraftStandardVO {
    /** 有标准的 8 段（不是本款填的），按顺序；没写的 content 是 "" */
    private List<CraftTextForm> texts;
    /** 标题格式：{yy} 款式年份后两位、{season} 季节的名字；默认 "{yy}{season}工艺单" */
    private String titleFormat;
    /** 导出时每页标题左边的 logo（签名地址） */
    private FileVO logo;
    /** 测量方法参考文件（不进导出，工厂要的话从这里下载） */
    private FileVO refMeasure;
    /** 用针与针距参考文件 */
    private FileVO refNeedle;
    /** 最后改的人 */
    private String updateByName;
    /** 最后改的时间；没设过是 null */
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX", timezone = "Asia/Shanghai")
    private OffsetDateTime updateTime;
}
