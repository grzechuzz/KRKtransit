package pl.krktransit.publicapi.application.quality;

public record Coverage(long sampled, long model, long operator, long both) {
    static final Coverage EMPTY = new Coverage(0, 0, 0, 0);

    Coverage plus(boolean hasModel, boolean hasOperator) {
        return new Coverage(sampled + 1, model + count(hasModel), operator + count(hasOperator),
                both + count(QualityWindow.isPaired(hasModel, hasOperator)));
    }

    private static int count(boolean present) { return present ? 1 : 0; }
}
