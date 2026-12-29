package pl.krktransit.schedule.application.querying;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

public final class ResponseBudget {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int NUMBER_BITS_PER_BYTE = 7;

    private long minimumBytes;

    public void addText(String value) {
        addBytes(textBytes(value));
    }

    public void addNumber(Integer value) {
        if (value != null) addBytes(numberBytes(value));
    }

    public void addDecimal(Double value) {
        if (value != null) addBytes(Double.BYTES);
    }

    public void addDate(LocalDate value) {
        addText(value.toString());
    }

    public void addBytes(long bytes) {
        minimumBytes += bytes;
        if (minimumBytes > MAX_BYTES) throw new ResponseTooLarge(minimumBytes);
    }

    public static int textBytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    public static int numberBytes(int value) {
        int bits = Integer.SIZE - Integer.numberOfLeadingZeros(value);
        return Math.max(1, Math.ceilDiv(bits, NUMBER_BITS_PER_BYTE));
    }
}
