package com.lingmao.scm.module.techpack.dto;

/**
 * 生效前检查的一条（前端 PublishProblem，docs/api/01 §3.7）。生效没通过时 1000 的 data 里只有 blocking 的，一次列全。
 *
 * @param row      物料清单第几行（从 1 起），0 说的是整个资料包、尺寸表、工艺说明
 * @param message  一句话
 * @param kind     BOM_ROW 物料清单的行或整版；SIZE_CHART 尺寸表（size 是哪个码，null 是整张表）；CRAFT_TEXT 工艺说明（section 是哪一段）
 * @param blocking false：提醒，不拦生效（工艺单的几条，RFC 033 §3.4）
 * @param size     SIZE_CHART 的码
 * @param section  CRAFT_TEXT 的段（CraftSection 的名字）
 */
public record PublishProblem(int row, String message, String kind, boolean blocking, String size, String section) {

    public static final String BOM_ROW = "BOM_ROW";
    public static final String SIZE_CHART = "SIZE_CHART";
    public static final String CRAFT_TEXT = "CRAFT_TEXT";

    /** 物料清单的一条：拦生效 */
    public PublishProblem(int row, String message) {
        this(row, message, BOM_ROW, true, null, null);
    }

    /** 尺寸表的提醒：不拦生效 */
    public static PublishProblem sizeChart(String size, String message) {
        return new PublishProblem(0, message, SIZE_CHART, false, size, null);
    }

    /** 工艺说明的提醒：不拦生效 */
    public static PublishProblem craftText(String section, String message) {
        return new PublishProblem(0, message, CRAFT_TEXT, false, null, section);
    }
}
