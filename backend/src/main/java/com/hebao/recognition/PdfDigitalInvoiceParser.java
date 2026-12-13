package com.hebao.recognition;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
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
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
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
    private static final float TARGET_RENDER_DPI = 180f;
    private static final float MIN_RENDER_DPI = 36f;
    private static final int MAX_RENDER_DIMENSION_PX = 2400;
    private static final Semaphore RENDER_SEMAPHORE = new Semaphore(4);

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
            boolean hasEmptyOrInvalidSigDict = false;
            if (signatures != null && !signatures.isEmpty()) {
                boolean hasValidCoveredSignature = false;
                long maxSignedEnd = 0L;
                for (PDSignature sig : signatures) {
                    int[] byteRange = sig.getByteRange();
                    boolean hasContents = sig.getCOSObject().getDictionaryObject(COSName.CONTENTS) != null
                            && sig.getContents() != null
                            && sig.getContents().length > 0;
                    if (byteRange == null || byteRange.length != 4 || !hasContents) {
                        hasEmptyOrInvalidSigDict = true;
                        continue;
                    }
                    long start1 = byteRange[0];
                    long len1 = byteRange[1];
                    long start2 = byteRange[2];
                    long len2 = byteRange[3];
                    long signedEnd = start2 + len2;
                    // 严格校验 ByteRange 连续性与覆盖范围：必须从文件字节 0 起始，且两段有序不相交且不越界
                    if (start1 != 0 || len1 <= 0 || start2 <= start1 + len1 || len2 <= 0 || signedEnd > pdfBytes.length) {
                        return new TamperAssessment(85, "PDF 电子签章 ByteRange 覆盖范围异常，疑似伪造或截断签章");
                    }
                    // 校验两段签名区间之间的间隙仅为合法的 /Contents <HEX...> 十六进制签名值，防止中间留出巨额未签名篡改区
                    if (!isPureHexSignatureGap(pdfBytes, (int) (start1 + len1), (int) start2)) {
                        return new TamperAssessment(85, "PDF 电子签章 ByteRange 间隙存在非签名未保护字节，疑似伪造或篡改");
                    }
                    hasValidCoveredSignature = true;
                    maxSignedEnd = Math.max(maxSignedEnd, signedEnd);
                }
                if (hasValidCoveredSignature) {
                    if (pdfBytes.length - maxSignedEnd > 64) {
                        return new TamperAssessment(85, "PDF 电子签章后存在增量字节篡改，疑似伪造改字");
                    }
                    return new TamperAssessment(0, null);
                }
            }

            int eofCount = countEofMarkers(pdfBytes);
            if (eofCount > 1) {
                return new TamperAssessment(65, "PDF 无有效税局数字签章且存在多次增量保存痕迹（%%EOF=" + eofCount + "）");
            }

            PDDocumentInformation info = document.getDocumentInformation();
            if (info != null) {
                Calendar created = info.getCreationDate();
                Calendar modified = info.getModificationDate();
                if (created != null && modified != null
                        && Math.abs(modified.getTimeInMillis() - created.getTimeInMillis()) > 5_000L) {
                    return new TamperAssessment(60, "PDF 无有效电子签章且修改时间与创建时间不一致，疑似二次编辑");
                }
                String meta = ((info.getProducer() == null ? "" : info.getProducer()) + " "
                        + (info.getCreator() == null ? "" : info.getCreator())).toLowerCase(Locale.ROOT);
                for (String kw : EDITOR_KEYWORDS) {
                    if (meta.contains(kw)) {
                        return new TamperAssessment(60, "PDF 无有效电子签章且元数据检出编辑器痕迹（" + kw + "）");
                    }
                }
            }
            if (hasEmptyOrInvalidSigDict) {
                return new TamperAssessment(55, "PDF 存在空签章字典（缺少有效 ByteRange 或签名内容），疑似伪造或已剥离签章");
            }
            return new TamperAssessment(0, null);
        } catch (Exception ignored) {
            return new TamperAssessment(0, null);
        }
    }

    private static boolean isPureHexSignatureGap(byte[] pdfBytes, int gapStart, int gapEnd) {
        if (gapStart < 0 || gapEnd > pdfBytes.length || gapEnd - gapStart < 4) {
            return false;
        }
        if (pdfBytes[gapStart] != '<' || pdfBytes[gapEnd - 1] != '>') {
            return false;
        }
        int hexDigits = 0;
        for (int i = gapStart + 1; i < gapEnd - 1; i++) {
            byte b = pdfBytes[i];
            boolean isHex = (b >= '0' && b <= '9') || (b >= 'a' && b <= 'f') || (b >= 'A' && b <= 'F');
            boolean isWs = b == ' ' || b == '\t' || b == '\r' || b == '\n';
            if (isHex) {
                hexDigits++;
            } else if (!isWs) {
                return false;
            }
        }
        return hexDigits >= 2;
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
        boolean acquired = false;
        try {
            acquired = RENDER_SEMAPHORE.tryAcquire(15, TimeUnit.SECONDS);
            if (!acquired) {
                throw new RecognitionException("PDF 渲染并发队列繁忙，请稍后重试", true, null);
            }
            try (PDDocument document = Loader.loadPDF(pdfBytes);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (document.getNumberOfPages() == 0) {
                    throw new RecognitionException("PDF 不包含有效页面", false, null);
                }
                PDPage firstPage = document.getPage(0);
                float effectiveDpi = computeSafeRenderDpi(firstPage);
                PDFRenderer renderer = new PDFRenderer(document);
                BufferedImage image = renderer.renderImageWithDPI(0, effectiveDpi);
                ImageIO.write(image, "png", out);
                return out.toByteArray();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RecognitionException("PDF 渲染被中断", true, interrupted);
        } catch (IOException exception) {
            throw new RecognitionException("PDF 渲染为图片失败", false, exception);
        } finally {
            if (acquired) {
                RENDER_SEMAPHORE.release();
            }
        }
    }

    static float computeSafeRenderDpi(PDPage page) {
        PDRectangle box = page.getCropBox() != null ? page.getCropBox() : page.getMediaBox();
        if (box == null || box.getWidth() <= 0 || box.getHeight() <= 0) {
            return TARGET_RENDER_DPI;
        }
        float maxPoints = Math.max(box.getWidth(), box.getHeight());
        float expectedMaxPx = (maxPoints / 72f) * TARGET_RENDER_DPI;
        if (expectedMaxPx <= MAX_RENDER_DIMENSION_PX) {
            return TARGET_RENDER_DPI;
        }
        float scaled = TARGET_RENDER_DPI * (MAX_RENDER_DIMENSION_PX / expectedMaxPx);
        return Math.max(MIN_RENDER_DPI, scaled);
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
