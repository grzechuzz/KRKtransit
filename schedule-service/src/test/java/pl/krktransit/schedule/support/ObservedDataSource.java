package pl.krktransit.schedule.support;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

public final class ObservedDataSource extends DelegatingDataSource {
    private static final int NEVER = 0;

    private final int pausedStatement;
    private final int pausedRow;
    private final AtomicInteger preparedStatements = new AtomicInteger();
    private final AtomicInteger readRows = new AtomicInteger();
    private final AtomicLong readBytes = new AtomicLong();
    private final AtomicInteger largestUnbatchedRead = new AtomicInteger();
    private final List<List<Integer>> batchSizes = new CopyOnWriteArrayList<>();
    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    private ObservedDataSource(DataSource source, int pausedStatement, int pausedRow) {
        super(source);
        this.pausedStatement = pausedStatement;
        this.pausedRow = pausedRow;
    }

    public static ObservedDataSource pausingBeforeStatement(DataSource source, int number) {
        return new ObservedDataSource(source, number, NEVER);
    }

    public static ObservedDataSource pausingAfterRow(DataSource source, int number) {
        return new ObservedDataSource(source, NEVER, number);
    }

    public static ObservedDataSource countingRows(DataSource source) {
        return new ObservedDataSource(source, NEVER, NEVER);
    }

    public boolean awaitPause() throws InterruptedException {
        return paused.await(10, TimeUnit.SECONDS);
    }

    public void release() {
        release.countDown();
    }

    public int readRows() {
        return readRows.get();
    }

    public long readBytes() {
        return readBytes.get();
    }

    public int largestUnbatchedRead() {
        return largestUnbatchedRead.get();
    }

    public List<List<Integer>> batchSizes() {
        return List.copyOf(batchSizes);
    }

    @Override
    public Connection getConnection() throws SQLException {
        var connection = super.getConnection();
        return proxy(Connection.class, (method, arguments) -> observe(connection, method, arguments));
    }

    private Object observe(Connection connection, Method method, Object[] arguments) throws Throwable {
        if (!method.getName().equals("prepareStatement")) return invoke(connection, method, arguments);
        if (preparedStatements.incrementAndGet() == pausedStatement) pause();
        var statement = (PreparedStatement) invoke(connection, method, arguments);
        return proxy(PreparedStatement.class, (called, values) -> observe(statement, called, values));
    }

    private Object observe(PreparedStatement statement, Method method, Object[] arguments) throws Throwable {
        if (!method.getName().equals("executeQuery")) return invoke(statement, method, arguments);
        boolean batched = statement.getFetchSize() > 0 && !statement.getConnection().getAutoCommit();
        var sizes = new CopyOnWriteArrayList<>(List.of(statement.getFetchSize()));
        if (batched) batchSizes.add(sizes);
        var rows = (ResultSet) invoke(statement, method, arguments);
        var unbatchedRows = new AtomicInteger();
        return proxy(ResultSet.class, (called, values) -> {
            var result = invoke(rows, called, values);
            if (called.getName().equals("setFetchSize")) sizes.add(rows.getFetchSize());
            if (called.getName().equals("next") && Boolean.TRUE.equals(result)) {
                readBytes.addAndGet(rowBytes(rows));
                if (!batched) largestUnbatchedRead.accumulateAndGet(unbatchedRows.incrementAndGet(), Math::max);
                if (readRows.incrementAndGet() == pausedRow) pause();
            }
            return result;
        });
    }

    private static long rowBytes(ResultSet rows) throws SQLException {
        long bytes = 0;
        for (int column = 1; column <= rows.getMetaData().getColumnCount(); column++) {
            byte[] value = rows.getBytes(column);
            if (value != null) bytes += value.length;
        }
        return bytes;
    }

    private static <T> T proxy(Class<T> type, Interception interception) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> interception.call(method, arguments)));
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private void pause() {
        paused.countDown();
        try {
            if (!release.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("Test did not release the paused read");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Paused read interrupted", interrupted);
        }
    }

    private interface Interception {
        Object call(Method method, Object[] arguments) throws Throwable;
    }
}
