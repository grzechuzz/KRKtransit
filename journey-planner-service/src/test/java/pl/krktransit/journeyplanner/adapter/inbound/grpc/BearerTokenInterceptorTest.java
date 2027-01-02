package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import pl.krktransit.journeyplanner.application.search.SearchResult;
import pl.krktransit.journeyplanner.application.search.SearchStatus;

class BearerTokenInterceptorTest {
    private final AtomicInteger searches = new AtomicInteger();
    private final PlannerServer server = new PlannerServer((_, _) -> {
        searches.incrementAndGet();
        return new SearchResult(SearchStatus.TIMETABLE_UNAVAILABLE, List.of(), List.of(), Optional.empty(), false,
                Optional.empty(), Optional.empty());
    });

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void callWithoutATokenIsRefusedBeforeAnySearch() {
        assertThatThrownBy(() -> server.anonymous().searchJourneys(PlannerServer.request()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> assertThat(
                        failure.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
        assertThat(searches).hasValue(0);
    }

    @Test
    void callWithAnotherTokenIsRefused() {
        var stranger = server.anonymous().withInterceptors(
                MetadataUtils.newAttachHeadersInterceptor(PlannerServer.authorization("schedule-token")));

        assertThatThrownBy(() -> stranger.searchJourneys(PlannerServer.request()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> {
                    assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
                    assertThat(failure.getStatus().getDescription()).doesNotContain("token-");
                });
        assertThat(searches).hasValue(0);
    }

    @Test
    void callWithTheTokenIsAnswered() {
        server.client().searchJourneys(PlannerServer.request());

        assertThat(searches).hasValue(1);
    }
}
