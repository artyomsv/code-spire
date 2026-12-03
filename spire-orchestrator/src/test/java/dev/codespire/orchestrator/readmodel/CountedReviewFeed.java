package dev.codespire.orchestrator.readmodel;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import dev.codespire.orchestrator.llm.catalog.LlmModelCatalog;
import dev.codespire.orchestrator.ws.ReviewChangeNotices;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.util.List;

/**
 * A real {@link ReviewProjection} and a real {@link AnsweringMarks} over it, both on the test's Postgres, whose change
 * notices land in a list (qa/M-2, review of PR #457). Every write, {@code touch} and {@code broadcast} included, runs as
 * in production; only the notices are a stand-in, recorded once per {@code changed} call before the 250 ms batching
 * that merges them, so a write that broadcasts twice is still counted twice. A fresh instance rather than the injected
 * projection: that one is a client proxy, and a field set on it never reaches the instance its calls delegate to.
 */
@Singleton
public class CountedReviewFeed {

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    @Inject
    AttentionBroadcaster attention;

    @Inject
    LlmModelCatalog catalog;

    /** The real projection; the id of each review it reports changed is added to {@code changed}. */
    public ReviewProjection projection(List<String> changed) {
        ReviewProjection projection = new ReviewProjection();
        projection.dataSource = dataSource;
        projection.mapper = mapper;
        projection.encryption = encryption;
        projection.attention = attention;
        projection.catalog = catalog;
        projection.notices = recording(changed);
        return projection;
    }

    /** The real marks, broadcasting through {@code projection}. */
    public AnsweringMarks marks(ReviewProjection projection) {
        AnsweringMarks marks = new AnsweringMarks();
        marks.dataSource = dataSource;
        marks.projection = projection;
        return marks;
    }

    static ReviewChangeNotices recording(List<String> changed) {
        return new ReviewChangeNotices() {
            @Override
            public void changed(String reviewId) {
                changed.add(reviewId);
            }
        };
    }
}
