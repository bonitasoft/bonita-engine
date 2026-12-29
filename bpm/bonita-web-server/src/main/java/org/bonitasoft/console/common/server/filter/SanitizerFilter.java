/**
 * Copyright (C) 2024 Bonitasoft S.A.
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

import static java.lang.String.format;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

import javax.servlet.FilterChain;
import javax.servlet.ReadListener;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.bonitasoft.console.common.server.preferences.properties.PropertiesFactory;
import org.owasp.html.HtmlChangeListener;
import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;
import org.owasp.html.Sanitizers;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

/**
 * This class is used to filter malicious payload (e.g. XSS injection) by
 * neutralizing the injected code.
 *
 * @author Vincent Hemery
 */
@Slf4j
public class SanitizerFilter extends ExcludingPatternFilter {

    private static final HtmlPolicyBuilder CUSTOM_POLICY = new HtmlPolicyBuilder().allowElements("a", "pre")
            .allowStandardUrlProtocols()
            .allowAttributes("href").onElements("a").requireRelsOnLinks("noopener", "noreferrer", "nofollow");

    /**
     * Sanitizer to apply to values.
     */
    private static final PolicyFactory sanitizer = Sanitizers.BLOCKS.and(Sanitizers.FORMATTING).and(Sanitizers.STYLES)
            .and(Sanitizers.IMAGES).and(Sanitizers.TABLES).and(CUSTOM_POLICY.toFactory());

    /**
     * The HTTP methods concerned by this filter.
     */
    private static final String[] CONCERNED_METHODS = { "POST", "PUT", "PATCH" };

    /**
     * The URLs excluded from sanitization.
     * <p>
     * The process expression update endpoint carries Groovy script content in its JSON body, which HTML
     * sanitization silently truncates at the first tag-like construct (BPA-862): {@code List<Object> list = new
     * ArrayList<>();} gets persisted as {@code List}. The pattern is anchored so that no neighbouring endpoint is
     * relaxed, and is supplied as a code default (not an {@code excludePattern} init-parameter) because only the
     * default goes through {@link URLExcludePattern}'s {@code replace("bonita", <webappName>)} rewrite on a renamed
     * web application; an init-parameter is used verbatim and would stop matching. The {@code bonita} literal is
     * load-bearing for that reason: it must match the token {@link URLExcludePattern} replaces.
     */
    protected static final String SANITIZER_FILTER_EXCLUDED_PAGES_PATTERN = "^/(bonita/)?API/bpm/process/[0-9]+/expression/[0-9]+/?$";

    /**
     * The number of times a value is unescaped before it is sanitized. One pass removes one level of escaping.
     */
    protected static final int MAX_UNESCAPING_PASSES = 10;

    /**
     * Json object mapper
     */
    private final ObjectMapper mapper = new ObjectMapper();

    private final boolean isEnabled = PropertiesFactory.getSecurityProperties().isSanitizerProtectionEnabled();

    private final List<String> attributesExcluded = PropertiesFactory.getSecurityProperties()
            .getAttributeExcludedFromSanitizerProtection();

    private final HtmlChangeListener<Object> changeListener = new HtmlChangeListener<>() {

        @Override
        public void discardedTag(Object context, String elementName) {
            if (log.isDebugEnabled()) {
                log.debug(format("Tag '%s' has been discarded", elementName));
            }
        }

        @Override
        public void discardedAttributes(Object context, String elementName, String... attributeNames) {
            if (log.isDebugEnabled()) {
                log.debug(format("Tag '%s' has been cleaned from the following attributes: %s", elementName,
                        String.join(", ", attributeNames)));
            }
        }
    };

    @Override
    public void destroy() {
    }

    @Override
    public String getDefaultExcludedPages() {
        return SANITIZER_FILTER_EXCLUDED_PAGES_PATTERN;
    }

