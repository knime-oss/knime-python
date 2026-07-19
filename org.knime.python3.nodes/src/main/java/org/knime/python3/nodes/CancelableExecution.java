/*
 * ------------------------------------------------------------------------
 *
 *  Copyright by KNIME AG, Zurich, Switzerland
 *  Website: http://www.knime.com; Email: contact@knime.com
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License, Version 3, as
 *  published by the Free Software Foundation.
 *
 *  This program is distributed in the hope that it will be useful, but
 *  WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, see <http://www.gnu.org/licenses>.
 *
 *  Additional permission under GNU GPL version 3 section 7:
 *
 *  KNIME interoperates with ECLIPSE solely via ECLIPSE's plug-in APIs.
 *  Hence, KNIME and ECLIPSE are both independent programs and are not
 *  derived from each other. Should, however, the interpretation of the
 *  GNU GPL Version 3 ("License") under any applicable laws result in
 *  KNIME and ECLIPSE being a combined program, KNIME AG herewith grants
 *  you the additional permission to use and propagate KNIME together with
 *  ECLIPSE with only the license terms in place for ECLIPSE applying to
 *  ECLIPSE and the GNU GPL Version 3 applying for KNIME, provided the
 *  license terms of ECLIPSE themselves allow for the respective use and
 *  propagation of ECLIPSE together with KNIME.
 *
 *  Additional permission relating to nodes for KNIME that extend the Node
 *  Extension (and in particular that are based on subclasses of NodeModel,
 *  NodeDialog, and NodeView) and that only interoperate with KNIME through
 *  standard APIs ("Nodes"):
 *  Nodes are deemed to be separate and independent programs and to not be
 *  covered works.  Notwithstanding anything to the contrary in the
 *  License, the License does not apply to Nodes, you are not required to
 *  license Nodes under the License, and you are granted a license to
 *  prepare and propagate Nodes, in each case even if such Nodes are
 *  propagated with or for interoperation with KNIME.  The owner of a Node
 *  may freely choose the license terms applicable to such Node, including
 *  when such Node is propagated with or for interoperation with KNIME.
 * ---------------------------------------------------------------------
 *
 * History
 *   Jul 17, 2026 (Marc Lehner, KNIME GmbH, Konstanz, Germany): created
 */
package org.knime.python3.nodes;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.knime.core.node.CanceledExecutionException;
import org.knime.core.node.ExecutionMonitor;

/**
 * Utility to run a blocking task with cooperative cancellation and a forced abort as last resort. Introduced for
 * EX-160 (pure-Python node stuck in a blocking py4j call cannot be cancelled). Kept free of any framework state so it
 * is unit-testable.
 *
 * @author Marc Lehner, KNIME GmbH, Konstanz, Germany
 */
final class CancelableExecution {

    /** Interval at which the executing thread polls for completion and cancellation. */
    static final long CANCEL_POLL_INTERVAL_MS = 500;

    /**
     * Grace period granted to a Python node to react to its {@code is_canceled()} callback and return on its own after
     * cancellation was requested, before the Python process is forcibly killed. Configurable via VM option.
     */
    static final long CANCEL_GRACE_PERIOD_MS = Long.getLong("org.knime.python3.nodes.cancelGracePeriodMs", 30_000);

    private CancelableExecution() {
        // utility class
    }

    /** Signals cancellation by throwing, matching {@link ExecutionMonitor#checkCanceled()}. */
    @FunctionalInterface
    interface CancelChecker {
        void checkCanceled() throws CanceledExecutionException;
    }

    /**
     * Polls the given future until it completes, cancellation is requested, or - {@code gracePeriodMs} after the
     * cancellation request - the task is forcibly aborted via {@code forceKill}. Cancellation is detected both via
     * {@code cancelChecker} and via {@link InterruptedException}: KNIME cancels a node by interrupting its worker
     * thread ({@code NodeExecutionJob}), so cancellation typically surfaces as an {@code InterruptedException} from
     * {@code Future#get} rather than through {@code checkCanceled()}. Either way the grace period applies; if the
     * future completes within it (e.g. the Python node reacted to {@code is_canceled()}), the result is returned
     * normally and {@code forceKill} is never invoked.
     * <p>
     * Note on interrupt handling: catching the {@code InterruptedException} clears the thread's interrupt flag, which
     * is required here - with the flag set, every subsequent {@code Future#get} would throw immediately, turning the
     * poll loop hot and skipping the grace period. The flag is restored exactly once when this method exits, so
     * callers (and KNIME's thread pool) still observe the interrupt.
     *
     * @param future the running task
     * @param cancelChecker throws {@link CanceledExecutionException} once cancellation has been requested
     * @param forceKill invoked (once) if the future does not complete within the grace period after cancellation
     * @param pollIntervalMs how long each poll waits for the future
     * @param gracePeriodMs how long after the cancellation request the future may still complete normally
     * @return the future's result if it completes before the grace period (if any) expires
     * @throws CanceledExecutionException if the task had to be forcibly aborted
     * @throws ExecutionException if the task threw
     */
    static <T> T runCancelable(final Future<T> future, final CancelChecker cancelChecker, final Runnable forceKill,
        final long pollIntervalMs, final long gracePeriodMs) throws CanceledExecutionException, ExecutionException {
        long killDeadline = -1;
        var interrupted = false;
        try {
            while (true) {
                try {
                    return future.get(pollIntervalMs, TimeUnit.MILLISECONDS);
                } catch (final TimeoutException ex) { // NOSONAR timeout is the polling mechanism, not an error
                    if (killDeadline < 0) {
                        try {
                            cancelChecker.checkCanceled();
                        } catch (final CanceledExecutionException ce) { // NOSONAR used as the cancellation signal
                            // Cancellation requested: give the node a chance to react to is_canceled() and shut
                            // down gracefully before we forcibly kill it.
                            killDeadline = System.currentTimeMillis() + gracePeriodMs;
                        }
                    }
                } catch (final InterruptedException ex) { // NOSONAR interrupt status is restored on method exit
                    // The interrupt is the usual way cancellation reaches us; keep polling so the node gets its
                    // grace period to return cooperatively. Do NOT re-interrupt here (see method javadoc).
                    interrupted = true;
                    if (killDeadline < 0) {
                        killDeadline = System.currentTimeMillis() + gracePeriodMs;
                    }
                }
                if (killDeadline >= 0 && System.currentTimeMillis() >= killDeadline) {
                    future.cancel(true);
                    forceKill.run();
                    throw new CanceledExecutionException();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
