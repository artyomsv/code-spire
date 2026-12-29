package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.PostedReview;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The encrypted checkpoint holds only intended membership, ladder progress and receipts. */
final class ReviewPart {
    record Group(InlineAnchor anchor, List<Finding> findings) {
    }

    static final class Receipt {
        public List<Group> groups;
        public List<Finding> unanchored;
        public ReviewVerdict posting;
        public boolean bodyOnly;
        public Integer writeRevision;
        public boolean awaitingConfirmation;
        public int fallbackToBodyPart;
        public PostedReview accepted;
        public Map<String, String> threads = new LinkedHashMap<>();
        public String uncertainAnchor;
        public boolean finished;
        public CommentsPosted result;
        public dev.codespire.contract.event.IntegrationEvent.ReviewFailed failure;
        // The primary owns the queue and the accumulated thread references. Individual parts own their receipts.
        public List<ReviewPlan.Page> pages;
        public int current = 1;
        public int revision;
        public long resumeMillis;
        public List<CommentsPosted.PostedInline> inline = new java.util.ArrayList<>();
        public List<ReviewPlan.Page> overflow = List.of();
    }

    private final ObjectMapper mapper;
    private final ReviewPartStore store;
    private final ReviewPartStore.Key key;
    final Receipt receipt;

    static ReviewPartStore.Key primary(PostComments command) {
        return new ReviewPartStore.Key(command.reviewId(), command.commit(), Objects.toString(command.runToken(), ""), 1);
    }

    ReviewPart(ObjectMapper mapper, ReviewPartStore store, ReviewPartStore.Key key) {
        this.mapper = mapper;
        this.store = store;
        this.key = key;
        String json = store.load(key);
        try {
            receipt = json == null ? new Receipt() : mapper.readValue(json, Receipt.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Unreadable review delivery");
        }
    }

    ReviewPart current() {
        if (receipt.current == 1) return this;
        return new ReviewPart(mapper, store, new ReviewPartStore.Key(
                key.reviewId(), key.head(), key.token(), receipt.current));
    }

    int number() {
        return key.part();
    }

    void save() {
        try {
            store.save(key, mapper.writeValueAsString(receipt));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not encode review delivery");
        }
    }
}
