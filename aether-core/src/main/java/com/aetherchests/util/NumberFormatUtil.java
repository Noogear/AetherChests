package com.aetherchests.util;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * Formatting helpers for arbitrarily large storage quantities.
 */
public final class NumberFormatUtil {

    private static final String[] SUFFIXES = {"", "K", "M", "B", "T", "Qa", "Qi", "Sx", "Sp", "Oc"};
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1000L);

    private NumberFormatUtil() {
    }

    public static String formatExact(BigInteger value) {
        DecimalFormat format = new DecimalFormat("#,###", DecimalFormatSymbols.getInstance(Locale.US));
        return format.format(value);
    }

    public static String formatCompact(BigInteger value) {
        if (value.compareTo(BigInteger.valueOf(1000L)) < 0) {
            return value.toString();
        }

        BigDecimal decimal = new BigDecimal(value);
        int index = 0;
        while (decimal.compareTo(THOUSAND) >= 0 && index < SUFFIXES.length - 1) {
            decimal = decimal.divide(THOUSAND, 4, RoundingMode.DOWN);
            index++;
        }

        DecimalFormat df = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.US));
        return df.format(decimal.setScale(2, RoundingMode.DOWN)) + SUFFIXES[index];
    }

    public static String formatMoney(BigDecimal value, boolean compact) {
        if (value == null || value.signum() <= 0) {
            return "0";
        }
        if (compact && value.compareTo(BigDecimal.valueOf(1_000)) >= 0) {
            return formatCompact(value.toBigInteger());
        }
        BigDecimal normalized = value.stripTrailingZeros();
        return normalized.scale() <= 0
                ? normalized.toPlainString()
                : normalized.setScale(Math.min(2, normalized.scale()), RoundingMode.HALF_UP).toPlainString();
    }

    public static String formatExactMoney(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            return "0";
        }
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() <= 0) {
            return formatExact(normalized.toBigInteger());
        }
        DecimalFormat df = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.US));
        return df.format(normalized.setScale(Math.min(2, normalized.scale()), RoundingMode.HALF_UP));
    }
}
