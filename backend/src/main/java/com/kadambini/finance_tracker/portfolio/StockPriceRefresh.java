package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.locks.ReentrantLock;

@Service
class StockPriceRefresh {
    record Result(int holdings, int pricesReceived) {}

    private static final Logger LOG = LoggerFactory.getLogger(StockPriceRefresh.class);
    private static final String MARKET_ZONE = "Asia/Kolkata";
    private final ReentrantLock refreshLock = new ReentrantLock();
    private final InstrumentService instruments;
    private final DalalOsQuotes feed;
    private final PriceHistory history;

    StockPriceRefresh(InstrumentService instruments, DalalOsQuotes feed, PriceHistory history) {
        this.instruments = instruments;
        this.feed = feed;
        this.history = history;
    }

    @Scheduled(initialDelay = 10_000)
    @Scheduled(cron = "${app.stock-prices.cron}", zone = MARKET_ZONE)
    void scheduledRefresh() {
        if (!feed.configured()) return;
        try {
            var result = refresh(null);
            LOG.info("Stock closing prices received for {} of {} held instruments", result.pricesReceived(), result.holdings());
        } catch (ResponseStatusException exception) {
            LOG.warn("Stock closing price refresh failed: {}", exception.getReason());
        }
    }

    Result refresh(Long user) {
        if (!refreshLock.tryLock()) throw Api.conflict("A stock price refresh is already running. Try again shortly.");
        try {
            var asOf = LocalDate.now(ZoneId.of(MARKET_ZONE));
            var holdings = instruments.heldStocks(user, asOf);
            if (holdings.isEmpty()) return new Result(0, 0);
            if (!feed.configured()) throw Api.invalid("Set DALALOS_API_KEY on the server to enable stock price refresh.");
            var quotes = feed.fetch(holdings, asOf);
            if (!quotes.isEmpty()) history.save(quotes);
            return new Result(holdings.size(), quotes.size());
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not fetch closing prices. Saved prices are still available.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The closing price refresh was interrupted.", exception);
        } finally {
            refreshLock.unlock();
        }
    }
}
