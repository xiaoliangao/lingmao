package com.lingmao.scm.module.techpack.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 从工艺单 Excel 认出来的（POST /api/tech-packs/{id}/craft-import，前端 CraftImport，docs/api/01 §3.17.2）：只解析、不写库。
 * 页面把它填进草稿（保存才算数），能撤销
 */
@Data
public class CraftImportVO {
    /** 上传的文件名 */
    private String fileName;
    /** 认出来的那一栏，按顺序显示；后端拼好的中文句子 */
    private List<Note> notes = new ArrayList<>();
    /** 文件里像尺寸表的几张（至少 3 个数的），按页、再按在页上的先后（先上后左） */
    private List<Table> tables = new ArrayList<>();
    /** 用的是 tables 里的第几张；一张都没认出来是 null（notes 里说为什么），这时 sizeChart 是空的 */
    private Integer table;
    /** 表里的方向：H 尺码横排、V 尺码竖排；没认出表是 null */
    private String direction;
    /** 表上方标题里的款号（没有取文件名里的），和这一款对不上时 notes 里有一条 warn */
    private String code;
    /** 表上方标题里的款式名称（没有取文件名里的） */
    private String name;
    /** 认出来的尺码组（RFC 033 §3.1） */
    private SizeGroupMatch sizeGroup;
    /** 认出来的尺寸表，values 的键用款式尺码组的写法，不在尺码组里的码照规整过的写法 */
    private List<Row> sizeChart = new ArrayList<>();
    /** 认出来的段落（没认出来的段不在里面）；standard = 和现在的公司标准一字不差 */
    private List<CraftTextVO> texts = new ArrayList<>();
    /** 包装方式（"平铺""挂装"后面打了 √ 的），字典 packing_mode 的值；没有是 null */
    private String packingMode;

    /** 认出来的那一栏的一条 */
    @Data
    public static class Note {
        /** ok 打勾、info 灰点、warn 琥珀 */
        private String level;
        /** 一句话 */
        private String text;

        public Note() {
        }

        public Note(String level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    /** 文件里一张像尺寸表的表 */
    @Data
    public static class Table {
        /** 第几张，从 0 起；"换成这张"带它再调一次 */
        private int index;
        /** 在哪一页、哪里：「尺寸标准指示」第 4 行是尺码（尺码横排） */
        private String where;
        /** 表上方标题里的款号，没有是 null（同一页并排着另一款的表时靠它分） */
        private String code;
    }

    /** 认出来的尺码组（RFC 033 §3.1） */
    @Data
    public static class SizeGroupMatch {
        /** MATCH 都在款式的尺码组里；OTHER_GROUP 有不在里面的码、找到了装得下的尺码组；NO_GROUP 一个尺码组都装不下 */
        private String status;
        /** 表里的码，按表里的顺序，写法照款式尺码组的（对得上的）或规整过的（对不上的） */
        private List<String> sizes = new ArrayList<>();
        /** 不在款式尺码组里、表里有数的码：页面上标红"不在尺码组里"，保存时不存 */
        private List<String> extra = new ArrayList<>();
        /** OTHER_GROUP：对上的尺码组 id */
        private Long groupId;
        /** OTHER_GROUP：对上的尺码组名 */
        private String groupName;
        /** 能一步把款式换成这个尺码组：有 style:style:edit 和 style:style:remove。真换的时候 SKU 删不掉（下过单）还是 1000 */
        private boolean canSwitch;
        /** NO_GROUP：有 basic:basics:add，能"用这些码建尺码组" */
        private boolean canCreate;
        /** 建尺码组时带的基码：表里标了"基码"的那个，没标取中间那个 */
        private String baseSize;
    }

    /** 认出来的一行：意思和 SizeChartRowVO 一样，多几个读的时候的标记 */
    @Data
    @lombok.EqualsAndHashCode(callSuper = true)
    public static class Row extends SizeChartRowVO {
        /** 从合并单元格读出来的码 */
        private List<String> merged = new ArrayList<>();
        /** 号型同身高、空着，沿用了上一码的码（页面上浅色标） */
        private List<String> filled = new ArrayList<>();
        /** 读不出来的格子：码 → 原样的字（不进 values） */
        private Map<String, String> bad = new HashMap<>();
        /** 公差格原样的字 */
        private String tolText;
        /** 公差读不出来：这时 tolPlus、tolMinus 是 null */
        private boolean tolBad;
    }
}
