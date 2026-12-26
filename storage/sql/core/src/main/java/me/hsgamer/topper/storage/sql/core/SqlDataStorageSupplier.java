package me.hsgamer.topper.storage.sql.core;

import io.github.projectunified.craftdatabase.Driver;
import io.github.projectunified.craftdatabase.Setting;
import io.github.projectunified.craftdatabase.client.sql.BatchBuilder;
import io.github.projectunified.craftdatabase.client.sql.SqlClient;
import io.github.projectunified.craftdatabase.client.sql.StatementBuilder;
import me.hsgamer.topper.storage.core.DataStorage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

public abstract class SqlDataStorageSupplier {
    private static final int MAX_POOL_SIZE = 8;
    protected final Logger logger = Logger.getLogger(getClass().getSimpleName());
    protected final SqlClient<?> client;
    private final Lock lock = new ReentrantLock();
    private final Semaphore poolPermits = new Semaphore(MAX_POOL_SIZE);
    private final Deque<Connection> idleConnections = new ArrayDeque<>();

    protected SqlDataStorageSupplier(Driver driver, SqlDatabaseSetting databaseSetting, Function<Setting, SqlClient<?>> clientFunction) {
        if (clientFunction == null) {
            throw new IllegalArgumentException("clientFunction is null");
        }
        Setting setting = applyDatabaseSetting(databaseSetting, Setting.create(driver));
        applyDefaultDriverProperties(setting);
        this.client = clientFunction.apply(setting);
    }

    protected void applyDefaultDriverProperties(Setting setting) {
    }

    protected static Setting applyDatabaseSetting(SqlDatabaseSetting databaseSetting, Setting setting) {
        setting.setHost(databaseSetting.getHost());
        setting.setPort(databaseSetting.getPort());
        setting.setDatabaseName(databaseSetting.getDatabase());
        setting.setUsername(databaseSetting.getUsername());
        setting.setPassword(databaseSetting.getPassword());
        if (databaseSetting.isUseSSL()) {
            setting.setDriverProperty("useSSL", "true");
        }
        setting.setDriverProperties(databaseSetting.getDriverProperties());
        setting.setClientProperties(databaseSetting.getClientProperties());
        return setting;
    }

    public static StorageOptions options() {
        return new StorageOptions();
    }

    protected boolean isSingleThread() {
        return false;
    }

    protected abstract String getIncrementalKeyDefinition();

    protected abstract List<String> toSaveStatement(String name, String[] keyColumns, String[] valueColumns);

    protected abstract List<Object[]> toSaveValues(Object[] keys, Object[] values);

    private void lock() {
        if (isSingleThread()) {
            lock.lock();
        }
    }

    private void unlock() {
        if (isSingleThread()) {
            lock.unlock();
        }
    }

    private Connection borrowConnection() throws SQLException {
        try {
            poolPermits.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while waiting for a database connection", e);
        }
        try {
            Connection idle;
            synchronized (idleConnections) {
                idle = idleConnections.pollFirst();
            }
            if (idle != null) {
                try {
                    if (!idle.isClosed()) {
                        return idle;
                    }
                } catch (SQLException ignored) {
                    // fall through and replace the connection
                }
                closeQuietly(idle);
            }
            return client.getConnection();
        } catch (SQLException | RuntimeException e) {
            poolPermits.release();
            throw e;
        }
    }

    private void releaseConnection(Connection connection) {
        if (connection == null) {
            return;
        }
        synchronized (idleConnections) {
            idleConnections.addLast(connection);
        }
        poolPermits.release();
    }

    private void discardConnection(Connection connection) {
        if (connection == null) {
            return;
        }
        closeQuietly(connection);
        poolPermits.release();
    }

