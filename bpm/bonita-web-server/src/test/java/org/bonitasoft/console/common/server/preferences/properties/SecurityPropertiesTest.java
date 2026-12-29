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
package org.bonitasoft.console.common.server.preferences.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.bonitasoft.console.common.server.preferences.properties.SecurityProperties.DEFAULT_REQUEST_BODY_MAX_SIZE_IN_MB;
import static org.bonitasoft.console.common.server.preferences.properties.SecurityProperties.DEFAULT_REQUEST_FORM_MAX_SIZE_IN_MB;
import static org.bonitasoft.console.common.server.preferences.properties.SecurityProperties.REQUEST_BODY_MAX_SIZE;
import static org.bonitasoft.console.common.server.preferences.properties.SecurityProperties.REQUEST_FORM_MAX_SIZE;
import static org.bonitasoft.console.common.server.preferences.properties.SecurityProperties.SANITIZER_PROTECTION;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import org.junit.Test;

public class SecurityPropertiesTest {

    private final SecurityProperties securityProperties = spy(new SecurityProperties());

    @Test
    public void invalid_or_absent_sanitizer_conf_should_be_enabled() {
        doReturn(null).when(securityProperties).getPlatformProperty(SANITIZER_PROTECTION);
        assertThat(securityProperties.isSanitizerProtectionEnabled()).isTrue();

        doReturn("").when(securityProperties).getPlatformProperty(SANITIZER_PROTECTION);
        assertThat(securityProperties.isSanitizerProtectionEnabled()).isTrue();

        doReturn("true").when(securityProperties).getPlatformProperty(SANITIZER_PROTECTION);
        assertThat(securityProperties.isSanitizerProtectionEnabled()).isTrue();
    }

    @Test
    public void sanitizer_should_be_disabled_for_false_value_whatever_the_case() {
        doReturn("false").when(securityProperties).getPlatformProperty(SANITIZER_PROTECTION);
        assertThat(securityProperties.isSanitizerProtectionEnabled()).isFalse();

        doReturn("falSE").when(securityProperties).getPlatformProperty(SANITIZER_PROTECTION);
        assertThat(securityProperties.isSanitizerProtectionEnabled()).isFalse();
    }

    @Test
    public void getRequestBodyMaxSize_should_convert_the_configured_megabytes_to_bytes() {
        doReturn(" 3 ").when(securityProperties).getPlatformProperty(REQUEST_BODY_MAX_SIZE);

        assertThat(securityProperties.getRequestBodyMaxSize()).isEqualTo(3L * 1024 * 1024);
    }

    @Test
    public void getRequestBodyMaxSize_should_support_a_size_over_2_gigabytes() {
        doReturn("4096").when(securityProperties).getPlatformProperty(REQUEST_BODY_MAX_SIZE);

        assertThat(securityProperties.getRequestBodyMaxSize()).isEqualTo(4L * 1024 * 1024 * 1024);
    }

    @Test
    public void getRequestBodyMaxSize_should_return_the_default_size_when_the_property_is_absent_or_invalid() {
        long defaultSize = DEFAULT_REQUEST_BODY_MAX_SIZE_IN_MB * 1024L * 1024L;

        for (String value : new String[] { null, "", "abc", "1.5", "0", "-1", "99999999999" }) {
            doReturn(value).when(securityProperties).getPlatformProperty(REQUEST_BODY_MAX_SIZE);
            assertThat(securityProperties.getRequestBodyMaxSize()).as("size for the value '%s'", value)
                    .isEqualTo(defaultSize);
        }
    }

    @Test
    public void getRequestFormMaxSize_should_return_the_configured_size_or_the_default_one() {
        doReturn("7").when(securityProperties).getPlatformProperty(REQUEST_FORM_MAX_SIZE);
        assertThat(securityProperties.getRequestFormMaxSize()).isEqualTo(7L * 1024 * 1024);

        doReturn(null).when(securityProperties).getPlatformProperty(REQUEST_FORM_MAX_SIZE);
        assertThat(securityProperties.getRequestFormMaxSize())
                .isEqualTo(DEFAULT_REQUEST_FORM_MAX_SIZE_IN_MB * 1024L * 1024L);
    }
}
