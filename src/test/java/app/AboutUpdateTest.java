package app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class AboutUpdateTest extends DbTest {
    @Autowired MockMvc mvc;
    @MockitoBean Updates updates;
    @MockitoBean DockerUpdates dockerUpdates;

    @Test
    void openingSettingsDoesNotForceAnUpdateCheck() throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        mvc.perform(get("/kinds").session(session)).andExpect(status().isOk());
        verifyNoInteractions(updates);

        jdbc.update("UPDATE users SET role='admin' WHERE id=?", uid);
        mvc.perform(get("/kinds").session(session)).andExpect(status().isOk());
        verify(updates).available();
        verify(updates, never()).checkNow();
    }

    @Test
    void manualCheckRequiresAnAdministratorAndWorksWithAutomaticChecksOff() throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        mvc.perform(post("/about/update-check-now").session(session)).andExpect(status().isForbidden());

        jdbc.update("UPDATE users SET role='admin' WHERE id=?", uid);
        when(updates.state()).thenReturn("off");
        when(updates.checkNow()).thenReturn("available", "failed");
        when(updates.latest()).thenReturn(new Updates.Release("2.0.0", "https://example.org/release"));
        when(dockerUpdates.enabled()).thenReturn(true);

        var result = mvc.perform(post("/about/update-check-now").session(session))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/about");
        String page = mvc.perform(get("/about").session(session).flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("action=\"/about/update-check-now\"", "action=\"/about/update\"",
                "onchange=\"saveUpdateCheck(this)\">", "value=\"2.0.0\"");

        when(updates.availableRelease()).thenReturn(new Updates.Release("2.0.0", "https://example.org/release"));
        when(dockerUpdates.request("2.0.0")).thenReturn("manual-update");
        mvc.perform(post("/about/update").session(session).param("version", "2.0.0"))
                .andExpect(status().isAccepted());

        result = mvc.perform(post("/about/update-check-now").session(session))
                .andExpect(status().is3xxRedirection()).andReturn();
        page = mvc.perform(get("/about").session(session).flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("action=\"/about/update\"");
        assertThat(result.getFlashMap().get("manualUpdateState")).isEqualTo("failed");
        verify(updates, never()).setEnabled(anyBoolean());
    }

    @Test
    void dockerUpdateRequiresAnAdministratorAndAnAvailableVersion() throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        when(dockerUpdates.enabled()).thenReturn(true);
        var release = new Updates.Release("2.0.0", "https://example.org/release");
        when(updates.availableRelease()).thenReturn(release);
        when(updates.state()).thenReturn("available");
        when(updates.latest()).thenReturn(release);
        mvc.perform(post("/about/update").session(session).param("version", "2.0.0"))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET role='admin' WHERE id=?", uid);
        String page = mvc.perform(get("/about").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("action=\"/about/update\"");
        mvc.perform(post("/about/update").session(session).param("version", "3.0.0"))
                .andExpect(status().isBadRequest());
        when(dockerUpdates.request("2.0.0")).thenReturn("request-id");
        mvc.perform(post("/about/update").session(session).param("version", "2.0.0"))
                .andExpect(status().isAccepted()).andExpect(header().string("X-Update-Request", "request-id"));
        verify(dockerUpdates).request("2.0.0");
    }

    @Test
    void dockerUpdaterPublishesOnlyOnePendingRequest(@TempDir Path folder) throws Exception {
        Path inbox = Files.createDirectory(folder.resolve("inbox"));
        Files.createDirectory(folder.resolve("status"));
        var updater = new DockerUpdates(folder.toString());
        String id = updater.request("2.0.0");
        assertThatThrownBy(() -> updater.request("2.0.1")).isInstanceOf(java.io.IOException.class);
        assertThat(Files.readString(inbox.resolve("request"))).isEqualTo(id + " 2.0.0\n");
    }

    @Test
    void headerCanFetchAReleaseThatArrivesAfterRendering() throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        mvc.perform(get("/about/update-indicator").session(session)).andExpect(status().isForbidden());

        jdbc.update("UPDATE users SET role='admin' WHERE id=?", uid);
        String page = mvc.perform(get("/about").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).containsPattern("<a class=\"update\"[^>]*hidden=\"hidden\">");
        mvc.perform(get("/about/update-indicator").session(session))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.version").doesNotExist());

        var release = mock(Updates.Release.class);
        when(release.version()).thenReturn("2.0.0");
        when(release.url()).thenReturn("https://example.org/release");
        when(updates.available()).thenReturn(release);
        mvc.perform(get("/about/update-indicator").session(session).cookie(new Cookie("lang", "en")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value("2.0.0"))
                .andExpect(jsonPath("$.url").value(release.url())).andExpect(jsonPath("$.external").value(true))
                .andExpect(jsonPath("$.title").isNotEmpty());

        when(dockerUpdates.enabled()).thenReturn(true);
        mvc.perform(get("/about/update-indicator").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("/about"))
                .andExpect(jsonPath("$.external").value(false));
    }

    @Test
    void automaticChecksDefaultToOnAndStayOffForANewService() {
        assertThat(repo.checkUpdates()).isTrue();
        Http http = mock(Http.class);
        try {
            new Updates(http, repo).setEnabled(false);
            var restarted = new Updates(http, repo);
            restarted.onStart();
            assertThat(restarted.state()).isEqualTo("off");
            assertThat(restarted.available()).isNull();
            verifyNoInteractions(http);
        } finally {
            jdbc.update("DELETE FROM app_settings WHERE id = 1");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void manualChecksFetchFreshReleasesWithoutEnablingAutomaticChecks() throws Exception {
        Repo settings = mock(Repo.class);
        Http http = mock(Http.class);
        var service = new Updates(http, settings);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "url", "https://example.org/latest");
        org.springframework.test.util.ReflectionTestUtils.setField(service, "current", "1.32.1");
        java.net.http.HttpResponse<String> reply = mock(java.net.http.HttpResponse.class);
        when(http.text("https://example.org/latest", "Accept", "application/vnd.github+json")).thenReturn(reply);
        when(reply.statusCode()).thenReturn(200);
        when(reply.body()).thenReturn("{\"tag_name\":\"v1.32.1\"}", "{\"tag_name\":\"v1.32.2\"}");

        assertThat(service.checkNow()).isEqualTo("latest");
        assertThat(service.checkNow()).isEqualTo("available");
        assertThat(service.state()).isEqualTo("off");
        assertThat(service.availableRelease().version()).isEqualTo("1.32.2");
        verify(http, times(2)).text("https://example.org/latest", "Accept", "application/vnd.github+json");
        verify(settings, never()).setCheckUpdates(anyBoolean());
    }

    @Test
    void onlyAdministratorsCanChangeAutomaticChecks() throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        String page = mvc.perform(get("/about").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("name=\"checkUpdates\"");
        clearInvocations(updates);
        mvc.perform(post("/about/update-check").session(session).param("checkUpdates", "false"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(updates);

        jdbc.update("UPDATE users SET role='admin' WHERE id=?", uid);
        when(updates.state()).thenReturn("unknown", "off");
        String enabled = mvc.perform(get("/about").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String disabled = mvc.perform(get("/about").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(enabled).contains("onchange=\"saveUpdateCheck(this)\" checked=\"checked\"",
                "id=\"update-check-error\"");
        assertThat(disabled).contains("onchange=\"saveUpdateCheck(this)\">");
        mvc.perform(post("/about/update-check").session(session).param("checkUpdates", "false"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/about/update-check").session(session).param("checkUpdates", "true"))
                .andExpect(status().isNoContent());
        verify(updates).setEnabled(false);
        verify(updates).setEnabled(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ru", "en"})
    void updateRowHasOneActionForTheUserAndInstallation(String lang) throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        var release = mock(Updates.Release.class);
        when(release.version()).thenReturn("2.0.0");
        when(release.url()).thenReturn("https://example.org/release");
        when(updates.latest()).thenReturn(release);
        when(updates.state()).thenReturn("available");
        String install = lang.equals("ru") ? "Установить 2.0.0 и перезапустить" : "Install 2.0.0 and restart";
        String manual = lang.equals("ru") ? "Примечания к версии 2.0.0" : "Release notes for 2.0.0";
        for (boolean admin : new boolean[]{false, true}) {
            if (admin) jdbc.update("UPDATE users SET role='admin' WHERE id=?", uid);
            for (boolean updaterEnabled : new boolean[]{false, true}) {
                when(dockerUpdates.enabled()).thenReturn(updaterEnabled);
                String html = mvc.perform(get("/about").session(session).cookie(new Cookie("lang", lang)))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                String card = html.substring(html.indexOf("id=\"f-version\""), html.indexOf("</main>"));
                assertThat(card).containsOnlyOnce(lang.equals("ru") ? ">Обновление<" : ">Update<");
                assertThat(card).containsOnlyOnce(admin && updaterEnabled ? install : manual);
                if (admin && updaterEnabled) assertThat(card).contains("action=\"/about/update\"").doesNotContain(release.url(), manual);
                else assertThat(card).contains(release.url()).doesNotContain("action=\"/about/update\"", install);
            }
            if (!admin) mvc.perform(post("/about/update").session(session).param("version", "2.0.0"))
                    .andExpect(status().isForbidden());
        }
    }
    @ParameterizedTest
    @ValueSource(strings = {"ru", "en"})
    void hidesLabelAndActionsWithoutAnAvailableRelease(String lang) throws Exception {
        long uid = newUser();
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        when(updates.state()).thenReturn("latest");
        String page = mvc.perform(get("/about").session(session).cookie(new Cookie("lang", lang)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("for=\"f-update\"", "id=\"f-update\" type=\"text\" readonly",
                lang.equals("ru") ? "Установлена последняя версия" : "You have the latest version");
        for (String state : new String[]{"unknown", "off", "failed", "available"}) {
            when(updates.state()).thenReturn(state);
            var release = state.equals("available") ? null : new Updates.Release("1.0.0", "https://example.org/old");
            when(updates.latest()).thenReturn(release);
            assertRowHidden(session, lang);
        }
        when(updates.latest()).thenReturn(new Updates.Release("2.0.0", ""));
        assertRowHidden(session, lang);
    }

    private void assertRowHidden(MockHttpSession session, String lang) throws Exception {
        String html = mvc.perform(get("/about").session(session).cookie(new Cookie("lang", lang)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String card = html.substring(html.indexOf("id=\"f-version\""), html.indexOf("</main>"));
        assertThat(card).doesNotContain(">Обновление<", ">Update<", "/about/update", "<a ", "<button");
    }

}
