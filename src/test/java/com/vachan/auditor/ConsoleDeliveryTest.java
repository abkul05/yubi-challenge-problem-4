package com.vachan.auditor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The React console is the only UI: one prebuilt shell, self-contained assets, legacy routes redirected. */
@SpringBootTest
@AutoConfigureMockMvc
class ConsoleDeliveryTest {
    private static final Path STATIC = Path.of("src/main/resources/static");

    @Autowired
    private MockMvc mvc;

    @Test
    void rootServesTheReactShellUncached() throws Exception {
        String html = mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("text/html")))
                .andExpect(header().string("Cache-Control", containsString("no-cache")))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("<div id=\"root\"").contains("/assets/dashboard-");
    }

    @Test
    void everyAssetTheShellReferencesResolves() throws Exception {
        String html = Files.readString(STATIC.resolve("dashboard.html"));
        Matcher m = Pattern.compile("(?:src|href)=\"(/assets/[^\"]+)\"").matcher(html);
        List<String> assets = new ArrayList<>();
        while (m.find()) {
            assets.add(m.group(1));
        }
        assertThat(assets).as("the shell links its JS and CSS").anyMatch(a -> a.endsWith(".js")).anyMatch(a -> a.endsWith(".css"));
        for (String a : assets) {
            mvc.perform(get(a)).andExpect(status().isOk());
        }
        // fonts and images the bundle imports must ship too
        String css = Files.readString(STATIC.resolve(assets.stream().filter(a -> a.endsWith(".css")).findFirst().orElseThrow().substring(1)));
        Matcher u = Pattern.compile("url\\(\"?(/assets/[^\")]+)\"?\\)").matcher(css);
        while (u.find()) {
            mvc.perform(get(u.group(1))).andExpect(status().isOk());
        }
    }

    @Test
    void legacyUiRoutesRedirectToTheConsole() throws Exception {
        for (String path : new String[] {"/ui", "/ui/", "/dashboard", "/dashboard.html"}) {
            mvc.perform(get(path)).andExpect(status().isPermanentRedirect()).andExpect(header().string("Location", "/"));
        }
    }

    @Test
    void theBuildMakesNoExternalRequests() throws Exception {
        // XML namespaces (w3.org) and React's error-decoder link are strings, not requests.
        Pattern external = Pattern.compile("(?:src|href)\\s*=\\s*[\"']https?://|url\\(\\s*[\"']?https?://|@import\\s+[\"']?(?:url\\()?https?://"
                + "|fetch\\(\\s*[\"']https?://|fonts\\.(?:googleapis|gstatic)\\.com|cdn\\.jsdelivr|unpkg\\.com|cdnjs\\.");
        try (Stream<Path> files = Files.walk(STATIC)) {
            for (Path f : files.filter(Files::isRegularFile).filter(p -> p.toString().matches(".*\\.(html|js|css)$")).toList()) {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                assertThat(external.matcher(text).find()).as("%s requests an external URL", f).isFalse();
            }
        }
    }

    @Test
    void noServerSideTemplateEngineIsOnTheClasspath() {
        for (String cls : new String[] {"org.thymeleaf.TemplateEngine", "freemarker.template.Configuration", "org.apache.velocity.app.VelocityEngine", "com.github.mustachejava.Mustache"}) {
            boolean present;
            try {
                Class.forName(cls);
                present = true;
            } catch (ClassNotFoundException e) {
                present = false;
            }
            assertThat(present).as("%s should not be a dependency", cls).isFalse();
        }
    }
}
