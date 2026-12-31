package com.kadambini.finance_tracker.portfolio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
class AmfiJob {
    private static final Logger LOG = LoggerFactory.getLogger(AmfiJob.class);

    private final InstrumentService instruments;
    private final PriceHistory prices;
    private final AmfiDirectory directory;

    AmfiJob(InstrumentService instruments, PriceHistory prices, AmfiDirectory directory) {
        this.instruments = instruments;
        this.prices = prices;
        this.directory = directory;
    }

    @Scheduled(cron = "${app.amfi.cron}", zone = "UTC")
    void refresh() {
        var funds = instruments.mutualFunds();
        if (funds.isEmpty()) {
            return;
        }
        var quotes = directory.snapshot().quotes(funds);
        if (quotes.isEmpty()) return;
        prices.save(quotes);
        LOG.info("Saved {} AMFI NAV records for {} tracked schemes", quotes.size(), funds.size());
    }
}
