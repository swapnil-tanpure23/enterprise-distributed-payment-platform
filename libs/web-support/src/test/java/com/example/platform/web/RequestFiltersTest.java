package com.example.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.kernel.CorrelationId;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestFiltersTest {

  private final MockHttpServletRequest request = new MockHttpServletRequest();
  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final MockFilterChain chain = new MockFilterChain();

  @Test
  void wellFormedCorrelationIdIsKept() throws Exception {
    request.addHeader(CorrelationId.HEADER, "corr-123");

    new CorrelationIdFilter().doFilter(request, response, chain);

    assertThat(response.getHeader(CorrelationId.HEADER)).isEqualTo("corr-123");
    assertThat(CorrelationId.current()).as("cleared after the request").isNull();
  }

  @Test
  void correlationIdThatCouldForgeALogLineIsReplaced() throws Exception {
    request.addHeader(CorrelationId.HEADER, "x\nERROR forged");

    new CorrelationIdFilter().doFilter(request, response, chain);

    assertThat(response.getHeader(CorrelationId.HEADER)).matches("[0-9a-f-]{36}");
  }

  @Test
  void oversizedBodyIsRejected() throws Exception {
    request.setContent(new byte[11]);

    sizeFilter().doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(chain.getRequest()).as("never reaches the application").isNull();
  }

  @Test
  void chunkedBodyWithinTheLimitArrivesIntact() throws Exception {
    sizeFilter().doFilter(chunked(new byte[] {1, 2, 3}), response, chain);

    assertThat(chain.getRequest().getInputStream().readAllBytes()).containsExactly(1, 2, 3);
  }

  @Test
  void oversizedChunkedBodyIsRejected() throws Exception {
    sizeFilter().doFilter(chunked(new byte[11]), response, chain);

    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(chain.getRequest()).isNull();
  }

  /** Like a chunked request: there is a body, but its length is not declared. */
  private static MockHttpServletRequest chunked(byte[] body) {
    var request =
        new MockHttpServletRequest() {
          @Override
          public long getContentLengthLong() {
            return -1;
          }
        };
    request.setContent(body);
    return request;
  }

  private static RequestSizeLimitFilter sizeFilter() {
    return new RequestSizeLimitFilter(10, new ProblemWriter(new ObjectMapper()));
  }
}
