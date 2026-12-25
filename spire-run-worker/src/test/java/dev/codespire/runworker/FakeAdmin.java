package dev.codespire.runworker;

import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.apache.kafka.clients.admin.Admin;

/** A broker that answers each look at a topic with a failure. */
final class FakeAdmin {

    /** By topic. A topic without one fails the test. */
    final Map<String, RuntimeException> failures = new ConcurrentHashMap<>();

    /** The topics in the order of the looks. */
    final List<String> asked = new CopyOnWriteArrayList<>();

    final CountDownLatch closed = new CountDownLatch(1);

    /** What happens during a look. */
    Runnable during = () -> { };

    Admin client() {
        return (Admin) Proxy.newProxyInstance(Admin.class.getClassLoader(), new Class<?>[] {Admin.class}, (proxy, method, given) -> {
            if (method.getName().equals("close")) {
                closed.countDown();
                return null;
            }
            if (!method.getName().equals("describeTopics")) {
                throw new AssertionError("not expected: " + method.getName());
            }
            String topic = (String) ((Collection<?>) given[0]).iterator().next();
            asked.add(topic);
            during.run();
            RuntimeException failure = failures.get(topic);
            throw failure == null ? new AssertionError("no answer for " + topic) : failure;
        });
    }
}
