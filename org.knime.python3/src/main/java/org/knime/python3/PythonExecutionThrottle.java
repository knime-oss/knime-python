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

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.knime.core.monitor.ProcessWatchdog;
import org.knime.core.monitor.ProcessWatchdog.MemoryPressureListener;
import org.knime.core.node.NodeLogger;

/**
 * Limits the number of {@link GatewayThrottling#THROTTLED throttled} {@link PythonGateway gateways} that are checked
 * out concurrently. A permit is acquired per gateway checkout and must be released when the gateway is closed.
 * <P>
 * The capacity is governed by two system properties: {@code knime.python.execution.maxprocesses} (default: unlimited)
 * applies at all times, {@code knime.python.execution.maxprocesses.underpressure} (default: 1) applies while the
 * {@link ProcessWatchdog} reports memory pressure. Shrinking the capacity never affects permits that are already held;
 * it only delays new acquisitions. Waiting threads are served in FIFO order.
 *
 * @author Marc Lehner, KNIME GmbH, Konstanz, Germany
 * @since 5.13
 */
public final class PythonExecutionThrottle {

    private static final NodeLogger LOGGER = NodeLogger.getLogger(PythonExecutionThrottle.class);

    private static final String MAX_PROCESSES_PROPERTY = "knime.python.execution.maxprocesses";

    private static final String MAX_PROCESSES_UNDER_PRESSURE_PROPERTY =
        "knime.python.execution.maxprocesses.underpressure";

    private static final int UNLIMITED = Integer.MAX_VALUE;

    /** The singleton instance, wired to the {@link ProcessWatchdog} memory-pressure signal. */
    public static final PythonExecutionThrottle INSTANCE = createWatchdogDrivenInstance();

    private static PythonExecutionThrottle createWatchdogDrivenInstance() {
        final var throttle = new PythonExecutionThrottle( //
            getCapacityProperty(MAX_PROCESSES_PROPERTY, UNLIMITED), //
            getCapacityProperty(MAX_PROCESSES_UNDER_PRESSURE_PROPERTY, 1));
        ProcessWatchdog.getInstance().registerMemoryPressureListener(pressureListenerFor(throttle));
        return throttle;
    }

    /**
     * The {@link ProcessWatchdog} memory-pressure listener that drives the given throttle: entering pressure shrinks
     * its capacity, leaving pressure restores it. Package-private so the wiring can be tested without the watchdog.
     */
    static MemoryPressureListener pressureListenerFor(final PythonExecutionThrottle throttle) {
        return new MemoryPressureListener() {

            @Override
            public void onPressureEnter() {
                throttle.setUnderPressure(true);
            }

            @Override
            public void onPressureExit() {
                throttle.setUnderPressure(false);
            }
        };
    }

    static int getCapacityProperty(final String name, final int defaultValue) { // package-private for testing
        final var value = System.getProperty(name);
        if (value == null) {
            return defaultValue;
        }
        try {
            final var parsed = Integer.parseInt(value);
            if (parsed >= 1) {
                return parsed;
            }
            LOGGER.warnWithFormat("Value of system property '%s' (%s) must be at least 1. Using the default.", name,
                value);
        } catch (final NumberFormatException e) { // NOSONAR falls through to the default
            LOGGER.warnWithFormat("Value of system property '%s' (%s) is not an integer. Using the default.", name,
                value);
        }
        return defaultValue;
    }

    /**
     * Fair (FIFO) semaphore holding the currently available slots. Started with the normal capacity; memory pressure
     * temporarily removes {@link #m_pressureReduction} permits (which may drive the available count negative - already
     * held permits are never revoked, only new acquisitions are delayed).
     */
    private final ResizableSemaphore m_semaphore;

    private final int m_normalCapacity;

    private final int m_pressureCapacity;

    /** Number of permits to remove while under pressure: {@code normalCapacity - pressureCapacity}. */
    private final int m_pressureReduction;

    /** Guards the pressure toggle so permits are removed/restored exactly once per transition. */
    private boolean m_underPressure;

    PythonExecutionThrottle(final int normalCapacity, final int pressureCapacity) {
        m_normalCapacity = normalCapacity;
        m_pressureCapacity = Math.min(pressureCapacity, normalCapacity);
        m_pressureReduction = m_normalCapacity - m_pressureCapacity;
        m_semaphore = new ResizableSemaphore(normalCapacity);
    }

    /**
     * Acquires a permit, waiting if the current capacity is exhausted.
     *
     * @return the permit, to be closed when the associated gateway is closed
     * @throws InterruptedException if interrupted while waiting for a permit
     */
    public Permit acquire() throws InterruptedException {
        // tryAcquire(0, ...) is the fair, non-barging variant: it atomically takes a permit if one is immediately
        // available (honoring the FIFO queue) so "did we have to wait?" and "take the permit" are one call - no window
        // for another thread to slip in between a separate check and the acquire.
        if (!m_semaphore.tryAcquire(0, TimeUnit.SECONDS)) {
            LOGGER.infoWithFormat("Waiting for a free Python execution slot%s on thread '%s'.",
                m_underPressure ? " (memory pressure)" : "", Thread.currentThread().getName());
            m_semaphore.acquire();
        }
        return new Permit();
    }

    synchronized void setUnderPressure(final boolean underPressure) {
        if (m_underPressure == underPressure) {
            return;
        }
        m_underPressure = underPressure;
        if (underPressure) {
            m_semaphore.reduce(m_pressureReduction);
        } else {
            m_semaphore.release(m_pressureReduction);
        }
        final var capacity = underPressure ? m_pressureCapacity : m_normalCapacity;
        LOGGER.infoWithFormat("Python execution capacity changed to %s.",
            capacity == UNLIMITED ? "unlimited" : Integer.toString(capacity));
    }

    /** A {@link Semaphore} that lets us shrink the permit count at runtime ({@code reducePermits} is protected). */
    private static final class ResizableSemaphore extends Semaphore {

        private static final long serialVersionUID = 1L;

        ResizableSemaphore(final int permits) {
            super(permits, true); // fair -> waiting threads are served in FIFO order
        }

        void reduce(final int reduction) {
            reducePermits(reduction);
        }
    }

    /**
     * A permit for one concurrently executing Python gateway. Closing is idempotent.
     */
    public final class Permit implements AutoCloseable {

        private final AtomicBoolean m_released = new AtomicBoolean();

        private Permit() {
        }

        @Override
        public void close() {
            if (m_released.compareAndSet(false, true)) {
                m_semaphore.release();
            }
        }
    }
}
