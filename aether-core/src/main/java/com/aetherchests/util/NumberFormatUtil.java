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
}
