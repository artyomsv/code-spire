package dev.codespire.contract.port;

/** What a block names: a thread, a person, a check or a rule. {@code url} is null when there is nothing to open. */
public record BlockItem(String name, String url) {}
