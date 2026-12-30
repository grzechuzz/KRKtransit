package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.Objects;
import pl.krktransit.journeyplanner.application.search.PlannerBusy;
import pl.krktransit.journeyplanner.application.search.SearchOutcome;
import pl.krktransit.journeyplanner.application.search.SearchPool;
import pl.krktransit.journeyplanner.application.timetable.FailureSite;
import pl.krktransit.journeyplanner.contracts.v1.JourneyPlannerServiceGrpc;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysRequest;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysResponse;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;

public final class JourneyPlannerGrpcEndpoint extends JourneyPlannerServiceGrpc.JourneyPlannerServiceImplBase {
    private static final System.Logger LOG = System.getLogger(JourneyPlannerGrpcEndpoint.class.getName());

    private final SearchPool pool;
    private final SearchRequestMapper requests = new SearchRequestMapper();
    private final SearchResponseMapper responses;
    private final GrpcFailureMapper failures = new GrpcFailureMapper();

    public JourneyPlannerGrpcEndpoint(SearchPool pool, TransferPolicy transfers) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.responses = new SearchResponseMapper(transfers);
    }

    @Override
    public void searchJourneys(SearchJourneysRequest request, StreamObserver<SearchJourneysResponse> observer) {
        var call = (ServerCallStreamObserver<SearchJourneysResponse>) observer;
        try {
            submit(request, call);
        } catch (InvalidRequest invalid) {
            call.onError(failures.invalidRequest(invalid));
        } catch (PlannerBusy _) {
            call.onError(failures.plannerBusy());
        } catch (RuntimeException failure) {
            fail(call, failure);
        }
    }

    private void submit(SearchJourneysRequest request, ServerCallStreamObserver<SearchJourneysResponse> call) {
        pool.submit(requests.map(request), call::isCancelled, outcome -> reply(outcome, call));
    }

    private void reply(SearchOutcome outcome, ServerCallStreamObserver<SearchJourneysResponse> call) {
        if (call.isCancelled()) {
            return;
        }
        try {
            send(outcome, call);
        } catch (RuntimeException failure) {
            fail(call, failure);
        }
    }

    private void send(SearchOutcome outcome, StreamObserver<SearchJourneysResponse> call) {
        switch (outcome) {
            case SearchOutcome.Answered(var result) -> {
                call.onNext(responses.map(result));
                call.onCompleted();
            }
            case SearchOutcome.Refused(var reason) -> call.onError(failures.refused(reason));
            case SearchOutcome.Failed() -> call.onError(failures.searchFailed());
        }
    }

    private void fail(StreamObserver<SearchJourneysResponse> call, RuntimeException failure) {
        FailureSite site = FailureSite.of(failure);
        LOG.log(System.Logger.Level.WARNING,
                "Search answer failed: exception=" + site.type() + " at=" + site.place());
        pool.answerFailed();
        call.onError(failures.searchFailed());
    }
}
