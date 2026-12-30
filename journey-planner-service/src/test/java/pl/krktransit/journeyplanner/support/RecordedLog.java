package pl.krktransit.journeyplanner.support;

import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

public final class RecordedLog extends Handler implements AutoCloseable {
    private static final Logger ROOT = Logger.getLogger("");
    private final StringBuffer text = new StringBuffer();

    public RecordedLog() {
        ROOT.addHandler(this);
    }

    public String text() {
        return text.toString();
    }

    @Override
    public void publish(LogRecord logged) {
        text.append(logged.getMessage()).append(' ').append(logged.getThrown()).append('\n');
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
        ROOT.removeHandler(this);
    }
}
