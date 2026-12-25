package com.theroyal.report.dto;

/** A rendered export and how to send it. */
public record ExportFile(String fileName, String contentType, byte[] bytes) {}
