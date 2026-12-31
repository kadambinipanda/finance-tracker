package com.kadambini.finance_tracker.portfolio;

import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

@Service
class AmfiPrices implements PriceProvider {
    private final PriceHistory history;

    AmfiPrices(PriceHistory history) {
        this.history = history;
    }

    @Override
    public InstrumentService.Type type() {
        return InstrumentService.Type.MF;
    }

    @Override
    public List<Quote> latest(long user, List<Long> ids, LocalDate asOf) {
        return history.latest(ids, asOf);
    }

}
