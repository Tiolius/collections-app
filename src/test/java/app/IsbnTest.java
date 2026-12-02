package app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class IsbnTest extends DbTest {
    static final HttpServer server;
    static {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/books", exchange -> {
                String query = exchange.getRequestURI().getQuery();
                int status = query.contains("9780306406157") ? 503 : 200;
                byte[] body = (query.contains("9780804429573")
                        ? """
                          {"ISBN:9780804429573":{"title":"Edition title","authors":[{"name":"An Author"}],"publish_date":"May 1999"}}
                          """ : "{}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }

    @DynamicPropertySource
    static void source(DynamicPropertyRegistry r) {
        r.add("openlibrary.api-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stop() { server.stop(0); }

    @Autowired MockMvc mvc;

    @Test
    void normalizationChecksBothChecksumsAndBookPrefix() {
        assertThat(OpenLibrary.normalize(" 0-8044-2957-x ")).isEqualTo("9780804429573");
        assertThat(OpenLibrary.normalize("979 10 90636 07 1")).isEqualTo("9791090636071");
        for (String invalid : new String[]{"0-8044-2957-1", "9780804429574", "4006381333931", "978080442957", "abc"})
            assertThat(OpenLibrary.normalize(invalid)).isNull();
    }

    @Test
    void reviewsEditionAndOffersOwnMatchEvenDuringOutage() throws Exception {
        long uid = newUser(), other = newUser();
        long cid = newCollection(uid, "Shelf", "Книги"), foreign = newCollection(other, "Private shelf", "Книги");
        repo.setIsbn(newItem(other, foreign, form("Private book")), "9780306406157");
        var session = new MockHttpSession();
        session.setAttribute("uid", uid);
        session.setAttribute(WebController.SESSION_PW, repo.user(uid).passwordHash());
        String url = "/collections/" + cid + "/isbn";
        String found = mvc.perform(get(url).session(session).param("number", "080442957X"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(found).contains("Edition title", "An Author", "1999", "9780804429573");
        assertThat(repo.isbnMatches(uid, "9780804429573")).isEmpty();
        mvc.perform(multipart("/collections/" + cid + "/items/new").session(session)
                .header("Sec-Fetch-Site", "same-origin").param("name", "Manual book").param("isbn", "0306406152"))
                .andExpect(status().is3xxRedirection());
        var match = repo.isbnMatches(uid, "9780306406157").getFirst();
        String offline = mvc.perform(get(url).session(session).param("number", "9780306406157"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(offline).contains("Open Library недоступна", "Shelf — Manual book", "/items/" + match.id() + "/edit",
                "Добавить ещё один экземпляр").doesNotContain("Private book", "Private shelf");
        String missing = mvc.perform(get(url).session(session).param("number", "9780131103627"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(missing).contains("Издание не найдено", "isbn-draft");
    }
}
