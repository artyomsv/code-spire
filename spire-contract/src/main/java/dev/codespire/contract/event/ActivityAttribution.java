package dev.codespire.contract.event;

/** Verified sender classification, optional account login and adapter-defined action. Grants no authority. */
public record ActivityAttribution(boolean bot, String login, String action) {}
