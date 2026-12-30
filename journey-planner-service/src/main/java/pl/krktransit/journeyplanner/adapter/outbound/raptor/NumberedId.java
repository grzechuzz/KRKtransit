package pl.krktransit.journeyplanner.adapter.outbound.raptor;

final class NumberedId {
    private static final int FIRST = 100_000_000;

    private NumberedId() {
    }

    static String of(int position) {
        return Integer.toString(FIRST + position);
    }

    static int position(String id) {
        return Integer.parseInt(id) - FIRST;
    }
}
