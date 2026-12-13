package com.hebao.risk;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiskEngineTest {

    private final RiskEngine engine = new RiskEngine();

    @Test
    void passesCleanInvoice() {
        RiskEngine.Outcome outcome = engine.evaluate(context(List.of(invoice(1L, "100", "88.00", "星澜科技")), List.of(), 1));
        assertEquals(RiskLevel.PASS, outcome.level());
        assertEquals(0, outcome.riskScore());
        assertTrue(outcome.hits().isEmpty());
    }

    @Test
    void rejectsDuplicateInsideClaim() {
        RiskEngine.Outcome outcome = engine.evaluate(context(List.of(
                invoice(1L, "100", "40.00", "星澜科技"),
                invoice(2L, "100", "40.00", "星澜科技")
        ), List.of(), 1));
        assertEquals(RiskLevel.REJECT, outcome.level());
        assertEquals("R001", outcome.hits().get(0).code());
    }

    @Test
    void rejectsDuplicateOccupiedInvoice() {
        RiskEngine.Outcome outcome = engine.evaluate(context(
                List.of(invoice(1L, "100", "88.00", "星澜科技")),
                List.of(new RiskEngine.OccupiedInvoice("#100", "BX1", "91310000MOCK00002X", "100", LocalDate.of(2026, 12, 1))),
                1
        ));
        assertEquals(RiskLevel.REJECT, outcome.level());
        assertTrue(outcome.hits().get(0).message().contains("BX1"));
    }

    @Test
    void rejectsDuplicateByFileSha256AcrossClaims() {
        RiskEngine.InvoiceFact inv = new RiskEngine.InvoiceFact(
                1L, "#999", "999", LocalDate.of(2026, 12, 2),
                "91310000MOCK00002X", "星澜科技", new BigDecimal("88.00"),
                "sha256-same-file", "91310000MOCK00001X", new BigDecimal("80.00"), new BigDecimal("8.00")
        );
        RiskEngine.OccupiedInvoice occupied = new RiskEngine.OccupiedInvoice(
                "#888", "BX202612010001", "91310000MOCK00002X", "888",
                LocalDate.of(2026, 12, 1), "sha256-same-file"
        );
        RiskEngine.Outcome outcome = engine.evaluate(context(List.of(inv), List.of(occupied), 1));
        assertEquals(RiskLevel.REJECT, outcome.level());
        assertEquals("R001", outcome.hits().get(0).code());
        assertTrue(outcome.hits().get(0).message().contains("BX202612010001"));
    }

    @Test
    void rejectsWrongBuyerAndStopsLaterRules() {
        RiskEngine.Outcome outcome = engine.evaluate(context(List.of(invoice(1L, "100", "88.00", "别的公司")), List.of(), 1));
        assertEquals(RiskLevel.REJECT, outcome.level());
        assertTrue(outcome.hits().stream().allMatch(hit -> hit.code().equals("R002")));
    }

    @Test
    void rejectsWrongBuyerTaxNo() {
        RiskEngine.InvoiceFact inv = new RiskEngine.InvoiceFact(
                1L, "#100", "100", LocalDate.of(2026, 12, 2),
                "91310000MOCK00002X", "星澜科技", new BigDecimal("88.00"),
                "sha1", "91310000WRONG9999X", new BigDecimal("80.00"), new BigDecimal("8.00")
        );
        RiskEngine.Context ctx = new RiskEngine.Context(
                new BigDecimal("88.00"), new BigDecimal("200.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, true, true, true, 1,
                List.of(inv), List.of(),
                "91310000MOCK00001X", 180, true, true
        );
        RiskEngine.Outcome outcome = engine.evaluate(ctx);
        assertEquals(RiskLevel.REJECT, outcome.level());
        assertEquals("R002", outcome.hits().get(0).code());
    }

    @Test
    void rejectsWhenClaimAmountExceedsInvoiceTotal() {
        RiskEngine.Context source = context(List.of(invoice(1L, "100", "88.00", "星澜科技")), List.of(), 1);
        RiskEngine.Outcome outcome = engine.evaluate(copy(source, new BigDecimal("100.00"), source.limitAmount(), source.recentClaimCount()));
        assertEquals(RiskLevel.REJECT, outcome.level());
        assertEquals("R003", outcome.hits().get(0).code());
    }

    @Test
    void manualWhenSlightlyOverLimitAndRejectWhenFarOver() {
        RiskEngine.Outcome manual = engine.evaluate(context(List.of(invoice(1L, "100", "230.00", "星澜科技")), List.of(), 1));
        assertEquals(RiskLevel.MANUAL, manual.level());
        assertEquals("R004", manual.hits().get(0).code());

        RiskEngine.Outcome reject = engine.evaluate(context(List.of(invoice(1L, "101", "300.00", "星澜科技")), List.of(), 1));
        assertEquals(RiskLevel.REJECT, reject.level());
        assertEquals("R004", reject.hits().get(0).code());
    }

    @Test
    void manualWhenFieldsMissingAndSkipsSerialRule() {
        RiskEngine.InvoiceFact incomplete = new RiskEngine.InvoiceFact(1L, "hash:abc", null, null, "91310000MOCK00002X", "星澜科技", null);
        RiskEngine.Context source = context(List.of(incomplete), List.of(), 1);
        RiskEngine.Outcome outcome = engine.evaluate(copy(source, BigDecimal.ZERO, source.limitAmount(), 1));
        assertEquals(RiskLevel.MANUAL, outcome.level());
        assertEquals("R006", outcome.hits().get(0).code());
        assertTrue(outcome.hits().stream().noneMatch(hit -> hit.code().equals("R005")));
    }

    @Test
    void manualWhenSerialNumberAcrossClaimsOrInsideClaim() {
        RiskEngine.Outcome outcome = engine.evaluate(context(
                List.of(invoice(1L, "101", "88.00", "星澜科技")),
                List.of(new RiskEngine.OccupiedInvoice("#100", "BX9", "91310000MOCK00002X", "100", LocalDate.of(2026, 12, 1))),
                1
        ));
        assertEquals(RiskLevel.MANUAL, outcome.level());
        assertEquals("R005", outcome.hits().get(0).code());

        RiskEngine.Outcome inside = engine.evaluate(context(
                List.of(
                        invoice(1L, "201", "50.00", "星澜科技"),
                        invoice(2L, "202", "50.00", "星澜科技")
                ),
                List.of(),
                1
        ));
        assertEquals(RiskLevel.MANUAL, inside.level());
        assertTrue(inside.hits().stream().anyMatch(hit -> "R005".equals(hit.code())));
    }

    @Test
    void skipsSerialWhenNumberIsNotNumeric() {
        RiskEngine.InvoiceFact invoice = new RiskEngine.InvoiceFact(
                1L, "#A1", "A1", LocalDate.of(2026, 12, 2), "91310000MOCK00002X", "星澜科技", new BigDecimal("88.00"));
        RiskEngine.Outcome outcome = engine.evaluate(context(
                List.of(invoice),
                List.of(new RiskEngine.OccupiedInvoice("#A2", "BX9", "91310000MOCK00002X", "A2", LocalDate.of(2026, 12, 1))),
                1
        ));
        assertEquals(RiskLevel.PASS, outcome.level());
    }

    @Test
    void manualWhenFrequentOrLarge() {
        RiskEngine.Outcome frequent = engine.evaluate(context(List.of(invoice(1L, "100", "88.00", "星澜科技")), List.of(), 6));
        assertEquals(RiskLevel.MANUAL, frequent.level());
        assertEquals("R007", frequent.hits().get(0).code());

        RiskEngine.Outcome large = engine.evaluate(context(List.of(invoice(1L, "100", "5000.00", "星澜科技")), List.of(), 1));
        assertTrue(large.hits().stream().anyMatch(hit -> hit.code().equals("R008") || hit.code().equals("R004")));
    }

    @Test
    void manualWhenInvoiceExpiredOrTaxMismatchAndCapsScore() {
        LocalDate expired = LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(200);
        RiskEngine.InvoiceFact inv = new RiskEngine.InvoiceFact(
                1L, "#301", "301", expired,
                "91310000MOCK00002X", "星澜科技", new BigDecimal("100.00"),
                "sha301", "91310000MOCK00001X", new BigDecimal("80.00"), new BigDecimal("8.00")
        );
        RiskEngine.Context ctx = new RiskEngine.Context(
                new BigDecimal("100.00"), new BigDecimal("500.00"), "星澜科技",
                new BigDecimal("0.20"), 3, 5, new BigDecimal("5000.00"),
                true, true, true, true, 10,
                List.of(inv), List.of(),
                "91310000MOCK00001X", 180, true, true
        );
        RiskEngine.Outcome outcome = engine.evaluate(ctx);
        assertEquals(RiskLevel.MANUAL, outcome.level());
        assertTrue(outcome.hits().stream().anyMatch(h -> "R009".equals(h.code())));
        assertTrue(outcome.hits().stream().anyMatch(h -> "R010".equals(h.code())));
        assertTrue(outcome.hits().stream().anyMatch(h -> "R007".equals(h.code())));
        assertTrue(outcome.riskScore() > 0 && outcome.riskScore() <= 100);
    }

    private static RiskEngine.InvoiceFact invoice(Long id, String number, String total, String buyer) {
        return new RiskEngine.InvoiceFact(
                id,
                "#" + number,
                number,
                LocalDate.of(2026, 12, 2),
                "91310000MOCK00002X",
                buyer,
                new BigDecimal(total)
        );
    }

    private static RiskEngine.Context context(List<RiskEngine.InvoiceFact> invoices, List<RiskEngine.OccupiedInvoice> occupied, long recent) {
        BigDecimal amount = invoices.stream()
                .map(RiskEngine.InvoiceFact::total)
                .filter(value -> value != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new RiskEngine.Context(
                amount,
                new BigDecimal("200.00"),
                "星澜科技",
                new BigDecimal("0.20"),
                3,
                5,
                new BigDecimal("5000.00"),
                true,
                true,
                true,
                true,
                recent,
                invoices,
                occupied
        );
    }

    private static RiskEngine.Context copy(RiskEngine.Context source, BigDecimal claimAmount, BigDecimal limit, long recent) {
        return new RiskEngine.Context(
                claimAmount,
                limit,
                source.buyerName(),
                source.manualRatio(),
                source.serialDays(),
                source.frequentCount(),
                source.largeAmount(),
                source.limitRuleEnabled(),
                source.serialRuleEnabled(),
                source.frequentRuleEnabled(),
                source.largeRuleEnabled(),
                recent,
                source.invoices(),
                source.occupied()
        );
    }
}
