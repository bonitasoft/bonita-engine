/**
 * Copyright (C) 2022 Bonitasoft S.A.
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

import java.io.IOException;
import java.util.regex.Pattern;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;

/**
 * Base filter that supports URL exclude patterns and ensures each filter instance
 * executes at most once per request (similar to Spring's {@code OncePerRequestFilter}).
 * <p>
 * The once-per-request guard uses a request attribute named {@code "<filter-name>.FILTERED"}
 * (where {@code <filter-name>} is the {@code <filter-name>} declared in {@code web.xml}).
 * This allows filter-mappings to include both REQUEST and FORWARD dispatchers for
 * defense-in-depth, without the filter logic running twice when a URL-rewritten request
 * is forwarded internally (e.g. {@code /APIToolkit/*} forwarded to {@code /API/*}).
 * <p>
 * Because the attribute key is derived from the filter name (not the class name),
 * two distinct {@code <filter>} declarations of the same class (e.g. {@code CacheFilter}
 * and {@code CustomPageCacheFilter}) are tracked independently.
 * <p>
 * A filter whose decision depends on the target of each dispatch can run again on a later
 * dispatch by overriding {@link #mustFilterAgain(HttpServletRequest)}.
 *
 * @author Anthony Birembaut
 */
public abstract class ExcludingPatternFilter implements Filter {

    protected URLExcludePattern urlExcludePattern;

    /**
     * Request attribute name used to mark that this filter instance has already
     * been applied to the current request. Derived from the filter-name in web.xml.
     */
    private String alreadyFilteredAttrName;

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        alreadyFilteredAttrName = filterConfig.getFilterName() + ".FILTERED";
        urlExcludePattern = new URLExcludePattern(filterConfig, getDefaultExcludedPages());
    }

    @Override
    public void destroy() {
    }

    @Override
    public final void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        // Skip if this filter instance already executed for this request (e.g. on FORWARD
        // after the initial REQUEST dispatch), unless it must run again for this dispatch.
        // This prevents double-filtering while still allowing the filter-mapping to cover
        // both REQUEST and FORWARD dispatchers.
        if (request.getAttribute(alreadyFilteredAttrName) != null
                && !mustFilterAgain((HttpServletRequest) request)) {
            chain.doFilter(request, response);
            return;
        }
        request.setAttribute(alreadyFilteredAttrName, Boolean.TRUE);
        final String url = ((HttpServletRequest) request).getRequestURL().toString();
        if (matchExcludePatterns(url)) {
            excludePatternFiltering(request, response, chain);
        } else {
            proceedWithFiltering(request, response, chain);
        }
    }

    /**
     * Tells whether this filter must run again on a later dispatch (e.g. FORWARD) of a request it
     * already filtered. When it does, the exclude pattern and the filter logic are applied to the
     * current dispatch. By default, the filter runs at most once per request.
     *
     * @param request the request of the current dispatch
     * @return true to filter the current dispatch again
     */
    protected boolean mustFilterAgain(HttpServletRequest request) {
        return false;
    }

    public void excludePatternFiltering(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        chain.doFilter(request, response);
    }

    public abstract void proceedWithFiltering(ServletRequest request, ServletResponse response, FilterChain chain)
            throws ServletException, IOException;

    public abstract String getDefaultExcludedPages();

    public Pattern compilePattern(final String stringPattern) {
        return urlExcludePattern.compilePattern(stringPattern);
    }

    /**
     * check the given url against the local url exclude pattern
     *
     * @param url
     *        the url to check
     * @return true if the url match the pattern
     */
    public boolean matchExcludePatterns(final String url) {
        return urlExcludePattern.matchExcludePatterns(url);
    }

    public Pattern getExcludePattern() {
        return urlExcludePattern.getExcludePattern();
    }

}