    @Override
    public void proceedWithFiltering(ServletRequest request, ServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        final HttpServletRequest req = (HttpServletRequest) request;
        var method = req.getMethod();
        if (!isSanitizerEnabled() || method == null
                || Stream.of(CONCERNED_METHODS).noneMatch(method::equalsIgnoreCase)) {
            // no body to sanitize, just skip this filter
            chain.doFilter(req, response);
            return;
        }
        // get body of request as Json
        var body = getJsonBody(req);
        if (body == null) {
            // request has no body
            chain.doFilter(req, response);
            return;
        }
        // sanitize body
        final var sanitized = sanitize(body);
        if (sanitized.isPresent()) {
            // Request-scoped counterpart of the per-value warning raised in sanitizeValueAndPerformAction:
            // that one reports that something was altered, this one reports which request it happened on,
            // without which the altered endpoint cannot be identified from a support log bundle.
            log.warn("Incoming HTML content has been altered by the sanitizer for request [{} {}]. The body "
                    + "forwarded to the API differs from the one sent by the client (content may be removed or "
                    + "truncated). More details at debug level.", method, req.getRequestURI());
        }
        if (sanitized.isEmpty() && req instanceof MultiReadHttpServletRequest) {
            // Body was not altered and request is a MultiReadHttpServletRequest
            // (supports re-reading): pass the original request through unchanged
            chain.doFilter(req, response);
            return;
        }
        // Wrap the request with body bytes when either:
        // - the body was sanitized (must forward sanitized content, even if the request is
        //   already a MultiReadHttpServletRequest from an earlier filter), or
        // - the request is a plain HttpServletRequest (input stream was consumed by
        //   getJsonBody and cannot be re-read, so we must restore it).
        byte[] saneBodyBytes = mapper.writeValueAsBytes(sanitized.orElse(body));
        final var wrapper = new HttpServletRequestWrapper(req) {

            private ServletInputStream inputStream = null;

            @Override
            public ServletInputStream getInputStream() throws IOException {
                if (inputStream == null) {
                    final ByteArrayInputStream is = new ByteArrayInputStream(saneBodyBytes);
                    inputStream = new ServletInputStream() {

                        @Override
                        public int read() throws IOException {
                            return is.read();
                        }

                        @Override
                        public boolean isFinished() {
                            return is.available() == 0;
                        }

                        @Override
                        public boolean isReady() {
                            return !isFinished();
                        }

                        @Override
                        public void setReadListener(ReadListener readListener) {
                            throw new UnsupportedOperationException(
                                    "Unimplemented method 'setReadListener'");
                        }
                    };
                }
                return inputStream;
            }

            @Override
            public int getContentLength() {
                return saneBodyBytes.length;
            }

            @Override
            public long getContentLengthLong() {
                return saneBodyBytes.length;
            }

            @Override
            public BufferedReader getReader() throws IOException {
                String enc = Optional.ofNullable(getCharacterEncoding()).orElse("UTF-8");
                return new BufferedReader(new InputStreamReader(getInputStream(), enc));
            }

        };
        chain.doFilter(wrapper, response);
    }

