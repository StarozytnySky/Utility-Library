package org.broken.arrow.library.menu.core;

import org.junit.jupiter.api.Test;

/** Runs the portable core verification as part of the Gradle test suite. */
final class CoreTest {
    /** Verifies geometry, pagination, session ownership and registered actions. */
    @Test
    void verifiesCoreContracts() { CoreSmoke.main(new String[0]); }
}
