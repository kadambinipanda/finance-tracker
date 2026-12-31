package com.kadambini.finance_tracker.common;

import java.util.regex.Pattern;

public final class BankReferences {
    private static final Pattern PAYMENT = Pattern.compile(
            "\\b(?:UPI\\s*/\\s*(?:CR|DR)|PAYMENT)\\s*/\\s*([0-9]{8,22})(?![0-9])", Pattern.CASE_INSENSITIVE);
    private static final Pattern UPI = Pattern.compile("\\bUPI\\s*/[^\\r\\n]*?/\\s*([0-9]{12})\\s*/", Pattern.CASE_INSENSITIVE);

    private BankReferences() {}

    public static String paymentIn(String description) {
        var payment = PAYMENT.matcher(description);
        if (payment.find()) return payment.group(1);
        var upi = UPI.matcher(description);
        return upi.find() ? upi.group(1) : null;
    }
}
