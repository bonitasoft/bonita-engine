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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringTokenizer;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ReadListener;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.fileupload.servlet.ServletFileUpload;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.bonitasoft.console.common.server.preferences.properties.PropertiesFactory;
import org.bonitasoft.console.common.server.preferences.properties.SecurityProperties;

/**
 * Refuses, with a 413 status, the requests with a body over the size set by
 * {@link SecurityProperties#REQUEST_BODY_MAX_SIZE}, or by {@link SecurityProperties#REQUEST_FORM_MAX_SIZE} for a form.
 * <p>
 * It must be mapped before every filter that reads the body or a parameter of the request. A body that announces its
 * size is refused before it is read. Otherwise (chunked body), the reading stops at the maximum size.
 * <p>
 * Two kinds of requests are not limited:
 * <ul>
 * <li>multipart POST requests: the upload servlets write the files to disk, and the REST API extensions may receive
 * files. A servlet or a filter that reads the body in memory must refuse them itself</li>
 * <li>the engine HTTP API, which requires an authentication by the container, and receives serialized parameters</li>
 * </ul>
 * The container would read the parameters of a chunked form without using the stream of this filter, with only the
 * maxPostSize attribute of the Tomcat connector as a limit: see {@link ChunkedFormRequest}.
 */
@Slf4j
public class RequestBodySizeFilter implements Filter {

    private static final String ENGINE_HTTP_API_SERVLET_PATH = "/serverAPI";

    private static final String FORM_CONTENT_TYPE = "application/x-www-form-urlencoded";

    private long maxBodySize;

    private long maxFormSize;

    @Override
    public void init(FilterConfig filterConfig) {
        final SecurityProperties securityProperties = getSecurityProperties();
        maxBodySize = securityProperties.getRequestBodyMaxSize();
        maxFormSize = securityProperties.getRequestFormMaxSize();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        final HttpServletRequest httpRequest = (HttpServletRequest) request;
        final HttpServletResponse httpResponse = (HttpServletResponse) response;
        if (!isLimited(httpRequest)) {
            chain.doFilter(request, response);
            return;
        }
        final long maxSize = isForm(httpRequest) ? maxFormSize : maxBodySize;
        if (httpRequest.getContentLengthLong() > maxSize) {
            refuse(httpRequest, httpResponse, maxSize);
            return;
        }
        final SizeLimitedRequest limitedRequest = isChunkedForm(httpRequest)
                ? new ChunkedFormRequest(httpRequest, maxSize)
                : new SizeLimitedRequest(httpRequest, maxSize);
        try {
            chain.doFilter(limitedRequest, response);
        } catch (IOException | ServletException | RuntimeException e) {
            // the next filters and the servlets wrap the exception of the stream in various ways: rely on the request
            if (!limitedRequest.limitExceeded || response.isCommitted()) {
                throw e;
            }
        }
        if (limitedRequest.limitExceeded && !response.isCommitted()) {
            refuse(httpRequest, httpResponse, maxSize);
        }
    }

    private static boolean isLimited(HttpServletRequest request) {
        // the servlet path is the one the container used to choose the servlet, unlike the requested URL
        return !ENGINE_HTTP_API_SERVLET_PATH.equals(request.getServletPath())
                && !ServletFileUpload.isMultipartContent(request);
    }

    private static boolean isForm(HttpServletRequest request) {
        return StringUtils.startsWithIgnoreCase(request.getContentType(), FORM_CONTENT_TYPE);
    }

    private static boolean isChunkedForm(HttpServletRequest request) {
        // the container only reads the parameters in the body of a POST request
        return isForm(request) && "POST".equals(request.getMethod()) && request.getContentLengthLong() < 0;
    }

    private static void refuse(HttpServletRequest request, HttpServletResponse response, long maxSize)
            throws IOException {
        log.warn("Request [{} {}] refused: its body is over the maximum size of {} bytes (see the property {})",
                request.getMethod(), request.getRequestURI(), maxSize, isForm(request)
                        ? SecurityProperties.REQUEST_FORM_MAX_SIZE
                        : SecurityProperties.REQUEST_BODY_MAX_SIZE);
        response.resetBuffer();
        response.setContentLength(0);
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.flushBuffer();
    }

    protected SecurityProperties getSecurityProperties() {
        return PropertiesFactory.getSecurityProperties();
    }

    private static class SizeLimitedRequest extends HttpServletRequestWrapper {

        private final long maxBodySize;
        private ServletInputStream inputStream;
        private BufferedReader reader;
        private boolean limitExceeded;

