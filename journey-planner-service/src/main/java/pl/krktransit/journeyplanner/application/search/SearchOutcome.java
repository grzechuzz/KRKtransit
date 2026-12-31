package pl.krktransit.journeyplanner.application.search;

import java.util.Objects;

public sealed interface SearchOutcome {
    record Answered(SearchResult result) implements SearchOutcome {
        public Answered {
            Objects.requireNonNull(result, "result");
        }
    }

    record Refused(SearchRejected.Reason reason) implements SearchOutcome {
        public Refused {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record Failed() implements SearchOutcome {
    }
}
