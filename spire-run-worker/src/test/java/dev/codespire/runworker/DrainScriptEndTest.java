package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The script ends while the worker writes its answer (artyomsv/code-spire#679). An answer counts as told once it is there, and
 * then this worker takes no permit any more. So the script either hears it, or takes the place away where it would be written.
 */
class DrainScriptEndTest extends DrainScriptCase {

    /** With an {@code mv} that lets the worker answer first, as when it comes between the script's last look and its rename. */
    @Test
    void anAnswerInTheLastMomentIsHeard() throws Exception {
        shadow("mv", """
                #!/bin/sh
                [ -d "$1" ] && echo drained > "$1/answer"
                exec /bin/mv "$@"
                """);
        Process script = startWithShadows("3");
        taken();

        assertEquals(new Ended(0, ""), end(script));
        assertNothingIsLeft();
    }

    /** A signal can come at any moment. A directory that is only being deleted would still take an answer. */
    @Test
    void aCallThatIsInterruptedTakesNoAnswerWhileItCleansUp() throws Exception {
        Path seen = scripts.resolve("seen");
        shadow("rm", """
                #!/bin/sh
                if [ -e "$2" ]; then echo there; else echo gone; fi > 'SEEN'
                exec /bin/rm "$@"
                """.replace("SEEN", seen.toString()));
        Process script = startWithShadows(LONG);
        taken();

        script.toHandle().destroy(); // Process.destroy closes the output too, which is read below.

        assertEquals(143, end(script).code());
        assertEquals("gone", Files.readString(seen).strip(), "the worker finds the place where it writes its answer");
        assertNothingIsLeft();
    }
}
