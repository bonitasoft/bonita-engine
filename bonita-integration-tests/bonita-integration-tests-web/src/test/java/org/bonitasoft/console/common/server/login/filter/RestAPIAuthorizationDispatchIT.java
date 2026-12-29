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
package org.bonitasoft.console.common.server.login.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ReadListener;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.commons.io.IOUtils;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.bonitasoft.console.common.server.page.CustomPageRequestModifier;
import org.bonitasoft.console.common.server.utils.SessionUtil;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.bonitasoft.engine.session.APISession;
import org.bonitasoft.web.rest.server.framework.utils.ParsedRestRequestURI;
import org.bonitasoft.web.rest.server.framework.utils.RestRequestURIParser;
import org.bonitasoft.web.toolkit.client.data.APIID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs the authorization filter and the URL rewrite filter of the web application in an embedded Tomcat,
 * with the URL rewrite rules of the web application, to check that a REST API call only runs a resource
 * the filter authorized for this request, whatever the internal forwards of the request.
 * <p>
 * Only the permission check of the engine is stubbed: it authorizes the resources of
 * {@link #RESOURCES_AUTHORIZED_BY_ENGINE}, whatever their id. The servlets the requests are forwarded to
 * reply with the resource they would serve, parsed as the toolkit servlet does, and with the request body.
 */
class RestAPIAuthorizationDispatchIT {

    /** The bonita-web-server webapp, from this module directory (see build.gradle). */
    private static final String WEBAPP_DIRECTORY = "../../bpm/bonita-web-server/src/main/webapp";

    /**
     * Rewrite rule of the Subscription edition, which sends system/feature to the toolkit servlet: copied from
     * subscription/bpm/bonita-web-server-sp/src/main/webapp/WEB-INF/urlrewrite.xml, keep it in line with it
     * (UrlRewriteConfigurationExtTest of that module fails when the rule changes there).
     */
    private static final String SUBSCRIPTION_FEATURE_RULE = """
                <rule>
                    <from>^(/portal/custom-page)?/API/system/feature([\\?/]|$)</from>
                    <to>/APIToolkit/system/feature$2</to>
                </rule>
            </urlrewrite>""";

    private static final Set<String> RESOURCES_AUTHORIZED_BY_ENGINE = Set.of("GET bpm/case", "POST bpm/comment",
            "POST bpm/userTask", "GET API/documentDownload", "GET portal/documentDownload");

    /** Resources the calls of the tests are not authorized to run, whatever their id. */
    private static final Set<String> FORBIDDEN_RESOURCES = Set.of("POST identity/role", "POST bpm/process");

    /**
     * Statuses of the calls with another resource after the API segment: served carrier (200), refused target (403),
     * no servlet for the URL (404). Any other status, such as an error, fails the tests.
     */
    private static final List<Integer> EXPECTED_STATUSES = List.of(200, 403, 404);

    /** Resources the requests can reach without permission check, through the exclude pattern of the filter. */
    private static final Set<String> EXCLUDED_RESOURCES = Set.of("GET system/feature");

    private static final List<String> authorizedResources = Collections.synchronizedList(new ArrayList<>());

    private static Tomcat tomcat;
    private static Path baseDirectory;
    private static String baseUrl;
    private static final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeAll
    static void startTomcat() throws Exception {
        baseDirectory = Files.createTempDirectory("tomcat-authorization-it");
        Path docBase = Files.createDirectories(baseDirectory.resolve("webapp/WEB-INF"));
        String urlRewriteRules = Files.readString(Path.of(WEBAPP_DIRECTORY, "WEB-INF/urlrewrite.xml"));
        Files.writeString(docBase.resolve("urlrewrite.xml"),
                urlRewriteRules.replace("</urlrewrite>", SUBSCRIPTION_FEATURE_RULE));

        tomcat = new Tomcat();
        tomcat.setPort(0);
        tomcat.setBaseDir(baseDirectory.toString());
        Context context = tomcat.addContext("/bonita", docBase.getParent().toString());

        // filters in the order of web.xml
        addFilter(context, "TestSessionFilter", new TestSessionFilter(), new String[] { "/*" }, "REQUEST");
        addFilter(context, "RestAPIAuthorizationFilter", new TestRestAPIAuthorizationFilter(),
                new String[] { "/API/*", "/APIToolkit/*", "/APISpringInternal/*", "/portal/custom-page/API/*",
                        "/portal/documentDownload" },
                "REQUEST", "FORWARD", "INCLUDE");
        addFilter(context, "SingleReadBodyFilter", new SingleReadBodyFilter(),
                new String[] { "/API/*", "/portal/custom-page/API/*" }, "REQUEST");
        FilterDef urlRewriteFilter = new FilterDef();
        urlRewriteFilter.setFilterName("UrlRewriteFilter");
        urlRewriteFilter.setFilterClass("org.tuckey.web.filters.urlrewrite.UrlRewriteFilter");
        urlRewriteFilter.addInitParameter("logLevel", "slf4j");
        context.addFilterDef(urlRewriteFilter);
        addFilterMap(context, "UrlRewriteFilter", new String[] { "/*" }, "REQUEST", "FORWARD");

        // servlet names used by RestRequestURIParser
        addServlet(context, "BonitaRestAPIServlet", new ResourceServlet(), "/APIToolkit/*");
        addServlet(context, RestRequestURIParser.SPRING_REST_SERVLET_NAME, new ResourceServlet(),
                "/APISpringInternal/*");
        addServlet(context, RestRequestURIParser.CUSTOM_PAGE_SERVLET_NAME, new ResourceServlet(),
                "/portal/custom-page/*");
        addServlet(context, "documentDownload", new ResourceServlet(), "/portal/documentDownload",
                "/API/documentDownload", "/portal/custom-page/API/documentDownload");
        addServlet(context, "ApplicationRouter", new APIForwardingServlet(), "/apps/*", "/portal/resource/*");
        // the /API/... URLs without servlet mapping reach the filters through the default servlet
        addServlet(context, "default", new NotFoundServlet(), "/");

        tomcat.start();
        baseUrl = "http://localhost:" + tomcat.getConnector().getLocalPort() + "/bonita";
    }

    @AfterAll
    static void stopTomcat() throws Exception {
        if (tomcat != null) {
            tomcat.stop();
            tomcat.destroy();
        }
        if (baseDirectory != null) {
            try (Stream<Path> paths = Files.walk(baseDirectory)) {
                paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
    }

    @BeforeEach
    void clearAuthorizedResources() {
        authorizedResources.clear();
    }

    static Stream<Arguments> legitimateCalls() {
        return Stream.of(
                Arguments.of("GET", "/API/bpm/case/1", "GET bpm/case/1"),
                Arguments.of("GET", "/portal/custom-page/API/bpm/case/1", "GET bpm/case/1"),
                Arguments.of("GET", "/apps/app/API/bpm/case/1", "GET bpm/case/1"),
                Arguments.of("GET", "/portal/resource/app/app/page/API/bpm/case/1", "GET bpm/case/1"),
                Arguments.of("GET", "/API/bpm/case/1/context", "GET bpm/case/1/context"),
                Arguments.of("GET", "/portal/custom-page/API/bpm/case/1/context", "GET bpm/case/1/context"),
                Arguments.of("GET", "/portal/resource/app/app/page/API/bpm/case/1/context",
                        "GET bpm/case/1/context"),
                Arguments.of("POST", "/API/bpm/comment", "POST bpm/comment"),
                Arguments.of("POST", "/API/bpm/userTask/1/execution", "POST bpm/userTask/1/execution"),
                Arguments.of("GET", "/API/system/feature?p=0&c=10", "GET system/feature"),
                Arguments.of("GET", "/apps/app/API/system/feature?p=0&c=10", "GET system/feature"),
                Arguments.of("GET", "/portal/custom-page/API/documentDownload?contentStorageId=1&fileName=a",
                        "GET portal/documentDownload"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("legitimateCalls")
    void legitimate_call_should_reach_the_servlet_serving_the_resource(String method, String path,
            String servedResource) throws Exception {
        //when
        HttpResponse<String> response = send(method, path);

        //then
        assertThat(response.statusCode()).as("status").isEqualTo(200);
        assertThat(servedResource(response)).isEqualTo(servedResource);
        assertThat(servedBody(response)).isEqualTo(body(method));
        assertServedResourceWasAuthorized(response);
    }

    static Stream<Arguments> callsWithAnotherResourceAfterTheAPISegment() {
        return Stream.of(
                // toolkit servlet
                Arguments.of("POST", "/API/bpm/comment/API/identity/role"),
                Arguments.of("POST", "/API/bpm/comment/%41PI/identity/role"),
                Arguments.of("POST", "/API/bpm/comment/API;x/identity/role"),
                Arguments.of("POST", "/API/bpm/comment/1/../API/identity/role"),
                Arguments.of("POST", "/portal/custom-page/API/bpm/comment/API/identity/role"),
                Arguments.of("POST", "/apps/anything/API/bpm/comment/API/identity/role"),
                Arguments.of("POST", "/portal/resource/anything/API/bpm/comment/API/identity/role"),
                Arguments.of("POST", "/portal/resource/app/app/page/API/bpm/comment/API/identity/role"),
                // Spring MVC controllers, through the rewrite rules starting with (/portal.*)?
                Arguments.of("GET", "/portal/custom-page/API/system/session/API/bpm/case/1/context"),
                Arguments.of("GET", "/portal/custom-page/API/system/i18nlocale/API/bpm/case/1/context"),
                Arguments.of("POST", "/portal/custom-page/API/bpm/userTask/0/API/bpm/process/1/instantiation"),
                Arguments.of("POST", "/portal/custom-page/API/bpm/userTask/0/API/bpm/userTask/1/execution"),
                // document download servlet, through the rewrite rule of custom page downloads
                Arguments.of("GET",
                        "/portal/custom-page/API/bpm/case/1/documentDownload?contentStorageId=1&fileName=a"),
                // resource excluded from the permission check
                Arguments.of("POST", "/API/system/feature/API/identity/role"),
                Arguments.of("POST", "/apps/anything/API/system/feature/API/identity/role"),
                Arguments.of("POST", "/API/system/i18ntranslation/API/identity/role"),
                // URLs matching the exclude pattern through its (apps/.+/) and (portal/resource/.+/) prefixes: the
                // filter only sees their forward to /API/..., which does not match it
                Arguments.of("GET", "/apps/a/API/bpm/case/API/system/feature"),
                Arguments.of("GET", "/portal/resource/app/a/p/API/bpm/case/API/system/feature"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("callsWithAnotherResourceAfterTheAPISegment")
    void call_should_only_reach_a_servlet_serving_a_resource_authorized_for_the_request(String method,
            String path) throws Exception {
        //when
        HttpResponse<String> response = send(method, path);

        //then
        assertThat(response.statusCode()).as("status").isIn(EXPECTED_STATUSES);
        assertServedResourceWasAuthorized(response);
        assertThat(FORBIDDEN_RESOURCES).as("forbidden resources").doesNotContain(withoutId(servedResource(response)));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("callsWithAnotherResourceAfterTheAPISegment")
    void call_should_keep_its_body_when_its_forward_is_checked(String method, String path) throws Exception {
        //when
        HttpResponse<String> response = send(method, path);

        //then
        assertThat(response.statusCode()).as("status").isIn(EXPECTED_STATUSES);
        if (response.statusCode() == 200) {
            assertThat(servedBody(response)).isEqualTo(body(method));
        }
    }

    private static void assertServedResourceWasAuthorized(HttpResponse<String> response) {
        if (response.statusCode() == 200) {
            String servedResource = servedResource(response);
            if (!EXCLUDED_RESOURCES.contains(servedResource)) {
                assertThat(authorizedResources).as("resources authorized by the filter")
                        .contains(servedResource);
            }
        }
    }

    private static HttpResponse<String> send(String method, String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .method(method, method.equals("GET") ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body(method)))
                .header("Content-Type", "application/json")
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String body(String method) {
        return method.equals("GET") ? "" : "{\"name\":\"value\"}";
    }

    private static String servedResource(HttpResponse<String> response) {
        return response.statusCode() == 200 ? response.body().split("\n", 2)[0] : "";
    }

    /** @return the method, API name and resource name of the given resource, without its id */
    private static String withoutId(String resource) {
        String[] parts = resource.split("/", 3);
        return parts.length < 2 ? resource : parts[0] + "/" + parts[1];
    }

    private static String servedBody(HttpResponse<String> response) {
        return response.body().split("\n", 2)[1];
    }

    private static String describe(String method, String apiName, String resourceName, APIID resourceQualifiers) {
        return method + " " + apiName + "/" + resourceName
                + (resourceQualifiers != null ? "/" + resourceQualifiers : "");
    }

    private static void addFilter(Context context, String name, Filter filter, String[] urlPatterns,
            String... dispatchers) {
        FilterDef filterDef = new FilterDef();
        filterDef.setFilterName(name);
        filterDef.setFilterClass(filter.getClass().getName());
        filterDef.setFilter(filter);
        context.addFilterDef(filterDef);
        addFilterMap(context, name, urlPatterns, dispatchers);
    }

    private static void addFilterMap(Context context, String name, String[] urlPatterns, String... dispatchers) {
        FilterMap filterMap = new FilterMap();
        filterMap.setFilterName(name);
        for (String urlPattern : urlPatterns) {
            filterMap.addURLPattern(urlPattern);
        }
        for (String dispatcher : dispatchers) {
            filterMap.setDispatcher(dispatcher);
        }
        context.addFilterMap(filterMap);
    }

    private static void addServlet(Context context, String name, HttpServlet servlet, String... urlPatterns) {
        Tomcat.addServlet(context, name, servlet);
        for (String urlPattern : urlPatterns) {
            context.addServletMappingDecoded(urlPattern, name);
        }
    }

    /** Puts a session of a user without technical rights in the HTTP session, as the authentication filter does. */
    public static class TestSessionFilter implements Filter {

        private final APISession apiSession = mock(APISession.class);

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            ((HttpServletRequest) request).getSession().setAttribute(SessionUtil.API_SESSION_PARAM_KEY, apiSession);
            chain.doFilter(request, response);
        }
    }

    /** The authorization filter, with the permission check of the engine stubbed. */
    public static class TestRestAPIAuthorizationFilter extends RestAPIAuthorizationFilter {

        @Override
        protected boolean isApiAuthorizationsCheckEnabled() {
            return true;
        }

        @Override
        protected boolean enginePermissionsCheck(APICallContext apiCallContext, APISession apiSession) {
            return RESOURCES_AUTHORIZED_BY_ENGINE.contains(apiCallContext.getMethod() + " "
                    + apiCallContext.getApiName() + "/" + apiCallContext.getResourceName());
        }

        @Override
        protected boolean checkPermissions(HttpServletRequest request, String apiName, String resourceName,
                APIID resourceQualifiers) throws ServletException {
            boolean authorized = super.checkPermissions(request, apiName, resourceName, resourceQualifiers);
            if (authorized) {
                authorizedResources.add(describe(request.getMethod(), apiName, resourceName, resourceQualifiers));
            }
            return authorized;
        }
    }

    /**
     * Wraps the request with a body that can only be read once, as SanitizerFilter does when it alters a body:
     * the check of a forward must not rely on the wrappers added since the first pass of the authorization filter
     * to give the body again to the servlet.
     */
    public static class SingleReadBodyFilter implements Filter {

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            ByteArrayInputStream body = new ByteArrayInputStream(request.getInputStream().readAllBytes());
            ServletInputStream singleReadBody = new ServletInputStream() {

                @Override
                public int read() {
                    return body.read();
                }

                @Override
                public boolean isFinished() {
                    return body.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    throw new UnsupportedOperationException();
                }
            };
            chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest) request) {

                @Override
                public ServletInputStream getInputStream() {
                    return singleReadBody;
                }
            }, response);
        }
    }

    /** Replies with the resource it would serve, as parsed by the toolkit servlet, and with the request body. */
    public static class ResourceServlet extends HttpServlet {

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
            ParsedRestRequestURI parsedURI = new RestRequestURIParser(request).parse();
            response.setStatus(200);
            response.getWriter().write(describe(request.getMethod(), parsedURI.getApiName(),
                    parsedURI.getResourceName(), parsedURI.getResourceQualifiers()) + "\n"
                    + IOUtils.toString(request.getInputStream(), StandardCharsets.UTF_8));
        }
    }

    /** Replies 404, as the default servlet does for the paths that are not files of the web application. */
    public static class NotFoundServlet extends HttpServlet {

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    /** Forwards the REST API calls of pages to /API/..., as the application router and the page servlet do. */
    public static class APIForwardingServlet extends HttpServlet {

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response)
                throws IOException, ServletException {
            String pathInfo = request.getPathInfo();
            int apiIndex = pathInfo.indexOf("/API/");
            if (apiIndex < 0) {
                response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            new CustomPageRequestModifier().forwardIfRequestIsAuthorized(request, response, "/API",
                    pathInfo.substring(apiIndex));
        }
    }
}
