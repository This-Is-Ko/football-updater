package com.ko.footballupdater.unit.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ForwardedHeadersTest {

    // Behind the Cloudflare tunnel, redirects (login page, saved request) must keep the public https scheme
    @Test
    public void applicationProperties_trustsForwardedHeadersByDefault() throws Exception {
        Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
        assertEquals("${SERVER_FORWARD_HEADERS_STRATEGY:framework}", properties.getProperty("server.forward-headers-strategy"));
    }
}
