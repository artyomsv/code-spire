package dev.codespire.runworker;

import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.SignInRuntime;

import java.time.Clock;

/** What one sign-in's session works with, taken from the worker when the command is handed to its thread. */
record SignInParts(SignInRuntime runtime, HarnessRegistry harnesses, EncryptionService encryption, Clock clock,
                   SignInUnits units, SignInResults results) {
}
