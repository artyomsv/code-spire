package dev.codespire.llm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which changed files are documents, and which a cut review diff packs last. */
class DocFilesTest {

    @Test
    void eachDocumentKindIsADocument() {
        List<String> docs = List.of("docs/TEST.md", "TEST.mdx", "docs/TEST.adoc", "TEST.rst", "TEST-notes.txt",
                "docs/TEST.MD", "LICENSE", "LICENSE-APACHE", "sub/NOTICE.txt", "NOTICE", "Cargo.lock", "web/yarn.lock",
                "spire-ui/package-lock.json", "pnpm-lock.yaml");

        for (String path : docs) {
            assertTrue(DocFiles.isDoc(path), path);
        }
    }

    /** Every {@code .txt} counts, a build list such as {@code requirements.txt} too: the rule reads the name only. */
    @Test
    void anyTextFileIsADocumentEvenABuildList() {
        assertTrue(DocFiles.isDoc("TEST/requirements.txt"));
        assertTrue(DocFiles.isDoc("TEST/CMakeLists.txt"));
    }

    @Test
    void codeAndLookAlikesAreNotDocuments() {
        List<String> code = List.of("src/TEST.java", "src/TEST.md.java", "TEST.txtx", "TEST.text",
                "src/TEST-LICENSE.java", "license", "package.json", "pnpm-workspace.yaml", "TEST.lock.json", ".lock",
                "docs/TEST-md");

        for (String path : code) {
            assertFalse(DocFiles.isDoc(path), path);
        }
    }

    @Test
    void aDocumentIsLateOnlyAboveTheBound() {
        assertFalse(DocFiles.isLateDoc("docs/TEST.md", DocFiles.LATE_DOC_TOKENS));
        assertTrue(DocFiles.isLateDoc("docs/TEST.md", DocFiles.LATE_DOC_TOKENS + 1));
        assertFalse(DocFiles.isLateDoc("src/TEST.java", 50_000), "code is never moved");
    }
}
