package com.hebao.recognition;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.PDFTextStripperByArea;

import javax.imageio.ImageIO;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 Apache PDFBox 3 的中国标准双栏数电票/电子发票坐标分区解析、签章增量篡改检测与扫描件转 PNG 工具。
 */
public class PdfDigitalInvoiceParser {

    private static final Pattern CODE_PATTERN = Pattern.compile("发票代码\\s*[:：]?\\s*(\\d{10,12})");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("发票号码\\s*[:：]?\\s*(\\d{8,20})");
    private static final Pattern DATE_PATTERN = Pattern.compile("开票日期\\s*[:：]?\\s*(\\d{4})\\s*[年\\-/]\\s*(\\d{1,2})\\s*[月\\-/]\\s*(\\d{1,2})\\s*日?");
    private static final Pattern NAME_PATTERN = Pattern.compile(
            "名\\s*称\\s*[:：]\\s*([^\\r\\n:：]+?)(?=\\s+(?:名\\s*称|销\\s*售\\s*方|购\\s*买\\s*方|(?:统一社会信用代码/)?纳税人识别号|统一社会信用代码|地\\s*址|开户行)|\\r|\\n|$)"
    );
    private static final Pattern TAX_NO_PATTERN = Pattern.compile("(?:纳税人识别号|统一社会信用代码/纳税人识别号)\\s*[:：]\\s*([0-9A-Z]{15,20})");
    private static final Pattern TOTAL_PATTERN = Pattern.compile("(?:价税合计|（小写）|\\(小写\\))[^\\d¥￥]*[¥￥]\\s*([\\d,]+\\.\\d{2})");
    private static final Pattern AMOUNT_TAX_PATTERN = Pattern.compile("合\\s*计\\s*[¥￥]?\\s*([\\d,]+\\.\\d{2})\\s*[¥￥]?\\s*([\\d,]+\\.\\d{2})");
    private static final Pattern SELLER_HEADER_PATTERN = Pattern.compile("销\\s*售\\s*方");
    private static final List<String> EDITOR_KEYWORDS = List.of(
            "acrobat", "foxit", "wps", "pdfescape", "sejda", "ilovepdf", "nitro", "phantompdf", "pdfelement", "libreoffice"
    );

