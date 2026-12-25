package pl.krktransit.publicapi.bootstrap;

import java.util.List;
import pl.krktransit.publicapi.application.upcoming.ArrivalTally;

final class ArrivalsHealthLine {
    private ArrivalsHealthLine() {}

    static List<String> format(ArrivalTally.Counts counts) {
        return List.of("event=arrivals_health ml_1m=" + counts.model() + " ml_missing_1m=" + counts.modelMissing()
                + " operator_1m=" + counts.operator() + " operator_missing_1m=" + counts.operatorMissing());
    }
}
