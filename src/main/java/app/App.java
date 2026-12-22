package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class App {
    public static void main(String[] args) throws IOException {
        var dataDir = Path.of(System.getProperty("DATA_DIR", System.getenv().getOrDefault("DATA_DIR", "/data")));
        Files.createDirectories(dataDir);
        DataReset.resetIfOld(dataDir);
        SpringApplication.run(App.class, args);
    }
}
