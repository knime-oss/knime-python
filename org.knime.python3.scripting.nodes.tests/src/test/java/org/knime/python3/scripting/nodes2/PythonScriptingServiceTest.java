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
 *   Jun 03, 2026 (benjamin): created
 */
package org.knime.python3.scripting.nodes2;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.knime.core.node.port.PortObject;
import org.knime.pixi.port.PythonEnvironmentPortObject;

/**
 * Unit tests for {@link PythonScriptingService}.
 *
 * @author Benjamin Wilhelm, KNIME GmbH, Berlin, Germany
 */
@SuppressWarnings({"javadoc", "static-method"})
public final class PythonScriptingServiceTest {

    @Rule
    public TemporaryFolder m_tmp = new TemporaryFolder();

    private static final String PIXI_TOML = "[project]\nname = \"test\"\n";

    // A non-blank pixi.lock string is sufficient for PythonEnvironmentPortObject to use the supplied envPath
    // directly (without consulting the OSGi PixiEnvMapping store).
    private static final String PIXI_LOCK = "version: 6\n";

    /**
     * Build a PEP port object backed by {@code envPath}. When {@code installed} is true, also creates the
     * {@code .pixi/envs/default/} directory so {@link PythonEnvironmentPortObject#isEnvironmentInstalled()} returns
     * true.
     */
    private static PythonEnvironmentPortObject pepAt(final Path envPath, final boolean installed) throws IOException {
        if (installed) {
            Files.createDirectories(envPath.resolve(".pixi").resolve("envs").resolve("default"));
        }
        return new PythonEnvironmentPortObject(PIXI_TOML, PIXI_LOCK, envPath);
    }

    @Test
    public void resolveInstalledPepExecutablePath_noPepInInputs_returnsNull() {
        // Empty array and null-only entries are both treated as "no PEP attached" - same fallback path.
        assertNull("empty inputs should fall back to the persisted executable selection",
            PythonScriptingService.resolveInstalledPepExecutablePath(new PortObject[0]));
        assertNull("null-only entries (upstream not executed) should fall back to the persisted selection",
            PythonScriptingService.resolveInstalledPepExecutablePath(new PortObject[]{null, null}));
    }

    @Test
    public void resolveInstalledPepExecutablePath_pepAttachedButNotInstalled_returnsNull() throws IOException {
        var envPath = m_tmp.newFolder("env-not-installed").toPath();
        var pep = pepAt(envPath, false);
        assertNull("PEP attached but env not installed should fall back to the persisted selection",
            PythonScriptingService.resolveInstalledPepExecutablePath(new PortObject[]{pep}));
    }

    @Test
    public void resolveInstalledPepExecutablePath_pepAttachedAndInstalled_returnsExecutablePath() throws IOException {
        var envPath = m_tmp.newFolder("env-installed").toPath();
        var pep = pepAt(envPath, true);

        var result = PythonScriptingService.resolveInstalledPepExecutablePath(new PortObject[]{pep});

        assertNotNull("PEP attached and installed should yield a Python executable path", result);
        // The returned path is rooted under the PEP env's .pixi/envs/default directory; the exact suffix
        // (bin/python vs python.exe) is platform-dependent so we only check the prefix and that it's absolute.
        var expectedPrefix = envPath.resolve(".pixi").resolve("envs").resolve("default").toAbsolutePath().toString();
        org.junit.Assert.assertTrue("expected path '" + result + "' to start with '" + expectedPrefix + "'",
            result.startsWith(expectedPrefix));
    }

    @Test
    public void resolveInstalledPepExecutablePath_picksFirstPepAndIgnoresOtherPortObjects() throws IOException {
        var envPath = m_tmp.newFolder("env-mixed").toPath();
        var pep = pepAt(envPath, true);
        // The PEP can appear at any index; resolution must skip null / non-PEP entries.
        var result = PythonScriptingService.resolveInstalledPepExecutablePath(new PortObject[]{null, pep});
        assertNotNull("PEP behind a null entry should still be resolved", result);
    }
}