    public Optional<InvoiceExtraction> tryParse(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            return Optional.empty();
        }
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            if (document.getNumberOfPages() == 0) {
                return Optional.empty();
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(document);
            if (text == null || text.isBlank()) {
                return Optional.empty();
            }

            String invoiceCode = truncate(matchGroup(CODE_PATTERN, text, 1), 32);
            String invoiceNumber = truncate(matchGroup(NUMBER_PATTERN, text, 1), 32);
            LocalDate invoiceDate = parseDate(text);

            PartyPair parties = extractPartiesByLayout(document.getPage(0), text);

            BigDecimal total = parseMoney(matchGroup(TOTAL_PATTERN, text, 1));
            BigDecimal amount = null;
            BigDecimal tax = null;
            Matcher amtMatcher = AMOUNT_TAX_PATTERN.matcher(text);
            if (amtMatcher.find()) {
                amount = parseMoney(amtMatcher.group(1));
                tax = parseMoney(amtMatcher.group(2));
            }

            if (invoiceNumber == null || total == null) {
                return Optional.empty();
            }

            TamperAssessment tamper = assessPdfIntegrity(document, pdfBytes);
            String raw = "{\"source\":\"pdf-text\",\"invoiceNumber\":\"" + invoiceNumber
                    + "\",\"textLength\":" + text.length()
                    + ",\"tamperRiskScore\":" + tamper.score() + "}";
            return Optional.of(new InvoiceExtraction(
                    invoiceCode == null ? "" : invoiceCode,
                    invoiceNumber,
                    invoiceDate,
                    truncate(parties.sellerName(), 128),
                    truncate(parties.sellerTaxNo(), 32),
                    truncate(parties.buyerName(), 128),
                    truncate(parties.buyerTaxNo(), 32),
                    amount,
                    tax,
                    total,
                    raw,
                    tamper.score(),
                    tamper.notes()
            ));
        } catch (Exception exception) {
            return Optional.empty();
        }
    }

    private static PartyPair extractPartiesByLayout(PDPage firstPage, String fullText) throws IOException {
        PDRectangle box = firstPage.getCropBox() != null ? firstPage.getCropBox() : firstPage.getMediaBox();
        float midX = box.getLowerLeftX() + box.getWidth() / 2f;
        float height = box.getHeight();
        float lowerY = box.getLowerLeftY();

        PDFTextStripperByArea areaStripper = new PDFTextStripperByArea();
        areaStripper.setSortByPosition(true);
        areaStripper.addRegion("leftBuyer", new Rectangle2D.Float(box.getLowerLeftX(), lowerY, box.getWidth() / 2f, height));
        areaStripper.addRegion("rightSeller", new Rectangle2D.Float(midX, lowerY, box.getWidth() / 2f, height));
        areaStripper.extractRegions(firstPage);

        String leftText = areaStripper.getTextForRegion("leftBuyer");
        String rightText = areaStripper.getTextForRegion("rightSeller");

        List<String> leftNames = matchAll(NAME_PATTERN, leftText);
        List<String> rightNames = matchAll(NAME_PATTERN, rightText);
        boolean dualColumn = !leftNames.isEmpty() && !rightNames.isEmpty()
                && (rightText.contains("销") || leftNames.size() == 1);

        if (dualColumn) {
            String buyerName = cleanName(leftNames.get(0));
            String sellerName = cleanName(rightNames.get(0));
            List<String> leftTaxNos = matchAll(TAX_NO_PATTERN, leftText);
            List<String> rightTaxNos = matchAll(TAX_NO_PATTERN, rightText);
            String buyerTaxNo = leftTaxNos.isEmpty() ? null : leftTaxNos.get(0).trim();
            String sellerTaxNo = rightTaxNos.isEmpty() ? null : rightTaxNos.get(0).trim();
            return new PartyPair(buyerName, buyerTaxNo, sellerName, sellerTaxNo);
        }

        // 单栏纵向排布回退：按「销售方」标题切分购销区块，防止个人抬头发票误将销方税号赋给购方
        Matcher sellerHeader = SELLER_HEADER_PATTERN.matcher(fullText);
        if (sellerHeader.find()) {
            String buyerSection = fullText.substring(0, sellerHeader.start());
            String sellerSection = fullText.substring(sellerHeader.start());
            String buyerName = cleanName(matchGroup(NAME_PATTERN, buyerSection, 1));
            String buyerTaxNo = matchGroup(TAX_NO_PATTERN, buyerSection, 1);
            String sellerName = cleanName(matchGroup(NAME_PATTERN, sellerSection, 1));
            String sellerTaxNo = matchGroup(TAX_NO_PATTERN, sellerSection, 1);
            if (buyerName != null || sellerName != null) {
                return new PartyPair(buyerName, buyerTaxNo, sellerName, sellerTaxNo);
            }
        }

        List<String> names = matchAll(NAME_PATTERN, fullText);
        String buyerName = names.size() >= 1 ? cleanName(names.get(0)) : null;
        String sellerName = names.size() >= 2 ? cleanName(names.get(1)) : null;

        List<TaxMatch> taxMatches = matchAllWithIndex(TAX_NO_PATTERN, fullText);
        String buyerTaxNo = null;
        String sellerTaxNo = null;
        if (taxMatches.size() >= 2) {
            buyerTaxNo = taxMatches.get(0).value();
            sellerTaxNo = taxMatches.get(1).value();
        } else if (taxMatches.size() == 1) {
            int secondNameIdx = findNthMatchStart(NAME_PATTERN, fullText, 2);
            if (secondNameIdx > 0 && taxMatches.get(0).startIndex() < secondNameIdx) {
                buyerTaxNo = taxMatches.get(0).value();
            } else {
                sellerTaxNo = taxMatches.get(0).value();
            }
        }
        return new PartyPair(buyerName, buyerTaxNo, sellerName, sellerTaxNo);
    }

    static TamperAssessment assessPdfIntegrity(PDDocument document, byte[] pdfBytes) {
        try {
            List<PDSignature> signatures = document.getSignatureDictionaries();
            if (signatures != null && !signatures.isEmpty()) {
                for (PDSignature sig : signatures) {
                    int[] byteRange = sig.getByteRange();
                    if (byteRange != null && byteRange.length == 4) {
                        long signedEnd = (long) byteRange[2] + (long) byteRange[3];
                        // 若签名覆盖范围之后仍被追加超过尾部空白的增量对象，判定为签章后二次篡改
                        if (signedEnd > 0 && pdfBytes.length - signedEnd > 64) {
                            return new TamperAssessment(85, "PDF 电子签章后存在增量字节篡改，疑似伪造改字");
                        }
                    }
                }
                return new TamperAssessment(0, null);
            }

            int eofCount = countEofMarkers(pdfBytes);
            if (eofCount > 1) {
                return new TamperAssessment(65, "PDF 无税局数字签章且存在多次增量保存痕迹（%%EOF=" + eofCount + "）");
            }

            PDDocumentInformation info = document.getDocumentInformation();
            if (info != null) {
                Calendar created = info.getCreationDate();
                Calendar modified = info.getModificationDate();
                if (created != null && modified != null
                        && Math.abs(modified.getTimeInMillis() - created.getTimeInMillis()) > 5_000L) {
                    return new TamperAssessment(60, "PDF 无电子签章且修改时间与创建时间不一致，疑似二次编辑");
                }
                String meta = ((info.getProducer() == null ? "" : info.getProducer()) + " "
                        + (info.getCreator() == null ? "" : info.getCreator())).toLowerCase(Locale.ROOT);
                for (String kw : EDITOR_KEYWORDS) {
                    if (meta.contains(kw)) {
                        return new TamperAssessment(60, "PDF 无电子签章且元数据检出编辑器痕迹（" + kw + "）");
                    }
                }
            }
            return new TamperAssessment(0, null);
        } catch (Exception ignored) {
            return new TamperAssessment(0, null);
        }
    }

    private static int countEofMarkers(byte[] pdfBytes) {
        String raw = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        int count = 0;
        int idx = 0;
        while ((idx = raw.indexOf("%%EOF", idx)) >= 0) {
            count++;
            idx += 5;
        }
        return count;
    }

    public byte[] renderFirstPageToPng(byte[] pdfBytes) {
        try (PDDocument document = Loader.loadPDF(pdfBytes);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDFRenderer renderer = new PDFRenderer(document);
            BufferedImage image = renderer.renderImageWithDPI(0, 180f);
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException exception) {
            throw new RecognitionException("PDF 渲染为图片失败", false, exception);
        }
    }

    private static String matchGroup(Pattern pattern, String text, int group) {
        if (text == null) {
            return null;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(group).trim() : null;
    }

    private static List<String> matchAll(Pattern pattern, String text) {
        if (text == null) {
            return List.of();
        }
        Matcher matcher = pattern.matcher(text);
        List<String> list = new ArrayList<>();
        while (matcher.find()) {
            list.add(matcher.group(1).trim());
        }
        return list;
    }

    private static List<TaxMatch> matchAllWithIndex(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        List<TaxMatch> list = new ArrayList<>();
        while (matcher.find()) {
            list.add(new TaxMatch(matcher.group(1).trim(), matcher.start()));
        }
        return list;
    }

    private static int findNthMatchStart(Pattern pattern, String text, int nth) {
        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
            if (count == nth) {
                return matcher.start();
            }
        }
        return -1;
    }

    private static LocalDate parseDate(String text) {
        Matcher matcher = DATE_PATTERN.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        int year = Integer.parseInt(matcher.group(1));
        int month = Integer.parseInt(matcher.group(2));
        int day = Integer.parseInt(matcher.group(3));
        return LocalDate.of(year, month, day);
    }

    private static BigDecimal parseMoney(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return new BigDecimal(raw.replace(",", "").trim());
    }

    private static String cleanName(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.replaceAll("\\s*(?:纳税人识别号|统一社会信用代码|销\\s*售\\s*方|购\\s*买\\s*方|名\\s*称\\s*[:：]).*$", "").trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    private record PartyPair(String buyerName, String buyerTaxNo, String sellerName, String sellerTaxNo) {
    }

    private record TaxMatch(String value, int startIndex) {
    }

    record TamperAssessment(int score, String notes) {
    }
}
