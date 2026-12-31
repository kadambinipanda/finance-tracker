package com.kadambini.finance_tracker.portfolio;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AmfiPricesTest {
    @Test
    void matchesTrackedSchemeCodesAndSkipsUnavailablePrices() throws Exception {
        var report = """
                Scheme Code;ISIN Div Payout/ISIN Growth;ISIN Div Reinvestment;Scheme Name;Net Asset Value;Date

                Open Ended Schemes (Equity Scheme)
                Example Mutual Fund
                123456;INF000000001;;Example Growth;127.3987;2-Dec-2026
                123457;;;Untracked Scheme;10.0000;2-Dec-2026
                123458;;;Missing NAV;N.A.;2-Dec-2026
                """;
        var reader = new BufferedReader(new StringReader(report));
        assertEquals(List.of(new PriceProvider.Quote(7, LocalDate.of(2026, 12, 2), new BigDecimal("127.3987"))),
                AmfiDirectory.read(reader).quotes(Map.of("123456", 7L, "123458", 8L)));
    }

    @Test
    void resolvesTheCurrentFeedByIsinAndRetainsSeparateFundPlans() throws Exception {
        var reader = new BufferedReader(new StringReader("""
                Scheme Code;ISIN Div Payout/ ISIN Growth;ISIN Div Reinvestment;Scheme Name;Plan;Option;Net Asset Value;Date
                Open Ended Schemes(Equity Scheme - Flexi Cap Fund)
                123456;INF000000001;-;Example Flexi Cap Fund;Direct Plan;Growth Option;127.3986;1-Dec-2026
                123457;INF000000002;INF000000003;Example Flexi Cap Fund;Regular Plan;IDCW Option;10.0000;2-Dec-2026
                123456;INF000000001;-;Example Flexi Cap Fund;Direct Plan;Growth Option;127.3987;2-Dec-2026
                """));
        var directory = AmfiDirectory.read(reader);
        assertEquals(2, directory.byName("Example Flexi Cap Fund").size());
        assertEquals("123456", directory.byName("Example Flexi Cap Fund - Direct Growth").getFirst().code());
        assertEquals(InstrumentService.AssetClass.EQUITY, directory.byIdentifier("INF000000001").getFirst().assetClass());
        assertEquals("123457", directory.byIdentifier("INF000000003").getFirst().code());
        assertEquals(List.of(new PriceProvider.Quote(7, LocalDate.of(2026, 12, 2), new BigDecimal("127.3987"))),
                directory.quotes(Map.of("123456", 7L)));
    }
}
