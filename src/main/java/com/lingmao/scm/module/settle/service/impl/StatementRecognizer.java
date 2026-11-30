package com.lingmao.scm.module.settle.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionClient.VisionException;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.settle.dto.OcrFile;
import com.lingmao.scm.module.settle.dto.OcrTable;
import com.lingmao.scm.module.system.service.FileService;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

/**
 * 对方对账单的照片、PDF → 一张表（RFC 022 §4）。
 * <ol>
 *   <li>拆页：照片一张一页（按 EXIF 摆正，长边超过 2000 像素的缩小）；PDF 每页按 150 DPI 画成图，能直接取出的文字一并带上（没嵌字体的中文画不出来时靠它）</li>
 *   <li>每页问一次看图模型（同时最多 4 页）：照原文逐格抄成 JSON，不换算、不补全，拿不准的写进 unclear</li>
 *   <li>拼起来：第一页的第一行当表头，后面几页重复的表头去掉，宽度补齐</li>
 * </ol>
 * 拼好的表交给人核对，核对完 {@link #toWorkbook} 变成一个工作表，走和 Excel 一样的读表、比对（TheirSheetReader、StatementComparer）
 */
@Component
@RequiredArgsConstructor
class StatementRecognizer {

    static final int MAX_PAGES = 20;
    private static final int MAX_SIDE = 2000;
    private static final int PARALLEL = 4;
    private static final int MAX_RAW_BYTES = 7 * 1024 * 1024;
    private static final int MAX_ROWS = 2000;
    private static final int MAX_COLS = 40;
    private static final int MAX_CELL = 500;
    private static final Duration PAGE_TIMEOUT = Duration.ofSeconds(150);

    static final String SYSTEM = "你是服装厂财务的录入员，把供应商、加工厂发来的对账单照片或 PDF 里的表格逐格抄成 JSON。只抄，不算、不改、不猜。";

    private final FileService fileService;
    private final VisionClient client;
    private final JsonMapper json;

    /** 交给模型的一页：label 用在提示和报错里（"照片 2""对账.pdf 第 3 页"） */
    record Page(String label, VisionClient.Image image, String textHint) {
    }

    /** 拼好的表和用量 */
    record Recognized(OcrTable table, int inputTokens, int outputTokens) {
    }

    // ---------------------------------------------------------------- 拆页

