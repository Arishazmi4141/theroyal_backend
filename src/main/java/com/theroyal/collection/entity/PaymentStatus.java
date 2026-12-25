package com.theroyal.collection.entity;

/** A payment is never deleted; a mistake is reversed (BR-10). */
public enum PaymentStatus {
  POSTED,
  REVERSED
}
