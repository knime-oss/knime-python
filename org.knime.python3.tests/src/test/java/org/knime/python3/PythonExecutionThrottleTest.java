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
 *   Jul 16, 2026 (Marc Lehner): created
 */
package org.knime.python3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Test;
import org.knime.python3.PythonExecutionThrottle.Permit;

/**
 * Tests for {@link PythonExecutionThrottle}.
 *
 * @author Marc Lehner, KNIME GmbH, Konstanz, Germany
 */
public final class PythonExecutionThrottleTest {

    private static final long WAIT_MS = 5000;

    private static final long NO_PROGRESS_MS = 200;

    private final ArrayList<Thread> m_threads = new ArrayList<>();

    @After
    public void interruptLeftoverThreads() throws InterruptedException {
        for (var thread : m_threads) {
            thread.interrupt();
            thread.join(WAIT_MS);
        }
    }

    /** Starts a thread that acquires a permit and counts down the latch once it has it. */
    private Thread acquireInBackground(final PythonExecutionThrottle throttle, final CountDownLatch acquired,
        final AtomicReference<Permit> permitRef) {
        var thread = new Thread(() -> {
            try {
                var permit = throttle.acquire();
                if (permitRef != null) {
                    permitRef.set(permit);
                }
                acquired.countDown();
            } catch (final InterruptedException e) { // NOSONAR test thread ends here
            }
        });
        m_threads.add(thread);
        thread.start();
        return thread;
    }

    @Test
    public void testUnlimitedCapacityDoesNotBlock() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(Integer.MAX_VALUE, 1);
        for (var i = 0; i < 100; i++) {
            throttle.acquire();
        }
    }

    @Test
    public void testBlocksWhenCapacityExhaustedAndResumesOnRelease() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(1, 1);
        var first = throttle.acquire();

        var acquired = new CountDownLatch(1);
        acquireInBackground(throttle, acquired, null);
        assertFalse("second acquire must block while the permit is held",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));

        first.close();
        assertTrue("second acquire must proceed after release", acquired.await(WAIT_MS, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testPressureShrinksCapacityWithoutAffectingHeldPermits() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(4, 1);
        var first = throttle.acquire();
        var second = throttle.acquire();

        throttle.setUnderPressure(true);

        var acquired = new CountDownLatch(1);
        acquireInBackground(throttle, acquired, null);
        assertFalse("acquire must block while more permits are in use than the pressure capacity",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));

        first.close();
        assertFalse("one of two permits released, still at pressure capacity",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));

        second.close();
        assertTrue("all permits released, one slot free under pressure",
            acquired.await(WAIT_MS, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testPressureExitUnblocksWaiters() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(2, 1);
        throttle.acquire();

        throttle.setUnderPressure(true);
        var acquired = new CountDownLatch(1);
        acquireInBackground(throttle, acquired, null);
        assertFalse("capacity 1 under pressure with one permit in use",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));

        throttle.setUnderPressure(false);
        assertTrue("back to normal capacity, waiter must proceed", acquired.await(WAIT_MS, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testWaitingAcquireIsInterruptible() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(1, 1);
        throttle.acquire();

        var interrupted = new AtomicBoolean();
        var done = new CountDownLatch(1);
        var thread = new Thread(() -> {
            try {
                throttle.acquire();
            } catch (final InterruptedException e) {
                interrupted.set(true);
            }
            done.countDown();
        });
        m_threads.add(thread);
        thread.start();

        assertFalse("acquire must block first", done.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));
        thread.interrupt();
        assertTrue("interrupt must end the wait", done.await(WAIT_MS, TimeUnit.MILLISECONDS));
        assertTrue("wait must end via InterruptedException", interrupted.get());
    }

    @Test
    public void testPermitCloseIsIdempotent() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(1, 1);
        var permit = throttle.acquire();
        permit.close();
        permit.close();

        // If the double close released two permits, both of the following acquires would succeed.
        throttle.acquire();
        var acquired = new CountDownLatch(1);
        acquireInBackground(throttle, acquired, null);
        assertFalse("only one permit may be available after an idempotent double close",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testPressureCapacityIsCappedByNormalCapacity() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(1, 5);
        throttle.setUnderPressure(true);
        throttle.acquire();

        var acquired = new CountDownLatch(1);
        acquireInBackground(throttle, acquired, null);
        assertFalse("pressure capacity must not exceed the normal capacity",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testGetCapacityPropertyParsing() {
        final var name = "knime.test.python.execution.throttle.capacity";
        System.clearProperty(name);
        try {
            assertEquals("an unset property falls back to the default", 7,
                PythonExecutionThrottle.getCapacityProperty(name, 7));

            System.setProperty(name, "5");
            assertEquals("a valid value is parsed", 5, PythonExecutionThrottle.getCapacityProperty(name, 7));

            System.setProperty(name, "0");
            assertEquals("a value below 1 falls back to the default", 7,
                PythonExecutionThrottle.getCapacityProperty(name, 7));

            System.setProperty(name, "not-an-integer");
            assertEquals("a non-integer value falls back to the default", 7,
                PythonExecutionThrottle.getCapacityProperty(name, 7));
        } finally {
            System.clearProperty(name);
        }
    }

    /**
     * The {@link org.knime.core.monitor.ProcessWatchdog.MemoryPressureListener} wired up for the watchdog-driven
     * instance must map pressure-enter/-exit onto the throttle's capacity (Test 2: the memory-pressure wiring, driven
     * deterministically without the watchdog itself).
     */
    @Test
    public void testPressureListenerDrivesThrottleCapacity() throws InterruptedException {
        var throttle = new PythonExecutionThrottle(2, 1);
        var listener = PythonExecutionThrottle.pressureListenerFor(throttle);
        throttle.acquire(); // 1 of 2 in use; one slot still free at normal capacity

        listener.onPressureEnter(); // capacity -> 1; with one permit already held there is no free slot
        var acquired = new CountDownLatch(1);
        acquireInBackground(throttle, acquired, null);
        assertFalse("under pressure the second acquire must block",
            acquired.await(NO_PROGRESS_MS, TimeUnit.MILLISECONDS));

        listener.onPressureExit(); // capacity -> 2; the waiter can proceed
        assertTrue("leaving pressure must let the waiter proceed", acquired.await(WAIT_MS, TimeUnit.MILLISECONDS));
    }
}
