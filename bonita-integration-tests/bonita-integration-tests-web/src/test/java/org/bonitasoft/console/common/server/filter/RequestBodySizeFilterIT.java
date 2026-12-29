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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.commons.io.IOUtils;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.bonitasoft.console.common.server.preferences.properties.SecurityProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks the filter with the way Tomcat reads the bodies and the parameters.
 */
class RequestBodySizeFilterIT {

    private static final int MAX_BODY_SIZE = 40;
    private static final int MAX_FORM_SIZE = 20;
    private static final String JSON = "application/json";
    private static final String FORM = "application/x-www-form-urlencoded";

    @TempDir
    static Path tomcatDir;
    private static Tomcat tomcat;

    @BeforeAll
    static void startTomcat() throws Exception {
        tomcat = new Tomcat();
        tomcat.setPort(0);
        tomcat.setBaseDir(tomcatDir.toString());
        final Context context = tomcat.addContext("/bonita", tomcatDir.toString());

        final FilterDef filterDef = new FilterDef();
        filterDef.setFilterName("RequestBodySizeFilter");
        filterDef.setFilter(filterWithSmallLimits());
        context.addFilterDef(filterDef);
        final FilterMap filterMap = new FilterMap();
        filterMap.setFilterName("RequestBodySizeFilter");
        filterMap.addURLPattern("/*");
        context.addFilterMap(filterMap);

        Tomcat.addServlet(context, "body", new BodyServlet());
        context.addServletMappingDecoded("/body", "body");
        Tomcat.addServlet(context, "parameters", new ParametersServlet());
        context.addServletMappingDecoded("/parameters", "parameters");
        tomcat.start();
    }

    @AfterAll
    static void stopTomcat() throws Exception {
        tomcat.stop();
        tomcat.destroy();
    }

    @Test
    void doFilter_should_give_the_whole_body_up_to_the_limit() throws Exception {
        final String body = "x".repeat(MAX_BODY_SIZE);

        assertThat(post("/body", JSON, announced(body)).body()).isEqualTo(body);
        assertThat(post("/body", JSON, chunked(body)).body()).isEqualTo(body);
    }

    @Test
    void doFilter_should_refuse_a_body_over_the_limit() throws Exception {
        final String body = "x".repeat(MAX_BODY_SIZE + 1);

        assertRefused(post("/body", JSON, announced(body)));
        assertRefused(post("/body", JSON, chunked(body)));
    }

    @Test
    void doFilter_should_give_the_same_parameters_for_a_chunked_form() throws Exception {
        final String form = "a=2&b=%C3%A9+1&c";
        final String expectedParameters = "a=[1, 2] b=[\u00e9 1] c=[]";

        assertThat(post("/parameters?a=1", FORM, announced(form)).body()).isEqualTo(expectedParameters);
        assertThat(post("/parameters?a=1", FORM, chunked(form)).body()).isEqualTo(expectedParameters);
    }

    @Test
    void doFilter_should_refuse_a_form_over_the_limit_of_the_forms() throws Exception {
        final String form = "a=" + "x".repeat(MAX_FORM_SIZE - 1);

        assertRefused(post("/parameters", FORM, announced(form)));
        assertRefused(post("/parameters", FORM, chunked(form)));
    }

    private static void assertRefused(final HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(response.body()).isEmpty();
    }

    private static BodyPublisher announced(final String body) {
        return BodyPublishers.ofString(body);
    }

    private static BodyPublisher chunked(final String body) {
        return BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body.getBytes(UTF_8)));
    }

    private static HttpResponse<String> post(final String path, final String contentType, final BodyPublisher body)
            throws IOException, InterruptedException {
        final URI uri = URI.create("http://localhost:" + tomcat.getConnector().getLocalPort() + "/bonita" + path);
        final HttpRequest request = HttpRequest.newBuilder(uri).version(HttpClient.Version.HTTP_1_1)
                .header("Content-Type", contentType + ";charset=UTF-8").POST(body).build();
        return HttpClient.newHttpClient().send(request, BodyHandlers.ofString(UTF_8));
    }

    private static RequestBodySizeFilter filterWithSmallLimits() {
        return new RequestBodySizeFilter() {

            @Override
            protected SecurityProperties getSecurityProperties() {
                return new SecurityProperties() {

                    @Override
                    public long getRequestBodyMaxSize() {
                        return MAX_BODY_SIZE;
                    }

                    @Override
                    public long getRequestFormMaxSize() {
                        return MAX_FORM_SIZE;
                    }
                };
            }
        };
    }

    private static class BodyServlet extends HttpServlet {

        @Override
        protected void doPost(final HttpServletRequest request, final HttpServletResponse response)
                throws IOException {
            response.getWriter().write(IOUtils.toString(request.getInputStream(), UTF_8));
        }
    }

    private static class ParametersServlet extends HttpServlet {

        @Override
        protected void doPost(final HttpServletRequest request, final HttpServletResponse response)
                throws IOException {
            response.setCharacterEncoding(UTF_8.name());
            response.getWriter().write(request.getParameterMap().entrySet().stream()
                    .map(parameter -> parameter.getKey() + "=" + Arrays.toString(parameter.getValue()))
                    .collect(Collectors.joining(" ")));
        }
    }
}
