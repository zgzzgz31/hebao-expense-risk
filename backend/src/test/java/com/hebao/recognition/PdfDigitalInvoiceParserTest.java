package com.hebao.recognition;

import com.hebao.file.ArchiveVoucherService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfDigitalInvoiceParserTest {

    private final PdfDigitalInvoiceParser parser = new PdfDigitalInvoiceParser();

    @Test
    void parsesChineseDigitalInvoiceTextAndRendersPng() throws Exception {
        byte[] pdfBytes = createVerticalSampleInvoicePdf();
        byte[] png = parser.renderFirstPageToPng(pdfBytes);
        assertTrue(png.length > 8);
        assertEquals((byte) 0x89, png[0]);
        assertEquals((byte) 0x50, png[1]);
        assertEquals((byte) 0x4E, png[2]);
        assertEquals((byte) 0x47, png[3]);

        try (PDDocument probe = new PDDocument();
             ArchiveVoucherService.FontBundle fonts = ArchiveVoucherService.loadCjkFont(probe)) {
            if (fonts.cjkSupported()) {
                Optional<InvoiceExtraction> parsed = parser.tryParse(pdfBytes);
                assertTrue(parsed.isPresent());
                InvoiceExtraction ext = parsed.get();
                assertEquals("26312000000012345678", ext.invoiceNumber());
                assertEquals(LocalDate.of(2026, 12, 10), ext.invoiceDate());
                assertEquals("星澜科技", ext.buyerName());
                assertEquals("91310000MOCK00001X", ext.buyerTaxNo());
                assertEquals("示例科技有限公司", ext.sellerName());
                assertEquals("91310000MOCK00002X", ext.sellerTaxNo());
                assertEquals(new BigDecimal("100.00"), ext.amount());
                assertEquals(new BigDecimal("6.00"), ext.tax());
                assertEquals(new BigDecimal("106.00"), ext.total());
            }
        }
    }

    @Test
    void parsesStandardDualColumnDigitalInvoiceAndPersonalBuyerAndDetectsIncrementalTamper() throws Exception {
        try (PDDocument probe = new PDDocument();
             ArchiveVoucherService.FontBundle probeFont = ArchiveVoucherService.loadCjkFont(probe)) {
            if (!probeFont.cjkSupported()) {
                return;
            }
        }

        // 1. 国家税务总局标准左右双栏数电票（购买方在左半区、销售方在右半区且处于同一 Y 坐标）
        byte[] dualColPdf = createDualColumnInvoicePdf("星澜科技", "91310000MOCK00001X", "上海美团点评科技有限公司", "91310115MA1K3B0B1X");
        InvoiceExtraction dual = parser.tryParse(dualColPdf).orElseThrow();
        assertEquals("星澜科技", dual.buyerName());
        assertEquals("91310000MOCK00001X", dual.buyerTaxNo());
        assertEquals("上海美团点评科技有限公司", dual.sellerName());
        assertEquals("91310115MA1K3B0B1X", dual.sellerTaxNo());
        assertEquals(new BigDecimal("212.00"), dual.total());

        // 2. 个人抬头数电票（仅销方有税号，严禁将销方税号错赋给购方）
        byte[] personalPdf = createDualColumnInvoicePdf("个人", null, "北京滴滴出行科技有限公司", "91110108MA01D0B09Y");
        InvoiceExtraction personal = parser.tryParse(personalPdf).orElseThrow();
        assertEquals("个人", personal.buyerName());
        assertNull(personal.buyerTaxNo());
        assertEquals("北京滴滴出行科技有限公司", personal.sellerName());
        assertEquals("91110108MA01D0B09Y", personal.sellerTaxNo());

        // 3. 模拟无签章 PDF 被二次增量编辑保存（多 %%EOF 痕迹），防伪风险分 >= 50 触发 R012 拦截复核
        byte[] appendedSuffix = "\n% incremental edit\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);
        byte[] tamperedPdf = new byte[dualColPdf.length + appendedSuffix.length];
        System.arraycopy(dualColPdf, 0, tamperedPdf, 0, dualColPdf.length);
        System.arraycopy(appendedSuffix, 0, tamperedPdf, dualColPdf.length, appendedSuffix.length);
        Optional<InvoiceExtraction> tamperedParsed = parser.tryParse(tamperedPdf);
        assertTrue(tamperedParsed.isPresent());
        assertTrue(tamperedParsed.get().tamperRiskScore() >= 50);
    }

    private static byte[] createVerticalSampleInvoicePdf() throws Exception {
        try (PDDocument doc = new PDDocument();
             ArchiveVoucherService.FontBundle fonts = ArchiveVoucherService.loadCjkFont(doc);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                if (fonts.cjkSupported()) {
                    String[] lines = {
                            "电子发票（普通发票）",
                            "发票号码：26312000000012345678",
                            "开票日期：2026年12月10日",
                            "购买方信息 名称：星澜科技 统一社会信用代码/纳税人识别号：91310000MOCK00001X",
                            "销售方信息 名称：示例科技有限公司 统一社会信用代码/纳税人识别号：91310000MOCK00002X",
                            "合计 ￥100.00 ￥6.00",
                            "价税合计（大写）壹佰零陆元整 （小写）￥106.00"
                    };
                    float y = 740f;
                    for (String line : lines) {
                        cs.beginText();
                        cs.setFont(fonts.font(), 11);
                        cs.newLineAtOffset(40, y);
                        cs.showText(line);
                        cs.endText();
                        y -= 24f;
                    }
                } else {
                    cs.beginText();
                    cs.setFont(fonts.font(), 12);
                    cs.newLineAtOffset(40, 740);
                    cs.showText("Sample Invoice PDF");
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createDualColumnInvoicePdf(
            String buyerName,
            String buyerTaxNo,
            String sellerName,
            String sellerTaxNo
    ) throws Exception {
        try (PDDocument doc = new PDDocument();
             ArchiveVoucherService.FontBundle fonts = ArchiveVoucherService.loadCjkFont(doc);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                writeAt(cs, fonts, 210, 760, "电子发票（普通发票）");
                writeAt(cs, fonts, 380, 760, "发票号码：26312000000088886666");
                writeAt(cs, fonts, 380, 740, "开票日期：2026年12月11日");

                // 左右双栏并排（完全相同的 Y 坐标 700 和 676）
                writeAt(cs, fonts, 36, 700, "购买方信息  名称：" + buyerName);
                if (buyerTaxNo != null) {
                    writeAt(cs, fonts, 36, 676, "统一社会信用代码/纳税人识别号：" + buyerTaxNo);
                }

                writeAt(cs, fonts, 320, 700, "销售方信息  名称：" + sellerName);
                if (sellerTaxNo != null) {
                    writeAt(cs, fonts, 320, 676, "统一社会信用代码/纳税人识别号：" + sellerTaxNo);
                }

                writeAt(cs, fonts, 36, 620, "合计 ￥200.00 ￥12.00");
                writeAt(cs, fonts, 36, 592, "价税合计（大写）贰佰壹拾贰元整 （小写）￥212.00");
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void writeAt(
            PDPageContentStream cs,
            ArchiveVoucherService.FontBundle fonts,
            float x,
            float y,
            String text
    ) throws Exception {
        cs.beginText();
        cs.setFont(fonts.font(), 10);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }
}
