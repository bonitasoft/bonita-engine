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

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.bonitasoft.console.common.server.page.CustomPageRequestModifier;
import org.bonitasoft.web.rest.server.framework.utils.ParsedRestRequestURI;
import org.bonitasoft.web.rest.server.framework.utils.RestRequestURIParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Runs the token validator filter and the URL rewrite filter of the web application in an embedded Tomcat,
 * with the URL rewrite rules of the web application, to check that a REST API call with a method that is not
 * safe needs the token of the session, whatever the internal forwards of the request. The only calls served
 * without it are the ones to the resources of the exclude pattern of the filter.
 * <p>
 * The servlets the requests are forwarded to reply with the resource they would serve, parsed as the toolkit
 * servlet does.
 * <p>
 * The rules read are the ones of the bonita-web-server module only: a web application with its own copy of the
 * rules is covered as long as the rules it adds match from the start of the path.
 */
class TokenValidatorDispatchIT {

    /** The bonita-web-server webapp, from this module directory (see build.gradle). */
    private static final String WEBAPP_DIRECTORY = "../../bpm/bonita-web-server/src/main/webapp";

    private static final String SESSION_TOKEN = "token-of-the-session";

    private static Tomcat tomcat;
    private static Path baseDirectory;
    private static String baseUrl;
    private static final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeAll
    static void startTomcat() throws Exception {
        baseDirectory = Files.createTempDirectory("tomcat-token-validator-it");
        Path docBase = Files.createDirectories(baseDirectory.resolve("webapp/WEB-INF"));
        Files.copy(Path.of(WEBAPP_DIRECTORY, "WEB-INF/urlrewrite.xml"), docBase.resolve("urlrewrite.xml"));

        tomcat = new Tomcat();
        tomcat.setPort(0);
        tomcat.setBaseDir(baseDirectory.toString());
        Context context = tomcat.addContext("/bonita", docBase.getParent().toString());

        // filters in the order of web.xml, with its mappings
        addFilter(context, "TestSessionFilter", new TestSessionFilter(), new String[] { "/*" }, "REQUEST");
        addFilter(context, "TokenValidatorFilter", new TestTokenValidatorFilter(),
                new String[] { "/API/*", "/APIToolkit/*", "/APISpringInternal/*", "/portal/custom-page/API/*",
                        "/portal/resource/*", "/apps/*" },
                "REQUEST", "FORWARD");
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

    static Stream<Arguments> callsServedWithTheToken() {
        return Stream.of(
                Arguments.of("/API/bpm/comment", "POST bpm/comment"),
                Arguments.of("/portal/custom-page/API/bpm/comment", "POST bpm/comment"),
                Arguments.of("/apps/app/API/bpm/comment", "POST bpm/comment"),
                Arguments.of("/portal/resource/page/API/bpm/comment", "POST bpm/comment"),
                Arguments.of("/API/bpm/process/1/instantiation", "POST bpm/process/1/instantiation"),
                Arguments.of("/portal/resource/page/API/bpm/process/1/instantiation",
                        "POST bpm/process/1/instantiation"),
                Arguments.of("/portal/resource/page/API/bpm/userTask/1/execution", "POST bpm/userTask/1/execution"));
    }

    @ParameterizedTest(name = "POST {0}")
    @MethodSource("callsServedWithTheToken")
    void call_with_the_token_of_the_session_should_reach_the_servlet_serving_the_resource(String path,
            String servedResource) throws Exception {
        //when
        HttpResponse<String> response = send("POST", path, SESSION_TOKEN);

        //then
        assertThat(response.statusCode()).as("status").isEqualTo(200);
        assertThat(response.body()).isEqualTo(servedResource);
    }

    @ParameterizedTest(name = "POST {0}")
    @MethodSource("callsServedWithTheToken")
    void call_without_token_should_be_refused(String path, String servedResource) throws Exception {
        //when
        HttpResponse<String> response = send("POST", path, null);

        //then
        assertThat(response.statusCode()).as("status").isEqualTo(401);
    }

    static Stream<Arguments> callsToTheResourcesOfTheExcludePattern() {
        return Stream.of(
                Arguments.of("GET", "/API/system/session/unusedId", "GET system/session/unusedId"),
                Arguments.of("GET", "/apps/app/API/system/session/unusedId", "GET system/session/unusedId"),
                Arguments.of("GET", "/portal/resource/page/API/system/session/unusedId",
                        "GET system/session/unusedId"),
                Arguments.of("POST", "/API/system/session/unusedId", "POST system/session/unusedId"),
                Arguments.of("POST", "/apps/app/API/system/session/unusedId", "POST system/session/unusedId"),
                Arguments.of("POST", "/portal/resource/page/API/system/session/unusedId",
                        "POST system/session/unusedId"),
                Arguments.of("POST", "/portal/resource/app/app/page/API/system/session",
                        "POST system/session"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("callsToTheResourcesOfTheExcludePattern")
    void call_to_a_resource_of_the_exclude_pattern_should_be_served_without_token(String method, String path,
            String servedResource) throws Exception {
        //when
        HttpResponse<String> response = send(method, path, null);

        //then
        assertThat(response.statusCode()).as("status").isEqualTo(200);
        assertThat(response.body()).isEqualTo(servedResource);
    }

    @ParameterizedTest(name = "POST {0}")
    @ValueSource(strings = {
            // another resource after a resource of the exclude pattern: toolkit servlet
            "/API/system/session/API/bpm/comment",
            "/API/system/session/unusedId/API/bpm/comment",
            "/apps/app/API/system/session/API/bpm/comment",
            "/portal/resource/page/API/system/session/API/bpm/comment",
            // another resource after a resource of the exclude pattern: Spring MVC controllers, through the rewrite
            // rules starting with (/portal.*)?
            "/portal/resource/page/API/system/session/API/bpm/process/1/instantiation",
            "/portal/resource/page/API/system/session/API/bpm/userTask/1/execution",
            "/portal/resource/page/API/system/feature/API/bpm/userTask/1/execution",
            "/portal/resource/page/API/system/i18ntranslation/API/bpm/process/1/instantiation",
            // another resource before a resource of the exclude pattern: the application router and the page
            // servlet forward from the first API segment
            "/apps/app/API/bpm/comment/API/system/session",
            "/apps/app/API/bpm/comment/API/system/session/unusedId",
            "/portal/resource/page/API/bpm/comment/API/system/session",
            "/portal/resource/page/API/bpm/comment/APIToolkit/system/session",
            "/portal/resource/page/APIToolkit/bpm/comment/API/system/session"
    })
    void call_without_token_should_be_refused_when_its_path_has_another_resource(String path) throws Exception {
        //when
        HttpResponse<String> response = send("POST", path, null);

        //then
        assertThat(response.statusCode()).as("status, resource served: " + response.body()).isEqualTo(401);
    }

    private static HttpResponse<String> send(String method, String path, String token)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .method(method, method.equals("GET") ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString("{\"name\":\"value\"}"))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("X-Bonita-API-Token", token);
        }
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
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

    /** Puts a token in the HTTP session, as the login does. */
    public static class TestSessionFilter implements Filter {

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            ((HttpServletRequest) request).getSession().setAttribute("api_token", SESSION_TOKEN);
            chain.doFilter(request, response);
        }
    }

    /** The token validator filter, without reading the security configuration of the platform. */
    public static class TestTokenValidatorFilter extends TokenValidatorFilter {

        @Override
        protected boolean isCsrfProtectionEnabled() {
            return true;
        }
    }

    /** Replies with the resource it would serve, as parsed by the toolkit servlet. */
    public static class ResourceServlet extends HttpServlet {

        @Override
        protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
            ParsedRestRequestURI parsedURI = new RestRequestURIParser(request).parse();
            response.setStatus(200);
            response.getWriter().write(request.getMethod() + " " + parsedURI.getApiName() + "/"
                    + parsedURI.getResourceName()
                    + (parsedURI.getResourceQualifiers() != null ? "/" + parsedURI.getResourceQualifiers() : ""));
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
