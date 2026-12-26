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
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

public abstract class SqlDataStorageSupplier {
    protected final Logger logger = Logger.getLogger(getClass().getSimpleName());
    protected final SqlClient<?> client;
    private final Lock lock = new ReentrantLock();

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

    public <K, V> DataStorage<K, V> getStorage(String name, SqlValueConverter<K> keyConverter, SqlValueConverter<V> valueConverter, StorageOptions options) {
        return new DataStorage<K, V>() {
            private final Lock connectionLock = new ReentrantLock();
            private Connection connection;

            private Connection getPersistentConnection() throws SQLException {
                Connection current = connection;
                if (current != null) {
                    try {
                        if (!current.isClosed()) {
                            return current;
                        }
                    } catch (SQLException ignored) {
                        // fall through to close and reconnect
                    }
                    closePersistentConnection();
                }
                connection = client.getConnection();
                return connection;
            }

            private void closePersistentConnection() {
                Connection current = connection;
                connection = null;
                if (current != null) {
                    try {
                        current.close();
                    } catch (SQLException e) {
                        logger.log(Level.FINE, "Failed to close connection", e);
                    }
                }
            }

            @Override
            public Map<K, V> load() {
                lock();
                connectionLock.lock();
                try {
                    Connection connection = getPersistentConnection();
                    return StatementBuilder.create(connection)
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
                } catch (SQLException e) {
                    closePersistentConnection();
                    logger.log(Level.SEVERE, "Failed to load holder", e);
                    return Collections.emptyMap();
                } finally {
                    connectionLock.unlock();
                    unlock();
                }
            }

            @Override
            public Optional<V> load(K key) {
                lock();
                connectionLock.lock();
                try {
                    Connection connection = getPersistentConnection();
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
                    return StatementBuilder.create(connection)
                            .setStatement(statement.toString())
                            .addValues(keyValues)
                            .query(resultSet -> resultSet.next()
                                    ? Optional.ofNullable(valueConverter.fromSqlResultSet(resultSet))
                                    : Optional.empty()
                            );
                } catch (SQLException e) {
                    closePersistentConnection();
                    logger.log(Level.SEVERE, "Failed to load holder", e);
                    return Optional.empty();
                } finally {
                    connectionLock.unlock();
                    unlock();
                }
            }

            @Override
            public Collection<K> keys() {
                lock();
                connectionLock.lock();
                try {
                    Connection connection = getPersistentConnection();
                    String columnQuery = Arrays.stream(keyConverter.getSqlColumns())
                            .map(s -> "`" + s + "`")
                            .collect(Collectors.joining(", "));
                    return StatementBuilder.create(connection)
                            .setStatement("SELECT " + columnQuery + " FROM `" + name + "`;")
                            .queryList(keyConverter::fromSqlResultSet);
                } catch (SQLException e) {
                    closePersistentConnection();
                    logger.log(Level.SEVERE, "Failed to load holder", e);
                    return Collections.emptyList();
                } finally {
                    connectionLock.unlock();
                    unlock();
                }
            }

            @Override
            public Optional<Modifier<K, V>> modify() {
                lock();
                connectionLock.lock();
                boolean handedOff = false;
                try {
                    Connection connection = getPersistentConnection();
                    connection.setAutoCommit(false);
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
                                BatchBuilder batchBuilder = BatchBuilder.create(connection, statement.get(i));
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

                            BatchBuilder batchBuilder = BatchBuilder.create(connection, statement.toString());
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
                                closePersistentConnection();
                            } else {
                                try {
                                    connection.setAutoCommit(true);
                                } catch (SQLException e) {
                                    closePersistentConnection();
                                }
                            }
                            connectionLock.unlock();
                            unlock();
                        }

                        @Override
                        public void commit() {
                            try {
                                connection.commit();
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
                                connection.rollback();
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
                    closePersistentConnection();
                    logger.log(Level.SEVERE, "Failed to get connection", e);
                    return Optional.empty();
                } finally {
                    if (!handedOff) {
                        connectionLock.unlock();
                        unlock();
                    }
                }
            }

            @Override
            public void onRegister() {
                lock();
                connectionLock.lock();
                try {
                    Connection connection = getPersistentConnection();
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
                } catch (SQLException e) {
                    closePersistentConnection();
                    logger.log(Level.SEVERE, "Failed to create table", e);
                } finally {
                    connectionLock.unlock();
                    unlock();
                }
            }

            @Override
            public void onUnregister() {
                lock();
                connectionLock.lock();
                try {
                    closePersistentConnection();
                } finally {
                    connectionLock.unlock();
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
