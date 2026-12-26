package me.hsgamer.topper.storage.sql.sqlite;

import io.github.projectunified.craftdatabase.Setting;
import io.github.projectunified.craftdatabase.client.sql.SqlClient;
import me.hsgamer.topper.storage.sql.core.SqlDatabaseSetting;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class SqliteDataStorageSupplierTest {
    @Test
    public void doesNotApplyDefaultsAndKeepsLockWithoutPragmas() {
        AtomicReference<Setting> captured = new AtomicReference<>();
        SqliteDataStorageSupplier supplier = new SqliteDataStorageSupplier(
                new File("."),
                setting(Collections.emptyMap()),
                setting -> {
                    captured.set(setting);
                    return fakeClient(setting, "delete", 0);
                }
        );

        assertTrue(captured.get().getClientProperties().isEmpty());
        assertTrue(supplier.isSingleThread());
    }

    @Test
    public void releasesLockWhenWALAndBusyTimeoutAreVerified() {
        SqliteDataStorageSupplier supplier = createSupplier("wal", 5000);
        assertFalse(supplier.isSingleThread());
    }

    @Test
    public void keepsLockWhenWALIsNotVerifiedOrBusyTimeoutIsMissing() {
        assertTrue(createSupplier("delete", 5000).isSingleThread());
        assertTrue(createSupplier("wal", 0).isSingleThread());
        assertTrue(createSupplier(null, 5000).isSingleThread());
    }

    @Test
    public void preservesUserClientProperties() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("journal_mode", "DELETE");
        properties.put("synchronous", "FULL");
        properties.put("busy_timeout", 0);
        AtomicReference<Setting> captured = new AtomicReference<>();
        new SqliteDataStorageSupplier(
                new File("."),
                setting(properties),
                setting -> {
                    captured.set(setting);
                    return fakeClient(setting, "delete", 0);
                }
        );

        Setting setting = captured.get();
        assertEquals("DELETE", setting.getClientProperties().get("journal_mode"));
        assertEquals("FULL", setting.getClientProperties().get("synchronous"));
        assertEquals(0, setting.getClientProperties().get("busy_timeout"));
    }

    private static SqliteDataStorageSupplier createSupplier(String journalMode, int busyTimeout) {
        return new SqliteDataStorageSupplier(
                new File("."),
                setting(Collections.emptyMap()),
                setting -> fakeClient(setting, journalMode, busyTimeout)
        );
    }

    private static SqlDatabaseSetting setting(Map<String, Object> clientProperties) {
        return new SqlDatabaseSetting() {
            @Override
            public String getHost() {
                return "localhost";
            }

            @Override
            public String getPort() {
                return "";
            }

            @Override
            public String getDatabase() {
                return "test";
            }

            @Override
            public String getUsername() {
                return "";
            }

            @Override
            public String getPassword() {
                return "";
            }

            @Override
            public boolean isUseSSL() {
                return false;
            }

            @Override
            public Map<String, Object> getDriverProperties() {
                return Collections.emptyMap();
            }

            @Override
            public Map<String, Object> getClientProperties() {
                return clientProperties;
            }
        };
    }

    private static SqlClient<Object> fakeClient(Setting setting, String journalMode, int busyTimeout) {
        return new SqlClient<Object>() {
            @Override
            public Connection getConnection() {
                return (Connection) Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "isClosed":
                                    return false;
                                case "close":
                                case "setAutoCommit":
                                case "commit":
                                case "rollback":
                                    return null;
                                case "prepareStatement":
                                    return preparedStatement((String) args[0], journalMode, busyTimeout);
                                case "toString":
                                    return "FakeConnection";
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                default:
                                    Class<?> returnType = method.getReturnType();
                                    if (returnType == boolean.class) return false;
                                    if (returnType == int.class) return 0;
                                    if (returnType == long.class) return 0L;
                                    return null;
                            }
                        }
                );
            }

            @Override
            public Object getOriginal() {
                return null;
            }

            @Override
            public Setting getSetting() {
                return setting;
            }
        };
    }

    private static PreparedStatement preparedStatement(String statement, String journalMode, int busyTimeout) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "executeQuery":
                            return resultSet(statement, journalMode, busyTimeout);
                        case "executeUpdate":
                            return 0;
                        case "close":
                        case "setObject":
                            return null;
                        case "toString":
                            return "FakePreparedStatement";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) return false;
                            if (returnType == int.class) return 0;
                            if (returnType == long.class) return 0L;
                            return null;
                    }
                }
        );
    }

    private static ResultSet resultSet(String statement, String journalMode, int busyTimeout) {
        boolean[] consumed = {false};
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "next":
                            if (consumed[0]) {
                                return false;
                            }
                            consumed[0] = true;
                            return true;
                        case "getString":
                            return statement.contains("journal_mode") ? journalMode : null;
                        case "getInt":
                            return statement.contains("busy_timeout") ? busyTimeout : 0;
                        case "close":
                            return null;
                        case "isClosed":
                            return false;
                        case "toString":
                            return "FakeResultSet";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) return false;
                            if (returnType == int.class) return 0;
                            if (returnType == long.class) return 0L;
                            return null;
                    }
                }
        );
    }
}
