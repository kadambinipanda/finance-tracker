package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.portfolio.InstrumentService.Exchange;
import com.kadambini.finance_tracker.portfolio.InstrumentService.HeldStock;
import com.kadambini.finance_tracker.portfolio.PriceProvider.Quote;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DalalOsQuotesTest {
    @Test
    void usesLatestUnadjustedEtfCloseWithinTheRequestedWindow() {
        var stock = new HeldStock(1, "EXAMPLE", Exchange.NSE, "INF000A01001");
        var body = JsonMapper.builder().build().readTree("""
                {"source":"nse","data":{"isin":"INF000A01001","adjusted":false,"results":[
                  {"trade_date":"2027-01-01","series":"EQ","close":120},
                  {"trade_date":"2026-12-31","series":"BE","close":118},
                  {"trade_date":"2026-12-30","series":"EQ","close":110.25},
                  {"trade_date":"2026-12-29","series":"EQ","close":109}
                ]}}
                """);
        var from = LocalDate.of(2026, 12, 29);
        var to = LocalDate.of(2026, 12, 31);
        assertEquals(Optional.of(new Quote(1, from.plusDays(1), new BigDecimal("110.2500"))),
                DalalOsQuotes.readSecurityHistory(body, stock, from, to));
        assertEquals(Optional.empty(), DalalOsQuotes.readSecurityHistory(body,
                new HeldStock(2, "SECOND", Exchange.NSE, "INF000A02001"), from, to));
    }

    @Test
    void usesDatedInrClosesForMatchingSecurities() {
        var stocks = Map.of(
                "INE000A01001", List.of(new HeldStock(1, "EXAMPLE", Exchange.BSE, "INE000A01001")),
                "SECOND", List.of(new HeldStock(2, "SECOND", Exchange.NSE, null)),
                "THIRD", List.of(new HeldStock(3, "THIRD", Exchange.NSE, null)));
        var rows = JsonMapper.builder().build().readTree("""
                [
                    {"query":"INE000A01001","status":"success","as_of":"2026-12-30","source":"nse-bhavcopy",
                      "quote":{"isin":"INE000A01001","price":110.25,"currency":"INR"}},
                    {"query":"SECOND","status":"success","as_of":"2026-12-30","source":"nse-bhavcopy",
                      "quote":{"nse_symbol":"SECOND","price":20.50,"currency":"INR"}},
                    {"query":"SECOND","status":"success","as_of":"2027-01-01","source":"nse-bhavcopy",
                      "quote":{"nse_symbol":"SECOND","price":50.25,"currency":"INR"}},
                    {"query":"THIRD","status":"success","as_of":"2026-12-30","source":"nse-bhavcopy",
                      "quote":{"nse_symbol":"RENAMED","price":50.25,"currency":"INR"}},
                    {"query":"INE000A01001","status":"success","as_of":"2026-12-31","source":"bse-bhavcopy",
                      "quote":{"isin":"INE000A02001","price":98,"currency":"INR"}},
                    {"query":"THIRD","status":"not_found"}
                ]
                """);
        var date = LocalDate.of(2026, 12, 30);
        assertEquals(Set.of(new Quote(1, date, new BigDecimal("110.2500")), new Quote(2, date, new BigDecimal("20.5000"))),
                Set.copyOf(DalalOsQuotes.readBatch(rows, stocks, LocalDate.of(2026, 12, 31))));
    }
}
