package lk.agentpass.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The React pages are reachable; everything else stays locked down.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SpaPagesTest {

    @Autowired
    private MockMvc mvc;

    @ParameterizedTest
    @FieldSource("lk.agentpass.web.SpaPages#ROUTES")
    void everyPageRouteServesTheReactApp(String route) throws Exception {
        mvc.perform(get(route))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
    }

    @Test
    void anApprovalLinkServesTheReactAppForOneSegmentOnly() throws Exception {
        mvc.perform(get("/approve/Qk3x9_aZ-1")).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/approve/a/b")).andExpect(status().isForbidden());
    }

    @Test
    void otherPathsStayLockedDown() throws Exception {
        mvc.perform(get("/not-a-page")).andExpect(status().isForbidden());
    }
}
