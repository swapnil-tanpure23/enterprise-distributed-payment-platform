package com.example.reconciliation.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.platform.kernel.CurrencyCode;
import com.example.reconciliation.domain.model.SettlementRow;
import com.example.reconciliation.domain.model.SettlementRow.Status;
import com.example.reconciliation.domain.policy.SettlementReader.Line;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SettlementReaderTest {

  private static final String HEADER =
      "settlement,1,simulator,2026-12-27T00:00:00Z,2026-12-28T00:00:00Z\n";
  private static final String COLUMNS =
      "row_reference,provider_reference,operation_id,status,amount_minor,currency,occurred_at\n";
  private static final String ROW = "stl_1,sim_1,op-1,CAPTURED,12550,INR,2026-12-27T10:15:30Z";

  @Test
  void readsRowsAndPeriod() {
    var reader = reader(HEADER + COLUMNS + ROW + "\n" + ROW.replace("op-1", "") + "\nend,2\n");

    assertThat(reader.from()).isEqualTo("2026-12-27T00:00:00Z");
    assertThat(reader.to()).isEqualTo("2026-12-28T00:00:00Z");
    assertThat(reader.next()).isEqualTo(new Line(3, row("op-1"), null));
    assertThat(reader.next()).isEqualTo(new Line(4, row(null), null));
    assertThat(reader.next()).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"end,0", "end,0\n", "end,0\r\n"})
  void quietDayAndAnyLineEndAreFine(String end) {
    assertThat(readAll(HEADER.replace("\n", "\r\n") + COLUMNS + end)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "stl_1,sim_1|stl_1;sim_1|wrong number of fields",
        "stl_1|=cmd()|row_reference is not valid",
        "sim_1||provider_reference is not valid",
        "op-1|op 1|operation_id is not valid",
        "CAPTURED|captured|unknown status",
        "CAPTURED|DECLINED|unknown status",
        "12550|0|amount_minor is not a positive whole number",
        "12550|-5|amount_minor is not a positive whole number",
        "12550|125.50|amount_minor is not a positive whole number",
        "12550|9999999999999999|amount_minor is not a positive whole number",
        "INR|XXX|unknown currency",
        "2026-12-27T10|2026-12-28T10|occurred_at is outside the period of the file",
        "2026-12-27T10|2026-12-26T23|occurred_at is outside the period of the file",
        "T10:15:30Z||occurred_at is not a time in ISO 8601 format",
      })
  void badRowIsReportedAndTheOthersAreStillRead(String good, String bad, String error) {
    String broken = ROW.replace(good, bad == null ? "" : bad);
    assertThat(broken).isNotEqualTo(ROW);

    List<Line> lines = readAll(HEADER + COLUMNS + broken + "\n" + ROW + "\nend,2");

    assertThat(lines).containsExactly(new Line(3, null, error), new Line(4, row("op-1"), null));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "settlement,1|settlement,2|not the header",
        "settlement,1|{|not the header",
        "simulator|other|another provider",
        "2026-12-28T00:00:00Z|2026-12-27T00:00:00Z|ends before it begins",
        "2026-12-28T00:00:00Z|tomorrow|period is not valid",
        "amount_minor|amount|expected columns",
        "end,1|end,2|number of rows",
        "end,1|end,1x|number of rows",
        "end,1||may be incomplete",
        "end,1|stl_2,sim_2|may be incomplete",
        "end,1|end,1#stl_9|after the end line",
      })
  void doubtfulFileIsRejected(String good, String bad, String message) {
    String file = HEADER + COLUMNS + ROW + "\nend,1";
    String broken = file.replace(good, bad == null ? "" : bad.replace('#', '\n'));

    assertThatThrownBy(() -> readAll(broken))
        .isInstanceOf(FileRejectedException.class)
        .hasMessageContaining(message);
  }

  @Test
  void everyTruncationIsNoticed() {
    String file = HEADER + COLUMNS + ROW + "\n" + ROW + "\nend,12\n";
    for (int length = 0; length < file.length() - 1; length++) {
      String cut = file.substring(0, length);
      assertThatThrownBy(() -> readAll(cut)).isInstanceOf(FileRejectedException.class);
    }
  }

  @Test
  void damagedTextIsRejected() {
    byte[] file = (HEADER + COLUMNS + ROW + "\nend,1").getBytes(StandardCharsets.UTF_8);
    file[file.length - 20] = (byte) 0xFF;

    assertThatThrownBy(() -> readAll(new SettlementReader(file, "simulator")))
        .isInstanceOf(FileRejectedException.class)
        .hasMessageContaining("UTF-8");
  }

  private static SettlementRow row(String ourReference) {
    return new SettlementRow(
        "stl_1",
        "sim_1",
        ourReference,
        Status.CAPTURED,
        12_550,
        CurrencyCode.INR,
        Instant.parse("2026-12-27T10:15:30Z"));
  }

  private static SettlementReader reader(String file) {
    return new SettlementReader(file.getBytes(StandardCharsets.UTF_8), "simulator");
  }

  private static List<Line> readAll(String file) {
    return readAll(reader(file));
  }

  private static List<Line> readAll(SettlementReader reader) {
    List<Line> lines = new ArrayList<>();
    for (Line line = reader.next(); line != null; line = reader.next()) {
      lines.add(line);
    }
    return lines;
  }
}
