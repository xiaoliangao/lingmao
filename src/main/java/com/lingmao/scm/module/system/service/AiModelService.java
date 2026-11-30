package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.dto.AiModelReq;
import com.lingmao.scm.module.system.dto.AiModelVO;

import java.util.Optional;

/**
 * AI 功能用的模型服务，管理后台 › AI 功能 里配（RFC 022 §7，用户 11-30："Ai功能和识别功能是一个开关（同一个key）"）：
 * 一个地址、一个 Key，助手用的模型和对账单识别用的模型分开填。开没开 AI 功能另看 {@link AiSwitchService}。
 * 只在管理后台配：甲方的管理员自己开通、自己换 Key，不用改 .env 重启（助手服务按 RFC 022 §7 来取）
 */
public interface AiModelService {

    /** 对账单识别用的：地址、Key、识别的模型；没配好、Key 解不开是空 */
    Optional<VisionSettings> vision();

    /** 助手用的：地址、Key、助手的模型；没配好、Key 解不开是空 */
    Optional<VisionSettings> assistant();

    AiModelVO config();

    /** 保存：不调模型。Key 空着是不改；两个模型名至少填一个 */
    AiModelVO save(AiModelReq req, long userId);

    /** 清掉：助手、对账单识别都用不了 */
    AiModelVO clear();

    /**
     * 试一下：填了助手的模型就问它一句话，填了识别的模型就画一张带 4 位数字的图让它认；都通了回一句话，
     * 有一个不通报 1000，说哪个不通、为什么
     */
    String test();
}
