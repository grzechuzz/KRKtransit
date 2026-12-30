package pl.krktransit.journeyplanner.adapter.inbound.grpc;

final class InvalidRequest extends RuntimeException {
    InvalidRequest(String description) {
        super(description);
    }
}
