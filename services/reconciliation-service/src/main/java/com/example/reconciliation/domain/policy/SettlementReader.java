package com.example.reconciliation.domain.policy;

import com.example.platform.kernel.CurrencyCode;
import com.example.reconciliation.domain.model.SettlementRow;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.regex.Pattern;

/**
 * Reads a settlement file line by line. The provider simulator's README describes the format.
 *
 * <p>A problem with one row concerns that row only. The file is rejected if it may be incomplete or
 * is not what it seems, because we also draw conclusions from what a file does not contain.
 */
public final class SettlementReader {

  /**
   * One line between the header and the end. Exactly one of the two is null.
   *
   * @param error why the line is not a valid row
   */
  public record Line(int number, SettlementRow row, String error) {}

  private static final class InvalidRowException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    InvalidRowException(String message) {
      super(message);
    }
  }

  private static final String COLUMNS =
      "row_reference,provider_reference,operation_id,status,amount_minor,currency,occurred_at";
  private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9_.:-]{1,160}");
  private static final Pattern NUMBER = Pattern.compile("[0-9]{1,15}");

  private final BufferedReader reader;
  private final Instant from;
  private final Instant to;
  private int number;
  private int rows;

  public SettlementReader(byte[] file, String provider) {
    // Unlike the decoder that readers get by default, this one does not hide damaged text.
    reader =
        new BufferedReader(
            new InputStreamReader(
                new ByteArrayInputStream(file), StandardCharsets.UTF_8.newDecoder()));
    String[] header = fields(line());
    if (header.length != 5 || !header[0].equals("settlement") || !header[1].equals("1")) {
      throw new FileRejectedException("The first line is not the header of a settlement file.");
    }
    if (!header[2].equals(provider)) {
      throw new FileRejectedException("The file is from another provider.");
    }
    try {
      from = instant(header[3]);
      to = instant(header[4]);
    } catch (InvalidRowException e) {
      throw new FileRejectedException("The period is not valid.");
    }
    if (!from.isBefore(to)) {
      throw new FileRejectedException("The period ends before it begins.");
    }
    if (!COLUMNS.equals(line())) {
      throw new FileRejectedException("The second line does not name the expected columns.");
    }
  }

  public Instant from() {
    return from;
  }

  /** Exclusive. */
  public Instant to() {
    return to;
  }

  /** The next row, or null after the last one, once the file has proven to be complete. */
  public Line next() {
    String text = line();
    if (text == null) {
      throw new FileRejectedException("The end line is missing. The file may be incomplete.");
    }
    if (text.startsWith("end,")) {
      if (!text.equals("end," + rows)) {
        throw new FileRejectedException("The end line does not state the number of rows.");
      }
      if (line() != null) {
        throw new FileRejectedException("There is more after the end line.");
      }
      return null;
    }
    rows++;
    try {
      return new Line(number, row(fields(text)), null);
    } catch (InvalidRowException e) {
      return new Line(number, null, e.getMessage());
    }
  }

  private SettlementRow row(String[] f) {
    if (f.length != 7) {
      throw new InvalidRowException("wrong number of fields");
    }
    Instant occurredAt = instant(f[6]);
    if (occurredAt.isBefore(from) || !occurredAt.isBefore(to)) {
      throw new InvalidRowException("occurred_at is outside the period of the file");
    }
    if (!NUMBER.matcher(f[4]).matches() || Long.parseLong(f[4]) == 0) {
      throw new InvalidRowException("amount_minor is not a positive whole number");
    }
    return new SettlementRow(
        reference("row_reference", f[0]),
        reference("provider_reference", f[1]),
        f[2].isEmpty() ? null : reference("operation_id", f[2]),
        status(f[3]),
        Long.parseLong(f[4]),
        CurrencyCode.parse(f[5]).orElseThrow(() -> new InvalidRowException("unknown currency")),
        occurredAt);
  }

  private static SettlementRow.Status status(String text) {
    return switch (text) {
      case "CAPTURED" -> SettlementRow.Status.CAPTURED;
      case "REFUNDED" -> SettlementRow.Status.REFUNDED;
      default -> throw new InvalidRowException("unknown status");
    };
  }

  private static String reference(String column, String text) {
    if (!REFERENCE.matcher(text).matches()) {
      throw new InvalidRowException(column + " is not valid");
    }
    return text;
  }

  private static Instant instant(String text) {
    try {
      return Instant.parse(text).truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
    } catch (DateTimeException e) {
      throw new InvalidRowException("occurred_at is not a time in ISO 8601 format");
    }
  }

  private static String[] fields(String line) {
    return line == null ? new String[0] : line.split(",", -1);
  }

  private String line() {
    try {
      number++;
      return reader.readLine();
    } catch (CharacterCodingException e) {
      throw new FileRejectedException("The file is not UTF-8 text.");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
