package com.kadambini.finance_tracker.portfolio;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XirrTest {
    @Test
    void matchesThePublishedExcelXirrExample() {
        var flows = List.of(flow("2008-01-01", "-10000"), flow("2008-03-01", "2750"),
                flow("2008-10-30", "4250"), flow("2009-02-15", "3250"), flow("2009-04-01", "2750"));

        assertEquals(new BigDecimal("37.34"), percent(flows));
    }

    @Test
    void calculatesALossAcrossExactly365Days() {
        assertEquals(new BigDecimal("-40.00"), percent(List.of(
                flow("2025-01-01", "-100"), flow("2026-01-01", "60"))));
    }

    @Test
    void leavesReturnUndefinedWithoutBothSignsOnDistinctDates() {
        assertTrue(Xirr.calculate(List.of(flow("2025-01-01", "-80"), flow("2026-01-01", "-20"))).isEmpty());
        assertTrue(Xirr.calculate(List.of(flow("2025-01-01", "-80"), flow("2025-01-01", "80"))).isEmpty());
    }

    private BigDecimal percent(List<Xirr.CashFlow> flows) {
        return Xirr.calculate(flows).orElseThrow().movePointRight(2).setScale(2, RoundingMode.HALF_UP);
    }

    private Xirr.CashFlow flow(String date, String amount) {
        return new Xirr.CashFlow(LocalDate.parse(date), new BigDecimal(amount));
    }
}
