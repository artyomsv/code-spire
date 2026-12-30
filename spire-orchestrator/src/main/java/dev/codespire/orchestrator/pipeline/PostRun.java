package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Identity shared by a held command and the worker's acknowledgement or failure. */
public record PostRun(String reviewId, String commit, String token) {
    static PostRun of(PostComments post) {
        return new PostRun(post.reviewId(), post.commit(), post.runToken());
    }

    void bind(PreparedStatement statement) throws SQLException {
        statement.setString(1, reviewId);
        statement.setString(2, commit);
        statement.setString(3, token);
    }
}
