package pl.krktransit.journeyplanner.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class ThirdPartyNoticesTest {
    @Test
    void noticeNamesEveryMitLibraryWithItsCopyrightAndTheLicence() throws IOException {
        var notice = new ClassPathResource("META-INF/THIRD-PARTY-NOTICES.txt")
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(notice).contains("naviqore-raptor", "naviqore-utils", "slf4j-api", "jul-to-slf4j",
                "animal-sniffer-annotations");
        assertThat(notice).contains("Copyright (c) 2024 Naviqore",
                "Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)", "Copyright (c) 2009 codehaus.org.");
        assertThat(notice).contains("Permission is hereby granted, free of charge",
                "THE SOFTWARE IS PROVIDED \"AS IS\"");
    }
}
