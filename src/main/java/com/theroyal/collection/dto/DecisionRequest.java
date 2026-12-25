package com.theroyal.collection.dto;

import jakarta.validation.constraints.Size;

/** Admin decision on a reversal request; a rejection needs the note. */
public record DecisionRequest(@Size(max = 300) String note) {}
