package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.dto.OcrConfigReq;
import com.lingmao.scm.module.system.dto.OcrConfigVO;

import java.util.Optional;

/**
 * 识别服务（看图的模型）的参数，管理后台 › 识别服务里配（RFC 022 §2）。对方对账单的照片、PDF 识别用它（§4）。
 * 只在管理后台配，部署配置里没有：甲方的管理员自己开通、自己换 Key，不用改 .env 重启
 */
public interface OcrSettingsService {

    /** 现在用的参数；没配好、Key 解不开是空 */
    Optional<VisionSettings> current();

    OcrConfigVO config();

    /** 保存：不调模型。Key 空着是不改 */
    OcrConfigVO save(OcrConfigReq req, long userId);

    /** 清掉：对账单上不能再传照片、PDF */
    OcrConfigVO clear();

    /** 试一下：画一张带 4 位数字的图让模型认，认对了说"通了"，回的不对、报错的报 1000 并说原因 */
    String test();
}
