package com.lingmao.scm.module.settle.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.llm.OcrFile;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.service.FileService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 照片、PDF → 表（RFC 022 §4）：拆页、读模型回的 JSON、拼页、核对后的表交给 Excel 那套读表 */
class StatementRecognizerTest {

    private final FileService fileService = mock(FileService.class);
    private final VisionClient client = mock(VisionClient.class);
    private final StatementRecognizer recognizer = new StatementRecognizer(fileService, client, JsonMapper.builder().build());

    @TempDir
    Path dir;

    /** 规则：照片一张一页、PDF 一页一页画成图并带上能取出的文字；不是照片、PDF 的不收 */
    @Test
    void pages_photoAndPdf() throws IOException {
        Path png = dir.resolve("a.png");
        BufferedImage img = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        Files.write(png, out.toByteArray());
        Path pdf = dir.resolve("b.pdf");
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < 2; i++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText("SH20261103 fabric 100 12.50 1250.00 page " + (i + 1));
                    cs.endText();
                }
            }
            doc.save(pdf.toFile());
        }
        when(fileService.localPath("/files/a.png")).thenReturn(Optional.of(png));
        when(fileService.localPath("/files/b.pdf")).thenReturn(Optional.of(pdf));
        when(fileService.localPath("/files/c.xlsx")).thenReturn(Optional.of(png));

        List<StatementRecognizer.Page> pages = recognizer.pages(List.of(new OcrFile("/files/a.png", "照片.png", 1L),
                new OcrFile("/files/b.pdf", "对账.pdf", 1L)));
        assertThat(pages).extracting(StatementRecognizer.Page::label).containsExactly("照片 1", "对账.pdf 第 1 页", "对账.pdf 第 2 页");
        assertThat(pages.getFirst().image().mime()).isEqualTo("image/png");
        assertThat(pages.getFirst().textHint()).isNull();
        assertThat(pages.get(1).image().mime()).isEqualTo("image/jpeg");
        assertThat(pages.get(1).textHint()).contains("SH20261103").contains("page 1");
        assertThat(pages.get(2).textHint()).contains("page 2");

        assertThatThrownBy(() -> recognizer.pages(List.of(new OcrFile("/files/c.xlsx", "对方.xlsx", 1L))))
                .isInstanceOf(BizException.class).hasMessageContaining("上传对方对账单");
    }

    /** 规则：每页问一次；回的 JSON 包在 ```json 里也认；后面几页重复的表头去掉，宽度补齐；拿不准的标上是哪一页 */
    @Test
    void recognize_mergesPages() {
        VisionSettings s = new VisionSettings("http://x/v1", "k", "m");
        VisionClient.Image img = new VisionClient.Image("image/png", new byte[]{1});
        when(client.ask(any(), anyString(), argThat(p -> p != null && p.contains("第 1 页")), any(), any(Duration.class)))
                .thenReturn(new VisionClient.Reply("""
                        ```json
                        {"rows": [["送货单号", "日期", "品名", "数量", "金额"], ["SH001", "11-03", "面料", 100, "1,250.00"]],
                         "unclear": ["第 2 行数量：可能是 100 或 160"]}
                        ```""", 900, 80));
        when(client.ask(any(), anyString(), argThat(p -> p != null && p.contains("第 2 页")), any(), any(Duration.class)))
                .thenReturn(new VisionClient.Reply("{\"rows\": [[\"送货单号\", \"日期\", \"品名\", \"数量\", \"金额\"], "
                        + "[\"SH002\", \"11-09\", \"里布\"], [\"\", \"\", \"\"], [\"合计\", \"\", \"\", \"\", \"2,050.00\", \"\"]], \"unclear\": []}", 950, 70));

        StatementRecognizer.Recognized r = recognizer.recognize(s, List.of(new StatementRecognizer.Page("照片 1", img, null),
                new StatementRecognizer.Page("照片 2", img, null)));

        assertThat(r.table().rows()).containsExactly(
                List.of("送货单号", "日期", "品名", "数量", "金额", ""),
                List.of("SH001", "11-03", "面料", "100", "1,250.00", ""),
                List.of("SH002", "11-09", "里布", "", "", ""),
                List.of("合计", "", "", "", "2,050.00", ""));
        assertThat(r.table().unclear()).containsExactly("照片 1：第 2 行数量：可能是 100 或 160");
        assertThat(r.inputTokens()).isEqualTo(1850);
        assertThat(r.outputTokens()).isEqualTo(150);
    }

    /** 规则：模型回的不是表：报哪一页、请再试 */
    @Test
    void parse_rejectsNonTable() {
        assertThatThrownBy(() -> recognizer.parse("照片 3", new VisionClient.Reply("NOT-A-TABLE-6dc624", 1, 1)))
                .isInstanceOf(VisionClient.VisionException.class).hasMessageContaining("照片 3").hasMessageNotContaining("NOT-A-TABLE-6dc624");
    }

    /** 规则：核对过的表变成工作表，和 Excel 一样读：认表头、补年份、去千分位、跳过合计行；改了几格按位置数 */
    @Test
    void checkedTable_readLikeExcel() throws IOException {
        List<List<String>> rows = List.of(
                List.of("送货单号", "日期", "品名", "数量", "单价", "金额"),
                List.of("SH001", "11-03", "风衣面料", "100", "12.5", "1,250.00"),
                List.of("SH002", "2026/11/09", "里布 退货", "-10", "8", "(80.00)"),
                List.of("", "", "合计", "", "", "1,170.00"));
        TheirSheetReader.Parsed parsed;
        try (Workbook wb = StatementRecognizer.toWorkbook(rows)) {
            parsed = TheirSheetReader.read(wb, LocalDate.of(2026, 11, 30));
        }
        assertThat(parsed.sheetName()).isEqualTo("识别结果");
        assertThat(parsed.rows()).hasSize(2);
        assertThat(parsed.rows().getFirst().no()).isEqualTo("SH001");
        assertThat(parsed.rows().getFirst().date()).isEqualTo(LocalDate.of(2026, 11, 3));
        assertThat(parsed.rows().getFirst().amount()).isEqualByComparingTo(new BigDecimal("1250"));
        assertThat(parsed.rows().get(1).amount()).isEqualByComparingTo(new BigDecimal("-80"));

        List<List<String>> edited = List.of(rows.get(0), List.of("SH001", "11-03", "风衣面料", "160", "12.5", "2,000.00"));
        // 改了数量、金额 2 格；删了退货行（6 格都有字）、合计行（2 格有字）
        assertThat(StatementRecognizer.editedCells(rows, edited)).isEqualTo(2 + 6 + 2);
    }

    /** 规则：手机照片的 EXIF 方向读得出来（6 = 要顺时针转 90 度）；没有 EXIF 的当正的 */
    @Test
    void exifOrientation() {
        byte[] tiff = {'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0};
        byte[] app1 = new byte[4 + 6 + tiff.length];
        app1[0] = (byte) 0xFF;
        app1[1] = (byte) 0xE1;
        int len = 2 + 6 + tiff.length;
        app1[2] = (byte) (len >> 8);
        app1[3] = (byte) len;
        System.arraycopy(new byte[]{'E', 'x', 'i', 'f', 0, 0}, 0, app1, 4, 6);
        System.arraycopy(tiff, 0, app1, 10, tiff.length);
        byte[] jpeg = new byte[2 + app1.length + 2];
        jpeg[0] = (byte) 0xFF;
        jpeg[1] = (byte) 0xD8;
        System.arraycopy(app1, 0, jpeg, 2, app1.length);
        jpeg[jpeg.length - 2] = (byte) 0xFF;
        jpeg[jpeg.length - 1] = (byte) 0xDA;
        assertThat(StatementRecognizer.exifOrientation(jpeg)).isEqualTo(6);
        assertThat(StatementRecognizer.exifOrientation(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xDA, 0, 2})).isEqualTo(1);
    }
}
