package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.llm.TableRecognizer;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.module.system.service.FileService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

@Component
class BomRecognizer extends TableRecognizer {
    BomRecognizer(FileService files, VisionClient client, JsonMapper json) {
        super(files::localPath, "你是服装物料清单录入员，逐格抄表，不补全、不换算。",
                (index, total) -> "这是 BOM 第 " + (index + 1) + " 页，共 " + total + " 页。"
                        + "按原顺序抄下款号、表头、面料、辅料、费用等所有区块，保持行列位置，空格写空字符串，合并单元格只写第一格。"
                        + "不要表格外的签字和印章。只回 JSON：{\"rows\":[[\"格子\"]],\"unclear\":[\"拿不准的地方\"]}。",
                "Excel 用「从 BOM 表导入」", Duration.ofMinutes(5), client, json);
    }
}
