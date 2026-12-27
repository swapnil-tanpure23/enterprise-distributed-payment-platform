package com.example.reconciliation.domain.policy;

/** The file as a whole cannot be trusted. The message says why, without quoting the file. */
public class FileRejectedException extends RuntimeException {

  public FileRejectedException(String message) {
    super(message);
  }
}