    private void closeIdleConnections() {
        List<Connection> toClose;
        synchronized (idleConnections) {
            if (idleConnections.isEmpty()) {
                return;
            }
            toClose = new ArrayList<>(idleConnections);
            idleConnections.clear();
        }
        for (Connection connection : toClose) {
            closeQuietly(connection);
        }
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // EMPTY
        }
    }

    public <K, V> DataStorage<K, V> getStorage(String name, SqlValueConverter<K> keyConverter, SqlValueConverter<V> valueConverter, StorageOptions options) {
        return new DataStorage<K, V>() {
            @Override
            public Map<K, V> load() {
                lock();
                Connection connection = null;
                boolean success = false;
                try {
                    connection = borrowConnection();
                    Map<K, V> result = StatementBuilder.create(connection)
                            .setStatement("SELECT * FROM `" + name + "`;")
                            .query(resultSet -> {
                                Map<K, V> map = new HashMap<>();
                                while (resultSet.next()) {
                                    K key = keyConverter.fromSqlResultSet(resultSet);
                                    V value = valueConverter.fromSqlResultSet(resultSet);
                                    if (key != null && value != null) {
                                        map.put(key, value);
                                    }
                                }
                                return map;
                            });
                    success = true;
                    return result;
                } catch (SQLException e) {
                    logger.log(Level.SEVERE, "Failed to load holder", e);
                    return Collections.emptyMap();
                } finally {
                    if (connection != null) {
                        if (success) {
                            releaseConnection(connection);
                        } else {
                            discardConnection(connection);
                        }
                    }
                    unlock();
                }
            }

            @Override
            public Optional<V> load(K key) {
                lock();
                Connection connection = null;
                boolean success = false;
                try {
                    connection = borrowConnection();
                    String[] keyColumns = keyConverter.getSqlColumns();
                    Object[] keyValues = keyConverter.toSqlValues(key);

                    StringBuilder statement = new StringBuilder("SELECT * FROM `")
                            .append(name)
                            .append("` WHERE ");
                    for (int i = 0; i < keyColumns.length; i++) {
                        statement.append("`")
                                .append(keyColumns[i])
                                .append("` = ?");
                        if (i != keyColumns.length - 1) {
                            statement.append(" AND ");
                        }
                    }
                    Optional<V> result = StatementBuilder.create(connection)
                            .setStatement(statement.toString())
                            .addValues(keyValues)
                            .query(resultSet -> resultSet.next()
                                    ? Optional.ofNullable(valueConverter.fromSqlResultSet(resultSet))
                                    : Optional.empty()
                            );
                    success = true;
                    return result;
                } catch (SQLException e) {
                    logger.log(Level.SEVERE, "Failed to load holder", e);
                    return Optional.empty();
                } finally {
                    if (connection != null) {
                        if (success) {
                            releaseConnection(connection);
                        } else {
                            discardConnection(connection);
                        }
                    }
                    unlock();
                }
            }

            @Override
            public Collection<K> keys() {
                lock();
                Connection connection = null;
                boolean success = false;
                try {
                    connection = borrowConnection();
                    String columnQuery = Arrays.stream(keyConverter.getSqlColumns())
                            .map(s -> "`" + s + "`")
                            .collect(Collectors.joining(", "));
                    Collection<K> result = StatementBuilder.create(connection)
                            .setStatement("SELECT " + columnQuery + " FROM `" + name + "`;")
                            .queryList(keyConverter::fromSqlResultSet);
                    success = true;
                    return result;
                } catch (SQLException e) {
                    logger.log(Level.SEVERE, "Failed to load holder", e);
                    return Collections.emptyList();
                } finally {
                    if (connection != null) {
                        if (success) {
                            releaseConnection(connection);
                        } else {
                            discardConnection(connection);
                        }
                    }
                    unlock();
                }
            }

            @Override
            public Optional<Modifier<K, V>> modify() {
                lock();
                boolean handedOff = false;
                Connection connection = null;
                try {
                    connection = borrowConnection();
                    connection.setAutoCommit(false);
                    final Connection transactionConnection = connection;
                    Modifier<K, V> modifier = new Modifier<K, V>() {
                        @Override
                        public void save(Map<K, V> map) throws SQLException {
                            String[] keyColumns = keyConverter.getSqlColumns();
                            String[] valueColumns = valueConverter.getSqlColumns();

                            List<String> statement = toSaveStatement(name, keyColumns, valueColumns);
                            List<List<Object[]>> values = new ArrayList<>();

                            map.forEach((key, value) -> {
                                Object[] keyValues = keyConverter.toSqlValues(key);
                                Object[] valueValues = valueConverter.toSqlValues(value);
                                values.add(toSaveValues(keyValues, valueValues));
                            });

                            for (int i = 0; i < statement.size(); i++) {
                                BatchBuilder batchBuilder = BatchBuilder.create(transactionConnection, statement.get(i));
                                for (List<Object[]> value : values) {
                                    batchBuilder.addValues(value.get(i));
                                }
                                batchBuilder.execute();
                            }
                        }

                        @Override
                        public void remove(Collection<K> keys) throws SQLException {
                            String[] keyColumns = keyConverter.getSqlColumns();

                            StringBuilder statement = new StringBuilder("DELETE FROM `")
                                    .append(name)
                                    .append("` WHERE ");
                            for (int i = 0; i < keyColumns.length; i++) {
                                statement.append("`")
                                        .append(keyColumns[i])
                                        .append("` = ?");
                                if (i != keyColumns.length - 1) {
                                    statement.append(" AND ");
                                }
                            }

                            BatchBuilder batchBuilder = BatchBuilder.create(transactionConnection, statement.toString());
                            keys.forEach(key -> {
                                Object[] keyValues = keyConverter.toSqlValues(key);
                                batchBuilder.addValues(keyValues);
                            });
                            batchBuilder.execute();
                        }

                        private boolean closed = false;

                        private void release(boolean closeConnection) {
                            if (closed) {
                                return;
                            }
                            closed = true;
                            if (closeConnection) {
                                discardConnection(transactionConnection);
                            } else {
                                boolean restored = false;
                                try {
                                    transactionConnection.setAutoCommit(true);
                                    restored = true;
                                } catch (SQLException ignored) {
                                    // discard the connection below
                                }
                                if (restored) {
                                    releaseConnection(transactionConnection);
                                } else {
                                    discardConnection(transactionConnection);
                                }
                            }
                            unlock();
                        }

                        @Override
                        public void commit() {
                            try {
                                transactionConnection.commit();
                            } catch (SQLException e) {
                                release(true);
                                throw new IllegalStateException("Failed to commit", e);
                            }
                            release(false);
                        }

                        @Override
                        public void rollback() {
                            if (closed) {
                                return;
                            }
                            try {
                                transactionConnection.rollback();
                            } catch (SQLException e) {
                                logger.log(Level.FINE, "Failed to rollback", e);
                            } finally {
                                release(true);
                            }
                        }
                    };
                    handedOff = true;
                    return Optional.of(modifier);
                } catch (SQLException e) {
                    logger.log(Level.SEVERE, "Failed to get connection", e);
                    return Optional.empty();
                } finally {
                    if (!handedOff) {
                        if (connection != null) {
                            discardConnection(connection);
                        }
                        unlock();
                    }
                }
            }

            @Override
            public void onRegister() {
                lock();
                Connection connection = null;
                boolean success = false;
                try {
                    connection = borrowConnection();
                    String incrementalKey = options.incrementalKey;
                    String[] keyColumns = keyConverter.getSqlColumns();
                    String[] keyColumnDefinitions = keyConverter.getSqlColumnDefinitions();
                    String[] valueColumns = valueConverter.getSqlColumns();
                    String[] valueColumnDefinitions = valueConverter.getSqlColumnDefinitions();
                    StringBuilder statement = new StringBuilder("CREATE TABLE IF NOT EXISTS `")
                            .append(name)
                            .append("` (");

                    if (incrementalKey != null) {
                        String incrementalKeyDefinition = getIncrementalKeyDefinition();
                        statement.append("`")
                                .append(incrementalKey)
                                .append("` ")
                                .append(incrementalKeyDefinition)
                                .append(", ");
                    }

                    for (int i = 0; i < keyColumns.length + valueColumns.length; i++) {
                        boolean isKey = i < keyColumns.length;
                        int index = isKey ? i : i - keyColumns.length;
                        statement.append("`")
                                .append(isKey ? keyColumns[index] : valueColumns[index])
                                .append("` ")
                                .append(isKey ? keyColumnDefinitions[index] : valueColumnDefinitions[index]);
                        if (i != keyColumns.length + valueColumns.length - 1) {
                            statement.append(", ");
                        }
                    }
                    statement.append(", ");
                    statement.append(incrementalKey != null ? "UNIQUE (" : "PRIMARY KEY (");
                    for (int i = 0; i < keyColumns.length; i++) {
                        statement.append("`")
                                .append(keyColumns[i])
                                .append("`");
                        if (i != keyColumns.length - 1) {
                            statement.append(", ");
                        }
                    }
                    statement.append(")");
                    statement.append(");");
                    StatementBuilder.create(connection)
                            .setStatement(statement.toString())
                            .update();
                    success = true;
                } catch (SQLException e) {
                    logger.log(Level.SEVERE, "Failed to create table", e);
                } finally {
                    if (connection != null) {
                        if (success) {
                            releaseConnection(connection);
                        } else {
                            discardConnection(connection);
                        }
                    }
                    unlock();
                }
            }

            @Override
            public void onUnregister() {
                lock();
                try {
                    closeIdleConnections();
                } finally {
                    unlock();
                }
            }
        };
    }

    public <K, V> DataStorage<K, V> getStorage(String name, SqlValueConverter<K> keyConverter, SqlValueConverter<V> valueConverter) {
        return getStorage(name, keyConverter, valueConverter, StorageOptions.DEFAULT);
    }

    public static class StorageOptions {
        public static final StorageOptions DEFAULT = new StorageOptions();
        private String incrementalKey = null;

        private StorageOptions() {
            // Default constructor
        }

        public StorageOptions setIncrementalKey(String incrementalKey) {
            this.incrementalKey = incrementalKey;
            return this;
        }

        public StorageOptions useIncrementalKey() {
            return setIncrementalKey("id");
        }
    }
}