    List<Page> pages(List<OcrFile> files) {
        List<Page> pages = new ArrayList<>();
        int photo = 0;
        for (OcrFile f : files) {
            Path path = fileService.localPath(f.url()).orElseThrow(() -> new BizException("文件 " + f.name() + " 找不到了，请重新上传"));
            String ext = ext(f.name() == null ? f.url() : f.name());
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(path);
            } catch (IOException e) {
                throw new BizException("文件 " + f.name() + " 读不出来，请重新上传");
            }
            switch (ext) {
                case "pdf" -> pdfPages(f.name(), bytes, pages);
                case "jpg", "jpeg", "png", "webp" -> pages.add(new Page("照片 " + (++photo), photo(f.name(), ext, bytes), null));
                default -> throw new BizException(f.name() + " 不是照片或 PDF：识别只收 JPG、PNG、WEBP、PDF；Excel 用「上传对方对账单」");
            }
            if (pages.size() > MAX_PAGES) {
                throw new BizException("一次最多识别 " + MAX_PAGES + " 页：只传有表格的几页");
            }
        }
        return pages;
    }

    private static String ext(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[?#].*", "");
    }

    private VisionClient.Image photo(String name, String ext, byte[] bytes) {
        BufferedImage img;
        try {
            img = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            img = null;
        }
        if (img == null) {
            // ImageIO 不认 WEBP：不缩小，原样发（模型那边认）
            if (bytes.length > MAX_RAW_BYTES) {
                throw new BizException(name + " 太大了，转成 JPG 再传");
            }
            return new VisionClient.Image("jpg".equals(ext) ? "image/jpeg" : "image/" + ext, bytes);
        }
        int orientation = "jpg".equals(ext) || "jpeg".equals(ext) ? exifOrientation(bytes) : 1;
        if (orientation == 1 && Math.max(img.getWidth(), img.getHeight()) <= MAX_SIDE && bytes.length <= 4 * 1024 * 1024) {
            return new VisionClient.Image("png".equals(ext) ? "image/png" : "image/jpeg", bytes);
        }
        return new VisionClient.Image("image/jpeg", jpeg(shrink(upright(img, orientation))));
    }

    private void pdfPages(String name, byte[] bytes, List<Page> out) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            int n = doc.getNumberOfPages();
            if (out.size() + n > MAX_PAGES) {
                throw new BizException(name + " 有 " + n + " 页，一次最多识别 " + MAX_PAGES + " 页：只留有表格的几页再传");
            }
            PDFRenderer renderer = new PDFRenderer(doc);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            for (int i = 0; i < n; i++) {
                BufferedImage img = renderer.renderImageWithDPI(i, 150, ImageType.RGB);
                stripper.setStartPage(i + 1);
                stripper.setEndPage(i + 1);
                String text = stripper.getText(doc).strip();
                String hint = text.length() < 20 ? null : text.length() > 6000 ? text.substring(0, 6000) : text;
                out.add(new Page(name + " 第 " + (i + 1) + " 页", new VisionClient.Image("image/jpeg", jpeg(shrink(img))), hint));
            }
        } catch (InvalidPasswordException e) {
            throw new BizException(name + " 有密码，打不开：让对方发没加密的，或者截图传照片");
        } catch (IOException e) {
            throw new BizException(name + " 不是正常的 PDF，打不开");
        }
    }

    /** JPEG 的 EXIF 方向（1 正、3 倒、6 要顺时针转 90 度、8 要逆时针转 90 度；镜像的按不镜像算）；读不出是 1 */
    static int exifOrientation(byte[] b) {
        int i = 2;
        while (i + 4 < b.length && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            if ((b[i] & 0xFF) != 0xFF) {
                return 1;
            }
            int marker = b[i + 1] & 0xFF;
            int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
            if (marker == 0xE1 && i + 10 < b.length && new String(b, i + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1).equals("Exif")) {
                int tiff = i + 10;
                boolean little = b[tiff] == 'I';
                int ifd = tiff + read32(b, tiff + 4, little);
                if (ifd + 2 > b.length) {
                    return 1;
                }
                int entries = read16(b, ifd, little);
                for (int e = 0; e < entries; e++) {
                    int at = ifd + 2 + e * 12;
                    if (at + 12 > b.length) {
                        return 1;
                    }
                    if (read16(b, at, little) == 0x0112) {
                        int v = read16(b, at + 8, little);
                        return switch (v) {
                            case 3, 4 -> 3;
                            case 5, 6 -> 6;
                            case 7, 8 -> 8;
                            default -> 1;
                        };
                    }
                }
                return 1;
            }
            if (marker == 0xDA) {
                return 1;   // 到图像数据了，前面没有 EXIF
            }
            i += 2 + len;
        }
        return 1;
    }

    private static int read16(byte[] b, int at, boolean little) {
        return little ? (b[at] & 0xFF) | ((b[at + 1] & 0xFF) << 8) : ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
    }

    private static int read32(byte[] b, int at, boolean little) {
        return little ? read16(b, at, true) | (read16(b, at + 2, true) << 16) : (read16(b, at, false) << 16) | read16(b, at + 2, false);
    }

    private static BufferedImage upright(BufferedImage img, int orientation) {
        if (orientation == 1) {
            return img;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        boolean swap = orientation == 6 || orientation == 8;
        BufferedImage out = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
        AffineTransform t = new AffineTransform();
        switch (orientation) {
            case 3 -> {
                t.translate(w, h);
                t.rotate(Math.PI);
            }
            case 6 -> {
                t.translate(h, 0);
                t.rotate(Math.PI / 2);
            }
            default -> {
                t.translate(0, w);
                t.rotate(-Math.PI / 2);
            }
        }
        Graphics2D g = out.createGraphics();
        g.drawImage(img, t, null);
        g.dispose();
        return out;
    }

    private static BufferedImage shrink(BufferedImage img) {
        int side = Math.max(img.getWidth(), img.getHeight());
        double k = side <= MAX_SIDE ? 1 : (double) MAX_SIDE / side;
        int w = (int) Math.round(img.getWidth() * k);
        int h = (int) Math.round(img.getHeight() * k);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(img, 0, 0, w, h, java.awt.Color.WHITE, null);
        g.dispose();
        return out;
    }

    private static byte[] jpeg(BufferedImage img) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.85f);
            writer.write(null, new IIOImage(img, null, null), p);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- 识别

    /** 一页一页问（同时最多 4 页），拼成一张表；哪一页出错整个报错（说是哪一页） */
    Recognized recognize(VisionSettings s, List<Page> pages) {
        Semaphore gate = new Semaphore(PARALLEL);
        List<Future<PageResult>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < pages.size(); i++) {
                int no = i;
                futures.add(pool.submit(() -> {
                    gate.acquire();
                    try {
                        return one(s, pages.get(no), no, pages.size());
                    } finally {
                        gate.release();
                    }
                }));
            }
            List<PageResult> results = new ArrayList<>();
            for (Future<PageResult> f : futures) {
                results.add(f.get());
            }
            return merge(results, pages.size() > 1);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new VisionException("识别出错了：" + e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VisionException("识别被中断");
        }
    }

    record PageResult(String label, List<List<String>> rows, List<String> unclear, int in, int out) {
    }

    private PageResult one(VisionSettings s, Page page, int index, int total) {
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
        if (page.textHint() != null) {
            prompt.append("\n\n这一页 PDF 里能直接取出的文字（排版可能乱，表格以图为准，用来核对字）：\n").append(page.textHint());
        }
        VisionClient.Reply reply;
        try {
            reply = client.ask(s, SYSTEM, prompt.toString(), List.of(page.image()), PAGE_TIMEOUT);
        } catch (VisionException e) {
            throw new VisionException(page.label() + "：" + e.getMessage());
        }
        return parse(page.label(), reply);
    }

    /** 模型回的文字 → 表：去掉 ```json 这种包装，取第一个 { 到最后一个 } */
    PageResult parse(String label, VisionClient.Reply reply) {
        String t = reply.text();
        int from = t.indexOf('{');
        int to = t.lastIndexOf('}');
        JsonNode node = null;
        if (from >= 0 && to > from) {
            try {
                node = json.readTree(t.substring(from, to + 1));
            } catch (RuntimeException ignored) {
                node = null;
            }
        }
        if (node == null || !node.path("rows").isArray()) {
            throw new VisionException(label + "：识别服务回的不是表格（" + (t.length() > 80 ? t.substring(0, 80) + "…" : t) + "），再试一次，或者换个清楚点的照片");
        }
        List<List<String>> rows = new ArrayList<>();
        for (JsonNode r : node.path("rows")) {
            if (!r.isArray()) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (JsonNode c : r) {
                String v = c.isNull() ? "" : c.isString() ? c.asString() : c.toString();
                v = v.replaceAll("\\s+", " ").strip();
                cells.add(v.length() > MAX_CELL ? v.substring(0, MAX_CELL) : v);
            }
            if (cells.stream().anyMatch(c -> !c.isEmpty())) {
                rows.add(cells);
            }
        }
        List<String> unclear = new ArrayList<>();
        for (JsonNode u : node.path("unclear")) {
            String v = u.asString("").strip();
            if (!v.isEmpty()) {
                unclear.add(v);
            }
        }
        return new PageResult(label, rows, unclear, reply.inputTokens(), reply.outputTokens());
    }

    /** 拼页：第一页有内容的第一行当表头；后面几页第一行和表头一样（大半格子相同）的去掉；宽度补齐到最宽的一行 */
    static Recognized merge(List<PageResult> pages, boolean labelUnclear) {
        List<List<String>> rows = new ArrayList<>();
        List<String> unclear = new ArrayList<>();
        List<String> header = null;
        int in = 0;
        int out = 0;
        for (PageResult p : pages) {
            in += p.in();
            out += p.out();
            for (String u : p.unclear()) {
                unclear.add(labelUnclear ? p.label() + "：" + u : u);
            }
            List<List<String>> body = p.rows();
            if (body.isEmpty()) {
                continue;
            }
            if (header == null) {
                header = body.getFirst();
            } else if (sameHeader(header, body.getFirst())) {
                body = body.subList(1, body.size());
            }
            rows.addAll(body);
        }
        int width = Math.min(MAX_COLS, rows.stream().mapToInt(List::size).max().orElse(0));
        List<List<String>> fixed = new ArrayList<>();
        for (List<String> r : rows.subList(0, Math.min(rows.size(), MAX_ROWS))) {
            List<String> cells = new ArrayList<>(r.subList(0, Math.min(r.size(), width)));
            while (cells.size() < width) {
                cells.add("");
            }
            fixed.add(cells);
        }
        return new Recognized(new OcrTable(fixed, unclear), in, out);
    }

    static boolean sameHeader(List<String> header, List<String> row) {
        int same = 0;
        int filled = 0;
        for (int i = 0; i < header.size(); i++) {
            String h = TheirSheetReader.normalize(header.get(i));
            if (h.isEmpty()) {
                continue;
            }
            filled++;
            if (i < row.size() && h.equals(TheirSheetReader.normalize(row.get(i)))) {
                same++;
            }
        }
        return filled > 0 && same * 2 > filled;
    }

    // ---------------------------------------------------------------- 给读表的

    /** 核对过的表 → 一个工作表（格子都是文字），交给 TheirSheetReader 和 Excel 一样读 */
    static Workbook toWorkbook(List<List<String>> rows) {
        Workbook wb = new XSSFWorkbook();
        Sheet sheet = wb.createSheet("识别结果");
        for (int r = 0; r < rows.size(); r++) {
            Row row = sheet.createRow(r);
            List<String> cells = rows.get(r);
            for (int c = 0; c < cells.size(); c++) {
                String v = cells.get(c);
                if (v != null && !v.isBlank()) {
                    row.createCell(c).setCellValue(v.strip());
                }
            }
        }
        return wb;
    }

    /** 人改了几个格子：按位置比，加的行、删的行按格子数算 */
    static int editedCells(List<List<String>> before, List<List<String>> after) {
        int n = 0;
        int rows = Math.max(before.size(), after.size());
        for (int r = 0; r < rows; r++) {
            List<String> a = r < before.size() ? before.get(r) : List.of();
            List<String> b = r < after.size() ? after.get(r) : List.of();
            for (int c = 0; c < Math.max(a.size(), b.size()); c++) {
                String x = c < a.size() && a.get(c) != null ? a.get(c).strip() : "";
                String y = c < b.size() && b.get(c) != null ? b.get(c).strip() : "";
                if (!x.equals(y)) {
                    n++;
                }
            }
        }
        return n;
    }
}
