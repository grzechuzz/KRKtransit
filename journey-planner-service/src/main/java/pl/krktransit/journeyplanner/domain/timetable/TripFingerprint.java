package pl.krktransit.journeyplanner.domain.timetable;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import pl.krktransit.journeyplanner.domain.time.ServiceDay;

public record TripFingerprint(String value) {
    private static final String FORMAT = "trip-v1";
    private static final String BY_CODE = "code";
    private static final String BY_ID = "id";
    private static final String ALGORITHM = "SHA-256";

    public static TripFingerprint of(Trip trip, ServiceDay day) {
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        writeHeader(input, trip, day);
        for (int call = 0; call < trip.visits().size(); call++) {
            writeCall(input, trip, call);
        }
        return new TripFingerprint(HexFormat.of().formatHex(sha256().digest(input.toByteArray())));
    }

    private static void writeHeader(ByteArrayOutputStream input, Trip trip, ServiceDay day) {
        write(input, FORMAT);
        write(input, trip.feed().cityId());
        write(input, trip.feed().sourceId());
        write(input, day.date().toString());
        write(input, trip.line());
        write(input, Integer.toString(trip.visits().size()));
    }

    private static void writeCall(ByteArrayOutputStream input, Trip trip, int call) {
        Stop stop = trip.visits().get(call).stop();
        write(input, stop.code().isPresent() ? BY_CODE : BY_ID);
        write(input, stop.code().orElse(stop.stopId()));
        write(input, Integer.toString(trip.times().arrival(call)));
        write(input, Integer.toString(trip.times().departure(call)));
    }

    private static void write(ByteArrayOutputStream input, String field) {
        byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
        input.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        input.writeBytes(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance(ALGORITHM);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("the Java platform requires " + ALGORITHM, missing);
        }
    }
}
