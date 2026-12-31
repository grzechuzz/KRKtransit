package pl.krktransit.journeyplanner.application.timetable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

public final class CurrentTimetable {
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile TimetableSnapshot snapshot;

    public Optional<TimetableSnapshot> snapshot() {
        return Optional.ofNullable(snapshot);
    }

    public void onReplacement(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    void replaceWith(TimetableSnapshot next) {
        snapshot = Objects.requireNonNull(next, "next");
        listeners.forEach(Runnable::run);
    }
}
