package com.example.reconciliation.adapter.outbound.files;

import com.example.reconciliation.application.FileStore;
import com.example.reconciliation.application.ReconciliationProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Only sees files that end in .csv, so a sender can finish writing under another name first. */
@Component
class DirectoryFileStore implements FileStore {

  private final Path input;
  private final Path processed;
  private final Path rejected;

  DirectoryFileStore(ReconciliationProperties properties) throws IOException {
    Path root = properties.filesDirectory();
    input = Files.createDirectories(root.resolve("input"));
    processed = Files.createDirectories(root.resolve("processed"));
    rejected = Files.createDirectories(root.resolve("rejected"));
  }

  @Override
  public List<String> incoming() throws IOException {
    try (var files = Files.list(input)) {
      return files
          .filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS))
          .map(f -> f.getFileName().toString())
          .filter(name -> name.endsWith(".csv"))
          .sorted()
          .toList();
    }
  }

  @Override
  public long size(String name) throws IOException {
    return Files.size(input.resolve(name));
  }

  @Override
  public byte[] read(String name) throws IOException {
    return Files.readAllBytes(input.resolve(name));
  }

  @Override
  public void moveToProcessed(String name, UUID id) throws IOException {
    move(name, processed, id);
  }

  @Override
  public void moveToRejected(String name, UUID id) throws IOException {
    move(name, rejected, id);
  }

  private void move(String name, Path target, UUID id) throws IOException {
    Files.move(
        input.resolve(name), target.resolve(id + "-" + name), StandardCopyOption.REPLACE_EXISTING);
  }
}
