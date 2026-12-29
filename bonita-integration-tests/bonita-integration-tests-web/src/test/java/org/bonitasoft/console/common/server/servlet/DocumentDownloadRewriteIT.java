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
package org.bonitasoft.console.common.server.servlet;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import javax.servlet.Filter;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks the rewriting of the document download URLs in an embedded Tomcat, with the urlrewrite.xml of the web
 * application: the permissions are checked on the query string of the rewritten request, so it must contain the
 * parameters that the servlet reads.
 */
class DocumentDownloadRewriteIT {

    private static final Path WEBAPP = Path.of("../../bpm/bonita-web-server/src/main/webapp");
    private static final String CUSTOM_PAGE_URL = "/portal/custom-page/custompage_myPage/documentDownload";
    private static final String CUSTOM_PAGE_API_URL = "/portal/custom-page/API/documentDownload";
    private static final String APPLICATION_URL = "/portal/resource/app/myApp/home/content/documentDownload";
    private static final String CHECKED_PARAMETERS = "checkedParameters";

    @TempDir
    static Path tomcatDir;
    private static Tomcat tomcat;

    @BeforeAll
    static void startTomcat() throws Exception {
        assertThat(WEBAPP.resolve("WEB-INF/urlrewrite.xml")).exists();
        tomcat = new Tomcat();
        tomcat.setPort(0);
        tomcat.setBaseDir(tomcatDir.toString());
        final Context context = tomcat.addContext("/bonita", WEBAPP.toAbsolutePath().normalize().toString());

        // same order and dispatchers as in web.xml
        final FilterDef authorizationFilter = new FilterDef();
        authorizationFilter.setFilter(parametersReadByThePermissionRules());
        addFilter(context, "RestAPIAuthorizationFilter", authorizationFilter, "/portal/documentDownload");
        final FilterDef rewriteFilter = new FilterDef();
        rewriteFilter.setFilterClass("org.tuckey.web.filters.urlrewrite.UrlRewriteFilter");
        addFilter(context, "UrlRewriteFilter", rewriteFilter, "/*");

        addServlet(context, "documentDownload", "/portal/documentDownload", new ParametersServlet());
        addServlet(context, "default", "/", new NotFoundServlet());
        tomcat.start();
    }

    @AfterAll
    static void stopTomcat() throws Exception {
        tomcat.stop();
        tomcat.destroy();
    }

    @Test
    void rewrite_should_give_the_same_parameters_to_the_permission_rules_and_to_the_servlet() throws Exception {
        for (final String path : List.of("/portal/documentDownload", CUSTOM_PAGE_URL, CUSTOM_PAGE_API_URL,
                APPLICATION_URL)) {
            assertThat(get(path + "?document=2")).as(path).isEqualTo("checked={document=2} read={document=2}");
            assertThat(get(path + "?fileName=my%20file.txt&contentStorageId=2")).as(path)
                    .isEqualTo("checked={contentStorageId=2, fileName=my file.txt} "
                            + "read={contentStorageId=2, fileName=my file.txt}");
            assertThat(get(path)).as(path).isEqualTo("checked={} read={}");
        }
    }

    @Test
    void rewrite_should_not_read_parameters_in_the_path() throws Exception {
        for (final String path : List.of(CUSTOM_PAGE_URL, CUSTOM_PAGE_API_URL, APPLICATION_URL)) {
            for (final String end : List.of("document=1", "document=1?document=2", "/document=1?document=2")) {
                assertThat(get(path + end)).as(path + end).isEqualTo("not found");
            }
        }
    }

    private static String get(final String path) throws IOException, InterruptedException {
        final URI uri = URI.create("http://localhost:" + tomcat.getConnector().getLocalPort() + "/bonita" + path);
        return HttpClient.newHttpClient()
                .send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private static Filter parametersReadByThePermissionRules() {
        return (request, response, chain) -> {
            final APICallContext context = new APICallContext("GET", "portal", "documentDownload", null,
                    ((HttpServletRequest) request).getQueryString(), null);
            request.setAttribute(CHECKED_PARAMETERS, firstValues(context.getParameters()));
            chain.doFilter(request, response);
        };
    }

    private static Map<String, String> firstValues(final Map<String, String[]> parameters) {
        return parameters.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue()[0], (a, b) -> a, TreeMap::new));
    }

    private static void addFilter(final Context context, final String name, final FilterDef filterDef,
            final String urlPattern) {
        filterDef.setFilterName(name);
        context.addFilterDef(filterDef);
        final FilterMap filterMap = new FilterMap();
        filterMap.setFilterName(name);
        filterMap.addURLPattern(urlPattern);
        filterMap.setDispatcher("REQUEST");
        filterMap.setDispatcher("FORWARD");
        context.addFilterMap(filterMap);
    }

    private static void addServlet(final Context context, final String name, final String urlPattern,
            final HttpServlet servlet) {
        Tomcat.addServlet(context, name, servlet);
        context.addServletMappingDecoded(urlPattern, name);
    }

    private static class ParametersServlet extends HttpServlet {

        @Override
        protected void doGet(final HttpServletRequest request, final HttpServletResponse response) throws IOException {
            response.getWriter().write("checked=" + request.getAttribute(CHECKED_PARAMETERS) + " read="
                    + firstValues(request.getParameterMap()));
        }
    }

    private static class NotFoundServlet extends HttpServlet {

        @Override
        protected void doGet(final HttpServletRequest request, final HttpServletResponse response) throws IOException {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.getWriter().write("not found");
        }
    }
}
