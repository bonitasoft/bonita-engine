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
package org.bonitasoft.web.rest.server.api.bpm.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.bonitasoft.engine.api.PlatformAPIAccessor;
import org.bonitasoft.engine.api.TemporaryContentAPI;
import org.bonitasoft.engine.bpm.contract.ContractViolationException;
import org.bonitasoft.engine.bpm.contract.Type;
import org.bonitasoft.engine.bpm.process.impl.ContractDefinitionBuilder;
import org.bonitasoft.engine.bpm.process.impl.ProcessDefinitionBuilder;
import org.bonitasoft.engine.exception.BonitaException;
import org.bonitasoft.engine.io.FileContent;
import org.bonitasoft.test.toolkit.bpm.TestProcess;
import org.bonitasoft.web.rest.server.SpringWebConfiguration;
import org.bonitasoft.web.rest.server.api.SpringRestResponseEntityExceptionHandler;
import org.bonitasoft.web.test.AbstractConsoleTest;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Runs the real controller against a real engine: the exception the global handler receives is the one the engine
 * throws,
 * with the login of the connected user in its context.
 */
public class ProcessInstantiationControllerIT extends AbstractConsoleTest {

    private MockMvc mockMvc;

    @Override
    public void consoleTestSetUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ProcessInstantiationController())
                .setControllerAdvice(new SpringRestResponseEntityExceptionHandler())
                .setMessageConverters(
                        SpringWebConfiguration.createBonitaMessageConverters().toArray(HttpMessageConverter<?>[]::new))
                .build();
    }

    @Test
    public void should_return_explanations_and_not_the_login_when_contract_is_violated() throws Exception {
        //given
        final TestProcess process = deployProcess("processWithTextInput", contract -> contract);

        //when
        final MockHttpServletResponse response = instantiate(process, "{\"nameInst\":\"aa\"}");

        //then
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).doesNotContain("USERNAME=", getInitiator().getUserName());
        final ObjectMapper mapper = new ObjectMapper();
        assertThat(mapper.readTree(response.getContentAsString())).isEqualTo(mapper.createObjectNode()
                .put("exception", ContractViolationException.class.toString())
                .put("message", "Error while validating constraints")
                .set("explanations", mapper.createArrayNode().add("nameInst minimum length is 4 ")));
    }

    @Test
    public void should_return_the_violation_in_json_when_the_client_does_not_accept_json() throws Exception {
        //given
        final TestProcess process = deployProcess("processCalledWithTextAccept", contract -> contract);

        //when
        final MockHttpServletResponse response = mockMvc
                .perform(instantiationRequest(process, "{\"nameInst\":\"aa\"}").accept(MediaType.TEXT_PLAIN))
                .andReturn().getResponse();

        //then
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getContentAsString()).contains("nameInst minimum length is 4 ");
    }

    @Test
    public void should_keep_the_uploaded_file_until_the_process_is_started() throws Exception {
        //given
        final TestProcess process = deployProcess("processWithFileInput",
                contract -> contract.addFileInput("doc", "a document"));
        final TemporaryContentAPI temporaryContentAPI = PlatformAPIAccessor.getTemporaryContentAPI();
        final String fileKey = temporaryContentAPI.storeTempFile(new FileContent("doc.txt",
                new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8)), "text/plain"));
        final String body = """
                {"nameInst":"%s","doc":{"filename":"doc.txt","tempPath":"%s","contentType":"text/plain"}}""";

        //when
        final MockHttpServletResponse violation = instantiate(process, body.formatted("aa", fileKey));
        final MockHttpServletResponse corrected = instantiate(process, body.formatted("aaaa", fileKey));

        //then
        assertThat(violation.getStatus()).isEqualTo(400);
        assertThat(corrected.getStatus()).as(corrected.getContentAsString()).isEqualTo(200);
        assertThatThrownBy(() -> temporaryContentAPI.retrieveTempFile(fileKey)).isInstanceOf(BonitaException.class);

        // The process runs asynchronously: let it finish, otherwise it can complete while the engine rule deletes the
        // instances left by the test, which then fails on an instance that no longer exists
        await("process instance to finish").until(() -> process.listAllOpenCases().isEmpty());
    }

    private TestProcess deployProcess(final String name,
            final UnaryOperator<ContractDefinitionBuilder> additionalInputs) {
        final ProcessDefinitionBuilder builder = new ProcessDefinitionBuilder()
                .createNewInstance(name, "1.0");
        builder.addActor("employee", true);
        builder.addAutomaticTask("step1");
        additionalInputs.apply(builder.addContract().addInput("nameInst", Type.TEXT, "name"))
                .addConstraint("minLength", "nameInst.length() > 3", "nameInst minimum length is 4 ", "nameInst");
        final TestProcess process = new TestProcess(builder);
        process.addActor(getInitiator()).enable();
        return process;
    }

    private MockHttpServletResponse instantiate(final TestProcess process, final String body) throws Exception {
        return mockMvc.perform(instantiationRequest(process, body)).andReturn().getResponse();
    }

    private MockHttpServletRequestBuilder instantiationRequest(final TestProcess process, final String body) {
        return post("/APISpringInternal/bpm/process/" + process.getId() + "/instantiation")
                .sessionAttr(API_SESSION_PARAM_KEY, getInitiator().getSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }
}
