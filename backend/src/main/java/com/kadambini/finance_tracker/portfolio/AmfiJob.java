package com.kadambini.finance_tracker.portfolio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

@Component
@EnableScheduling
class AmfiJob {
    record Result(int holdings, int navsReceived) {}

    private static final Logger LOG = LoggerFactory.getLogger(AmfiJob.class);

    private final InstrumentService instruments;
    private final PriceHistory prices;
    private final AmfiDirectory directory;

    AmfiJob(InstrumentService instruments, PriceHistory prices, AmfiDirectory directory) {
        this.instruments = instruments;
        this.prices = prices;
        this.directory = directory;
    }

    @Scheduled(initialDelay = 12_000)
    @Scheduled(cron = "${app.amfi.cron}", zone = "UTC")
    void refresh() {
        var funds = instruments.mutualFunds();
        var result = refresh(funds);
        if (result.holdings() > 0) LOG.info("Received AMFI NAVs for {} of {} tracked schemes",
                result.navsReceived(), result.holdings());
    }

    Result refresh(long user) {
        return refresh(instruments.heldMutualFunds(user, LocalDate.now(ZoneId.of("Asia/Kolkata"))));
    }

    private Result refresh(Map<String, Long> funds) {
        if (funds.isEmpty()) return new Result(0, 0);
        var quotes = directory.refresh().quotes(funds);
        if (!quotes.isEmpty()) prices.save(quotes);
        return new Result(funds.size(), quotes.size());
    }
}
