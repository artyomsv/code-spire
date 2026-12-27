package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** docs/HISTORY.md, the way back from the version that hides tickets without a factory label (artyomsv/code-spire#638). */
@QuarkusTest
class GuideHiddenItemsIT extends WorkFixture {

    @Test
    void theHiddenItemsAreShownAgain() throws Exception {
        Matcher found = Pattern.compile("`([^`]*UPDATE work_item SET left_out[^`]*)`")
                .matcher(GuideText.of("docs/HISTORY.md").text());
        assertTrue(found.find(), "docs/HISTORY.md does not say how the hidden items come back");
        legacyIdle(issue);
        execute("UPDATE work_item SET left_out=true WHERE id=?", itemId);

        new GuideDatabase(dataSource).psql(found.group(1));

        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT left_out", itemId));
    }
}
