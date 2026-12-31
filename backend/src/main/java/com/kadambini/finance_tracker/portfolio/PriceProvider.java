package com.kadambini.finance_tracker.portfolio;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface PriceProvider {
    record Quote(long instrumentId, LocalDate date, BigDecimal price) {}

    InstrumentService.Type type();

    List<Quote> latest(long user, List<Long> instruments, LocalDate asOf);
}
