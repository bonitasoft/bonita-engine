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
package org.bonitasoft.console.common.server.login.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import javax.servlet.*;
import javax.servlet.http.HttpServletMapping;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.Condition;
import org.bonitasoft.console.common.server.login.servlet.PlatformLoginServlet;
import org.bonitasoft.console.common.server.utils.SessionUtil;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.bonitasoft.engine.session.APISession;
import org.bonitasoft.engine.session.InvalidSessionException;
import org.bonitasoft.engine.session.PlatformSession;
import org.bonitasoft.web.toolkit.client.data.APIID;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.slf4j.LoggerFactory;

@RunWith(MockitoJUnitRunner.class)
public class RestAPIAuthorizationFilterTest {

    @Mock
    private HttpServletRequest request;
    @Mock
    private HttpServletResponse response;
    @Mock
    private FilterChain chain;
    @Mock
    private APISession apiSession;
    @Mock
    private HttpSession httpSession;
    @Mock
    private FilterConfig filterConfig;
    @Mock
    private ServletContext servletContext;
    @Mock
    private HttpServletMapping httpServletMapping;

    private final RestAPIAuthorizationFilter restAPIAuthorizationFilter = new RestAPIAuthorizationFilter();

    @Before
    public void setUp() throws Exception {
        doReturn(httpServletMapping).when(request).getHttpServletMapping();
        doReturn(httpSession).when(request).getSession();
        doReturn("").when(request).getQueryString();
        doReturn(apiSession).when(httpSession).getAttribute(SessionUtil.API_SESSION_PARAM_KEY);
        doReturn(false).when(apiSession).isTechnicalUser();
        when(servletContext.getContextPath()).thenReturn("");
        when(filterConfig.getServletContext()).thenReturn(servletContext);
        restAPIAuthorizationFilter.init(filterConfig);
    }

    private void initSpy(final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy) throws ServletException {
        doReturn("GET").when(request).getMethod();
        doReturn("").when(restAPIAuthorizationFilterSpy).getRequestBody(request);
    }

    @Test
    public void should_checkPermissions_call_engine_check_if_security_is_enabled() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        initSpy(restAPIAuthorizationFilterSpy);
        doReturn(true).when(restAPIAuthorizationFilterSpy).isApiAuthorizationsCheckEnabled();
        doReturn(true).when(restAPIAuthorizationFilterSpy)
                .enginePermissionsCheck(new APICallContext("GET", "bpm", "case", null, "", ""), apiSession);

        //when
        final boolean isAuthorized = restAPIAuthorizationFilterSpy.checkPermissions(request, "bpm", "case", null);

