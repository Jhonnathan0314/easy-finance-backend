package com.easyfinance.debts.application.usecase;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Test-only SQL statement counter: wraps a {@link DataSource} with {@link Proxy} (no extra dependency) and records one entry per
 * executed statement (execute, executeQuery, executeUpdate, executeBatch). Recording is switched on only around the measured call.
 */
final class SqlStatementRecorder {

    private static final Set<String> EXECUTES = Set.of("execute", "executeQuery", "executeUpdate", "executeBatch", "executeLargeUpdate", "executeLargeBatch");
    private static final List<String> RECORDED = Collections.synchronizedList(new ArrayList<>());
    private static volatile boolean recording;

    private SqlStatementRecorder() {
    }

    static synchronized void start() {
        RECORDED.clear();
        recording = true;
    }

    static synchronized List<String> stop() {
        recording = false;
        return new ArrayList<>(RECORDED);
    }

    static DataSource wrap(DataSource delegate) {
        return (DataSource) Proxy.newProxyInstance(SqlStatementRecorder.class.getClassLoader(), new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
            Object result = invoke(delegate, method, args);
            return result instanceof Connection connection ? wrapConnection(connection) : result;
        });
    }

    private static Connection wrapConnection(Connection connection) {
        return (Connection) Proxy.newProxyInstance(SqlStatementRecorder.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            Object result = invoke(connection, method, args);
            if (result instanceof CallableStatement cs) {
                return wrapStatement(cs, CallableStatement.class, args != null && args.length > 0 ? String.valueOf(args[0]) : null);
            }
            if (result instanceof PreparedStatement ps) {
                return wrapStatement(ps, PreparedStatement.class, args != null && args.length > 0 ? String.valueOf(args[0]) : null);
            }
            if (result instanceof Statement st) {
                return wrapStatement(st, Statement.class, null);
            }
            return result;
        });
    }

    private static Object wrapStatement(Statement statement, Class<?> type, String preparedSql) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (recording && EXECUTES.contains(method.getName())) {
                String sql = preparedSql != null ? preparedSql : (args != null && args.length > 0 ? String.valueOf(args[0]) : "batch");
                RECORDED.add(sql.replaceAll("\\s+", " ").trim());
            }
            return invoke(statement, method, args);
        };
        return Proxy.newProxyInstance(SqlStatementRecorder.class.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }
}
