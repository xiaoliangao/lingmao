package com.lingmao.scm.common.llm;

import com.lingmao.scm.common.llm.VisionClient.VisionException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TableRecognizerTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final TableRecognizer recognizer = new TableRecognizer(null, null, null, null, null, null, json);

    @Test
    void rowLimitCountsHeaderOnlyOnceAcrossPages() {
        var first = page(1, rows(1000));
        var last = page(20, rows(999));
        assertThat(TableRecognizer.merge(List.of(first, last), true).table().rows()).hasSize(2000);
        var over = page(20, rows(1000));
        assertThatThrownBy(() -> TableRecognizer.merge(List.of(first, over), true))
                .isInstanceOf(VisionException.class).hasMessageContaining("第 20 页").hasMessageContaining("2000 行").hasMessageContaining("拆");
        assertThat(page(2, rows(1999)).rows()).hasSize(2000);
        assertThatThrownBy(() -> page(2, rows(2000))).isInstanceOf(VisionException.class).hasMessageContaining("2000 行");
    }

    @Test
    void columnAndCellLimitsRejectOnlyExcess() {
        var exact = page(2, List.of(Collections.nCopies(40, "字".repeat(500))));
        var row = TableRecognizer.merge(List.of(exact), false).table().rows().getFirst();
        assertThat(row).hasSize(40);
        assertThat(row.getLast()).hasSize(500);
        assertThatThrownBy(() -> page(3, List.of(Collections.nCopies(41, "列")))).isInstanceOf(VisionException.class)
                .hasMessageContaining("第 3 页").hasMessageContaining("40 列").hasMessageContaining("拆");
        assertThatThrownBy(() -> page(4, List.of(List.of("字".repeat(501))))).isInstanceOf(VisionException.class)
                .hasMessageContaining("第 4 页").hasMessageContaining("500 个字").hasMessageContaining("拆");
    }

    private List<List<String>> rows(int count) {
        var data = new ArrayList<List<String>>();
        data.add(List.of("表头"));
        data.addAll(Collections.nCopies(count, List.of("内容")));
        return data;
    }

    private TableRecognizer.PageResult page(int number, List<List<String>> rows) {
        return recognizer.parse("第 " + number + " 页", new VisionClient.Reply(json.writeValueAsString(Map.of("rows", rows)), 1, 1));
    }
}