        //then
        assertThat(isAuthorized).isTrue();
        verify(restAPIAuthorizationFilterSpy)
                .enginePermissionsCheck(new APICallContext("GET", "bpm", "case", null, "", ""), apiSession);
    }

    @Test
    public void should_not_call_engine_check_if_secu_is_enabled_but_session_call_is_always_authorized()
            throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn("GET").when(request).getMethod();
        doReturn(true).when(restAPIAuthorizationFilterSpy).isApiAuthorizationsCheckEnabled();
        doReturn("").when(restAPIAuthorizationFilterSpy).getRequestBody(any());
        //when
        final boolean isAuthorized = restAPIAuthorizationFilterSpy.checkPermissions(request, "system", "session", null);

        //then
        assertThat(isAuthorized).isTrue();
        verify(restAPIAuthorizationFilterSpy).isAlwaysAuthorizedResource(any(APICallContext.class));
        verify(restAPIAuthorizationFilterSpy, never()).enginePermissionsCheck(any(APICallContext.class),
                any(APISession.class));
    }

    @Test
    public void should_checkPermissions_do_not_call_check_if_technical() throws Exception {
        doReturn(true).when(apiSession).isTechnicalUser();
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        initSpy(restAPIAuthorizationFilterSpy);
        doReturn(true).when(restAPIAuthorizationFilterSpy).isApiAuthorizationsCheckEnabled();

        //when
        final boolean isAuthorized = restAPIAuthorizationFilterSpy.checkPermissions(request, "bpm", "case", null);

        //then
        assertThat(isAuthorized).isTrue();
        verify(restAPIAuthorizationFilterSpy, never()).enginePermissionsCheck(any(APICallContext.class),
                any(APISession.class));
    }

    @Test
    public void should_checkPermissions_do_nothing_if_secu_is_disabled() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        initSpy(restAPIAuthorizationFilterSpy);
        doReturn(false).when(restAPIAuthorizationFilterSpy).isApiAuthorizationsCheckEnabled();

        //when
        final boolean isAuthorized = restAPIAuthorizationFilterSpy.checkPermissions(request, "bpm", "case", null);

        //then
        assertThat(isAuthorized).isTrue();
        verify(restAPIAuthorizationFilterSpy, never()).enginePermissionsCheck(any(APICallContext.class),
                any(APISession.class));
    }

    @Test
    public void should_checkPermissions_parse_the_request() throws Exception {
        doReturn("/bpm/case/15").when(request).getPathInfo();
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn(true).when(restAPIAuthorizationFilterSpy).checkPermissions(eq(request), eq("bpm"), eq("case"),
                eq(APIID.makeAPIID(15L)));

        //when
        restAPIAuthorizationFilterSpy.checkPermissions(request);

        //then
        verify(restAPIAuthorizationFilterSpy).checkPermissions(eq(request), eq("bpm"), eq("case"),
                eq(APIID.makeAPIID(15L)));
    }

    @Test
    public void should_checkValidCondition_check_session_is_platform() throws Exception {
        doReturn("/API").when(request).getServletPath();
        doReturn("/platform/plop").when(request).getPathInfo();
        doReturn(mock(PlatformSession.class)).when(httpSession)
                .getAttribute(PlatformLoginServlet.PLATFORM_SESSION_PARAM_KEY);
        //when
        restAPIAuthorizationFilter.proceedWithFiltering(request, response, chain);

        verify(chain).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void should_checkValidCondition_check_session_is_platform_with_API_toolkit() throws Exception {
        doReturn("/APIToolkit").when(request).getServletPath();
        doReturn("/platform/plop").when(request).getPathInfo();
        doReturn(mock(PlatformSession.class)).when(httpSession)
                .getAttribute(PlatformLoginServlet.PLATFORM_SESSION_PARAM_KEY);
        //when
        restAPIAuthorizationFilter.proceedWithFiltering(request, response, chain);

        verify(chain).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void should_checkValidCondition_check_unauthorized_if_no_platform_session() throws Exception {
        doReturn("/API").when(request).getServletPath();
        doReturn("/platform/plop").when(request).getPathInfo();
        doReturn(null).when(httpSession)
                .getAttribute(PlatformLoginServlet.PLATFORM_SESSION_PARAM_KEY);
        //when
        restAPIAuthorizationFilter.proceedWithFiltering(request, response, chain);

        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }

    @Test
    public void should_checkValidCondition_check_unauthorized_if_no_tenant_session() throws Exception {
        doReturn(null).when(httpSession).getAttribute(SessionUtil.API_SESSION_PARAM_KEY);
        doReturn("/API").when(request).getServletPath();
        doReturn("/bpm/case/15").when(request).getPathInfo();
        //when
        restAPIAuthorizationFilter.proceedWithFiltering(request, response, chain);

        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }

    @Test
    public void should_checkValidCondition_check_unauthorized_if_session_is_invalid() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn("/API").when(request).getServletPath();
        doThrow(InvalidSessionException.class).when(restAPIAuthorizationFilterSpy)
                .checkPermissions(any(HttpServletRequest.class));
        //when
        restAPIAuthorizationFilterSpy.proceedWithFiltering(request, response, chain);

        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        verify(response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    }

    @Test
    public void should_checkValidCondition_check_permission_if_is_tenant_is_forbidden() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn("/API").when(request).getServletPath();
        doReturn(false).when(restAPIAuthorizationFilterSpy).checkPermissions(any(HttpServletRequest.class));

        //when
        restAPIAuthorizationFilterSpy.proceedWithFiltering(request, response, chain);

        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
    }

    @Test
    public void should_checkValidCondition_check_permission_if_is_tenant_is_ok() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn("/API").when(request).getServletPath();
        doReturn("/bpm/case/15").when(request).getPathInfo();
        doReturn(true).when(restAPIAuthorizationFilterSpy).checkPermissions(any(HttpServletRequest.class));

        //when
        restAPIAuthorizationFilterSpy.proceedWithFiltering(request, response, chain);

        verify(chain).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void should_checkValidCondition_check_permission_if_pathInfo_is_null() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn("/API").when(request).getServletPath();
        doReturn(null).when(request).getPathInfo();
        doReturn(true).when(restAPIAuthorizationFilterSpy).checkPermissions(any(HttpServletRequest.class));

        //when
        restAPIAuthorizationFilterSpy.proceedWithFiltering(request, response, chain);

        verify(chain).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test(expected = ServletException.class)
    public void should_checkValidCondition_catch_runtime() throws ServletException {
        doThrow(new RuntimeException()).when(request).getServletPath();

        //when
        restAPIAuthorizationFilter.proceedWithFiltering(request, response, chain);
    }

    @Test
    public void testFilterWithExcludedURL() throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        final String url = "test";
        when(request.getRequestURL()).thenReturn(new StringBuffer(url));
        doReturn(true).when(restAPIAuthorizationFilterSpy).matchExcludePatterns(url);
        restAPIAuthorizationFilterSpy.doFilter(request, response, chain);
        verify(restAPIAuthorizationFilterSpy, times(0)).proceedWithFiltering(request, response, chain);
        verify(chain, times(1)).doFilter(request, response);
    }

    @Test
    public void doFilter_should_refuse_to_write_on_a_public_resource_without_a_session() throws Exception {
        doReturn(null).when(httpSession).getAttribute(SessionUtil.API_SESSION_PARAM_KEY);
        final String[] methods = { "POST", "PUT", "PATCH", "DELETE" };
        final String[] paths = { "/API/system/i18ntranslation", "/API/system/feature",
                "/APIToolkit/system/i18ntranslation", "/APIToolkit/system/feature",
                "/API/system/feature/", "/API/system/feature/anything", "/API/system/%66eature",
                "/API/system;x=1/feature", "/API/system%3bx/feature", "/API/system/feature%0Ax",
                "/API/system/feature/../../x/..%3b/system/feature" };

        for (String method : methods) {
            for (String path : paths) {
                assertThat(isServed(restAPIAuthorizationFilter, method, path)).as("%s %s", method, path).isFalse();
            }
        }

        verify(response, times(methods.length * paths.length)).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        verify(request, never()).getInputStream();
    }

    @Test
    public void doFilter_should_serve_the_reading_of_a_public_resource_without_a_session() throws Exception {
        for (String method : new String[] { "GET", "HEAD", "OPTIONS" }) {
            for (String path : new String[] { "/API/system/i18ntranslation", "/API/system/feature",
                    "/APIToolkit/system/i18ntranslation", "/APIToolkit/system/feature" }) {
                assertThat(isServed(restAPIAuthorizationFilter, method, path)).as("%s %s", method, path).isTrue();
            }
        }

        verify(request, never()).getSession();
    }

    @Test
    public void doFilter_should_check_the_permissions_of_a_logged_in_user_to_write_on_a_public_resource()
            throws Exception {
        final RestAPIAuthorizationFilter restAPIAuthorizationFilterSpy = spy(restAPIAuthorizationFilter);
        doReturn(false).when(restAPIAuthorizationFilterSpy).checkPermissions(any(HttpServletRequest.class));

        assertThat(isServed(restAPIAuthorizationFilterSpy, "POST", "/API/system/feature")).isFalse();

        verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
    }

    @Test
    public void doFilter_should_refuse_to_write_on_a_public_resource_when_the_webapp_is_renamed() throws Exception {
        doReturn(null).when(httpSession).getAttribute(SessionUtil.API_SESSION_PARAM_KEY);
        when(servletContext.getContextPath()).thenReturn("/myportal");
        restAPIAuthorizationFilter.init(filterConfig);

        assertThat(isServed(restAPIAuthorizationFilter, "GET", "/myportal", "/API/system/feature")).isTrue();
        assertThat(isServed(restAPIAuthorizationFilter, "POST", "/myportal", "/API/system/feature")).isFalse();
    }

    @Test
    public void doFilter_should_keep_serving_the_other_resources_of_a_custom_exclude_pattern() throws Exception {
        doReturn(null).when(httpSession).getAttribute(SessionUtil.API_SESSION_PARAM_KEY);
        doReturn("^/(bonita/)?API/(system/(i18ntranslation|feature)|extension/public)").when(filterConfig)
                .getInitParameter("excludePattern");
        restAPIAuthorizationFilter.init(filterConfig);

        assertThat(isServed(restAPIAuthorizationFilter, "POST", "/API/extension/public")).isTrue();
        assertThat(isServed(restAPIAuthorizationFilter, "GET", "/API/system/feature")).isTrue();
        assertThat(isServed(restAPIAuthorizationFilter, "POST", "/API/system/feature")).isFalse();
        assertThat(isServed(restAPIAuthorizationFilter, "POST", "/API/system/feature/anything")).isFalse();
    }

    private boolean isServed(final RestAPIAuthorizationFilter filter, final String method, final String path)
            throws Exception {
        return isServed(filter, method, "/bonita", path);
    }

    private boolean isServed(final RestAPIAuthorizationFilter filter, final String method, final String contextPath,
            final String path) throws Exception {
        doReturn(method).when(request).getMethod();
        doReturn(new StringBuffer("http://host" + contextPath + path)).when(request).getRequestURL();
        final FilterChain filterChain = mock(FilterChain.class);

        filter.doFilter(request, response, filterChain);

        return !mockingDetails(filterChain).getInvocations().isEmpty();
    }

    @Test
    public void testMatchExcludePatterns() {
        matchExcludePattern("http://host/bonita/portal/resource/page/API/system/i18ntranslation", true);
        matchExcludePattern("http://host/bonita/apps/app/API/system/i18ntranslation", true);
        matchExcludePattern("http://host/bonita/API/system/i18ntranslation", true);
        matchExcludePattern("http://host/bonita/API/bpm/process", false);
        matchExcludePattern("http://host/bonita/API/bpm/process/;i18ntranslation", false);
        matchExcludePattern("http://host/bonita/API/bpm/process/../../../API/system/i18ntranslation", false);
        matchExcludePattern("http://host/bonita/API/system/i18ntranslation/../../bpm/process", false);
        matchExcludePattern("http://host/bonita/API/bpm/activity/test/../i18ntranslation/..?p=0&c=10", false);
        matchExcludePattern("http://host/bonita/API/bpm/activity/i18ntranslation/../?p=0&c=10", false);
    }

    @Test
    public void testSemicolonTraversalUrlsMustNotBeExcluded() throws Exception {
        // Semicolon traversal patterns must NOT bypass the authorization filter
        matchExcludePattern("http://host/bonita/apps/FAKE/API/system/i18ntranslation/..;/..;/..;/serverAPI/something",
                false);
        matchExcludePattern("http://host/bonita/apps/FAKE/API/..;/..;/serverAPI/something", false);
        matchExcludePattern(
                "http://host/bonita/portal/resource/page/API/system/i18ntranslation/..;/..;/..;/serverAPI/something",
                false);
    }

    @Test
    public void testPercentEncodedSemicolonTraversalUrlsMustNotBeExcluded() throws Exception {
        // Percent-encoded semicolons (%3b / %3B) must also NOT bypass the authorization filter
        matchExcludePattern(
                "http://host/bonita/apps/FAKE/API/system/i18ntranslation/..%3b/..%3b/..%3b/serverAPI/something",
                false);
        matchExcludePattern("http://host/bonita/apps/FAKE/API/..%3b/..%3b/serverAPI/something", false);
        matchExcludePattern(
                "http://host/bonita/portal/resource/page/API/system/i18ntranslation/..%3B/..%3B/..%3B/serverAPI/something",
                false);
    }

    @Test
    public void testCompileNullPattern() {
        assertThat(restAPIAuthorizationFilter.compilePattern(null)).isNull();
    }

    @Test
    public void testCompileWrongPattern() {
        assertThat(restAPIAuthorizationFilter.compilePattern("((((")).isNull();
    }

    @Test
    public void testCompileSimplePattern() {
        final String patternToCompile = "test";
        assertThat(restAPIAuthorizationFilter.compilePattern(patternToCompile)).isNotNull().has(new Condition<>() {

            @Override
            public boolean matches(final Pattern pattern) {
                return pattern.pattern().equalsIgnoreCase(patternToCompile);
            }
        });
    }

    @Test
    public void testCompileExcludePattern() {
        final String patternToCompile = RestAPIAuthorizationFilter.AUTHORIZATION_FILTER_EXCLUDED_PAGES_PATTERN;
        assertThat(restAPIAuthorizationFilter.compilePattern(patternToCompile)).isNotNull().has(new Condition<>() {

            @Override
            public boolean matches(final Pattern pattern) {
                return pattern.pattern().equalsIgnoreCase(patternToCompile);
            }
        });
    }

    @Test
    public void should_return_bad_request_when_api_url_is_malformed() throws Exception {
        doReturn(new StringBuffer("http://host/bonita/API")).when(request).getRequestURL();
        doReturn("/API").when(request).getServletPath();
        doReturn(null).when(request).getPathInfo();

        //when
        restAPIAuthorizationFilter.proceedWithFiltering(request, response, chain);

        //then
        verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
        verify(response).flushBuffer();
        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void matchExcludePatterns_should_not_match_urls_with_segments_after_the_excluded_resource() {
        //when-then
        matchExcludePattern("http://host/bonita/API/system/feature", true);
        matchExcludePattern("http://host/bonita/API/system/feature/", true);
        matchExcludePattern("http://host/bonita/API/system/feature?p=0&c=100", true);
        matchExcludePattern("http://host/bonita/APIToolkit/system/feature", true);
        matchExcludePattern("http://host/bonita/apps/app/API/system/feature", true);
        matchExcludePattern("http://host/bonita/API/system/feature/API/identity/role", false);
        matchExcludePattern("http://host/bonita/APIToolkit/system/feature/API/identity/role", false);
        matchExcludePattern("http://host/bonita/API/system/i18ntranslation/API/bpm/case/1/context", false);
        matchExcludePattern("http://host/bonita/apps/app/API/system/feature/API/identity/role", false);
        matchExcludePattern(
                "http://host/bonita/portal/resource/app/app/page/API/system/i18ntranslation/API/identity/role",
                false);
    }

    @Test
    public void matchExcludePatterns_should_not_match_a_path_ending_with_a_line_terminator() {
        //when-then
        assertThat(restAPIAuthorizationFilter.matchExcludePatterns("http://host/bonita/API/system/feature")).isTrue();
        assertThat(restAPIAuthorizationFilter.matchExcludePatterns("http://host/bonita/API/system/feature/")).isTrue();
        assertThat(restAPIAuthorizationFilter.matchExcludePatterns("http://host/bonita/API/system/feature%0A"))
                .isFalse();
        assertThat(restAPIAuthorizationFilter.matchExcludePatterns("http://host/bonita/API/system/feature/%0D%0A"))
                .isFalse();
        assertThat(restAPIAuthorizationFilter
                .matchExcludePatterns("http://host/bonita/apps/app/API/system/i18ntranslation%E2%80%A8")).isFalse();
    }

    @Test
    public void doFilter_should_not_check_again_a_forward_to_the_authorized_resource() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("GET");
        doReturn(true).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("bpm"), eq("case"),
                any());

        //when
        dispatch(filterSpy, "/API/bpm/case/1", null);
        dispatch(filterSpy, "/APIToolkit", "/bpm/case/1");

        //then
        verify(filterSpy, times(1)).checkPermissions(any(HttpServletRequest.class), anyString(), anyString(),
                any());
        verify(chain, times(2)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void doFilter_should_check_a_forward_to_another_resource() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("POST");
        doReturn(true).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("bpm"), eq("comment"),
                any());
        doReturn(false).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("identity"),
                eq("role"), any());

        //when
        dispatch(filterSpy, "/API/bpm/comment", null);
        dispatch(filterSpy, "/APIToolkit", "/identity/role");

        //then
        verify(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("identity"), eq("role"),
                any());
        verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(chain, times(1)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void doFilter_should_allow_a_forward_to_another_resource_authorized_for_the_user() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("GET");
        doReturn(true).when(filterSpy).checkPermissions(any(HttpServletRequest.class), anyString(), anyString(),
                any());

        //when
        dispatch(filterSpy, "/API/documentDownload", null);
        dispatch(filterSpy, "/portal/documentDownload", null);

        //then
        verify(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("API"), eq("documentDownload"),
                any());
        verify(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("portal"), eq("documentDownload"),
                any());
        verify(chain, times(2)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void doFilter_should_log_a_warning_when_a_forward_to_another_resource_is_refused() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("POST");
        doReturn(true).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("bpm"), eq("comment"),
                any());
        doReturn(false).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("identity"),
                eq("role"), any());
        final Logger logger = (Logger) LoggerFactory.getLogger(RestAPIAuthorizationFilter.class.getName());
        final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        //when
        try {
            dispatch(filterSpy, "/API/bpm/comment", null);
            dispatch(filterSpy, "/APIToolkit", "/identity/role");
        } finally {
            logger.detachAppender(appender);
        }

        //then
        assertThat(appender.list).filteredOn(event -> event.getLevel() == Level.WARN)
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly("Access to POST identity/role refused after an internal forward"
                        + " of a request authorized for POST bpm/comment");
    }

    @Test
    public void doFilter_should_check_a_forward_when_the_first_dispatch_was_excluded() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("POST");
        doReturn(false).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("identity"),
                eq("role"), any());

        //when
        dispatch(filterSpy, "/API/system/feature", null);
        dispatch(filterSpy, "/APIToolkit", "/identity/role");

        //then
        verify(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("identity"), eq("role"),
                any());
        verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(chain, times(1)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void doFilter_should_check_a_forward_whose_target_cannot_be_parsed() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("GET");
        doReturn(true).when(filterSpy).checkPermissions(any(HttpServletRequest.class), eq("bpm"), eq("case"),
                any());

        //when
        dispatch(filterSpy, "/API/bpm/case/1", null);
        dispatch(filterSpy, "/APIToolkit", "/");

        //then
        verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
        verify(chain, times(1)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void doFilter_should_exclude_a_forward_matching_the_exclude_pattern() throws Exception {
        //given
        final RestAPIAuthorizationFilter filterSpy = spyWithRequestAttributes("GET");

        //when
        dispatch(filterSpy, "/API/system/feature", null);
        dispatch(filterSpy, "/APIToolkit", "/system/feature");

        //then
        verify(filterSpy, never()).proceedWithFiltering(any(ServletRequest.class), any(ServletResponse.class),
                any(FilterChain.class));
        verify(chain, times(2)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    /**
     * @return a spy of the filter, with a request that keeps its attributes between dispatches
     */
    private RestAPIAuthorizationFilter spyWithRequestAttributes(final String method) throws ServletException {
        final Map<String, Object> attributes = new HashMap<>();
        lenient().doAnswer(invocation -> attributes.get(invocation.<String> getArgument(0))).when(request)
                .getAttribute(anyString());
        lenient().doAnswer(invocation -> attributes.put(invocation.getArgument(0), invocation.getArgument(1)))
                .when(request)
                .setAttribute(anyString(), any());
        lenient().doAnswer(invocation -> attributes.remove(invocation.<String> getArgument(0))).when(request)
                .removeAttribute(anyString());
        lenient().doReturn(method).when(request).getMethod();
        final RestAPIAuthorizationFilter filterSpy = spy(restAPIAuthorizationFilter);
        lenient().doReturn(true).when(filterSpy).isApiAuthorizationsCheckEnabled();
        return filterSpy;
    }

    /**
     * Simulate a dispatch (initial request or forward) of the request to the given servlet path and path info
     */
    private void dispatch(final RestAPIAuthorizationFilter filter, final String servletPath, final String pathInfo)
            throws Exception {
        doReturn(servletPath).when(request).getServletPath();
        doReturn(pathInfo).when(request).getPathInfo();
        doReturn(new StringBuffer("http://host/bonita" + servletPath + (pathInfo != null ? pathInfo : "")))
                .when(request).getRequestURL();
        filter.doFilter(request, response, chain);
    }

    private void matchExcludePattern(final String urlToMatch, final Boolean mustMatch) {
        if (restAPIAuthorizationFilter.matchExcludePatterns(urlToMatch) != mustMatch) {
            Assertions.fail("Matching excludePattern and the Url " + urlToMatch + " must return " + mustMatch);
        }
    }
}
