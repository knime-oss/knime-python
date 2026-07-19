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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Test;
import org.knime.core.node.CanceledExecutionException;
import org.knime.python3.nodes.CancelableExecution.CancelChecker;

/**
 * Unit tests for {@link CancelableExecution#runCancelable}, the poll/grace/force-abort loop introduced for
 * EX-160. Covers both cancellation signals: the cooperative {@link CancelChecker} and the thread interrupt that KNIME
 * uses to cancel a running node.
 *
 * @author Marc Lehner, KNIME GmbH, Konstanz, Germany
 */
public class RunCancelableTest {

    private static final long POLL_MS = 10;

    private static final long GRACE_MS = 300;

    private static final CancelChecker NOT_CANCELED = () -> {
    };

    private static final CancelChecker CANCELED = () -> {
        throw new CanceledExecutionException();
    };

    private final ExecutorService m_executor = Executors.newSingleThreadExecutor();

    private final AtomicBoolean m_forceAborted = new AtomicBoolean();

    private final CountDownLatch m_blocker = new CountDownLatch(1);

    @After
    public void tearDown() {
        m_blocker.countDown();
        m_executor.shutdownNow();
        Thread.interrupted(); // clear a leftover interrupt flag so it cannot leak into other tests
    }

    private Future<String> submitBlockedTask() {
        return m_executor.submit(() -> {
            m_blocker.await();
            return "done";
        });
    }

    private Future<String> submitDelayedTask(final long delayMs) {
        return m_executor.submit(() -> {
            Thread.sleep(delayMs);
            return "done";
        });
    }

    /** Without cancellation, the result is returned as-is and no force-abort happens. */
    @Test
    public void testCompletesNormally() throws Exception {
        final var result = CancelableExecution.runCancelable(submitDelayedTask(30), NOT_CANCELED,
            () -> m_forceAborted.set(true), POLL_MS, GRACE_MS);
        assertEquals("done", result);
        assertFalse("no force-abort expected", m_forceAborted.get());
    }

    /** A task that returns within the grace period after cancellation is not aborted (cooperative shutdown). */
    @Test
    public void testCancellationWithCooperativeCompletion() throws Exception {
        final var result = CancelableExecution.runCancelable(submitDelayedTask(50), CANCELED,
            () -> m_forceAborted.set(true), POLL_MS, GRACE_MS);
        assertEquals("done", result);
        assertFalse("cooperative completion must not be force-aborted", m_forceAborted.get());
    }

    /** A task that never returns is force-aborted once the grace period after cancellation has expired. */
    @Test
    public void testCancellationWithStuckTask() {
        final var start = System.currentTimeMillis();
        assertThrows(CanceledExecutionException.class, () -> CancelableExecution
            .runCancelable(submitBlockedTask(), CANCELED, () -> m_forceAborted.set(true), POLL_MS, GRACE_MS));
        assertTrue("force-abort expected for a stuck task", m_forceAborted.get());
        assertTrue("grace period must be awaited before aborting",
            System.currentTimeMillis() - start >= GRACE_MS);
    }

    /**
     * KNIME cancels a node by interrupting the worker thread. The interrupt must arm the grace period (not abort
     * immediately), so a cooperative task can still return normally; the interrupt flag is restored on exit.
     */
    @Test
    public void testInterruptWithCooperativeCompletion() throws Exception {
        Thread.currentThread().interrupt();
        final var result = CancelableExecution.runCancelable(submitDelayedTask(50), NOT_CANCELED,
            () -> m_forceAborted.set(true), POLL_MS, GRACE_MS);
        assertTrue("interrupt flag must be restored on exit", Thread.interrupted());
        assertEquals("done", result);
        assertFalse("cooperative completion must not be force-aborted", m_forceAborted.get());
    }

    /** An interrupted worker thread with a stuck task: grace period first, then force-abort. */
    @Test
    public void testInterruptWithStuckTask() {
        final var start = System.currentTimeMillis();
        Thread.currentThread().interrupt();
        assertThrows(CanceledExecutionException.class, () -> CancelableExecution
            .runCancelable(submitBlockedTask(), NOT_CANCELED, () -> m_forceAborted.set(true), POLL_MS, GRACE_MS));
        assertTrue("interrupt flag must be restored on exit", Thread.interrupted());
        assertTrue("force-abort expected for a stuck task", m_forceAborted.get());
        assertTrue("grace period must be awaited before aborting",
            System.currentTimeMillis() - start >= GRACE_MS);
    }

    /** Exceptions from the task are propagated as {@link ExecutionException} with the original cause. */
    @Test
    public void testTaskFailurePropagates() {
        final Future<String> failing = m_executor.submit(() -> {
            throw new IllegalStateException("boom");
        });
        final var ex = assertThrows(ExecutionException.class, () -> CancelableExecution.runCancelable(failing,
            NOT_CANCELED, () -> m_forceAborted.set(true), POLL_MS, GRACE_MS));
        assertEquals(IllegalStateException.class, ex.getCause().getClass());
        assertFalse("no force-abort expected", m_forceAborted.get());
    }

    /** The task thread itself is interrupted via {@code Future#cancel(true)} when the grace period expires. */
    @Test
    public void testStuckTaskThreadIsInterruptedOnAbort() throws Exception {
        final var taskInterrupted = new CountDownLatch(1);
        final Future<String> future = m_executor.submit(() -> {
            try {
                m_blocker.await();
            } catch (final InterruptedException ex) {
                taskInterrupted.countDown();
                throw ex;
            }
            return "done";
        });
        assertThrows(CanceledExecutionException.class, () -> CancelableExecution.runCancelable(future, CANCELED,
            () -> m_forceAborted.set(true), POLL_MS, GRACE_MS));
        assertTrue("task thread should have been interrupted by Future#cancel(true)",
            taskInterrupted.await(2, TimeUnit.SECONDS));
    }
}
