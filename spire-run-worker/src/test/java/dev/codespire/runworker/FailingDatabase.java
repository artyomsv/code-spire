package dev.codespire.runworker;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;

/** The real database, with one thing that fails. */
final class FailingDatabase {

    interface Call {
        Object of(Method method, Object[] arguments) throws Throwable;
    }

    private FailingDatabase() {
    }

    /** Each statement that has this part is refused. */
    static DataSource refusing(DataSource real, String part) {
        return refusingWhile(real, part, () -> true);
    }

    /** The same, for as long as it is said. It is asked at each such statement. */
    static DataSource refusingWhile(DataSource real, String part, BooleanSupplier isDown) {
        return connecting(real, connection -> (method, arguments) -> {
            if ("prepareStatement".equals(method.getName()) && arguments[0].toString().contains(part) && isDown.getAsBoolean()) {
                throw new SQLException("TEST statement refused");
            }
            return called(connection, method, arguments);
        });
    }

    /** Each commit is made, and its answer is lost. */
    static DataSource losingTheAnswerOfACommit(DataSource real, Runnable meanwhile) {
        return connecting(real, connection -> (method, arguments) -> {
            Object answer = called(connection, method, arguments);
            if ("commit".equals(method.getName())) {
                meanwhile.run();
                throw new SQLException("TEST answer lost");
            }
            return answer;
        });
    }

    private interface Connected {
        Call to(Connection connection);
    }

    private static DataSource connecting(DataSource real, Connected each) {
        return proxied(DataSource.class, (method, arguments) -> {
            Object answer = called(real, method, arguments);
            return answer instanceof Connection connection ? proxied(Connection.class, each.to(connection)) : answer;
        });
    }

    static <T> T proxied(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(FailingDatabase.class.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> call.of(method, arguments)));
    }

    static Object called(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failed) {
            throw failed.getCause();
        }
    }
}
