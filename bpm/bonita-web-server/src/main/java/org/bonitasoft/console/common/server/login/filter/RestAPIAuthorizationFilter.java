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

import java.io.IOException;
import java.util.Optional;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.apache.commons.fileupload.servlet.ServletFileUpload;
import org.apache.commons.io.IOUtils;
import org.bonitasoft.console.common.server.filter.ExcludingPatternFilter;
import org.bonitasoft.console.common.server.filter.MultiReadHttpServletRequest;
import org.bonitasoft.console.common.server.filter.URLExcludePattern;
import org.bonitasoft.console.common.server.login.servlet.PlatformLoginServlet;
import org.bonitasoft.console.common.server.preferences.properties.PropertiesFactory;
import org.bonitasoft.console.common.server.utils.SessionUtil;
import org.bonitasoft.engine.api.TenantAPIAccessor;
import org.bonitasoft.engine.api.permission.APICallContext;
import org.bonitasoft.engine.exception.*;
import org.bonitasoft.engine.session.APISession;
import org.bonitasoft.engine.session.InvalidSessionException;
import org.bonitasoft.engine.session.PlatformSession;
import org.bonitasoft.web.rest.server.framework.utils.ParsedRestRequestURI;
import org.bonitasoft.web.rest.server.framework.utils.RestRequestURIParser;
import org.bonitasoft.web.toolkit.client.common.exception.api.APIException;
import org.bonitasoft.web.toolkit.client.common.exception.api.APIMalformedUrlException;
import org.bonitasoft.web.toolkit.client.common.i18n.model.I18nLocaleDefinition;
import org.bonitasoft.web.toolkit.client.common.session.SessionDefinition;
import org.bonitasoft.web.toolkit.client.data.APIID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author Zhiheng Yang, Chong Zhao
 * @author Baptiste Mesta
 * @author Anthony Birembaut
 */
public class RestAPIAuthorizationFilter extends ExcludingPatternFilter {

    public static final String PLATFORM_API_URI_REGEXP = "^/(API|APIToolkit)/platform/.*";

    protected static final String AUTHORIZATION_FILTER_EXCLUDED_PAGES_PATTERN = "^/(bonita/)?((apps/.+/)|(portal/resource/.+/))?(API|APIToolkit)/system/(i18ntranslation|feature)/?$";

    /**
     * Request attribute holding the last resource this filter authorized for the request,
     * as described by {@link #getRequestedResource(HttpServletRequest)}
     */
    protected static final String AUTHORIZED_RESOURCE_ATTRIBUTE = RestAPIAuthorizationFilter.class.getName()
            + ".AUTHORIZED_RESOURCE";

    /**
     * The resources of the default exclude pattern, wherever they are in the URL. They are read-only.
     */
    private static final URLExcludePattern READ_ONLY_PUBLIC_RESOURCES = new URLExcludePattern(
            "/(API|APIToolkit)/system/(i18ntranslation|feature)");

    /**
     * Logger
     */
    protected static final Logger LOGGER = LoggerFactory.getLogger(RestAPIAuthorizationFilter.class.getName());

    /**
     * Writing on a read-only public resource is always checked, even if the exclude pattern matches.
     */
    @Override
    public void excludePatternFiltering(final ServletRequest request, final ServletResponse response,
            final FilterChain chain)
            throws IOException, ServletException {
        if (isWriteOnReadOnlyResource((HttpServletRequest) request)) {
            proceedWithFiltering(request, response, chain);
        } else {
            super.excludePatternFiltering(request, response, chain);
        }
    }

