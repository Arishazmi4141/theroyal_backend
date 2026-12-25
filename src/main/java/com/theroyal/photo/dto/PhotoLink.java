package com.theroyal.photo.dto;

import java.time.Instant;

/** A short-lived signed URL to a photo in private storage (Q-26, docs/08 §8). */
public record PhotoLink(String url, Instant expiresAt) {}
