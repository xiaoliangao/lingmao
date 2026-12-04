package com.lingmao.scm.module.settle.service.impl;

import com.lingmao.scm.common.llm.TableRecognizer;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.module.system.service.FileService;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/** 对账单专用抄表规则。 */
@Component
class StatementRecognizer extends TableRecognizer {
    static final String SYSTEM = "你是服装厂财务的录入员，把供应商、加工厂发来的对账单照片或 PDF 里的表格逐格抄成 JSON。只抄，不算、不改、不猜。";

    StatementRecognizer(FileService files, VisionClient client, JsonMapper json) {
        super(files::localPath, SYSTEM, StatementRecognizer::instructions, "Excel 用「上传对方对账单」", null, client, json);
    }

    private static String instructions(int index, int total) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("这是对账单的第 ").append(index + 1).append(" 页，共 ").append(total).append(" 页。把图里的表格照原文逐格抄成 JSON：\n")
                .append("{\"rows\": [[\"表头1\", \"表头2\", …], [\"格子\", …], …], \"unclear\": [\"拿不准的地方\"]}\n")
                .append("- 第一行是表头（单号、日期、品名、款号、数量、单价、金额、扣款、备注……照原文写）；这页是续页、没有表头的，直接写数据行\n")
                .append("- 每行格子数和表头一样多，空格子写 \"\"；合并的格子只在第一行写\n")
                .append("- 单号、日期、数字照原文抄：不换算、不补年份、不算合计、不去掉负号和括号；合计、小计、扣款、退货行也照抄\n")
                .append("- 手写的照最可能的写，拿不准的在 unclear 里写是哪一行哪一列（用那一行的单号或日期说，不用行号）：")
                .append("如\"单号 SH1125-03 的金额：可能是 210.00 或 240.00\"\n")
                .append("- 表格外面的标题、抬头、地址、签字、印章不要；这页没有表格就回 {\"rows\": [], \"unclear\": []}\n")
                .append("只回 JSON，不要别的字。");
        return prompt.toString();
    }

    static Workbook toWorkbook(List<List<String>> rows) {
        return TableRecognizer.toWorkbook(rows, "识别结果");
    }
}