    @Override
    public void proceedWithFiltering(ServletRequest request, ServletResponse response, FilterChain chain)
            throws ServletException {
        HttpServletRequest httpServletRequest = (HttpServletRequest) request;
        final Object previouslyAuthorizedResource = request.getAttribute(AUTHORIZED_RESOURCE_ATTRIBUTE);
        try {
            // body of multi-parts requests is not needed when checking permissions
            if (!ServletFileUpload.isMultipartContent(httpServletRequest)) {
                //we need to use a MultiReadHttpServletRequest wrapper in order to be able to get the input stream twice (in the filter and in the API servlet)
                //a forward checked again is wrapped again: a filter that ran since the first pass may have wrapped the request with a body that can only be read once
                httpServletRequest = new MultiReadHttpServletRequest(httpServletRequest);
            }
            String pathInfo = Optional.ofNullable(httpServletRequest.getPathInfo()).orElse("");
            String requestPath = httpServletRequest.getServletPath() + pathInfo;
            HttpServletResponse httpServletResponse = (HttpServletResponse) response;
            boolean isAuthorized;
            if (requestPath.matches(PLATFORM_API_URI_REGEXP)) {
                isAuthorized = platformAPIsCheck(httpServletRequest, httpServletResponse);
            } else {
                isAuthorized = tenantAPIsCheck(httpServletRequest, httpServletResponse);
            }
            if (isAuthorized) {
                rememberAuthorizedResource(httpServletRequest);
                chain.doFilter(httpServletRequest, response);
            } else if (previouslyAuthorizedResource != null) {
                LOGGER.warn("Access to {} refused after an internal forward of a request authorized for {}",
                        stripLineBreaks(getRequestedResource(httpServletRequest)),
                        stripLineBreaks(previouslyAuthorizedResource.toString()));
            }
        } catch (final InvalidSessionException e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Invalid Bonita engine session: {}", e.getMessage());
            }
            SessionUtil.sessionLogout(httpServletRequest.getSession());
            ((HttpServletResponse) response).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        } catch (final TenantStatusException e) {
            if (LOGGER.isInfoEnabled()) {
                LOGGER.info("Platform is probably under Maintenance : {}", e.getMessage());
            }
            ((HttpServletResponse) response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        } catch (final Exception e) {
            if (LOGGER.isErrorEnabled()) {
                LOGGER.error(e.getMessage(), e);
            }
            if (e instanceof APIException) {
                throw new ServletException(e);
            } else {
                //wrap exception in APIException to avoid disclose too much information
                throw new ServletException(new APIException(e));
            }
        }
    }

