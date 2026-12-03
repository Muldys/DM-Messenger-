package dmmessenger.groups;

import dmmessenger.config.PasswordPolicy;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupPasswordServiceTest {
    @Test
    void queueReloadChangesAdmissionWithoutCancellingExistingWork() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var passwords = new GroupPasswordService()) {
            passwords.configure(new PasswordPolicy(100_000, 2, 128));
            var running = passwords.submit(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            });
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var first = passwords.submit(() -> 2);
                var second = passwords.submit(() -> 3);
                assertTrue(passwords.submit(() -> 4).get(5, TimeUnit.SECONDS).isEmpty());

                passwords.configure(new PasswordPolicy(100_000, 1, 128));
                assertFalse(first.isDone());
                assertFalse(second.isDone());
                assertTrue(passwords.submit(() -> 4).get(5, TimeUnit.SECONDS).isEmpty());

                passwords.configure(new PasswordPolicy(100_000, 3, 128));
                var third = passwords.submit(() -> 4);
                assertFalse(third.isDone());
                release.countDown();
                assertEquals(Optional.of(1), running.get(5, TimeUnit.SECONDS));
                assertEquals(Optional.of(2), first.get(5, TimeUnit.SECONDS));
                assertEquals(Optional.of(3), second.get(5, TimeUnit.SECONDS));
                assertEquals(Optional.of(4), third.get(5, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }
}
