package pl.krktransit.publicapi.application.quality;

public interface ArrivalEventSource {
    ArrivalPage page(String cityId, String lineNumber, EventCursor after);
}
