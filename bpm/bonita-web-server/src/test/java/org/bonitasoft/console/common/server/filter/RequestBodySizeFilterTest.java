/**
 * Copyright (C) 2026 Bonitasoft S.A.
 * Bonitasoft, 32 rue Gustave Eiffel - 38000 Grenoble
 * This library is free software; you can redistribute it and/or modify it under the terms
 * of the GNU Lesser General Public License as published by the Free Software Foundation
 * version 2.1 of the License.
 * This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, write to the Free Software Foundation, Inc., 51 Franklin Street, Fifth
 * Floor, Boston, MA 02110-1301, USA.
 **/
package org.bonitasoft.console.common.server.filter;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.http.HttpServletRequest;

import org.apache.commons.io.IOUtils;
import org.bonitasoft.console.common.server.preferences.properties.SecurityProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestBodySizeFilterTest {

    private static final int MAX_BODY_SIZE = 10;

    private static final int MAX_FORM_SIZE = 5;

    private static final String BODY_AT_THE_LIMIT = "0123456789";

    private static final String BODY_OVER_THE_LIMIT = BODY_AT_THE_LIMIT + "0";

    private static final String FORM = "application/x-www-form-urlencoded";

    private long maxFormSize = MAX_FORM_SIZE;

    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private final RequestBodySizeFilter filter = new RequestBodySizeFilter() {

        @Override
        protected SecurityProperties getSecurityProperties() {
            return new SecurityProperties() {

                @Override
                public long getRequestBodyMaxSize() {
                    return MAX_BODY_SIZE;
                }

                @Override
                public long getRequestFormMaxSize() {
                    return maxFormSize;
                }
            };
        }
    };

    @BeforeEach
    void initFilter() throws Exception {
        filter.init(new MockFilterConfig());
    }

    @Test
    void doFilter_should_refuse_a_request_announcing_a_body_over_the_limit_whatever_its_content_type()
            throws Exception {
        for (String contentType : new String[] { "application/json", "application/x-www-form-urlencoded",
                "text/plain", null }) {
            MockHttpServletResponse refusal = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request("/API", contentType, BODY_OVER_THE_LIMIT), refusal, chain);

            assertThat(refusal.getStatus()).as("status for the content type %s", contentType).isEqualTo(413);
            assertThat(chain.getRequest()).as("request given to the next filters for %s", contentType).isNull();
        }
    }

    @Test
    void doFilter_should_refuse_a_form_over_the_limit_of_the_forms() throws Exception {
        for (String contentType : new String[] { "application/x-www-form-urlencoded",
                "Application/X-WWW-Form-Urlencoded; charset=UTF-8" }) {
            MockHttpServletResponse refusal = new MockHttpServletResponse();

            filter.doFilter(request("/loginservice", contentType, "a=1234"), refusal, new MockFilterChain());

            assertThat(refusal.getStatus()).as("status for the content type %s", contentType).isEqualTo(413);
        }
    }

    @Test
    void doFilter_should_let_a_form_at_the_limit_of_the_forms_go_through() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request("/loginservice", "application/x-www-form-urlencoded", "a=123"), response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void doFilter_should_let_a_body_at_the_limit_go_through_unchanged() throws Exception {
        StringBuilder readBody = new StringBuilder();

        filter.doFilter(request("/API", "application/json", BODY_AT_THE_LIMIT), response,
                (req, res) -> readBody.append(IOUtils.toString(req.getInputStream(), UTF_8)));

        assertThat(readBody).hasToString(BODY_AT_THE_LIMIT);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void doFilter_should_let_a_body_of_unknown_size_at_the_limit_go_through_unchanged() throws Exception {
        StringBuilder readBody = new StringBuilder();

        filter.doFilter(requestOfUnknownSize("application/json", BODY_AT_THE_LIMIT), response,
                (req, res) -> readBody.append(IOUtils.toString(req.getInputStream(), UTF_8)));

        assertThat(readBody).hasToString(BODY_AT_THE_LIMIT);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void doFilter_should_answer_413_when_the_parameters_of_a_form_of_unknown_size_exceed_the_limit() throws Exception {
        List<Consumer<ServletRequest>> readings = List.of(req -> req.getParameter("a"),
                req -> req.getParameterValues("a"), ServletRequest::getParameterNames, ServletRequest::getParameterMap);
        for (Consumer<ServletRequest> reading : readings) {
            MockHttpServletResponse refusal = new MockHttpServletResponse();

            filter.doFilter(requestOfUnknownSize(FORM, "a=1234"), refusal, (req, res) -> reading.accept(req));

            assertThat(refusal.getStatus()).as("reading %s", readings.indexOf(reading)).isEqualTo(413);
        }
    }

    @Test
    void doFilter_should_give_the_parameters_of_the_url_then_the_ones_of_a_form_of_unknown_size() throws Exception {
        MockHttpServletRequest request = requestOfUnknownSize(FORM, "a=2&b=x+y%26z&a=3&c&=d&e=%zz");
        // MockHttpServletRequest does not read the body: these are the parameters of the URL
        request.addParameter("a", "1");
        request.addParameter("url", "u");

        ServletRequest limitedRequest = filterForm(request);

        assertThat(limitedRequest.getParameterMap()).containsOnlyKeys("a", "url", "b", "c");
        assertThat(Collections.list(limitedRequest.getParameterNames())).containsExactly("a", "url", "b", "c");
        assertThat(limitedRequest.getParameterValues("a")).containsExactly("1", "2", "3");
        assertThat(limitedRequest.getParameter("a")).isEqualTo("1");
        assertThat(limitedRequest.getParameter("b")).isEqualTo("x y&z");
        assertThat(limitedRequest.getParameter("c")).isEmpty();
        assertThat(limitedRequest.getParameter("unknown")).isNull();
        assertThat(limitedRequest.getParameterValues("unknown")).isNull();
    }

    @Test
    void doFilter_should_decode_a_form_of_unknown_size_with_the_encoding_set_by_the_servlet() throws Exception {
        ServletRequest limitedRequest = filterForm(requestOfUnknownSize(FORM, "a=%C3%A9"));

        limitedRequest.setCharacterEncoding("UTF-8");

        assertThat(limitedRequest.getParameter("a")).isEqualTo("\u00e9");
    }

    @Test
    void doFilter_should_decode_a_form_of_unknown_size_in_latin1_without_a_valid_encoding() throws Exception {
        for (String contentType : new String[] { FORM, FORM + "; charset=unknown" }) {
            ServletRequest limitedRequest = filterForm(requestOfUnknownSize(contentType, "a=%E9"));

            assertThat(limitedRequest.getParameter("a")).as(contentType).isEqualTo("\u00e9");
        }
    }

    @Test
    void doFilter_should_ignore_the_parameters_of_a_form_of_unknown_size_over_the_maximum_number() throws Exception {
        String body = IntStream.range(0, 10_001).mapToObj(i -> "p" + i).collect(Collectors.joining("&"));

        ServletRequest limitedRequest = filterForm(requestOfUnknownSize(FORM, body));

        assertThat(limitedRequest.getParameterMap()).hasSize(10_000).containsKey("p9999").doesNotContainKey("p10000");
    }

    @Test
    void doFilter_should_keep_the_body_of_a_form_of_unknown_size_for_a_servlet_that_reads_it() throws Exception {
        ServletRequest limitedRequest = filterForm(requestOfUnknownSize(FORM, "a=1"));

        assertThat(IOUtils.toString(limitedRequest.getInputStream(), UTF_8)).isEqualTo("a=1");
        assertThat(limitedRequest.getParameterMap()).isEmpty();
    }

    @Test
    void doFilter_should_answer_413_when_the_copy_of_the_body_exceeds_the_limit() throws Exception {
        // same reading as RestAPIAuthorizationFilter, which wraps the exceptions
        FilterChain chain = (req, res) -> {
            try {
                new MultiReadHttpServletRequest((HttpServletRequest) req).getInputStream();
            } catch (IOException e) {
                throw new ServletException(e);
            }
        };

        filter.doFilter(requestOfUnknownSize("application/json", BODY_OVER_THE_LIMIT), response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void doFilter_should_answer_413_when_the_reader_exceeds_the_limit() throws Exception {
        filter.doFilter(requestOfUnknownSize("application/json", BODY_OVER_THE_LIMIT), response,
                (req, res) -> IOUtils.toString(req.getReader()));

        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void doFilter_should_answer_413_when_the_body_is_read_byte_by_byte() throws Exception {
        filter.doFilter(requestOfUnknownSize("application/json", BODY_OVER_THE_LIMIT), response, (req, res) -> {
            while (req.getInputStream().read() != -1) {
                // reads the whole body
            }
        });

        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void doFilter_should_never_give_a_truncated_body_when_the_first_read_error_is_hidden() throws Exception {
        filter.doFilter(requestOfUnknownSize("application/pdf", BODY_OVER_THE_LIMIT), response, (req, res) -> {
            // as in the REST API: a first reader hides the error, then a REST API extension reads the body
            ServletRequest bodyCopy = new MultiReadHttpServletRequest((HttpServletRequest) req);
            assertThatThrownBy(bodyCopy::getInputStream).isInstanceOf(IOException.class);

            assertThatThrownBy(bodyCopy::getInputStream).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> req.getInputStream().read()).isInstanceOf(IOException.class);
        });

        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void doFilter_should_replace_the_response_of_a_servlet_hiding_the_read_error() throws Exception {
        filter.doFilter(requestOfUnknownSize("application/json", BODY_OVER_THE_LIMIT), response, (req, res) -> {
            try {
                IOUtils.toByteArray(req.getInputStream());
            } catch (IOException e) {
                res.getWriter().write("unexpected error");
            }
        });

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void doFilter_should_keep_a_response_already_sent_when_the_limit_is_exceeded() throws Exception {
        filter.doFilter(requestOfUnknownSize("application/json", BODY_OVER_THE_LIMIT), response, (req, res) -> {
            try {
                IOUtils.toByteArray(req.getInputStream());
            } catch (IOException e) {
                res.flushBuffer();
            }
        });

        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void doFilter_should_propagate_the_exceptions_that_do_not_come_from_the_limit() {
        ServletException exception = new ServletException("not related to the size");

        assertThatThrownBy(() -> filter.doFilter(request("/API", "application/json", BODY_AT_THE_LIMIT), response,
                (req, res) -> {
                    throw exception;
                })).isSameAs(exception);
    }

    @Test
    void doFilter_should_not_limit_a_multipart_body() throws Exception {
        MockHttpServletRequest request = request("/portal", "multipart/form-data; boundary=x", BODY_OVER_THE_LIMIT);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isSameAs(request);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void doFilter_should_limit_a_multipart_body_that_is_not_in_a_post_request() throws Exception {
        MockHttpServletRequest request = request("/API", "multipart/form-data; boundary=x", BODY_OVER_THE_LIMIT);
        request.setMethod("PUT");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void doFilter_should_not_limit_the_engine_http_api() throws Exception {
        MockHttpServletRequest request = request("/serverAPI", "application/x-www-form-urlencoded",
                BODY_OVER_THE_LIMIT);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isSameAs(request);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void doFilter_should_limit_a_request_naming_the_engine_http_api_in_a_path_served_by_another_servlet()
            throws Exception {
        MockHttpServletRequest request = request("/loginservice", "application/x-www-form-urlencoded",
                BODY_OVER_THE_LIMIT);
        request.setRequestURI("/bonita/serverAPI/../loginservice");

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(413);
    }

    /** @return the request given to the next filters, with a limit that the form does not exceed */
    private ServletRequest filterForm(MockHttpServletRequest request) throws Exception {
        maxFormSize = 100_000;
        initFilter();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return chain.getRequest();
    }

    private static MockHttpServletRequest request(String servletPath, String contentType, String body) {
        return fill(new MockHttpServletRequest(), servletPath, contentType, body);
    }

    /** A request with a chunked body: it does not announce its size */
    private static MockHttpServletRequest requestOfUnknownSize(String contentType, String body) {
        return fill(new MockHttpServletRequest() {

            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public long getContentLengthLong() {
                return -1;
            }
        }, "/API", contentType, body);
    }

    private static MockHttpServletRequest fill(MockHttpServletRequest request, String servletPath, String contentType,
            String body) {
        request.setMethod("POST");
        request.setServletPath(servletPath);
        request.setContentType(contentType);
        request.setContent(body.getBytes(UTF_8));
        return request;
    }
}
