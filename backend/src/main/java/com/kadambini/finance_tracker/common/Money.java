package com.kadambini.finance_tracker.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class Money {
    public static final BigDecimal ZERO = new BigDecimal("0.0000");

    private Money() {}

    public static BigDecimal round(BigDecimal amount) {
        return amount.setScale(4, RoundingMode.HALF_UP);
    }

    public static BigDecimal signed(BigDecimal amount) {
        if (amount == null || amount.scale() > 4 || amount.abs().compareTo(new BigDecimal("1000000000000000")) >= 0) {
            throw Api.invalid("Use an amount with up to 15 whole digits and 4 decimal places.");
        }
        return round(amount);
    }

    public static BigDecimal positive(BigDecimal amount) {
        var result = signed(amount);
        if (result.signum() <= 0) {
            throw Api.invalid("Amount must be greater than zero.");
        }
        return result;
    }
}
