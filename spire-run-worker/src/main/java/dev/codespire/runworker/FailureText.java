package dev.codespire.runworker;

import dev.codespire.secrets.SecretScrub;
import dev.codespire.secrets.SecretShapes;

/**
 * Makes a vendor's or a harness's own words safe to store and to show: no control character, no credential of the run, and
 * nothing in the shape of another credential or of an email address ({@link SecretShapes}).
 *
 * <p>The run's own credentials go first, while the text is still as it came.
 */
final class FailureText {

    private FailureText() {
    }

    static String clean(SecretScrub runs, String text) {
        return SecretShapes.clean(runs.clean(ControlCharacters.strip(text)));
    }
}
