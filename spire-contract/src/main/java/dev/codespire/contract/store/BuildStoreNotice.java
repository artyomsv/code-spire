package dev.codespire.contract.store;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/** What the orchestrator tells every run worker about the build stores, on {@code cs.build-stores}. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes(@JsonSubTypes.Type(value = BuildStoresCurrent.class, name = "BuildStoresCurrent"))
public sealed interface BuildStoreNotice permits BuildStoresCurrent {
}