    /**
     * A later dispatch of the request, such as the FORWARD done by the URL rewrite filter or by the
     * application and page servlets, reaches the servlet that really serves the call: its target is
     * checked again unless it is the resource already authorized for this request.
     * <p>
     * A forward to the resource already authorized is accepted because the URL rewrite rules and the
     * routers keep the method, the query string and the body of the request: a forward changing them
     * must change the resource too, or be checked otherwise.
     * <p>
     * The target of an INCLUDE dispatch is never checked: during an include, the servlet path and path
     * info of the request are those of the including request, so a check, when it happens (no resource
     * authorized yet), is about the including resource.
     */
    @Override
    protected boolean mustFilterAgain(final HttpServletRequest request) {
        final Object authorizedResource = request.getAttribute(AUTHORIZED_RESOURCE_ATTRIBUTE);
        if (authorizedResource == null) {
            // nothing authorized yet for this request, e.g. its first dispatch matched the exclude pattern
            return true;
        }
        final String requestedResource = getRequestedResource(request);
        if (authorizedResource.equals(requestedResource)) {
            return false;
        }
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("Internal forward to {} of a request authorized for {}: checking the permissions again",
                    stripLineBreaks(requestedResource), stripLineBreaks(authorizedResource.toString()));
        }
        return true;
    }

    private void rememberAuthorizedResource(final HttpServletRequest request) {
        final String authorizedResource = getRequestedResource(request);
        if (authorizedResource != null) {
            request.setAttribute(AUTHORIZED_RESOURCE_ATTRIBUTE, authorizedResource);
        } else {
            request.removeAttribute(AUTHORIZED_RESOURCE_ATTRIBUTE);
        }
    }

    /**
     * @return the method, API name, resource name and resource id targeted by the current dispatch
     *         of the request, or null if its URL cannot be parsed
     */
    protected String getRequestedResource(final HttpServletRequest request) {
        // The platform or tenant type of the API is not part of the resource: legitimate calls to
        // /portal/custom-page/API/platform/... are checked as tenant APIs, then forwarded to
        // /APIToolkit/platform/..., checked as platform APIs, which would require a platform session.
        try {
            final ParsedRestRequestURI parsedURI = new RestRequestURIParser(request).parse();
            final APIID resourceQualifiers = parsedURI.getResourceQualifiers();
            return request.getMethod() + " " + parsedURI.getApiName() + "/" + parsedURI.getResourceName()
                    + (resourceQualifiers != null ? "/" + resourceQualifiers : "");
        } catch (final RuntimeException e) {
            // a dispatch whose target is unknown gets a full permission check
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Unable to parse the REST API request URL: {}", stripLineBreaks(e.getMessage()));
            }
            return null;
        }
    }

    private static String stripLineBreaks(final String value) {
        return value == null ? null : value.replaceAll("[\\r\\n]", "_");
    }

    protected boolean tenantAPIsCheck(final HttpServletRequest httpRequest, final HttpServletResponse httpResponse)
            throws ServletException, IOException {
        final APISession apiSession = (APISession) httpRequest.getSession()
                .getAttribute(SessionUtil.API_SESSION_PARAM_KEY);
        try {
            if (apiSession == null) {
                httpResponse.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                httpResponse.flushBuffer();
                return false;
            } else if (!checkPermissions(httpRequest)) {
                httpResponse.setStatus(HttpServletResponse.SC_FORBIDDEN);
                httpResponse.flushBuffer();
                return false;
            } else {
                return true;
            }
        } catch (APIMalformedUrlException e) {
            LOGGER.info("Malformed API URL: {}", e.getMessage());
            httpResponse.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            httpResponse.flushBuffer();
            return false;
        } catch (InvalidSessionException e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Invalid Bonita engine session.", e);
            }
            httpResponse.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            SessionUtil.sessionLogout(httpRequest.getSession());
            httpResponse.flushBuffer();
            return false;
        }
    }

    protected boolean platformAPIsCheck(final HttpServletRequest httpRequest, final HttpServletResponse httpResponse) {
        final PlatformSession platformSession = (PlatformSession) httpRequest.getSession()
                .getAttribute(PlatformLoginServlet.PLATFORM_SESSION_PARAM_KEY);
        if (platformSession != null) {
            return true;
        } else {
            httpResponse.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
    }

    protected boolean checkPermissions(final HttpServletRequest request) throws ServletException {
        final ParsedRestRequestURI parsedURI = new RestRequestURIParser(request).parse();
        return checkPermissions(request, parsedURI.getApiName(), parsedURI.getResourceName(),
                parsedURI.getResourceQualifiers());
    }

    protected boolean checkPermissions(final HttpServletRequest request, final String apiName,
            final String resourceName, final APIID resourceQualifiers)
            throws ServletException {
        final String method = request.getMethod();
        final HttpSession session = request.getSession();
        // userPermissions are of type: "organization_visualization"
        //        @SuppressWarnings("unchecked") final Set<String> userPermissions = (Set<String>) session.getAttribute(SessionUtil.PERMISSIONS_SESSION_PARAM_KEY);
        final APISession apiSession = (APISession) session.getAttribute(SessionUtil.API_SESSION_PARAM_KEY);

        final boolean apiAuthorizationsCheckEnabled = isApiAuthorizationsCheckEnabled();
        if (!apiAuthorizationsCheckEnabled || apiSession.isTechnicalUser()) {
            return true;
        }
        final String resourceQualifiersAsString = resourceQualifiers != null ? resourceQualifiers.toString() : null;
        final String body = getRequestBody(request);
        final APICallContext apiCallContext = new APICallContext(method, apiName, resourceName,
                resourceQualifiersAsString, request.getQueryString(), body);
        if (isAlwaysAuthorizedResource(apiCallContext)) {
            return true;
        }
        try {
            return enginePermissionsCheck(apiCallContext, apiSession);
        } catch (BonitaException e) {
            throw new ServletException(e);
        }
    }

    protected boolean isAlwaysAuthorizedResource(final APICallContext apiCallContext) {
        return apiCallContext.isGET()
                && (isSingleResourceCall(apiCallContext, SessionDefinition.TOKEN)
                        || isSingleResourceCall(apiCallContext, I18nLocaleDefinition.TOKEN));
    }

    private boolean isSingleResourceCall(final APICallContext apiCallContext, final String authorizedResourceName) {
        return authorizedResourceName.equals(apiCallContext.getResourceName())
                && "system".equals(apiCallContext.getApiName());
    }

    protected String getRequestBody(final HttpServletRequest request) throws ServletException {
        try {
            // body of multi-parts requests is not needed when checking permissions
            if (ServletFileUpload.isMultipartContent(request)) {
                if (LOGGER.isDebugEnabled()) {
                    LOGGER.debug("[Multi-Part Request] not adding body to APIContext");
                }
                return null;
            }
            final ServletInputStream inputStream = request.getInputStream();
            return IOUtils.toString(inputStream, request.getCharacterEncoding());
        } catch (final IOException e) {
            throw new ServletException(e);
        }
    }

    protected boolean isApiAuthorizationsCheckEnabled() {
        return PropertiesFactory.getSecurityProperties().isAPIAuthorizationsCheckEnabled();
    }

    protected boolean enginePermissionsCheck(final APICallContext apiCallContext, final APISession apiSession)
            throws ServerAPIException, BonitaHomeNotSetException, UnknownAPITypeException, ExecutionException {
        return TenantAPIAccessor.getPermissionAPI(apiSession).isAuthorized(apiCallContext);
    }

    private static boolean isWriteOnReadOnlyResource(final HttpServletRequest request) {
        return !isReadMethod(request.getMethod())
                && READ_ONLY_PUBLIC_RESOURCES.matchExcludePatterns(request.getRequestURL().toString());
    }

    private static boolean isReadMethod(final String method) {
        return "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
    }

    @Override
    public String getDefaultExcludedPages() {
        return AUTHORIZATION_FILTER_EXCLUDED_PAGES_PATTERN;
    }
}
