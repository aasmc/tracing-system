package ru.aasmc.tracing.collector.persistence.config;

import java.util.function.LongFunction;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Runs changes of the configuration. Each change runs in one transaction that first increments the configuration
 * revision and then makes the change:
 *
 * <ul>
 *   <li>a service that sees the new revision also sees the whole change, and a change that fails leaves both the
 *       configuration and the revision as they were;
 *   <li>incrementing locks the revision row until the transaction ends. Because it comes first, a second change waits
 *       before it reads anything, and its checks then see every change committed before it. Two admins can therefore
 *       not each pass a check against the other's old state, e.g. one shortening the retention while the other
 *       lengthens a merge window that must stay shorter than the retention.
 * </ul>
 *
 * <p>The repositories' methods that change the configuration call {@link #requireActive()}, so that they cannot run
 * outside a change.
 */
@Component
public class ConfigChanges {

    private static final ScopedValue<Boolean> CHANGE_RUNNING = ScopedValue.newInstance();

    private final TransactionOperations transactions;
    private final ConfigRevisionRepository revisions;

    public ConfigChanges(TransactionOperations transactions, ConfigRevisionRepository revisions) {
        this.transactions = transactions;
        this.revisions = revisions;
    }

    /**
     * Runs {@code change} as described in the class documentation and returns its result.
     *
     * @param change the change; it receives the new configuration revision, e.g. for the audit log
     * @throws IllegalStateException if called from inside another change, which would increment the revision twice
     */
    public <T> T apply(LongFunction<T> change) {
        if (CHANGE_RUNNING.isBound()) {
            throw new IllegalStateException("a configuration change cannot run inside another one");
        }
        return transactions.execute(_ -> {
            long revision = revisions.increment();
            return ScopedValue.where(CHANGE_RUNNING, true).call(() -> change.apply(revision));
        });
    }

    /**
     * Checks that the caller runs inside {@link #apply}.
     *
     * @throws IllegalStateException if it does not
     */
    static void requireActive() {
        if (!CHANGE_RUNNING.isBound()) {
            throw new IllegalStateException("the configuration may be changed only inside ConfigChanges.apply");
        }
    }
}
