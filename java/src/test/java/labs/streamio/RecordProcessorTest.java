package labs.streamio;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class RecordProcessorTest {

  private RecordProcessor.Result read(String text, int max) throws IOException {
    return RecordProcessor.process(
        new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), max, () -> false);
  }

  private RecordProcessor.Result read(byte[] bytes, int max) throws IOException {
    return RecordProcessor.process(new ByteArrayInputStream(bytes), max, () -> false);
  }

  // ---- Worked examples and framing ----

  @Test
  void workedExample() throws Exception {
    assertEquals(new RecordProcessor.Result(3, 10), read("12\n-5\r\n+3", 4));
  }

  @Test
  void emptyStreamAndTrailingNewline() throws Exception {
    assertEquals(new RecordProcessor.Result(0, 0), read("", 4));
    assertEquals(new RecordProcessor.Result(1, 7), read("7\n", 4));
    assertEquals(new RecordProcessor.Result(1, 0), read("0\n", 4));
    assertEquals(new RecordProcessor.Result(1, 0), read("0", 4));
  }

  @Test
  void crlfHandling() throws Exception {
    assertEquals(new RecordProcessor.Result(2, 3), read("1\r\n2\r\n", 4));
    assertEquals(new RecordProcessor.Result(3, 6), read("1\r\n2\n3\r\n", 4));
    // A lone CR at EOF stays in the record buffer but is stripped before validation.
    assertEquals(new RecordProcessor.Result(1, 1), read("1\r", 4));
    // Only one trailing CR is stripped; a second one leaves an invalid record.
    assertThrows(IOException.class, () -> read("1\r\r\n", 4));
    // A lone CR is a record, not a terminator, and strips to an empty record.
    assertThrows(IOException.class, () -> read("\r\n", 4));
  }

  @Test
  void unterminatedFinalRecord() throws Exception {
    assertEquals(new RecordProcessor.Result(1, 42), read("42", 4));
    assertEquals(new RecordProcessor.Result(2, 3), read("1\n2", 4));
  }

  @Test
  void byteLimitBoundaries() throws Exception {
    // Exactly maxBytes bytes followed by LF is admitted; one more byte is not.
    assertEquals(new RecordProcessor.Result(1, 123), read("123\n", 3));
    assertThrows(IOException.class, () -> read("1234\n", 3));
    // The optional CR counts toward the limit (page: limit excludes LF, includes CR).
    assertEquals(new RecordProcessor.Result(1, 12), read("12\r\n", 3));
    assertThrows(IOException.class, () -> read("123\r\n", 3));
    // A maxBytes-sized final record without a newline is admitted at EOF.
    assertEquals(new RecordProcessor.Result(1, 123), read("123", 3));
    assertThrows(IOException.class, () -> read("1234", 3));
    // maxBytes = 1: single-digit records pass, two-digit records fail.
    assertEquals(new RecordProcessor.Result(2, 3), read("1\n2\n", 1));
    assertEquals(new RecordProcessor.Result(1, 1), read("1\n", 1));
    assertThrows(IOException.class, () -> read("12\n", 1));
  }

  @Test
  void nonPositiveMaxBytesRejected() {
    assertThrows(IllegalArgumentException.class, () -> read("1\n", 0));
    assertThrows(IllegalArgumentException.class, () -> read("1\n", -1));
    assertThrows(IllegalArgumentException.class, () -> read("", Integer.MIN_VALUE));
  }

  @Test
  void emptyRecordRejected() {
    assertThrows(IOException.class, () -> read("\n", 4));
    assertThrows(IOException.class, () -> read("1\n\n2", 4));
    assertThrows(IOException.class, () -> read("\n1", 4));
  }

  @Test
  void invalidSyntaxRejected() {
    for (String text :
        new String[] {" 4", "4 ", "\t1", "1\t", "+", "-", "1a", "a1", "1.5", "0x1", "1,2", "--1", "++1", "1\n 4", "4\n\n"})
      assertThrows(IOException.class, () -> read(text, 20));
    // Valid UTF-8 but not a decimal record.
    assertThrows(IOException.class, () -> read("\u00e9", 4));
    assertThrows(IOException.class, () -> read("1\n\u00e9\n2", 4));
  }

  @Test
  void invalidUtf8Rejected() throws Exception {
    assertThrows(IOException.class, () -> read(new byte[] {(byte) 0xff}, 4));
    assertThrows(IOException.class, () -> read(new byte[] {'1', '\n', (byte) 0xff, '2', '\n'}, 4));
    // Truncated two-byte sequence is malformed, not silently replaced.
    assertThrows(IOException.class, () -> read(new byte[] {(byte) 0xc3}, 4));
    assertThrows(
        IOException.class,
        () -> read(new byte[] {'1', '\n', (byte) 0xe2, (byte) 0x82}, 4));
    // A well-formed multi-byte UTF-8 sequence that is not a digit still fails syntax.
    assertThrows(IOException.class, () -> read(new byte[] {(byte) 0xe2, (byte) 0x82, (byte) 0xac}, 4));
  }

  @Test
  void valueOutOfRangeRejected() {
    assertThrows(IOException.class, () -> read("9223372036854775808\n", 20));
    assertThrows(IOException.class, () -> read("-9223372036854775809\n", 20));
    assertThrows(IOException.class, () -> read("9223372036854775808", 20));
    assertThrows(IOException.class, () -> read("1\n99999999999999999999999\n", 30));
  }

  @Test
  void sumOverflowRejected() {
    assertThrows(IOException.class, () -> read("9223372036854775807\n1", 20));
    assertThrows(IOException.class, () -> read("-9223372036854775808\n-1", 20));
    assertThrows(IOException.class, () -> read("9223372036854775807\n9223372036854775807", 20));
    // Intermediate overflow fails even though the mathematical total returns to range.
    assertThrows(IOException.class, () -> read("9223372036854775807\n1\n-1", 20));
  }

  @Test
  void validExtremesAndSigns() throws Exception {
    assertEquals(
        new RecordProcessor.Result(1, Long.MAX_VALUE), read("9223372036854775807", 20));
    assertEquals(
        new RecordProcessor.Result(1, Long.MIN_VALUE), read("-9223372036854775808", 20));
    assertEquals(new RecordProcessor.Result(1, 7), read("007", 4));
    assertEquals(new RecordProcessor.Result(1, 0), read("000", 4));
    assertEquals(new RecordProcessor.Result(1, 5), read("+5", 4));
    assertEquals(new RecordProcessor.Result(2, 0), read("+0\n-0", 4));
    assertEquals(new RecordProcessor.Result(3, 100), read("100\n-100\n100", 4));
  }

  @Test
  void cancellationBeforeAndDuringRead() throws Exception {
    // Already cancelled before the first read, even on an empty stream.
    assertThrows(
        IOException.class,
        () -> RecordProcessor.process(new ByteArrayInputStream(new byte[0]), 4, () -> true));
    // Cancellation flips once the first byte has been read: the next check must abort.
    AtomicInteger reads = new AtomicInteger();
    InputStream input =
        new ByteArrayInputStream("1\n2\n3\n".getBytes(StandardCharsets.UTF_8)) {
          @Override
          public synchronized int read() {
            reads.incrementAndGet();
            return super.read();
          }

          @Override
          public synchronized int read(byte[] bytes, int offset, int length) {
            reads.incrementAndGet();
            return super.read(bytes, offset, length);
          }
        };
    assertThrows(
        IOException.class,
        () ->
            RecordProcessor.process(
                input, 4, () -> reads.get() > 0));
    // A never-cancelled supplier completes valid input normally.
    assertEquals(
        new RecordProcessor.Result(2, 3), RecordProcessor.process(readStream("1\n2\n"), 4, () -> false));
  }

  private InputStream readStream(String text) {
    return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void chunkSizeDoesNotChangeSemantics() throws Exception {
    byte[] data = "1\r\n-2\n+3\n".getBytes(StandardCharsets.UTF_8);
    assertEquals(
        new RecordProcessor.Result(3, 2),
        RecordProcessor.process(chunked(data, 1), 4, () -> false));
    assertEquals(
        new RecordProcessor.Result(3, 2),
        RecordProcessor.process(chunked(data, 2), 4, () -> false));
    assertEquals(
        new RecordProcessor.Result(3, 2),
        RecordProcessor.process(chunked(data, data.length), 4, () -> false));
  }

  private InputStream chunked(byte[] data, int chunk) {
    return new ByteArrayInputStream(data) {
      @Override
      public synchronized int read(byte[] bytes, int offset, int length) {
        return super.read(bytes, offset, Math.min(length, chunk));
      }
    };
  }

  @Test
  void injectedReadErrorPropagates() {
    InputStream failing =
        new InputStream() {
          int i;

          @Override
          public int read() throws IOException {
            if (i++ < 2) return i == 1 ? '1' : '\n';
            throw new IOException("injected");
          }
        };
    assertThrows(IOException.class, () -> RecordProcessor.process(failing, 4, () -> false));
  }

  @Test
  void streamIsNeverClosed() throws Exception {
    AtomicBoolean closed = new AtomicBoolean();
    var success =
        new ByteArrayInputStream("1\n2\n".getBytes(StandardCharsets.UTF_8)) {
          @Override
          public synchronized void close() throws IOException {
            closed.set(true);
            super.close();
          }
        };
    assertEquals(new RecordProcessor.Result(2, 3), RecordProcessor.process(success, 4, () -> false));
    assertFalse(closed.get(), "processor must not close the caller's stream");

    AtomicBoolean closedOnFailure = new AtomicBoolean();
    var failure =
        new ByteArrayInputStream("1\noops\n".getBytes(StandardCharsets.UTF_8)) {
          @Override
          public synchronized void close() throws IOException {
            closedOnFailure.set(true);
            super.close();
          }
        };
    assertThrows(IOException.class, () -> RecordProcessor.process(failure, 4, () -> false));
    assertFalse(closedOnFailure.get(), "processor must not close the caller's stream on failure");
  }
}
