package com.example.reconciliation.application;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Where the provider's files arrive. A local directory for now, and an S3 bucket in Phase 7. */
public interface FileStore {

  /** The names of files that wait to be imported. */
  List<String> incoming() throws IOException;

  long size(String name) throws IOException;

  byte[] read(String name) throws IOException;

  /** Files are never deleted, only moved out of the way under a name that starts with their ID. */
  void moveToProcessed(String name, UUID id) throws IOException;

  void moveToRejected(String name, UUID id) throws IOException;
}
