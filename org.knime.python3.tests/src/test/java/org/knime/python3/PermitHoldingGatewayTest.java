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
 *   Jul 20, 2026 (Marc Lehner): created
 */
package org.knime.python3;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import org.junit.Test;
import org.knime.python3.QueuedPythonGatewayFactory.PermitHoldingGateway;

/**
 * Tests for {@link PermitHoldingGateway} and the shared {@link ForwardingPythonGateway} forwarding behaviour.
 *
 * @author Marc Lehner, KNIME GmbH, Konstanz, Germany
 */
@SuppressWarnings("resource") // gateways are stubs; closing is asserted explicitly, not via try-with-resources
public final class PermitHoldingGatewayTest {

    /** Every getter must be forwarded verbatim to the wrapped delegate. */
    @Test
    public void testForwardsAllGettersToDelegate() throws Exception {
        final var throttle = new PythonExecutionThrottle(Integer.MAX_VALUE, 1);
        final var delegate = new StubGateway();
        try (var gateway = new PermitHoldingGateway<>(delegate, throttle.acquire())) {
            assertSame("getEntryPoint must be forwarded", delegate.m_entryPoint, gateway.getEntryPoint());
            assertSame("getStandardOutputStream must be forwarded", delegate.m_stdout,
                gateway.getStandardOutputStream());
            assertSame("getStandardErrorStream must be forwarded", delegate.m_stderr,
                gateway.getStandardErrorStream());
            assertSame("getTerminationReason must be forwarded", delegate.m_terminationReason,
                gateway.getTerminationReason());
        }
    }

    /**
     * Closing the wrapper must close the delegate and release the throttle permit. Bounded by a timeout: if the permit
     * were not released, the final {@code acquire()} on the exhausted capacity-1 throttle would block forever.
     *
     * @throws Exception if interrupted
     */
    @Test(timeout = 5_000)
    public void testCloseClosesDelegateAndReleasesPermit() throws Exception {
        final var throttle = new PythonExecutionThrottle(1, 1);
        final var delegate = new StubGateway();
        final var gateway = new PermitHoldingGateway<>(delegate, throttle.acquire()); // capacity now exhausted

        gateway.close();

        assertTrue("closing the wrapper must close the delegate", delegate.m_closed);
        throttle.acquire(); // succeeds immediately iff the permit was released; otherwise the test times out
    }

    /** A failing delegate close must still release the permit (finally block). */
    @Test(timeout = 5_000)
    public void testPermitReleasedEvenIfDelegateCloseThrows() throws Exception {
        final var throttle = new PythonExecutionThrottle(1, 1);
        final var delegate = new StubGateway();
        delegate.m_closeException = new IOException("boom");
        final var gateway = new PermitHoldingGateway<>(delegate, throttle.acquire());

        assertThrowsIOException(gateway);
        throttle.acquire(); // permit must have been released despite the exception
    }

    /** An unthrottled checkout returns the gateway unwrapped. */
    @Test
    public void testThrottledUnthrottledReturnsGatewayDirectly() throws Exception {
        final var delegate = new StubGateway();
        final var result = QueuedPythonGatewayFactory.throttled(GatewayThrottling.UNTHROTTLED, () -> delegate);
        assertSame("an unthrottled checkout must return the gateway unwrapped", delegate, result);
    }

    /** A throttled checkout is wrapped so the permit is released on close. */
    @Test(timeout = 5_000)
    public void testThrottledWrapsGatewayInPermitHolder() throws Exception {
        final var delegate = new StubGateway();
        try (var result = QueuedPythonGatewayFactory.throttled(GatewayThrottling.THROTTLED, () -> delegate)) {
            assertTrue("a throttled checkout must be wrapped", result instanceof PermitHoldingGateway);
            assertNotSame(delegate, result);
        }
        assertTrue("closing the wrapper must close the delegate", delegate.m_closed);
    }

    /** If the throttled checkout itself fails, the exception propagates (and the permit is released). */
    @Test(timeout = 5_000)
    public void testThrottledPropagatesSupplierFailure() {
        final var failure = new IOException("checkout failed");
        final var thrown = assertThrows(IOException.class,
            () -> QueuedPythonGatewayFactory.<PythonEntryPoint>throttled(GatewayThrottling.THROTTLED, () -> {
                throw failure;
            }));
        assertSame(failure, thrown);
    }

    private static void assertThrowsIOException(final PermitHoldingGateway<?> gateway) {
        try {
            gateway.close();
            org.junit.Assert.fail("expected the delegate's IOException to propagate");
        } catch (final IOException expected) { // NOSONAR asserting the exception propagates
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    /** Minimal {@link PythonGateway} delegate returning sentinel values and recording {@link #close()}. */
    private static final class StubGateway implements PythonGateway<PythonEntryPoint> {

        private final PythonEntryPoint m_entryPoint = new StubEntryPoint();

        private final InputStream m_stdout = new ByteArrayInputStream(new byte[0]);

        private final InputStream m_stderr = new ByteArrayInputStream(new byte[0]);

        private final String m_terminationReason = "terminated";

        private boolean m_closed;

        private IOException m_closeException;

        @Override
        public PythonEntryPoint getEntryPoint() {
            return m_entryPoint;
        }

        @Override
        public InputStream getStandardOutputStream() {
            return m_stdout;
        }

        @Override
        public InputStream getStandardErrorStream() {
            return m_stderr;
        }

        @Override
        public String getTerminationReason() {
            return m_terminationReason;
        }

        @Override
        public void close() throws IOException {
            m_closed = true;
            if (m_closeException != null) {
                throw m_closeException;
            }
        }
    }

    /** No-op {@link PythonEntryPoint} used as the delegate's entry point sentinel. */
    private static final class StubEntryPoint implements PythonEntryPoint {

        @Override
        public int getPid() {
            return 0;
        }

        @Override
        public void enableDebugging() {
            // no-op
        }

        @Override
        public void enableDebugging(final boolean enableBreakpoints, final boolean enableDebugLog,
            final boolean debugLogToStderr, final int port) {
            // no-op
        }

        @Override
        public void registerExtensions(final List<String> extensions) {
            // no-op
        }

        @Override
        public void registerPythonValueFactory(final String pythonModule, final String pythonValueFactoryName,
            final String valueFactoryDataType, final String dataSpec, final String dataTraits,
            final String pythonValueTypeName, final boolean isDefaultPythonRepresentation) {
            // no-op
        }

        @Override
        public void registerToPandasColumnConverter(final String pythonModule, final String pythonClassName,
            final String valueFactory) {
            // no-op
        }

        @Override
        public void registerFromPandasColumnConverter(final String pythonModule, final String pythonClassName,
            final String valueTypeName) {
            // no-op
        }
    }
}