        SizeLimitedRequest(HttpServletRequest request, long maxBodySize) {
            super(request);
            this.maxBodySize = maxBodySize;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (inputStream == null) {
                inputStream = new SizeLimitedInputStream(super.getInputStream());
            }
            return inputStream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (reader == null) {
                final String encoding = getCharacterEncoding();
                // same default encoding as the servlet specification
                reader = new BufferedReader(new InputStreamReader(getInputStream(),
                        encoding != null ? encoding : StandardCharsets.ISO_8859_1.name()));
            }
            return reader;
        }

        boolean isInputStreamUsed() {
            return inputStream != null;
        }

        private class SizeLimitedInputStream extends ServletInputStream {

            private final ServletInputStream input;
            private long readBytes;

            SizeLimitedInputStream(ServletInputStream input) {
                this.input = input;
            }

            @Override
            public int read() throws IOException {
                // once the limit is exceeded, every read fails: the rest of the body must not look like a complete one
                checkSize(0);
                final int nextByte = input.read();
                if (nextByte != -1) {
                    checkSize(1);
                }
                return nextByte;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                checkSize(0);
                final int numberOfBytesRead = input.read(b, off, len);
                if (numberOfBytesRead > 0) {
                    checkSize(numberOfBytesRead);
                }
                return numberOfBytesRead;
            }

            private void checkSize(int numberOfBytesRead) throws IOException {
                readBytes += numberOfBytesRead;
                if (readBytes > maxBodySize) {
                    limitExceeded = true;
                    throw new IOException("The body of the request is over the maximum size of " + maxBodySize
                            + " bytes");
                }
            }

            @Override
            public int available() throws IOException {
                return input.available();
            }

            @Override
            public void close() throws IOException {
                input.close();
            }

            @Override
            public boolean isFinished() {
                return input.isFinished();
            }

            @Override
            public boolean isReady() {
                return input.isReady();
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                input.setReadListener(readListener);
            }
        }
    }

    /**
     * A form that does not announce its size. Its parameters are read here from the limited stream, with the same rules
     * as Tomcat: the parameters of the URL come first, and the malformed or too numerous ones are ignored. Only the
     * parameters of the body are counted here, while Tomcat also counts the ones of the URL.
     */
    private static class ChunkedFormRequest extends SizeLimitedRequest {

        /** same value as the default maxParameterCount attribute of the Tomcat 9 connector */
        private static final int MAX_PARAMETER_COUNT = 10_000;

        private Map<String, String[]> parameters;

        ChunkedFormRequest(HttpServletRequest request, long maxBodySize) {
            super(request, maxBodySize);
        }

        @Override
        public String getParameter(String name) {
            final String[] values = getParameterValues(name);
            return values == null ? null : values[0];
        }

        @Override
        public String[] getParameterValues(String name) {
            return getParameterMap().get(name);
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return Collections.enumeration(getParameterMap().keySet());
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            if (parameters == null) {
                // once the stream is used, the container only returns the parameters of the URL
                parameters = isInputStreamUsed() ? super.getParameterMap() : readParameters();
            }
            return parameters;
        }

        private Map<String, String[]> readParameters() {
            final Charset charset = getCharset();
            final String form;
            try {
                form = new String(IOUtils.toByteArray(getInputStream()), charset);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            final Map<String, List<String>> values = new LinkedHashMap<>();
            super.getParameterMap().forEach((name, urlValues) -> values.put(name, new ArrayList<>(List.of(urlValues))));
            final StringTokenizer formParameters = new StringTokenizer(form, "&");
            for (int i = 0; i < MAX_PARAMETER_COUNT && formParameters.hasMoreTokens(); i++) {
                final String parameter = formParameters.nextToken();
                try {
                    final String name = URLDecoder.decode(StringUtils.substringBefore(parameter, "="), charset);
                    final String value = URLDecoder.decode(StringUtils.substringAfter(parameter, "="), charset);
                    if (!name.isEmpty()) {
                        values.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
                    }
                } catch (IllegalArgumentException e) {
                    log.debug("A malformed parameter of the form is ignored", e);
                }
            }
            final Map<String, String[]> result = new LinkedHashMap<>();
            values.forEach((name, allValues) -> result.put(name, allValues.toArray(new String[0])));
            return Collections.unmodifiableMap(result);
        }

        private Charset getCharset() {
            try {
                return Charset.forName(getCharacterEncoding());
            } catch (IllegalArgumentException e) {
                // no encoding, or an unknown one: same default encoding as the servlet specification
                return StandardCharsets.ISO_8859_1;
            }
        }
    }
}