    /**
     * Sanitize the given JsonNode.
     *
     * @param node Json node to sanitize
     * @return the sanitized Json node if it has effectively changed
     */
    protected Optional<JsonNode> sanitize(JsonNode node) {
        if (node == null) {
            return Optional.empty();
        } else if (node.isObject()) {
            AtomicBoolean changed = new AtomicBoolean(false);
            ObjectNode object = (ObjectNode) node;
            List<Runnable> operationsToPerformAfterIteration = new ArrayList<>();
            object.fields().forEachRemaining(entry -> {
                var key = entry.getKey();
                sanitizeValueAndPerformAction(key, s -> {
                    // can't remove key while iterating, or we get a ConcurrentModificationException
                    // the new key takes the value that the field holds at the end of the iteration
                    operationsToPerformAfterIteration.add(() -> object.set(s, object.remove(key)));
                    changed.set(true);
                });

                if (getAttributesExcluded() == null || !getAttributesExcluded().contains(key)) {
                    var value = entry.getValue();
                    sanitize(value).ifPresent(v -> {
                        // the value stays under its current key during the iteration
                        object.set(key, v);
                        changed.set(true);
                    });
                }
            });
            operationsToPerformAfterIteration.forEach(Runnable::run);
            return changed.get() ? Optional.of(object) : Optional.empty();
        } else if (node.isArray()) {
            AtomicBoolean changed = new AtomicBoolean(false);
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                var value = array.get(i);
                final int index = i;
                sanitize(value).ifPresent(v -> {
                    array.set(index, v);
                    changed.set(true);
                });
            }
            return changed.get() ? Optional.of(array) : Optional.empty();
        } else if (node.isValueNode()) {
            if (node.isBoolean() || node.isNumber() || node.isPojo() || StringUtils.isEmpty(node.textValue())) {
                // that's safe
                return Optional.empty();
            }
            var changedValue = sanitizeValueAndPerformAction(node.textValue(), v -> {
            });
            return changedValue.map(TextNode::new);
        }
        return Optional.empty();
    }

    private JsonNode getJsonBody(HttpServletRequest request) throws ServletException {
        if (request.getContentType() != null && request.getContentType().toLowerCase().startsWith("application/json")) {
            try (ServletInputStream inputStream = request.getInputStream()) {
                if (inputStream == null) {
                    return null;
                }
                String characterEncoding = Optional.ofNullable(request.getCharacterEncoding()).orElse("UTF-8");
                var stringBody = IOUtils.toString(inputStream, characterEncoding);
                if (!stringBody.isBlank()) {
                    return mapper.readTree(stringBody);
                }
            } catch (IOException e) {
                throw new ServletException(e);
            }
        }
        return null;
    }

    /**
     * Sanitize the value and perform the action only when value has changed
     *
     * @param value String value to sanitize
     * @param action action to perform when value has changed
     * @return the sanitized value if it has changed
     */
    private Optional<String> sanitizeValueAndPerformAction(String value, Consumer<String> action) {
        /*
         * Sanitize the value.
         * It's not just about applying the sanitizer...
         * We want the value to contain unescaped characters, but no script.
         * To avoid values with multiple escaping, we unescape until the value does not
         * change, up to MAX_UNESCAPING_PASSES levels of escaping.
         * Then we apply the sanitizer.
         * And finally, we unescape once again to get values that the frontend can
         * easily handle, unless the value is escaped more times than this limit.
         * The sanitizer and the unescaping do not read the same character references,
         * so the last two steps are repeated until the value does not change any more:
         * the value we return is one that the sanitizer leaves as it is.
         */
        var unescaped = value;
        var fullyUnescaped = false;
        // one pass more than the limit: it removes nothing on a value escaped up to the limit, it only proves that
        // nothing is left to unescape
        for (int pass = 0; pass <= MAX_UNESCAPING_PASSES && !fullyUnescaped; pass++) {
            var previous = unescaped;
            unescaped = HtmlUtils.htmlUnescape(previous);
            fullyUnescaped = unescaped.equals(previous);
        }
        var sanitized = sanitizer.sanitize(unescaped, changeListener, null);
        if (fullyUnescaped) {
            var candidate = unescaped;
            var stable = false;
            // one pass is enough for a value that the sanitizer does not change
            for (int pass = 0; pass <= MAX_UNESCAPING_PASSES && !stable; pass++) {
                var previous = candidate;
                candidate = HtmlUtils.htmlUnescape(sanitized);
                stable = candidate.equals(previous);
                if (!stable) {
                    sanitized = sanitizer.sanitize(candidate, changeListener, null);
                }
            }
            if (stable) {
                sanitized = candidate;
            } else {
                log.warn("Incoming content still changes after {} sanitization passes, it is kept escaped after"
                        + " sanitization", MAX_UNESCAPING_PASSES + 1);
            }
        } else {
            // The last unescaping is only applied to a value that holds no escaped character any more: this one
            // is kept as the sanitizer returned it.
            log.warn("Incoming content is escaped more than {} times, it is kept escaped after sanitization",
                    MAX_UNESCAPING_PASSES);
        }
        // check whether value has effectively changed before doing anything
        if (!sanitized.equals(value)) {
            log.warn("Incoming HTML content has been altered. More details at debug level");
            action.accept(sanitized);
            return Optional.of(sanitized);
        }
        return Optional.empty();
    }

    public List<String> getAttributesExcluded() {
        return attributesExcluded;
    }

    public boolean isSanitizerEnabled() {
        return isEnabled;
    }

}
