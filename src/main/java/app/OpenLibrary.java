package app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Base64;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
class OpenLibrary {
    private final Http http;
    private final ObjectMapper json;

    private final String api;
    private final String covers;

    OpenLibrary(Http http, ObjectMapper json,
                @org.springframework.beans.factory.annotation.Value("${openlibrary.api-url:https://openlibrary.org}") String api,
                @org.springframework.beans.factory.annotation.Value("${openlibrary.covers-url:https://covers.openlibrary.org}") String covers) {
        this.api = api;
        this.covers = covers;
        this.http = http;
        this.json = json;
    }

    static String normalize(String input) {
        String n = input.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.ROOT);
        if (n.matches("[0-9]{9}[0-9X]")) {
            int sum = 0;
            for (int i = 0; i < 10; i++)
                sum += (10 - i) * (n.charAt(i) == 'X' ? 10 : n.charAt(i) - '0');
            if (sum % 11 != 0) return null;
            n = "978" + n.substring(0, 9);
        } else if (!n.matches("97[89][0-9]{10}")) return null;
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (n.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        String canonical = n.substring(0, 12) + (10 - sum % 10) % 10;
        return n.length() == 12 || n.equals(canonical) ? canonical : null;
    }

    record Edition(String title, String authors, String year, String publishers, String cover) {}

    Edition find(String isbn) throws IOException, InterruptedException {
        String key = "ISBN:" + isbn;
        var response = http.text(api + "/api/books?bibkeys=" + key + "&format=json&jscmd=data");
        if (response.statusCode() != 200) throw new IOException("Open Library HTTP " + response.statusCode());
        JsonNode book = json.readTree(response.body()).path(key);
        if (book.isMissingNode() || book.path("title").asText("").isBlank()) return null;
        Matcher year = Pattern.compile("\\b[0-9]{4}\\b").matcher(book.path("publish_date").asText(""));
        String cover = "";
        if (book.has("cover")) {
            try {
                byte[] image = http.image(covers + "/b/isbn/" + isbn + "-L.jpg?default=false");
                if (image != null) cover = "data:" + Repo.imageType(image) + ";base64," + Base64.getEncoder().encodeToString(image);
            } catch (IOException ignored) { /* Metadata is still available without a cover. */ }
        }
        return new Edition(book.path("title").asText(), names(book.path("authors")), year.find() ? year.group() : "",
                names(book.path("publishers")), cover);
    }

    private static String names(JsonNode list) {
        StringJoiner names = new StringJoiner(", ");
        for (JsonNode row : list) {
            String name = row.path("name").asText("");
            if (!name.isBlank()) names.add(name);
        }
        return names.toString();
    }
}
